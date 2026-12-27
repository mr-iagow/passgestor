// Package core é o núcleo do PassGestor. A interface pública usa só tipos
// aceitos pelo gomobile (string, bool, error); listas voltam como JSON.
package core

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/google/uuid"
	"github.com/passbolt/go-passbolt/api"
)

// Códigos no início da mensagem de erro, para a interface decidir o que mostrar.
const (
	codeInsecure    = "INSECURE_URL"
	codeKey         = "BAD_KEY"
	codeServer      = "SERVER_MISMATCH"
	codeNotAdmin    = "NOT_ADMIN"
	codeRefused     = "AUTH_REFUSED"
	codeMFARequired = "MFA_REQUIRED"
	codeMFAInvalid  = "MFA_INVALID"
	codeReadOnly    = "READ_ONLY"
	codeSelf        = "SELF_ACTION"
	codeLastAdmin   = "LAST_ADMIN"
	codeConfirm     = "CONFIRMATION_MISMATCH"
	codeNoSession   = "NO_SESSION"
	codeRole        = "UNKNOWN_ROLE"
	codeInput       = "INVALID_INPUT"
	codeHealth      = "HEALTH_UNAVAILABLE"
	codeNotPending  = "NOT_PENDING"
	codeUnavailable = "ACTION_UNAVAILABLE"

	// Fase 5 (contrato 10.5)
	codeConflict        = "CONFLICT"
	codePermission      = "PERMISSION_DENIED"
	codeNoOwner         = "NO_OWNER"
	codeMetaUntrusted   = "METADATA_KEY_UNTRUSTED"
	codeMetaUnavailable = "METADATA_KEY_UNAVAILABLE"
)

// timeout é variável só para os testes encurtarem; não muda em produção.
var timeout = 30 * time.Second

func fail(code, msg string) error { return errors.New(code + ": " + msg) }

// Session é uma conexão autenticada com um Passbolt.
type Session struct {
	client   *api.Client
	me       string
	loggedIn bool
	readOnly bool
	vault    vault // Fase 4: parâmetros TOTP só na memória (phase4.go)
	// Fase 5: impressão digital (40 hex maiúsculas) da chave de metadados em que
	// o usuário confiou (trustMetadataKey); vazia = nenhuma (phase5.go).
	trustedMetaFP string
	// Fase 5 (B1): resultado do último simulateShare (item + mudanças + quem
	// ganha/perde acesso); shareResource só grava se a simulação final for igual.
	lastShareSim *shareSimRecord
}

// NewSession abre a chave privada. Nada é enviado ao servidor ainda.
// A sessão começa em modo somente leitura.
func NewSession(serverURL, privateKey, passphrase string) (*Session, error) {
	u, err := url.Parse(strings.TrimSpace(serverURL))
	if err != nil || u.Host == "" {
		return nil, fail(codeInsecure, "endereço do servidor inválido")
	}
	if u.Scheme != "https" && !(u.Scheme == "http" && isLoopback(u.Hostname())) {
		return nil, fail(codeInsecure, "use https")
	}
	if strings.TrimSpace(privateKey) == "" {
		return nil, fail(codeKey, "chave ou passphrase incorreta")
	}
	c, err := api.NewClient(&http.Client{Timeout: timeout, Transport: &callRecorder{next: baseTransport()}}, "PassGestor/0.1", u.String(), privateKey, passphrase)
	if err != nil {
		return nil, fail(codeKey, "chave ou passphrase incorreta")
	}
	return &Session{client: c, readOnly: true}, nil
}

func isLoopback(host string) bool {
	ip := net.ParseIP(host)
	return host == "localhost" || (ip != nil && ip.IsLoopback())
}

// SetReadOnly liga ou desliga a trava de escrita.
func (s *Session) SetReadOnly(v bool) { s.readOnly = v }

