package core

// Fase 5: escrita de senhas (contrato, seção 10). Todas as escritas usam
// begin(true) (somente leitura → READ_ONLY), esvaziam a fila de chaves de
// sessão da biblioteca (dropPendingKeys), recuperam pânicos com texto fixo e
// tiram do vault TOTP a entrada do item. Nenhum texto de erro cita valor de
// campo, segredo, corpo de resposta ou mensagem do jsonschema.
//
// Ordem das verificações (contrato 10): NO_SESSION → READ_ONLY → validação
// local (INVALID_INPUT, TOTP_INVALID) → GET do item (404 → RESOURCE_GONE) →
// permissão (PERMISSION_DENIED) → CONFLICT → chave de metadados
// (METADATA_KEY_UNTRUSTED / _UNAVAILABLE) → escrita.
//
// Os corpos de POST/PUT são montados aqui (mapas), sem helper.CreateResourceGeneric
// nem helper.UpdateResourceGeneric: a biblioteca valida no modo estrito (recusaria
// campos desconhecidos que o contrato manda preservar), não troca o tipo do item,
// ignora string vazia na v4 (omitempty) e escolhe a chave de metadados sem filtrar
// expirada/excluída e sem a conferência humana da impressão digital (F5-17).

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/passbolt/go-passbolt/api"
	"github.com/santhosh-tekuri/jsonschema/v6"
)

// ---------------------------------------------------------------- tipos editáveis (decisão 9)

const (
	kindPassword     = "password"
	kindPasswordTotp = "password_totp"
	kindTotp         = "totp"
)

type editableType struct {
	kind string
	v5   bool
}

// editableTypes: os únicos tipos que o app cria e edita. Nunca v5-password-string.
var editableTypes = map[string]editableType{
	"v5-default":                {kindPassword, true},
	"v5-default-with-totp":      {kindPasswordTotp, true},
	"v5-totp-standalone":        {kindTotp, true},
	"password-and-description":  {kindPassword, false},
	"password-description-totp": {kindPasswordTotp, false},
	"totp":                      {kindTotp, false},
}

func slugFor(kind string, v5 bool) string {
	for slug, et := range editableTypes {
		if et.kind == kind && et.v5 == v5 {
			return slug
		}
	}
	return ""
}

func kindHasPassword(kind string) bool { return kind == kindPassword || kind == kindPasswordTotp }
func kindHasTotp(kind string) bool     { return kind == kindPasswordTotp || kind == kindTotp }

// Limites dos esquemas embutidos (api/schemas da go-passbolt v0.8.5, iguais aos
// do passbolt_api); contados em caracteres, como o maxLength do JSON Schema.
const (
	maxName     = 255
	maxUsername = 255
	maxURI      = 1024
	maxURIs     = 32
	maxPassword = 4096
	maxNoteV5   = 50000
	maxNoteV4   = 10000
	maxTotpKey  = 1024
)

// ---------------------------------------------------------------- entrada (contrato 10.2)

// resourceInput é o ResourceInput já lido. Ponteiro nil = campo ausente (manter,
// na edição). Carrega segredo: String/GoString mascarados.
type resourceInput struct {
	kind       string
	folder     *string
	name       *string
	username   *string
	uris       *[]string
	password   *string
	note       *string
	totp       map[string]any // normalizado (secret_key em maiúsculas, sem espaços nem '=')
	totpSet    bool
	totpRemove bool
}

func (resourceInput) String() string   { return "resourceInput{***}" }
func (resourceInput) GoString() string { return "resourceInput{***}" }

// totpInput é o TOTP digitado. Carrega segredo: String/GoString mascarados.
type totpInput struct {
	SecretKey string `json:"secretKey"`
	Algorithm string `json:"algorithm"`
	Digits    int    `json:"digits"`
	Period    int    `json:"period"`
}

func (totpInput) String() string   { return "totpInput{***}" }
func (totpInput) GoString() string { return "totpInput{***}" }

func isNullJSON(r json.RawMessage) bool {
	t := bytes.TrimSpace(r)
	return len(t) == 0 || string(t) == "null"
}

func parseResourceInput(raw string) (*resourceInput, error) {
	var m map[string]json.RawMessage
	if json.Unmarshal([]byte(raw), &m) != nil || m == nil {
		return nil, fail(codeInput, "dados do item em formato inválido")
	}
	in := &resourceInput{}
	str := func(key, label string) (*string, error) {
		v, ok := m[key]
		if !ok || isNullJSON(v) {
			return nil, nil
		}
		var s string
		if json.Unmarshal(v, &s) != nil {
			return nil, fail(codeInput, label+": formato inválido")
		}
		return &s, nil
	}
	var err error
	var kind *string
	if kind, err = str("kind", "tipo"); err != nil {
		return nil, err
	}
	if kind != nil {
		in.kind = *kind
	}
	if in.folder, err = str("folderParentId", "pasta"); err != nil {
		return nil, err
	}
	if in.name, err = str("name", "nome"); err != nil {
		return nil, err
	}
	if in.username, err = str("username", "usuário"); err != nil {
		return nil, err
	}
	if in.password, err = str("password", "senha"); err != nil {
		return nil, err
	}
	if in.note, err = str("note", "notas"); err != nil {
		return nil, err
	}
	if v, ok := m["uris"]; ok && !isNullJSON(v) {
		var l []string
		if json.Unmarshal(v, &l) != nil {
			return nil, fail(codeInput, "URLs: formato inválido")
		}
		in.uris = &l
	}
	if v, ok := m["totp"]; ok {
		if isNullJSON(v) {
			in.totpRemove = true
		} else {
			if in.totp, err = normTotp(v); err != nil {
				return nil, err
			}
			in.totpSet = true
		}
	}
	// Espaços nas pontas saem; URLs vazias são ignoradas (F5-01 item 2).
	for _, p := range []*string{in.name, in.username, in.folder} {
		if p != nil {
			*p = strings.TrimSpace(*p)
		}
	}
	if in.uris != nil {
		clean := []string{}
		for _, u := range *in.uris {
			if u = strings.TrimSpace(u); u != "" {
				clean = append(clean, u)
			}
		}
		in.uris = &clean
	}
	return in, nil
}

// normTotp valida (core/totp.go) e normaliza o TOTP para o formato do segredo
// do Passbolt: {"algorithm","secret_key","digits","period"}. Erro: TOTP_INVALID.
func normTotp(raw json.RawMessage) (map[string]any, error) {
	var in totpInput
	if json.Unmarshal(raw, &in) != nil {
		return nil, fail(codeTotpInvalid, "configuração TOTP em formato inválido")
	}
	return totpDoc(in)
}

func totpDoc(in totpInput) (map[string]any, error) {
	var b strings.Builder
	for _, r := range in.SecretKey {
		switch {
		case r == ' ' || r == '\t' || r == '\n' || r == '\r':
		case r >= 'a' && r <= 'z':
			b.WriteRune(r - 'a' + 'A')
		default:
			b.WriteRune(r)
		}
	}
	key := strings.TrimRight(b.String(), "=")
	if len(key) > maxTotpKey {
		return nil, fail(codeTotpInvalid, "segredo TOTP muito longo")
	}
	digits := in.Digits
	if digits == 0 {
		digits = 6
	}
	p, err := parseTOTP(key, in.Algorithm, digits, in.Period)
	if err != nil {
		return nil, err
	}
	doc := map[string]any{"algorithm": p.algo, "secret_key": key, "digits": p.digits, "period": p.period}
	p.wipe()
	return doc, nil
}

func tooLong(s string, max int) bool { return utf8.RuneCountInString(s) > max }

