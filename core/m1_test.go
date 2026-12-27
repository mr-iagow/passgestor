package core

// Achado M1 da revisão de segurança: a chave com a impressão digital conferida
// tem que ser a mesma usada no desafio de verificação do servidor.
// E Close() (achado B2).

import (
	"encoding/json"
	"net/http"
	"strings"
	"sync"
	"testing"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
)

var (
	m1KeyOnce sync.Once
	m1KeyB    unitKeyPair // chave do impostor
	m1KeyErr  error
)

func m1Keys(t *testing.T) {
	t.Helper()
	unitKeys(t)
	m1KeyOnce.Do(func() { m1KeyB, m1KeyErr = unitGenKey("Impostor", "impostor@example.com", "") })
	if m1KeyErr != nil {
		t.Fatal("gerar chave do impostor:", m1KeyErr)
	}
}

// m1Decrypt devolve o token decifrado com a chave privada (sem passphrase) ou "".
func m1Decrypt(t *testing.T, priv, enc string) string {
	t.Helper()
	k, err := crypto.NewKeyFromArmored(priv)
	if err != nil {
		t.Errorf("abrir chave do servidor falso: %v", err)
		return ""
	}
	dec, err := crypto.PGP().Decryption().DecryptionKey(k).New()
	if err != nil {
		t.Errorf("preparar decifragem: %v", err)
		return ""
	}
	res, err := dec.Decrypt([]byte(enc), crypto.Armor)
	if err != nil {
		return ""
	}
	return string(res.Bytes())
}

// m1Server: GET /auth/verify.json devolve keyFor(n) na n-ésima chamada (1, 2, ...);
// POST /auth/verify.json responde o desafio se conseguir decifrar com a chave
// privada de decryptWith. Conta as buscas e as decifragens bem-sucedidas.
type m1Counts struct {
	mu        sync.Mutex
	gets      int
	decrypted int
}

func m1Server(t *testing.T, keyFor func(n int) unitKeyPair, decryptWith unitKeyPair) (*unitFakeServer, *m1Counts) {
	t.Helper()
	c := &m1Counts{}
	f := unitServer(t, map[string]http.HandlerFunc{
		"GET /auth/verify.json": func(w http.ResponseWriter, r *http.Request) {
			c.mu.Lock()
			c.gets++
			k := keyFor(c.gets)
			c.mu.Unlock()
			unitWriteAPI(w, "success", 200, map[string]string{"fingerprint": "ignorado", "keydata": k.public})
		},
		"POST /auth/verify.json": func(w http.ResponseWriter, r *http.Request) {
			var body struct {
				Req struct {
					Token string `json:"server_verify_token"`
				} `json:"gpg_auth"`
			}
			_ = json.NewDecoder(r.Body).Decode(&body)
			token := m1Decrypt(t, decryptWith.private, body.Req.Token)
			if token == "" {
				unitWriteAPI(w, "error", 400, nil)
				return
			}
			c.mu.Lock()
			c.decrypted++
			c.mu.Unlock()
			w.Header().Set("X-GPGAuth-Verify-Response", token)
			unitWriteAPI(w, "success", 200, nil)
		},
	})
	return f, c
}

// Impostor devolve a chave verdadeira (A) na 1ª busca e a dele (B) nas seguintes.
// O login tem que falhar sem o impostor conseguir decifrar o desafio.
func TestUnitM1ChaveTrocadaEntreBuscas(t *testing.T) {
	m1Keys(t)
	f, c := m1Server(t, func(n int) unitKeyPair {
		if n == 1 {
			return unitSrvKey
		}
		return m1KeyB
	}, m1KeyB)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	unitWantCode(t, s.Login(unitSrvKey.fingerprint, ""), codeRefused, "chave trocada entre buscas")
	if s.loggedIn {
		t.Fatal("sessão ficou logada")
	}
	if c.gets != 1 {
		t.Fatalf("a chave do servidor deve ser buscada uma vez só no Login, foi %d", c.gets)
	}
	if c.decrypted != 0 {
		t.Fatal("o impostor decifrou o desafio com a chave B")
	}
	for _, p := range f.seen() {
		if strings.HasPrefix(p, "POST /auth/login") {
			t.Fatalf("seguiu para a autenticação (%s) com servidor não verificado", p)
		}
	}
}

// Controle: servidor honesto (chave A nas duas pontas) passa da verificação
// com o desafio cifrado pela chave conferida e segue para /auth/login.json.
func TestUnitM1ServidorHonestoPassaVerificacao(t *testing.T) {
	m1Keys(t)
	f, c := m1Server(t, func(int) unitKeyPair { return unitSrvKey }, unitSrvKey)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	err = s.Login(unitSrvKey.fingerprint, "")
	if err == nil {
		t.Fatal("servidor falso não implementa o login: esperava erro")
	}
	for _, code := range []string{codeServer, codeRefused} {
		if strings.HasPrefix(err.Error(), code+": ") {
			t.Fatalf("verificação deveria ter passado, veio %q", err.Error())
		}
	}
	if c.gets != 1 || c.decrypted != 1 {
		t.Fatalf("esperava 1 busca e 1 desafio decifrado, veio %d e %d", c.gets, c.decrypted)
	}
	if !strings.Contains(strings.Join(f.seen(), ","), "POST /auth/login.json") {
		t.Fatalf("não seguiu para /auth/login.json: %v", f.seen())
	}
}

// ---------------------------------------------------------------- Close (B2)

func TestUnitCloseDescartaCliente(t *testing.T) {
	f := unitServer(t, nil)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn = true
	s.Close()
	if s.client != nil || s.loggedIn {
		t.Fatal("Close deve soltar o cliente e desligar o login")
	}
	s.Close() // segunda vez não pode quebrar

	_, err = s.ServerFingerprint()
	unitWantCode(t, err, codeNoSession, "ServerFingerprint")
	unitWantCode(t, s.Login(unitSrvKey.fingerprint, ""), codeNoSession, "Login")
	_, err = s.ListUsers()
	unitWantCode(t, err, codeNoSession, "ListUsers")
	_, err = s.ListGroups()
	unitWantCode(t, err, codeNoSession, "ListGroups")
	_, err = s.ListRoles()
	unitWantCode(t, err, codeNoSession, "ListRoles")
	_, err = s.CheckDelete("id")
	unitWantCode(t, err, codeNoSession, "CheckDelete")
	s.SetReadOnly(false)
	_, err = s.InviteUser("novo@example.com", "Novo", "Teste", "user")
	unitWantCode(t, err, codeNoSession, "InviteUser")
	unitWantCode(t, s.Suspend("id"), codeNoSession, "Suspend")
	if err := s.Logout(); err != nil {
		t.Fatalf("Logout depois de Close deveria ser nil, veio %v", err)
	}
	if p := f.seen(); len(p) != 0 {
		t.Fatalf("Close e chamadas depois dele não podem usar a rede: %v", p)
	}
}