// ServerFingerprint devolve a impressão digital da chave do servidor,
// para o usuário conferir no primeiro acesso.
func (s *Session) ServerFingerprint() (string, error) {
	if s.client == nil {
		return "", fail(codeNoSession, "sessão encerrada")
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	_, fp, err := s.client.GetPublicKey(ctx)
	return fp, err
}

// Login confere o servidor, autentica e exige conta admin.
// pinnedFingerprint é a impressão digital aceita no primeiro acesso.
// totp é o código de 6 dígitos; deixe vazio se o servidor não pedir.
func (s *Session) Login(pinnedFingerprint, totp string) error {
	if s.client == nil {
		return fail(codeNoSession, "sessão encerrada")
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	// A chave é buscada uma vez só: a mesma que teve a impressão digital
	// conferida cifra o desafio abaixo. Não usar SetupServerVerification, que
	// busca a chave de novo e permitiria trocar a chave entre as duas buscas.
	armored, fp, err := s.client.GetPublicKey(ctx)
	if err != nil {
		return err
	}
	if pinnedFingerprint == "" || !strings.EqualFold(fp, pinnedFingerprint) {
		return fail(codeServer, "a chave do servidor não é a esperada")
	}
	// O servidor precisa provar que tem a chave privada correspondente.
	if err := s.verifyServer(ctx, armored); err != nil {
		// A impressão digital já conferiu. O Passbolt falha aqui também quando a
		// conta foi suspensa ou removida, sem distinguir os casos.
		return fail(codeRefused, "o servidor recusou a conta: confira se ela não foi suspensa ou removida")
	}

	var mfaErr error
	s.client.MFACallback = func(ctx context.Context, c *api.Client, _ *api.APIResponse) (http.Cookie, error) {
		if totp == "" {
			mfaErr = fail(codeMFARequired, "informe o código de verificação")
			return http.Cookie{}, mfaErr
		}
		raw, _, err := c.DoCustomRequestAndReturnRawResponseV5(ctx, "POST", "mfa/verify/totp.json", api.MFAChallengeResponse{TOTP: totp}, nil)
		if err == nil {
			for _, ck := range raw.Cookies() {
				if ck.Name == "passbolt_mfa" {
					return *ck, nil
				}
			}
		}
		mfaErr = fail(codeMFAInvalid, "código recusado")
		return http.Cookie{}, mfaErr
	}

	if err := s.client.Login(ctx); err != nil {
		if mfaErr != nil {
			return mfaErr
		}
		return err
	}
	me, err := s.client.GetMe(ctx)
	if err != nil {
		if mfaErr != nil {
			return mfaErr
		}
		return err
	}
	if me.Role == nil || me.Role.Name != "admin" {
		_ = s.client.Logout(ctx)
		return fail(codeNotAdmin, "esta conta não é administradora")
	}
	s.me, s.loggedIn = me.ID, true
	return nil
}

// verifyServer manda ao servidor um token cifrado com serverKey (a chave já
// conferida) e exige que ele devolva o token decifrado.
func (s *Session) verifyServer(ctx context.Context, serverKey string) error {
	key, err := crypto.NewKeyFromArmored(serverKey)
	if err != nil {
		return err
	}
	id, err := uuid.NewRandom()
	if err != nil {
		return err
	}
	token := "gpgauthv1.3.0|36|" + id.String() + "|gpgauthv1.3.0"
	enc, err := s.client.EncryptMessageWithKey(key, token)
	if err != nil {
		return err
	}
	return s.client.VerifyServer(ctx, token, enc)
}

// Close descarta o cliente sem falar com o servidor (para quando o Logout não
// foi feito ou falhou). Depois dele, todos os métodos devolvem NO_SESSION e a
// Session não é reutilizável. Limpa os caches de chaves da biblioteca e solta a
// referência à chave privada para o coletor de lixo; não encerra a sessão no
// servidor e não garante que a chave seja apagada da memória (o Go não permite
// zerar a chave aberta sem o Logout HTTP da go-passbolt).
// Não chamar ao mesmo tempo que outro método da mesma Session.
func (s *Session) Close() {
	s.vault.wipe()
	s.trustedMetaFP = ""
	s.lastShareSim = nil
	if s.client != nil {
		s.dropPendingKeys()
		s.client.ClearCache()
	}
	s.client, s.me, s.loggedIn = nil, "", false
}

// Logout encerra a sessão e apaga a chave da memória. A Session não é reutilizável.
func (s *Session) Logout() error {
	s.vault.wipe()
	s.trustedMetaFP = ""
	s.lastShareSim = nil
	s.dropPendingKeys()
	if !s.loggedIn {
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	s.loggedIn = false
	return s.client.Logout(ctx)
}

func (s *Session) begin(write bool) (context.Context, context.CancelFunc, error) {
	if !s.loggedIn {
		return nil, nil, fail(codeNoSession, "faça login")
	}
	if write && s.readOnly {
		return nil, nil, fail(codeReadOnly, "o modo somente leitura está ligado")
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	return ctx, cancel, nil
}

func toJSON(v any) (string, error) {
	b, err := json.Marshal(v)
	return string(b), err
}