// checkInput valida os campos presentes contra o tipo de destino (kind, v5).
// create exige os campos obrigatórios.
func checkInput(in *resourceInput, kind string, v5, create bool) error {
	if in.name != nil {
		if *in.name == "" {
			return fail(codeInput, "informe o nome")
		}
		if tooLong(*in.name, maxName) {
			return fail(codeInput, "nome: muito longo (máx. 255 caracteres)")
		}
	} else if create {
		return fail(codeInput, "informe o nome")
	}
	if in.username != nil {
		if tooLong(*in.username, maxUsername) {
			return fail(codeInput, "usuário: muito longo (máx. 255 caracteres)")
		}
		if kind == kindTotp && *in.username != "" {
			return fail(codeInput, "o tipo Só TOTP não tem usuário")
		}
	}
	if in.uris != nil {
		if len(*in.uris) > maxURIs {
			return fail(codeInput, "URLs: no máximo 32")
		}
		if !v5 && len(*in.uris) > 1 {
			return fail(codeInput, "URLs: este servidor guarda só uma URL por item")
		}
		for _, u := range *in.uris {
			if tooLong(u, maxURI) {
				return fail(codeInput, "URL: muito longa (máx. 1024 caracteres)")
			}
		}
	}
	if in.password != nil {
		if !kindHasPassword(kind) {
			if *in.password != "" {
				return fail(codeInput, "o tipo Só TOTP não tem senha")
			}
		} else if *in.password == "" {
			return fail(codeInput, "informe a senha")
		}
		if tooLong(*in.password, maxPassword) {
			return fail(codeInput, "senha: muito longa (máx. 4096 caracteres)")
		}
	} else if create && kindHasPassword(kind) {
		return fail(codeInput, "informe a senha")
	}
	if in.note != nil {
		// Decisão 5: notas só no segredo. O segredo do Só TOTP não tem campo de notas.
		if kind == kindTotp && *in.note != "" {
			return fail(codeInput, "o tipo Só TOTP não guarda notas")
		}
		max := maxNoteV4
		if v5 {
			max = maxNoteV5
		}
		if tooLong(*in.note, max) {
			if v5 {
				return fail(codeInput, "notas: muito longas (máx. 50000 caracteres)")
			}
			return fail(codeInput, "notas: muito longas (máx. 10000 caracteres)")
		}
	}
	if create {
		if kindHasTotp(kind) && !in.totpSet {
			return fail(codeTotpInvalid, "informe o segredo TOTP")
		}
		if !kindHasTotp(kind) && in.totpSet {
			return fail(codeInput, "o tipo Senha não tem TOTP (use Senha + TOTP)")
		}
	}
	if in.folder != nil && *in.folder != "" && !validID(*in.folder) {
		return fail(codeInput, "id de pasta inválido")
	}
	return nil
}

// ---------------------------------------------------------------- esquema (modo tolerante)

var schemaCache sync.Map // slug + "|r" / "|s" → *jsonschema.Schema

// validateDoc valida o documento final contra o esquema embutido do tipo, no
// modo tolerante (campos desconhecidos passam: o contrato manda preservá-los).
// Falha = INVALID_INPUT com texto fixo (o jsonschema pode citar valores).
func validateDoc(rt *api.ResourceType, secret bool, doc any) error {
	key := rt.Slug + "|r"
	if secret {
		key = rt.Slug + "|s"
	}
	var sch *jsonschema.Schema
	if v, ok := schemaCache.Load(key); ok {
		sch = v.(*jsonschema.Schema)
	} else {
		def, err := rt.Schema()
		if err != nil {
			return fail(codeInput, "tipo de item não suportado")
		}
		node := def.Resource
		if secret {
			node = def.Secret
		}
		comp := jsonschema.NewCompiler()
		if comp.AddResource("urn:passgestor:schema", node) != nil {
			return fail(codeInput, "tipo de item não suportado")
		}
		if sch, err = comp.Compile("urn:passgestor:schema"); err != nil {
			return fail(codeInput, "tipo de item não suportado")
		}
		schemaCache.Store(key, sch)
	}
	b, err := json.Marshal(doc)
	if err != nil {
		return fail(codeInput, "dados do item em formato inválido")
	}
	var v any
	if json.Unmarshal(b, &v) != nil {
		return fail(codeInput, "dados do item em formato inválido")
	}
	if sch.Validate(v) != nil {
		if secret {
			return fail(codeInput, "o segredo não está no formato do tipo do item")
		}
		return fail(codeInput, "os dados do item não estão no formato do tipo")
	}
	return nil
}

// ---------------------------------------------------------------- chave de metadados (10.4)

type pbMetadataKey struct {
	ID                  string          `json:"id"`
	Fingerprint         string          `json:"fingerprint"`
	ArmoredKey          string          `json:"armored_key"`
	Created             *api.Time       `json:"created"`
	Expired             json.RawMessage `json:"expired"`
	Deleted             json.RawMessage `json:"deleted"`
	MetadataPrivateKeys []struct {
		UserID *string `json:"user_id"`
		Data   string  `json:"data"`
	} `json:"metadata_private_keys"`
}

type metaKeysQuery struct {
	ContainPrivate bool `url:"contain[metadata_private_keys],omitempty"`
}

var fpRe = regexp.MustCompile(`^(?:[0-9A-F]{40}|[0-9A-F]{64})$`)

// normFP: maiúsculas, sem espaços. "" continua "".
func normFP(fp string) string {
	return strings.ToUpper(strings.Join(strings.Fields(fp), ""))
}

// groupFP mostra a impressão digital em blocos de 4 (F5-17).
func groupFP(fp string) string {
	var b strings.Builder
	for i := 0; i < len(fp); i += 4 {
		if i > 0 {
			b.WriteByte(' ')
		}
		b.WriteString(fp[i:min(i+4, len(fp))])
	}
	return b.String()
}

func metaUnavailable(msg string) error { return fail(codeMetaUnavailable, msg) }

// activeMetaKey busca a chave de metadados compartilhada ativa (sem expired nem
// deleted; havendo mais de uma, a criada por último) e decifra a cópia da conta.
// A cópia assinada pelo servidor (zero_knowledge_key_share=false) é aceita: a
// assinatura não é conferida aqui; quem confere é o usuário, pela impressão
// digital (metaKeyForWrite). Devolve id, chave privada (o chamador limpa) e a
// impressão digital (40 ou 64 hex maiúsculas) da chave que de fato cifraria.
func (s *Session) activeMetaKey(ctx context.Context) (string, *crypto.Key, string, error) {
	var list []pbMetadataKey
	if status, err := s.get(ctx, "/metadata/keys.json", metaKeysQuery{ContainPrivate: true}, &list); err != nil {
		if status == http.StatusUnauthorized {
			return "", nil, "", s.mapErr(status, err, false)
		}
		if status >= 400 && status < 500 {
			return "", nil, "", metaUnavailable("o servidor não oferece chave de metadados")
		}
		if errors.Is(err, errFormat) {
			return "", nil, "", metaUnavailable("chave de metadados em formato inesperado")
		}
		return "", nil, "", err
	}
	var best *pbMetadataKey
	for i := range list {
		k := &list[i]
		if !isNullJSON(k.Expired) || !isNullJSON(k.Deleted) || k.ID == "" {
			continue
		}
		if best == nil || (k.Created != nil && (best.Created == nil || k.Created.After(best.Created.Time))) {
			best = k
		}
	}
	if best == nil {
		return "", nil, "", metaUnavailable("o servidor não tem chave de metadados ativa")
	}
	var data string
	for _, p := range best.MetadataPrivateKeys {
		if p.UserID != nil && s.me != "" && strings.EqualFold(*p.UserID, s.me) {
			data = p.Data
			break
		}
	}
	if data == "" {
		return "", nil, "", metaUnavailable("sua conta não tem a chave de metadados deste servidor")
	}
	plain, err := s.client.DecryptMessage(data)
	if err != nil {
		return "", nil, "", metaUnavailable("a cópia da chave de metadados não decifra com a sua chave")
	}
	var pk api.MetadataPrivateKeyData
	if json.Unmarshal([]byte(plain), &pk) != nil || pk.ObjectType != "PASSBOLT_METADATA_PRIVATE_KEY" || pk.ArmoredKey == "" {
		return "", nil, "", metaUnavailable("chave de metadados em formato inesperado")
	}
	key, err := api.GetPrivateKeyFromArmor(pk.ArmoredKey, []byte(pk.Passphrase))
	if err != nil || !key.IsPrivate() {
		return "", nil, "", metaUnavailable("chave de metadados em formato inesperado")
	}
	fp := strings.ToUpper(key.GetFingerprint())
	// A pública anunciada (que os outros clientes usam para cifrar) tem de ser a mesma.
	if best.ArmoredKey != "" {
		pub, err := crypto.NewKeyFromArmored(best.ArmoredKey)
		if err != nil || !strings.EqualFold(pub.GetFingerprint(), fp) {
			key.ClearPrivateParams()
			return "", nil, "", metaUnavailable("a chave pública de metadados não corresponde à privada")
		}
	} else if best.Fingerprint != "" && !strings.EqualFold(best.Fingerprint, fp) {
		key.ClearPrivateParams()
		return "", nil, "", metaUnavailable("a chave pública de metadados não corresponde à privada")
	}
	if key.IsExpired(time.Now().Unix()) || !key.CanEncrypt(time.Now().Unix()) {
		key.ClearPrivateParams()
		return "", nil, "", metaUnavailable("a chave de metadados está expirada ou revogada")
	}
	return best.ID, key, fp, nil
}

// metaKeyForWrite: a chave de metadados compartilhada só serve para cifrar se a
// impressão digital for a confiada pelo usuário (trustMetadataKey).
func (s *Session) metaKeyForWrite(ctx context.Context) (string, *crypto.Key, error) {
	id, key, fp, err := s.activeMetaKey(ctx)
	if err != nil {
		return "", nil, err
	}
	if s.trustedMetaFP == "" {
		key.ClearPrivateParams()
		return "", nil, fail(codeMetaUntrusted, "nenhuma chave de metadados confirmada; impressão atual: "+groupFP(fp))
	}
	if fp != s.trustedMetaFP {
		key.ClearPrivateParams()
		return "", nil, fail(codeMetaUntrusted, "a chave de metadados do servidor mudou desde que você a confirmou; impressão atual: "+groupFP(fp))
	}
	// Mantém a biblioteca coerente (minúsculas, como GetFingerprint).
	s.client.SetTrustedMetadatakeyFingerprint(strings.ToLower(fp), time.Time{})
	return id, key, nil
}

type metadataKeyView struct {
	Fingerprint string `json:"fingerprint"`
	Trusted     bool   `json:"trusted"`
}

// MetadataKeyInfo devolve JSON {"fingerprint","trusted"} da chave de metadados
// compartilhada ativa (F5-17). Só leitura; funciona com setReadOnly(true).
func (s *Session) MetadataKeyInfo() (out string, err error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	defer recoverWrite(&err, nil)
	defer s.dropPendingKeys()
	_, key, fp, err := s.activeMetaKey(ctx)
	if err != nil {
		return "", err
	}
	key.ClearPrivateParams()
	return toJSON(metadataKeyView{Fingerprint: fp, Trusted: s.trustedMetaFP != "" && fp == s.trustedMetaFP})
}

// TrustMetadataKey entrega ao núcleo a impressão digital confiada (do cofre ou
// recém-confirmada). "" = nenhuma. Não vai à rede. Aceita espaços e minúsculas;
// precisa ter 40 (ou 64) dígitos hexadecimais.
func (s *Session) TrustMetadataKey(fingerprint string) (err error) {
	defer recoverWrite(&err, nil)
	if s.client == nil {
		return fail(codeNoSession, "sessão encerrada")
	}
	fp := normFP(fingerprint)
	if fp != "" && !fpRe.MatchString(fp) {
		return fail(codeInput, "impressão digital inválida")
	}
	s.trustedMetaFP = fp
	return nil
}

// ---------------------------------------------------------------- HTTP de escrita e erros

// writeTrack marca se uma escrita já foi enviada nesta chamada (B8): pânico
// depois do envio não pode virar "falhou".
type writeTrack struct{ sent bool }

type writeTrackKey struct{}

// withWriteTrack acrescenta ao contexto da chamada o marcador de envio.
func withWriteTrack(ctx context.Context) (context.Context, *writeTrack) {
	wt := &writeTrack{}
	return context.WithValue(ctx, writeTrackKey{}, wt), wt
}

// send faz uma escrita e decodifica o body em out (se não for nil). Devolve o
// erro original da biblioteca (para writeErr). Marca o envio antes de chamar a
// biblioteca (a simulação de compartilhamento não grava e não conta).
func (s *Session) send(ctx context.Context, method, path string, body, out any) error {
	writes := false
	if wt, ok := ctx.Value(writeTrackKey{}).(*writeTrack); ok && !strings.HasPrefix(path, "/share/simulate/") {
		wt.sent = true
		writes = true
	}
	_, res, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, method, path, body, nil)
	if err != nil {
		return err
	}
	if out != nil && json.Unmarshal(res.Body, out) != nil {
		if writes {
			// O servidor aceitou a escrita, mas a resposta não se lê (P1 da
			// revisão de pastas): "pode ou não ter sido feita", nunca "falhou".
			return errMaybeDone
		}
		return errFormat
	}
	return nil
}

var fieldNameRe = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_.\-]{0,63}$`)

// errorNames junta os nomes (chaves) do corpo de erro de validação do Passbolt:
// campos e regras, nunca valores nem mensagens.
func errorNames(body string) []string {
	var v any
	if json.Unmarshal([]byte(body), &v) != nil {
		return nil
	}
	seen := map[string]bool{}
	var out []string
	var walk func(any, int)
	walk = func(x any, depth int) {
		if depth > 4 {
			return
		}
		switch t := x.(type) {
		case map[string]any:
			keys := make([]string, 0, len(t))
			for k := range t {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			for _, k := range keys {
				if fieldNameRe.MatchString(k) && !seen[k] {
					seen[k] = true
					out = append(out, k)
				}
				walk(t[k], depth+1)
			}
		case []any:
			for _, e := range t {
				walk(e, depth+1)
			}
		}
	}
	walk(v, 0)
	return out
}

// writeErr traduz a falha de uma chamada de escrita (contrato 10.5): 401 →
// NO_SESSION; 403 → PERMISSION_DENIED; 404 → RESOURCE_GONE; 400 com
// at_least_one_owner → NO_OWNER; 400 com has_folder_access/has_access →
// PERMISSION_DENIED; outro 400 → INVALID_INPUT com os nomes dos campos. Sem
// resposta (rede, timeout) volta como veio: o app mostra "pode ou não ter sido
// feita" (UNREACHABLE).
func (s *Session) writeErr(err error) error {
	if err == nil {
		return nil
	}
	var apiErr *api.APIError
	if !errors.As(err, &apiErr) {
		return err
	}
	switch apiErr.StatusCode {
	case http.StatusUnauthorized:
		return s.mapErr(apiErr.StatusCode, err, false)
	case http.StatusForbidden:
		return fail(codePermission, "você não tem permissão para esta ação neste item")
	case http.StatusNotFound:
		return fail(codeGone, "este item não está mais disponível para você")
	case http.StatusBadRequest, http.StatusUnprocessableEntity, http.StatusConflict:
		names := errorNames(apiErr.Body)
		for _, n := range names {
			switch n {
			case "at_least_one_owner":
				return fail(codeNoOwner, "o item precisa ter pelo menos um dono")
			case "has_folder_access", "has_access":
				return fail(codePermission, "você não tem permissão nesta pasta")
			}
		}
		if len(names) > 6 {
			names = names[:6]
		}
		if len(names) == 0 {
			return fail(codeInput, "o servidor recusou o pedido")
		}
		return fail(codeInput, "o servidor recusou o pedido ("+strings.Join(names, ", ")+")")
	}
	return err
}

// errMaybeDone: pânico depois de uma escrita enviada. Sem código, como as
// falhas sem resposta: código UNREACHABLE explícito (o CoreError.kt mapeia), e o
// app diz "pode ou não ter sido feita" (C12).
var errMaybeDone = fail("UNREACHABLE", "sem resposta confirmada do servidor depois do envio; a operação pode ou não ter sido feita")

// recoverWrite transforma pânico da biblioteca em erro com texto fixo. Com wt
// marcado (escrita já enviada) → errMaybeDone; senão INVALID_INPUT. wt nil =
// leitura.
func recoverWrite(err *error, wt *writeTrack) {
	if r := recover(); r != nil {
		if wt != nil && wt.sent {
			*err = errMaybeDone
			return
		}
		*err = fail(codeInput, "operação interrompida: dados inesperados")
	}
}

func (v *vault) drop(id string) {
	v.mu.Lock()
	defer v.mu.Unlock()
	for k, e := range v.totp {
		if strings.EqualFold(k, id) {
			e.p.wipe()
			delete(v.totp, k)
		}
	}
}

// item busca o item com a permissão da conta, o favorito e as permissões (e o
// segredo da conta, se withSecret). 403/404 → RESOURCE_GONE.
func (s *Session) item(ctx context.Context, id string, withSecret bool) (*pbResource, error) {
	var r pbResource
	q := resourcesQuery{ContainFavorite: true, ContainPermission: true, ContainPermissions: true, ContainSecret: withSecret}
	if status, err := s.get(ctx, "/resources/"+id+".json", q, &r); err != nil {
		return nil, s.mapErr(status, err, true)
	}
	if !strings.EqualFold(r.ID, id) || r.Deleted {
		return nil, fail(codeGone, "este item não está mais disponível para você")
	}
	return &r, nil
}

func permType(r *pbResource) int {
	if r.Permission == nil {
		return 0
	}
	return r.Permission.Type
}

func needLevel(r *pbResource, min int) error {
	if permType(r) < min {
		return fail(codePermission, "você não tem permissão para esta ação neste item")
	}
	return nil
}

// sameID: a não vazio e igual a b (sem diferenciar maiúsculas).
func sameID(a, b string) bool { return a != "" && strings.EqualFold(a, b) }

// mySecret devolve o segredo da conta que veio com contain[secret]. Exige
// resource_id e user_id preenchidos e iguais ao item e à conta (B2).
func mySecret(r *pbResource, me string) *api.Secret {
	for i := range r.Secrets {
		sec := &r.Secrets[i]
		if sameID(sec.ResourceID, r.ID) && sameID(sec.UserID, me) {
			return sec
		}
	}
	return nil
}

type folderQuery struct {
	ContainPermission bool `url:"contain[permission],omitempty"`
}

// folderLevel devolve o nível da conta na pasta (0 = pasta inexistente ou sem
// acesso).
func (s *Session) folderLevel(ctx context.Context, id string) (int, error) {
	var f pbFolder
	status, err := s.get(ctx, "/folders/"+id+".json", folderQuery{ContainPermission: true}, &f)
	if err != nil {
		if status == http.StatusNotFound || status == http.StatusForbidden || status == http.StatusBadRequest {
			return 0, nil
		}
		return 0, s.mapErr(status, err, false)
	}
	if f.Permission == nil {
		return 0, nil
	}
	return f.Permission.Type, nil
}

// itemView relê o item depois de gravar (com favorito e permissões). Se a
// releitura falhar, usa fallback (o que a escrita devolveu), para não dizer
// "falhou" a uma escrita que aconteceu.
func (s *Session) itemView(ctx context.Context, id string, types map[string]*api.ResourceType, fallback *pbResource) (resourceView, error) {
	r, err := s.item(ctx, id, false)
	if err != nil {
		if fallback == nil || fallback.ID == "" {
			return resourceView{}, err
		}
		r = fallback
	}
	return s.viewResource(ctx, r, types), nil
}

// ---------------------------------------------------------------- destinatários do segredo

type pbUser struct {
	ID       string `json:"id"`
	Username string `json:"username"`
	Active   bool   `json:"active"`
	Profile  *struct {
		FirstName string `json:"first_name"`
		LastName  string `json:"last_name"`
	} `json:"profile"`
	GPGKey *struct {
		ArmoredKey  string `json:"armored_key"`
		Fingerprint string `json:"fingerprint"`
	} `json:"gpgkey"`
	MissingMetadataKeyIDs []string `json:"missing_metadata_key_ids"`
}

func (u *pbUser) name() string {
	if u.Profile == nil {
		return ""
	}
	return strings.TrimSpace(u.Profile.FirstName + " " + u.Profile.LastName)
}

type usersQuery struct {
	FilterHasAccess []string `url:"filter[has-access][],omitempty"`
	ContainMissing  bool     `url:"contain[missing_metadata_key_ids],omitempty"`
}

func (s *Session) usersFull(ctx context.Context, q usersQuery) ([]pbUser, error) {
	var list []pbUser
	status, err := s.get(ctx, "/users.json", q, &list)
	if err != nil && q.ContainMissing && status == http.StatusForbidden {
		q.ContainMissing = false // só admin pode pedir; sem ela, missingMetadataKey fica falso
		status, err = s.get(ctx, "/users.json", q, &list)
	}
	if err != nil {
		return nil, s.mapErr(status, err, false)
	}
	return list, nil
}

// encryptFor cifra plain para o usuário u (assinado pela conta). A chave
// pública tem de bater com a impressão digital que o servidor anuncia.
func (s *Session) encryptFor(u *pbUser, plain string) (string, error) {
	if strings.EqualFold(u.ID, s.me) {
		enc, err := s.client.EncryptMessage(plain)
		if err != nil {
			return "", fail(codeInput, "não foi possível cifrar o segredo")
		}
		return enc, nil
	}
	if u.GPGKey == nil || u.GPGKey.ArmoredKey == "" {
		return "", fail(codeInput, "uma pessoa com acesso não tem chave pública (ainda não ativou a conta)")
	}
	pub, err := crypto.NewKeyFromArmored(u.GPGKey.ArmoredKey)
	if err != nil || (u.GPGKey.Fingerprint != "" && !strings.EqualFold(pub.GetFingerprint(), u.GPGKey.Fingerprint)) {
		return "", fail(codeInput, "a chave pública de uma pessoa com acesso é inválida")
	}
	enc, err := s.client.EncryptMessageWithKey(pub, plain)
	if err != nil {
		return "", fail(codeInput, "não foi possível cifrar o segredo")
	}
	return enc, nil
}

// secretsForAll cifra o segredo para todos com acesso ao item (inclusive pelos
// grupos: filter[has-access], que é a mesma regra que o servidor confere).
func (s *Session) secretsForAll(ctx context.Context, id, plain string) ([]map[string]any, error) {
	users, err := s.usersFull(ctx, usersQuery{FilterHasAccess: []string{id}})
	if err != nil {
		return nil, err
	}
	out := make([]map[string]any, 0, len(users))
	meFound := false
	for i := range users {
		u := &users[i]
		if strings.EqualFold(u.ID, s.me) {
			meFound = true
		}
		enc, err := s.encryptFor(u, plain)
		if err != nil {
			return nil, err
		}
		out = append(out, map[string]any{"user_id": u.ID, "data": enc})
	}
	if !meFound {
		return nil, fail(codeGone, "este item não está mais disponível para você")
	}
	return out, nil
}

// ---------------------------------------------------------------- criar

// CreateResource cria um item (contrato 10.3) e devolve JSON Resource. Tipo
// v5 quando o servidor permite criar v5; senão o equivalente v4. Pasta de
// destino exige "pode editar" nela. O segredo é cifrado só para a conta.
func (s *Session) CreateResource(input string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	in, err := parseResourceInput(input)
	if err != nil {
		return "", err
	}
	if in.kind != kindPassword && in.kind != kindPasswordTotp && in.kind != kindTotp {
		return "", fail(codeInput, "tipo de item inválido")
	}
	settings := s.client.MetadataTypeSettings()
	v5 := settings.AllowCreationOfV5Resources
	if !v5 && !settings.AllowCreationOfV4Resources {
		return "", fail(codeInput, "o servidor não permite criar itens")
	}
	if err := checkInput(in, in.kind, v5, true); err != nil {
		return "", err
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	slug := slugFor(in.kind, v5)
	var rt *api.ResourceType
	for _, t := range types {
		if t.Slug == slug {
			rt = t
			break
		}
	}
	if rt == nil {
		return "", fail(codeInput, "o servidor não oferece este tipo de item")
	}
	folder := ""
	if in.folder != nil {
		folder = *in.folder
	}
	if folder != "" {
		lvl, err := s.folderLevel(ctx, folder)
		if err != nil {
			return "", err
		}
		if lvl < permUpdate {
			return "", fail(codePermission, "você não pode criar itens nesta pasta")
		}
	}

	// Metadados.
	meta := map[string]any{"name": *in.name}
	if in.kind != kindTotp {
		meta["username"] = deref(in.username)
	}
	uris := []string{}
	if in.uris != nil {
		uris = *in.uris
	}
	if v5 {
		meta["uris"] = uris
		meta["object_type"] = api.PassboltObjectTypeResourceMetadata
		meta["resource_type_id"] = rt.ID
	} else {
		uri := ""
		if len(uris) > 0 {
			uri = uris[0]
		}
		meta["uri"] = uri
	}
	if err := validateDoc(rt, false, meta); err != nil {
		return "", err
	}

	// Segredo.
	secret := map[string]any{}
	if kindHasPassword(in.kind) {
		secret["password"] = *in.password
		if note := deref(in.note); note != "" {
			secret["description"] = note
		}
	}
	if kindHasTotp(in.kind) {
		secret["totp"] = in.totp
	}
	if v5 {
		secret["object_type"] = api.PassboltObjectTypeSecretData
	}
	defer clear(secret)
	if err := validateDoc(rt, true, secret); err != nil {
		return "", err
	}
	plain, err := json.Marshal(secret)
	if err != nil {
		return "", fail(codeInput, "dados do item em formato inválido")
	}

	body := map[string]any{"resource_type_id": rt.ID, "folder_parent_id": nil}
	if folder != "" {
		body["folder_parent_id"] = folder
	}
	if v5 {
		keyID, key, err := s.metaKeyForWrite(ctx)
		if err != nil {
			return "", err
		}
		mb, _ := json.Marshal(meta)
		enc, err := s.client.EncryptMetadataWithKeyType(key, api.MetadataKeyTypeSharedKey, string(mb))
		key.ClearPrivateParams()
		if err != nil {
			return "", fail(codeMetaUnavailable, "não foi possível cifrar com a chave de metadados")
		}
		body["metadata"], body["metadata_key_id"], body["metadata_key_type"] = enc, keyID, string(api.MetadataKeyTypeSharedKey)
	} else {
		body["name"], body["username"], body["uri"] = meta["name"], deref(in.username), meta["uri"]
	}
	encSecret, err := s.client.EncryptMessage(string(plain))
	clear(plain)
	if err != nil {
		return "", fail(codeInput, "não foi possível cifrar o segredo")
	}
	body["secrets"] = []map[string]any{{"data": encSecret}}
	// Mesma regra da biblioteca: política de expiração do servidor (só com o
	// plugin de políticas; no CE fica zerada).
	if exp := s.client.GetPasswordExpirySettings(); exp.DefaultExpiryPeriod != 0 {
		body["expired"] = time.Now().UTC().Add(time.Duration(exp.DefaultExpiryPeriod) * 24 * time.Hour).Format(time.RFC3339)
	}

	var created pbResource
	if err := s.send(ctx, http.MethodPost, "/resources.json", body, &created); err != nil {
		return "", s.writeErr(err)
	}
	if !validID(created.ID) {
		return "", errMaybeDone // enviado e aceito, mas sem id legível
	}
	s.vault.drop(created.ID)
	fallback := created
	fallback.Secrets = nil
	if fallback.Permission == nil {
		fallback.Permission = &api.Permission{Type: permOwner}
	}
	v, err := s.itemView(ctx, created.ID, types, &fallback)
	if err != nil {
		return "", err
	}
	return toJSON(v)
}

func deref(p *string) string {
	if p == nil {
		return ""
	}
	return *p
}

// ---------------------------------------------------------------- editar

// sameModified compara o modified esperado (o que listResources entregou) com o
// atual do servidor.
func sameModified(expected string, cur *api.Time) bool {
	if expected == fmtTime(cur) {
		return true
	}
	t, err := time.Parse(time.RFC3339, strings.TrimSpace(expected))
	return err == nil && cur != nil && t.Equal(cur.Time)
}

// UpdateResource edita o item (contrato 10.3) e devolve JSON Resource.
// Campos ausentes mantêm; "" limpa (nome obrigatório). "totp": null remove o
// TOTP e um objeto o substitui (os dois podem mudar o tipo entre Senha e
// Senha + TOTP). "kind" é ignorado na edição: o tipo resulta de "totp". O
// segredo só vai ao servidor se senha, notas ou TOTP vierem; aí é recifrado
// para todos com acesso. Trocar a senha limpa a expiração (decisão 10).
// Campos desconhecidos dos metadados e do segredo voltam como vieram.
func (s *Session) UpdateResource(id, expectedModified, input string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	if strings.TrimSpace(expectedModified) == "" {
		return "", fail(codeInput, "data de modificação ausente")
	}
	in, err := parseResourceInput(input)
	if err != nil {
		return "", err
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	secretChange := in.password != nil || in.note != nil || in.totpSet || in.totpRemove
	r, err := s.item(ctx, id, secretChange)
	if err != nil {
		return "", err
	}
	if err := needLevel(r, permUpdate); err != nil {
		return "", err
	}
	if !sameModified(expectedModified, r.Modified) {
		return "", fail(codeConflict, "este item foi alterado por outra pessoa; recarregue e tente de novo")
	}
	rt := types[strings.ToLower(r.ResourceTypeID)]
	if rt == nil {
		return "", fail(codeInput, "edite este tipo de item no Passbolt pelo computador")
	}
	et, ok := editableTypes[rt.Slug]
	if !ok {
		return "", fail(codeInput, "edite este tipo de item no Passbolt pelo computador")
	}
	isV5 := r.Metadata != ""
	if isV5 != et.v5 {
		return "", fail(codeInput, "edite este tipo de item no Passbolt pelo computador")
	}
	// Tipo resultante.
	newKind := et.kind
	switch {
	case in.totpRemove && et.kind == kindTotp:
		return "", fail(codeInput, "o tipo Só TOTP não pode ficar sem TOTP")
	case in.totpRemove && et.kind == kindPasswordTotp:
		newKind = kindPassword
	case in.totpSet && et.kind == kindPassword:
		newKind = kindPasswordTotp
	}
	if err := checkInput(in, newKind, isV5, false); err != nil {
		return "", err
	}
	newRT := rt
	if newKind != et.kind {
		newSlug := slugFor(newKind, isV5)
		newRT = nil
		for _, t := range types {
			if t.Slug == newSlug {
				newRT = t
				break
			}
		}
		if newRT == nil {
			return "", fail(codeInput, "o servidor não oferece este tipo de item")
		}
	}
	defer s.vault.drop(id)

	body := map[string]any{"resource_type_id": newRT.ID}

	// Metadados.
	var meta map[string]any
	if isV5 {
		raw, err := s.rawMetadata(ctx, r.ID, r.MetadataKeyID, r.MetadataKeyType, r.Metadata, true)
		if err != nil || json.Unmarshal([]byte(raw), &meta) != nil || meta == nil || !metaConsistent(meta, r.ResourceTypeID) {
			return "", fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
		}
	} else {
		meta = map[string]any{"name": r.Name, "uri": r.URI}
		if r.Username != "" || newKind != kindTotp {
			meta["username"] = r.Username
		}
	}
	if in.name != nil {
		meta["name"] = *in.name
	}
	if in.username != nil {
		meta["username"] = *in.username
	}
	if in.uris != nil {
		if isV5 {
			meta["uris"] = *in.uris
		} else {
			uri := ""
			if len(*in.uris) > 0 {
				uri = (*in.uris)[0]
			}
			meta["uri"] = uri
		}
	}
	if isV5 {
		meta["object_type"] = api.PassboltObjectTypeResourceMetadata
		meta["resource_type_id"] = newRT.ID
	}
	if err := validateDoc(newRT, false, metaForSchema(meta, isV5)); err != nil {
		return "", err
	}

	// Segredo (só se mudou, ou se o tipo mudou).
	var plain []byte
	passwordChanged := false
	if secretChange || newRT != rt {
		sec := mySecret(r, s.me)
		if sec == nil || sec.Data == "" {
			return "", fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
		}
		old, err := s.client.DecryptSecretWithResourceID(r.ID, sec.Data)
		var secret map[string]any
		if err != nil || json.Unmarshal([]byte(old), &secret) != nil || secret == nil {
			return "", fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
		}
		defer clear(secret)
		if in.password != nil && kindHasPassword(newKind) {
			if prev, _ := secret["password"].(string); prev != *in.password {
				passwordChanged = true
			}
			secret["password"] = *in.password
		}
		if in.note != nil {
			if *in.note == "" {
				delete(secret, "description")
			} else {
				secret["description"] = *in.note
			}
		}
		switch {
		case in.totpSet:
			secret["totp"] = in.totp
		case in.totpRemove:
			delete(secret, "totp")
		}
		if isV5 {
			secret["object_type"] = api.PassboltObjectTypeSecretData
		}
		if err := validateDoc(newRT, true, secret); err != nil {
			return "", err
		}
		if plain, err = json.Marshal(secret); err != nil {
			return "", fail(codeInput, "dados do item em formato inválido")
		}
		defer clear(plain)
	}

	// Chave de metadados (depois de permissão e conflito, antes de qualquer escrita).
	if isV5 {
		var key *crypto.Key
		var keyID string
		keyType := api.MetadataKeyTypeSharedKey
		if r.MetadataKeyType == api.MetadataKeyTypeUserKey && s.client.MetadataKeySettings().AllowUsageOfPersonalKeys {
			// Item pessoal: cifra de novo com a chave da própria conta.
			if key, err = s.client.GetUserPrivateKeyCopy(); err != nil {
				return "", fail(codeMetaUnavailable, "não foi possível usar a sua chave")
			}
			keyID, keyType = r.MetadataKeyID, api.MetadataKeyTypeUserKey
		} else if keyID, key, err = s.metaKeyForWrite(ctx); err != nil {
			return "", err
		}
		mb, _ := json.Marshal(meta)
		enc, err := s.client.EncryptMetadataWithKeyType(key, keyType, string(mb))
		key.ClearPrivateParams()
		if err != nil {
			return "", fail(codeMetaUnavailable, "não foi possível cifrar com a chave de metadados")
		}
		body["metadata"], body["metadata_key_id"], body["metadata_key_type"] = enc, keyID, string(keyType)
	} else {
		body["name"], body["uri"] = meta["name"], meta["uri"]
		if u, ok := meta["username"]; ok {
			body["username"] = u
		}
	}
	if plain != nil {
		secrets, err := s.secretsForAll(ctx, id, string(plain))
		if err != nil {
			return "", err
		}
		body["secrets"] = secrets
	}
	if passwordChanged && r.Expired != nil && !r.Expired.IsZero() {
		exp := s.client.GetPasswordExpirySettings()
		if exp.AutomaticUpdate && exp.DefaultExpiryPeriod > 0 {
			body["expired"] = time.Now().UTC().Add(time.Duration(exp.DefaultExpiryPeriod) * 24 * time.Hour).Format(time.RFC3339)
		} else {
			body["expired"] = nil
		}
	}

	var saved pbResource
	if err := s.send(ctx, http.MethodPut, "/resources/"+id+".json", body, &saved); err != nil {
		return "", s.writeErr(err)
	}
	fallback := saved
	fallback.ID, fallback.Secrets = r.ID, nil
	fallback.Permission, fallback.Favorite, fallback.Permissions = r.Permission, r.Favorite, r.Permissions
	if fallback.FolderParentID == "" {
		fallback.FolderParentID = r.FolderParentID
	}
	v, err := s.itemView(ctx, id, types, &fallback)
	if err != nil {
		return "", err
	}
	return toJSON(v)
}

// metaForSchema: na v4 os metadados em claro seguem o esquema "resource" do tipo
// (name, username, uri); a v5 valida o documento inteiro.
func metaForSchema(meta map[string]any, v5 bool) map[string]any {
	if v5 {
		return meta
	}
	out := map[string]any{}
	for _, k := range []string{"name", "username", "uri"} {
		if v, ok := meta[k]; ok {
			out[k] = v
		}
	}
	return out
}

// ---------------------------------------------------------------- excluir, mover, favoritar

// DeleteResource exclui o item: dono ou "pode editar" (decisão 1).
func (s *Session) DeleteResource(id string) (err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	if !validID(id) {
		return fail(codeInput, "id de item inválido")
	}
	r, err := s.item(ctx, id, false)
	if err != nil {
		return err
	}
	if err := needLevel(r, permUpdate); err != nil {
		return err
	}
	defer s.vault.drop(id)
	return s.writeErr(s.send(ctx, http.MethodDelete, "/resources/"+id+".json", nil, nil))
}

// MoveResource move o item para a pasta ("" = raiz; o núcleo manda null). Não
// mexe em permissões (decisão 8). Exige "pode editar" no item e na pasta de
// destino, e na de origem se ela for compartilhada (o servidor confere de novo:
// 400 has_folder_access/has_access → PERMISSION_DENIED).
func (s *Session) MoveResource(id, folderParentID string) (err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	folderParentID = strings.TrimSpace(folderParentID)
	if !validID(id) || (folderParentID != "" && !validID(folderParentID)) {
		return fail(codeInput, "id de item ou de pasta inválido")
	}
	r, err := s.item(ctx, id, false)
	if err != nil {
		return err
	}
	if err := needLevel(r, permUpdate); err != nil {
		return err
	}
	if strings.EqualFold(r.FolderParentID, folderParentID) {
		return nil // já está lá
	}
	if folderParentID != "" {
		lvl, err := s.folderLevel(ctx, folderParentID)
		if err != nil {
			return err
		}
		if lvl < permUpdate {
			return fail(codePermission, "você não pode mover para esta pasta")
		}
	}
	if r.FolderParentID != "" {
		// Só leitura na origem = pasta compartilhada sem "pode editar".
		lvl, err := s.folderLevel(ctx, r.FolderParentID)
		if err != nil {
			return err
		}
		if lvl != 0 && lvl < permUpdate {
			return fail(codePermission, "você não pode tirar itens desta pasta")
		}
	}
	var dest any // nil → null (raiz); api.MoveResource mandaria {} e o servidor recusa
	if folderParentID != "" {
		dest = folderParentID
	}
	defer s.vault.drop(id)
	return s.writeErr(s.send(ctx, http.MethodPut, "/move/resource/"+id+".json", map[string]any{"folder_parent_id": dest}, nil))
}

// SetFavorite marca (on) ou desmarca o item como favorito da conta. Qualquer
// nível de acesso. Idempotente: já no estado pedido = sucesso sem escrita.
// Devolve JSON Resource relido.
func (s *Session) SetFavorite(id string, on bool) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	r, err := s.item(ctx, id, false)
	if err != nil {
		return "", err
	}
	if (r.Favorite != nil) == on {
		return toJSON(s.viewResource(ctx, r, types))
	}
	defer s.vault.drop(id)
	fallback := *r
	if on {
		var fav api.Favorite
		werr := s.send(ctx, http.MethodPost, "/favorites/resource/"+id+".json", nil, &fav)
		if werr != nil {
			mapped := s.writeErr(werr)
			if !strings.HasPrefix(mapped.Error(), codeInput+":") {
				return "", mapped
			}
			// 400: talvez já seja favorito (marcado em outro lugar). Relê e decide.
			again, err := s.item(ctx, id, false)
			if err != nil || again.Favorite == nil {
				return "", mapped
			}
			return toJSON(s.viewResource(ctx, again, types))
		}
		fallback.Favorite = &fav
	} else {
		if !validID(r.Favorite.ID) {
			return "", errFormat
		}
		werr := s.send(ctx, http.MethodDelete, "/favorites/"+r.Favorite.ID+".json", nil, nil)
		if werr != nil {
			mapped := s.writeErr(werr)
			if !strings.HasPrefix(mapped.Error(), codeGone+":") {
				return "", mapped
			}
			// 404 do favorito: já foi desmarcado em outro lugar? Relê e decide.
			again, err := s.item(ctx, id, false)
			if err != nil || again.Favorite != nil {
				return "", mapped
			}
			return toJSON(s.viewResource(ctx, again, types))
		}
		fallback.Favorite = nil
	}
	v, err := s.itemView(ctx, id, types, &fallback)
	if err != nil {
		return "", err
	}
	return toJSON(v)
}

// ---------------------------------------------------------------- compartilhar

type shareChange struct {
	Kind  string `json:"kind"`
	ID    string `json:"id"`
	Level string `json:"level"`
}

type pbPermFull struct {
	ID            string `json:"id"`
	ARO           string `json:"aro"`
	AROForeignKey string `json:"aro_foreign_key"`
	Type          int    `json:"type"`
}

func levelType(l string) (int, bool) {
	switch l {
	case "owner":
		return permOwner, true
	case "update":
		return permUpdate, true
	case "read":
		return permRead, true
	case "none":
		return 0, true
	}
	return 0, false
}

func parseShareChanges(raw string) ([]shareChange, error) {
	var list []shareChange
	if json.Unmarshal([]byte(raw), &list) != nil {
		return nil, fail(codeInput, "mudanças de acesso em formato inválido")
	}
	if len(list) == 0 {
		return nil, fail(codeInput, "nenhuma mudança de acesso")
	}
	seen := map[string]bool{}
	for i := range list {
		c := &list[i]
		c.ID = strings.ToLower(strings.TrimSpace(c.ID))
		if (c.Kind != "user" && c.Kind != "group") || !validID(c.ID) {
			return nil, fail(codeInput, "pessoa ou grupo inválido")
		}
		if _, ok := levelType(c.Level); !ok {
			return nil, fail(codeInput, "nível de acesso inválido")
		}
		k := c.Kind + ":" + c.ID
		if seen[k] {
			return nil, fail(codeInput, "a mesma pessoa ou grupo aparece duas vezes")
		}
		seen[k] = true
	}
	return list, nil
}

// shareSimRecord guarda o que o usuário viu no último simulateShare (B1):
// item, mudanças pedidas (forma canônica) e os conjuntos de quem ganha e de
// quem perde acesso. Só ids: nada secreto.
type shareSimRecord struct {
	key     string
	added   []string
	removed []string
}

// shareSimKey: id do item + mudanças em ordem fixa (a ordem do JSON não conta).
// Chamar só depois de sharePlan aceitar o changesJSON.
func shareSimKey(id, changesJSON string) string {
	changes, _ := parseShareChanges(changesJSON)
	sort.Slice(changes, func(i, j int) bool {
		return changes[i].Kind+":"+changes[i].ID < changes[j].Kind+":"+changes[j].ID
	})
	b, _ := json.Marshal(changes)
	return strings.ToLower(id) + "|" + string(b)
}

// idSet: ids em minúsculas, sem repetição, em ordem.
func idSet(ids []string) []string {
	seen := map[string]bool{}
	out := []string{}
	for _, id := range ids {
		id = strings.ToLower(id)
		if !seen[id] {
			seen[id] = true
			out = append(out, id)
		}
	}
	sort.Strings(out)
	return out
}

func sameSet(a, b []string) bool {
	a, b = idSet(a), idSet(b)
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// selfRemoved (B7): a conta perderia o acesso ao item, inclusive quando ele vem
// só de um grupo removido.
func (s *Session) selfRemoved(removed []string) error {
	for _, uid := range removed {
		if sameID(uid, s.me) {
			return fail(codeSelf, "esta mudança tira o seu próprio acesso ao item (inclusive pelo grupo); não é possível pelo app")
		}
	}
	return nil
}

// sharePlan confere item, dono, própria permissão e último dono, e monta as
// permissões para o servidor (só as que mudam). Lista vazia = nada a mudar.
func (s *Session) sharePlan(ctx context.Context, id, changesJSON string) (*pbResource, []map[string]any, error) {
	if !validID(id) {
		return nil, nil, fail(codeInput, "id de item inválido")
	}
	changes, err := parseShareChanges(changesJSON)
	if err != nil {
		return nil, nil, err
	}
	r, err := s.item(ctx, id, false)
	if err != nil {
		return nil, nil, err
	}
	if err := needLevel(r, permOwner); err != nil {
		return nil, nil, err
	}
	var perms []pbPermFull
	if status, err := s.get(ctx, "/permissions/resource/"+id+".json", nil, &perms); err != nil {
		return nil, nil, s.mapErr(status, err, true)
	}
	type key struct{ aro, id string }
	current := map[key]*pbPermFull{}
	final := map[key]int{}
	for i := range perms {
		p := &perms[i]
		k := key{strings.ToLower(p.ARO), strings.ToLower(p.AROForeignKey)}
		current[k] = p
		final[k] = p.Type
	}
	var out []map[string]any
	for _, c := range changes {
		aro := "User"
		if c.Kind == "group" {
			aro = "Group"
		}
		k := key{strings.ToLower(aro), c.ID}
		t, _ := levelType(c.Level)
		cur := current[k]
		if c.Kind == "user" && strings.EqualFold(c.ID, s.me) {
			if (cur == nil && t != 0) || (cur != nil && cur.Type != t) {
				return nil, nil, fail(codeSelf, "não é possível mudar o seu próprio acesso pelo app")
			}
			continue
		}
		switch {
		case cur == nil && t == 0:
			// remover quem não tem acesso: nada a fazer
		case cur == nil:
			out = append(out, map[string]any{"is_new": true, "aro": aro, "aro_foreign_key": c.ID,
				"aco": "Resource", "aco_foreign_key": r.ID, "type": t})
			final[k] = t
		case t == 0:
			out = append(out, map[string]any{"id": cur.ID, "delete": true})
			delete(final, k)
		case cur.Type != t:
			out = append(out, map[string]any{"id": cur.ID, "type": t})
			final[k] = t
		}
	}
	owner := false
	for _, t := range final {
		if t == permOwner {
			owner = true
		}
	}
	if !owner {
		return nil, nil, fail(codeNoOwner, "o item precisa ter pelo menos um dono")
	}
	return r, out, nil
}

type simulationResult struct {
	Changes struct {
		Added []struct {
			User struct {
				ID string `json:"id"`
			} `json:"User"`
		} `json:"added"`
		Removed []struct {
			User struct {
				ID string `json:"id"`
			} `json:"User"`
		} `json:"removed"`
	} `json:"changes"`
}

func (s *Session) simulate(ctx context.Context, id string, perms []map[string]any) (added, removed []string, err error) {
	var res simulationResult
	if err := s.send(ctx, http.MethodPost, "/share/simulate/resource/"+id+".json", map[string]any{"permissions": perms}, &res); err != nil {
		return nil, nil, s.writeErr(err)
	}
	for _, a := range res.Changes.Added {
		if validID(a.User.ID) {
			added = append(added, a.User.ID)
		}
	}
	for _, r := range res.Changes.Removed {
		if validID(r.User.ID) {
			removed = append(removed, r.User.ID)
		}
	}
	return added, removed, nil
}

type sharePersonView struct {
	ID                 string `json:"id"`
	Name               string `json:"name"`
	Email              string `json:"email"`
	MissingMetadataKey bool   `json:"missingMetadataKey"`
}

type removedPersonView struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Email string `json:"email"`
}

type shareSimulationView struct {
	Added   []sharePersonView   `json:"added"`
	Removed []removedPersonView `json:"removed"`
}

// SimulateShare devolve JSON ShareSimulation: quem ganha e quem perde acesso
// (membros de grupo expandidos pelo servidor). Só dono. Não grava; exige o
// modo de alterações ligado, como o compartilhamento.
func (s *Session) SimulateShare(id, changesJSON string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	s.lastShareSim = nil // só a simulação que der certo agora vale para o shareResource
	_, perms, err := s.sharePlan(ctx, id, changesJSON)
	if err != nil {
		return "", err
	}
	view := shareSimulationView{Added: []sharePersonView{}, Removed: []removedPersonView{}}
	var added, removed []string
	if len(perms) > 0 {
		if added, removed, err = s.simulate(ctx, id, perms); err != nil {
			return "", err
		}
		if err := s.selfRemoved(removed); err != nil {
			return "", err
		}
	}
	rec := &shareSimRecord{key: shareSimKey(id, changesJSON), added: idSet(added), removed: idSet(removed)}
	if len(added)+len(removed) == 0 {
		s.lastShareSim = rec
		return toJSON(view)
	}
	users, err := s.usersFull(ctx, usersQuery{ContainMissing: true})
	if err != nil {
		return "", err
	}
	byID := make(map[string]*pbUser, len(users))
	for i := range users {
		byID[strings.ToLower(users[i].ID)] = &users[i]
	}
	for _, uid := range added {
		p := sharePersonView{ID: uid}
		if u := byID[strings.ToLower(uid)]; u != nil {
			p.Name, p.Email, p.MissingMetadataKey = u.name(), u.Username, len(u.MissingMetadataKeyIDs) > 0
		}
		view.Added = append(view.Added, p)
	}
	for _, uid := range removed {
		p := removedPersonView{ID: uid}
		if u := byID[strings.ToLower(uid)]; u != nil {
			p.Name, p.Email = u.name(), u.Username
		}
		view.Removed = append(view.Removed, p)
	}
	out, err = toJSON(view)
	if err == nil {
		s.lastShareSim = rec
	}
	return out, err
}

// ShareResource aplica as mudanças de acesso (contrato 10.3): simula de novo,
// recifra o segredo para cada pessoa que ganha acesso e grava tudo num PUT
// /share atômico. Só dono. Devolve JSON [Permission] relido.
//
// B1: só grava se a simulação final trouxer exatamente quem ganha e quem perde
// acesso no último simulateShare do mesmo item com as mesmas mudanças (o que o
// usuário confirmou). Sem essa simulação, ou com outra lista → INVALID_INPUT
// "o compartilhamento mudou; revise de novo", sem gravar.
// B7: se a conta perderia o acesso (inclusive pelo grupo) → SELF_ACTION.
func (s *Session) ShareResource(id, changesJSON string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	r, perms, err := s.sharePlan(ctx, id, changesJSON)
	if err != nil {
		return "", err
	}
	if len(perms) > 0 {
		added, removed, err := s.simulate(ctx, id, perms)
		if err != nil {
			return "", err
		}
		if err := s.selfRemoved(removed); err != nil {
			return "", err
		}
		seen := s.lastShareSim
		if seen == nil || seen.key != shareSimKey(id, changesJSON) || !sameSet(seen.added, added) || !sameSet(seen.removed, removed) {
			return "", fail(codeInput, "o compartilhamento mudou; revise de novo")
		}
		defer s.vault.drop(id)
		// Item v5 com metadados na chave pessoal: antes de dividir, passa para a
		// compartilhada (servidor: isMetadataKeyTypeSharedOnSharedItem).
		if len(added) > 0 && r.Metadata != "" && r.MetadataKeyType == api.MetadataKeyTypeUserKey {
			if err := s.toSharedKey(ctx, r); err != nil {
				return "", err
			}
		}
		secrets := []map[string]any{}
		if len(added) > 0 {
			var sec api.Secret
			if status, err := s.get(ctx, "/secrets/resource/"+id+".json", nil, &sec); err != nil {
				return "", s.mapErr(status, err, true)
			}
			// B2: o segredo tem de ser deste item e desta conta.
			if !sameID(sec.ResourceID, id) || !sameID(sec.UserID, s.me) || sec.Data == "" {
				return "", fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
			}
			plain, err := s.client.DecryptSecretWithResourceID(id, sec.Data)
			if err != nil {
				return "", fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
			}
			users, err := s.usersFull(ctx, usersQuery{})
			if err != nil {
				return "", err
			}
			byID := make(map[string]*pbUser, len(users))
			for i := range users {
				byID[strings.ToLower(users[i].ID)] = &users[i]
			}
			for _, uid := range added {
				u := byID[strings.ToLower(uid)]
				if u == nil {
					return "", fail(codeInput, "uma pessoa que ganha acesso não está na lista de usuários")
				}
				enc, err := s.encryptFor(u, plain)
				if err != nil {
					return "", err
				}
				secrets = append(secrets, map[string]any{"user_id": u.ID, "data": enc})
			}
		}
		body := map[string]any{"permissions": perms}
		if len(secrets) > 0 {
			body["secrets"] = secrets
		}
		if err := s.send(ctx, http.MethodPut, "/share/resource/"+id+".json", body, nil); err != nil {
			return "", s.writeErr(err)
		}
	}
	view, err := s.permissionsView(ctx, id)
	if err != nil {
		return "", err
	}
	return toJSON(view)
}

// toSharedKey recifra os metadados de um item pessoal (user_key) com a chave
// compartilhada confiada, num PUT próprio (como helper.ShareResource).
func (s *Session) toSharedKey(ctx context.Context, r *pbResource) error {
	raw, err := s.rawMetadata(ctx, r.ID, r.MetadataKeyID, r.MetadataKeyType, r.Metadata, true)
	var meta map[string]any
	if err != nil || json.Unmarshal([]byte(raw), &meta) != nil || meta == nil || !metaConsistent(meta, r.ResourceTypeID) {
		return fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
	}
	keyID, key, err := s.metaKeyForWrite(ctx)
	if err != nil {
		return err
	}
	enc, err := s.client.EncryptMetadataWithKeyType(key, api.MetadataKeyTypeSharedKey, raw)
	key.ClearPrivateParams()
	if err != nil {
		return fail(codeMetaUnavailable, "não foi possível cifrar com a chave de metadados")
	}
	body := map[string]any{"resource_type_id": r.ResourceTypeID, "metadata": enc,
		"metadata_key_id": keyID, "metadata_key_type": string(api.MetadataKeyTypeSharedKey)}
	return s.writeErr(s.send(ctx, http.MethodPut, "/resources/"+r.ID+".json", body, nil))
}

// ---------------------------------------------------------------- TOTP (10.1)

type totpInfoView struct {
	Algorithm string `json:"algorithm"`
	Digits    int    `json:"digits"`
	Period    int    `json:"period"`
}

// TotpInfo devolve JSON {"algorithm","digits","period"} do TOTP do item: os
// parâmetros não secretos, para a tela de editar. Nunca o segredo. Usa (e
// preenche) a memória da sessão, como totpCode.
func (s *Session) TotpInfo(id string) (out string, err error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	defer recoverWrite(&err, nil)
	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	if e := s.vault.get(id); e != nil && e.p != nil {
		return toJSON(totpInfoView{Algorithm: e.p.algo, Digits: e.p.digits, Period: e.p.period})
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	r, sec, err := s.fetchItem(ctx, id)
	if err != nil {
		return "", err
	}
	defer s.dropPendingKeys()
	e := s.totpEntryFrom(r, sec, types)
	if e.errCode != "" {
		return "", fail(e.errCode, totpErrText(e.errCode))
	}
	s.vault.put(id, e)
	return toJSON(totpInfoView{Algorithm: e.p.algo, Digits: e.p.digits, Period: e.p.period})
}

type totpPreviewView struct {
	Code      string `json:"code"`
	Digits    int    `json:"digits"`
	Period    int    `json:"period"`
	Remaining int    `json:"remaining"`
}

func (totpPreviewView) String() string   { return "totpPreview{***}" }
func (totpPreviewView) GoString() string { return "totpPreview{***}" }

// TotpPreview calcula o código de um TOTP digitado (JSON
// {"secretKey","algorithm","digits","period"}), sem rede e sem guardar.
// Devolve JSON TotpCode sem "id". Inválido → TOTP_INVALID.
func (s *Session) TotpPreview(input string) (out string, err error) {
	defer recoverWrite(&err, nil)
	var in totpInput
	if json.Unmarshal([]byte(input), &in) != nil {
		return "", fail(codeTotpInvalid, "configuração TOTP em formato inválido")
	}
	digits := in.Digits
	if digits == 0 {
		digits = 6
	}
	if tooLong(in.SecretKey, maxTotpKey) {
		return "", fail(codeTotpInvalid, "segredo TOTP muito longo")
	}
	p, err := parseTOTP(in.SecretKey, in.Algorithm, digits, in.Period)
	if err != nil {
		return "", err
	}
	defer p.wipe()
	code, rem := p.code(s.vault.now())
	return toJSON(totpPreviewView{Code: code, Digits: p.digits, Period: p.period, Remaining: rem})
}
