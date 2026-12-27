package core

// Fase 4 contra servidor falso (httptest), com login GPGAuth completo e
// metadados v5 cifrados de verdade (chaves geradas na hora pela gopenpgp).
// Todos os segredos são fictícios. Usa o buffer do registro de chamadas: não
// usar t.Parallel aqui.

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"reflect"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/google/uuid"
	"github.com/passbolt/go-passbolt/helper"
)

// ---------------------------------------------------------------- dados fictícios

const (
	p4MeID     = "11111111-1111-4111-8111-111111111111"
	p4OtherID  = "11111111-1111-4111-8111-222222222222"
	p4GroupID  = "22222222-2222-4222-8222-222222222222"
	p4MetaKey  = "33333333-3333-4333-8333-333333333333"
	p4FRoot    = "44444444-4444-4444-8444-000000000001"
	p4FChild   = "44444444-4444-4444-8444-000000000002"
	p4FGrand   = "44444444-4444-4444-8444-000000000003"
	p4FCipher  = "44444444-4444-4444-8444-000000000004"
	p4FBroken  = "44444444-4444-4444-8444-000000000005"
	p4TDefault = "55555555-5555-4555-8555-000000000001"
	p4TDefTotp = "55555555-5555-4555-8555-000000000002"
	p4TTotp    = "55555555-5555-4555-8555-000000000003"
	p4TV4PD    = "55555555-5555-4555-8555-000000000004"
	p4TV4Str   = "55555555-5555-4555-8555-000000000005"
	p4TV4Totp  = "55555555-5555-4555-8555-000000000006"
	p4TUnknown = "55555555-5555-4555-8555-000000000009"

	p4RShared   = "66666666-6666-4666-8666-000000000001"
	p4RPersonal = "66666666-6666-4666-8666-000000000002"
	p4RTotp     = "66666666-6666-4666-8666-000000000003"
	p4RV4       = "66666666-6666-4666-8666-000000000004"
	p4RV4Str    = "66666666-6666-4666-8666-000000000005"
	p4RV4Totp   = "66666666-6666-4666-8666-000000000006"
	p4RBad      = "66666666-6666-4666-8666-000000000007"
	p4RUnknown  = "66666666-6666-4666-8666-000000000008"
	p4RBadTotp  = "66666666-6666-4666-8666-000000000009"
	p4RTamper   = "66666666-6666-4666-8666-00000000000a"
	p4RCustom   = "66666666-6666-4666-8666-00000000000b"
)

// Segredos fictícios: nenhum pode aparecer em lista, erro ou registro.
const (
	p4Pw1      = "SENHA-FICTICIA-7f3a9c"
	p4Note1    = "NOTA-CIFRADA-FICTICIA-41d2"
	p4Pw2      = "SENHA-FICTICIA-PESSOAL-b81e"
	p4PwV4     = "SENHA-FICTICIA-V4-0c55"
	p4NoteV4   = "NOTA-FICTICIA-V4-9921"
	p4PwV4Str  = "SENHA-FICTICIA-STRING-6a0d"
	p4PwBad    = "SENHA-FICTICIA-ILEGIVEL-e417"
	p4Custom   = "CAMPO-SECRETO-FICTICIO-3b7f"
	p4PwCustom = "SENHA-FICTICIA-CAMPOS-58aa"
)

// Sementes do Apêndice B do RFC 6238, em base32 (as do item usam variações de
// formato aceitas: minúsculas, espaços, sem '=').
var (
	p4Seed1   = "12345678901234567890"
	p4Seed256 = "12345678901234567890123456789012"
	p4Seed512 = "1234567890123456789012345678901234567890123456789012345678901234"
)

func b32(s string) string { return strings.TrimRight(b32Pad(s), "=") }
func b32Pad(s string) string {
	const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
	var out strings.Builder
	bits, n := 0, 0
	for _, c := range []byte(s) {
		bits = bits<<8 | int(c)
		n += 8
		for n >= 5 {
			out.WriteByte(alphabet[(bits>>(n-5))&31])
			n -= 5
		}
	}
	if n > 0 {
		out.WriteByte(alphabet[(bits<<(5-n))&31])
	}
	for out.Len()%8 != 0 {
		out.WriteByte('=')
	}
	return out.String()
}

var (
	p4KeysOnce sync.Once
	p4MetaK    unitKeyPair // chave de metadados compartilhada
	p4AlienK   unitKeyPair // chave alheia: metadado que a conta não decifra
	p4KeysErr  error
)

func p4Keys(t *testing.T) {
	t.Helper()
	unitKeys(t)
	p4KeysOnce.Do(func() {
		if p4MetaK, p4KeysErr = unitGenKey("Metadata", "metadata@example.com", ""); p4KeysErr != nil {
			return
		}
		p4AlienK, p4KeysErr = unitGenKey("Alheia", "alheia@example.com", "")
	})
	if p4KeysErr != nil {
		t.Fatal("gerar chaves de teste:", p4KeysErr)
	}
}

func p4Encrypt(t *testing.T, pub string, v any) string {
	t.Helper()
	plain, ok := v.(string)
	if !ok {
		b, err := json.Marshal(v)
		if err != nil {
			t.Fatal(err)
		}
		plain = string(b)
	}
	k, err := crypto.NewKeyFromArmored(pub)
	if err != nil {
		t.Fatal(err)
	}
	enc, err := crypto.PGP().Encryption().Recipient(k).New()
	if err != nil {
		t.Fatal(err)
	}
	msg, err := enc.Encrypt([]byte(plain))
	if err != nil {
		t.Fatal(err)
	}
	a, err := msg.Armor()
	if err != nil {
		t.Fatal(err)
	}
	return a
}

// ---------------------------------------------------------------- mundo falso

type p4World struct {
	t         *testing.T
	resources []map[string]any  // GET /resources.json
	secrets   map[string]string // id -> data cifrado
	folders   []map[string]any  // GET /folders.json
	perms     map[string][]map[string]any
	status    map[string]int // "GET /caminho" -> status de erro forçado
	slow      map[string]bool
	mu        sync.Mutex
	queries   []string // query de cada GET /resources.json
}

func p4Meta(typeID string, extra map[string]any) map[string]any {
	m := map[string]any{"object_type": "PASSBOLT_RESOURCE_METADATA", "resource_type_id": typeID}
	for k, v := range extra {
		m[k] = v
	}
	return m
}

func (w *p4World) addV5(id, typeID, keyType string, meta map[string]any, pub string, secret any, extra map[string]any) {
	r := map[string]any{
		"id": id, "resource_type_id": typeID, "metadata": p4Encrypt(w.t, pub, meta),
		"metadata_key_type": keyType, "modified": "2026-12-27T10:00:00+00:00",
		"folder_parent_id": nil, "favorite": nil, "permission": map[string]any{"type": 1},
	}
	if keyType == "shared_key" {
		r["metadata_key_id"] = p4MetaKey
	}
	for k, v := range extra {
		r[k] = v
	}
	w.resources = append(w.resources, r)
	if secret != nil {
		w.secrets[id] = p4Encrypt(w.t, unitUserKey.public, secret)
	}
}

func (w *p4World) addV4(id, typeID string, fields map[string]any, secret any) {
	r := map[string]any{"id": id, "resource_type_id": typeID, "modified": "2026-01-02T03:04:05+00:00",
		"permission": map[string]any{"type": 7}}
	for k, v := range fields {
		r[k] = v
	}
	w.resources = append(w.resources, r)
	w.secrets[id] = p4Encrypt(w.t, unitUserKey.public, secret)
}

func p4NewWorld(t *testing.T) *p4World {
	t.Helper()
	p4Keys(t)
	w := &p4World{t: t, secrets: map[string]string{}, perms: map[string][]map[string]any{},
		status: map[string]int{}, slow: map[string]bool{}}
	shared := "shared_key"
	w.addV5(p4RShared, p4TDefault, shared, p4Meta(p4TDefault, map[string]any{
		"name": "Wi-Fi escritório", "username": "admin",
		"uris": []string{"https://exemplo.test", "https://b.exemplo.test"}, "description": "texto dos metadados",
	}), p4MetaK.public, map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": p4Pw1, "description": p4Note1},
		map[string]any{
			"folder_parent_id": p4FGrand, "favorite": map[string]any{"id": uuid.NewString()},
			"permission":  map[string]any{"type": 15},
			"permissions": []map[string]any{{"aro": "User", "aro_foreign_key": p4MeID, "type": 15}, {"aro": "Group", "aro_foreign_key": p4GroupID, "type": 1}},
			"expired":     "2026-12-01T00:00:00+00:00",
		})
	w.addV5(p4RPersonal, p4TDefTotp, "user_key", p4Meta(p4TDefTotp, map[string]any{"name": "Banco", "username": "ana"}),
		unitUserKey.public, map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": p4Pw2,
			"totp": map[string]any{"algorithm": "SHA256", "secret_key": strings.ToLower(b32(p4Seed256)), "digits": 8, "period": 60}}, nil)
	w.addV5(p4RTotp, p4TTotp, shared, p4Meta(p4TTotp, map[string]any{"name": "VPN"}), p4MetaK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA",
			"totp": map[string]any{"algorithm": "SHA512", "secret_key": b32Pad(p4Seed512), "digits": 7, "period": 30}}, nil)
	w.addV4(p4RV4, p4TV4PD, map[string]any{"name": "Legado", "username": "root", "uri": "https://legado.test"},
		map[string]any{"password": p4PwV4, "description": p4NoteV4})
	w.addV4(p4RV4Str, p4TV4Str, map[string]any{"name": "Só senha", "description": "descrição em claro"}, p4PwV4Str)
	// SHA1 sem algoritmo nem período (padrões) e com espaços no base32.
	sp := b32(p4Seed1)
	w.addV4(p4RV4Totp, p4TV4Totp, map[string]any{"name": "Token v4"},
		map[string]any{"totp": map[string]any{"algorithm": "SHA1", "secret_key": sp[:8] + " " + sp[8:16] + " " + sp[16:], "digits": 6}})
	// Metadado cifrado para outra chave: ilegível.
	w.addV5(p4RBad, p4TDefault, shared, p4Meta(p4TDefault, map[string]any{"name": "não deveria aparecer"}), p4AlienK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": p4PwBad}, nil)
	// Tipo desconhecido (sem esquema embutido), metadado legível.
	w.addV5(p4RUnknown, p4TUnknown, shared, p4Meta(p4TUnknown, map[string]any{"name": "Tipo novo"}), p4MetaK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": "x"}, nil)
	// TOTP com algoritmo desconhecido (passa no esquema, recusado pelo núcleo).
	w.addV5(p4RBadTotp, p4TTotp, shared, p4Meta(p4TTotp, map[string]any{"name": "TOTP quebrado"}), p4MetaK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA",
			"totp": map[string]any{"algorithm": "SHA3", "secret_key": b32(p4Seed1), "digits": 6, "period": 30}}, nil)
	// Metadado adulterado: resource_type_id não bate com o do item.
	w.addV5(p4RTamper, p4TDefault, shared, p4Meta(p4TTotp, map[string]any{"name": "Trocado"}), p4MetaK.public, nil, nil)
	// Campos extras (v5-default com custom_fields).
	cf := uuid.NewString()
	w.addV5(p4RCustom, p4TDefault, shared, p4Meta(p4TDefault, map[string]any{"name": "Com campos",
		"custom_fields": []map[string]any{{"id": cf, "type": "text", "metadata_key": "PIN"}}}), p4MetaK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": p4PwCustom,
			"custom_fields": []map[string]any{{"id": cf, "type": "text", "secret_value": p4Custom}}}, nil)

	w.folders = []map[string]any{
		{"id": p4FRoot, "name": "Infra", "folder_parent_id": nil},
		{"id": p4FChild, "name": "Redes", "folder_parent_id": p4FRoot},
		{"id": p4FGrand, "name": "Wi-Fi", "folder_parent_id": p4FChild},
		{"id": p4FCipher, "name": nil, "folder_parent_id": p4FRoot, "metadata_key_type": "shared_key", "metadata_key_id": p4MetaKey,
			"metadata": p4Encrypt(t, p4MetaK.public, map[string]any{"object_type": "PASSBOLT_FOLDER_METADATA", "name": "Pasta cifrada"})},
		{"id": p4FBroken, "name": nil, "folder_parent_id": nil, "metadata_key_type": "shared_key", "metadata_key_id": p4MetaKey,
			"metadata": p4Encrypt(t, p4AlienK.public, map[string]any{"object_type": "PASSBOLT_FOLDER_METADATA", "name": "segredo"})},
	}
	w.perms[p4RShared] = []map[string]any{
		{"aro": "User", "aro_foreign_key": p4MeID, "type": 15,
			"user": map[string]any{"username": "ana@example.com", "profile": map[string]any{"first_name": "Ana", "last_name": "Souza"}}},
		{"aro": "Group", "aro_foreign_key": p4GroupID, "type": 1, "group": map[string]any{"name": "NOC"}},
		{"aro": "User", "aro_foreign_key": p4OtherID, "type": 7,
			"user": map[string]any{"username": "bia@example.com", "profile": map[string]any{"first_name": "Bia", "last_name": "Lima"}}},
	}
	// Sem os contain: nomes completados pelas listas.
	w.perms[p4RV4] = []map[string]any{
		{"aro": "User", "aro_foreign_key": p4OtherID, "type": 1},
		{"aro": "Group", "aro_foreign_key": p4GroupID, "type": 7},
	}
	return w
}

func (w *p4World) byID(id string) map[string]any {
	for _, r := range w.resources {
		if r["id"] == id {
			return r
		}
	}
	return nil
}

func p4Types() []map[string]any {
	return []map[string]any{
		{"id": p4TDefault, "slug": "v5-default"}, {"id": p4TDefTotp, "slug": "v5-default-with-totp"},
		{"id": p4TTotp, "slug": "v5-totp-standalone"}, {"id": p4TV4PD, "slug": "password-and-description"},
		{"id": p4TV4Str, "slug": "password-string"}, {"id": p4TV4Totp, "slug": "totp"},
		{"id": p4TUnknown, "slug": "v9-holograma"},
	}
}

// handlers do login GPGAuth completo + rotas da Fase 4.
func (w *p4World) handlers(base func() string) map[string]http.HandlerFunc {
	t := w.t
	var tokenMu sync.Mutex
	var token string
	ok := func(body any) http.HandlerFunc {
		return func(rw http.ResponseWriter, r *http.Request) { unitWriteAPI(rw, "success", 200, body) }
	}
	h := map[string]http.HandlerFunc{
		"POST /auth/verify.json": func(rw http.ResponseWriter, r *http.Request) {
			var body struct {
				Req struct {
					Token string `json:"server_verify_token"`
				} `json:"gpg_auth"`
			}
			_ = json.NewDecoder(r.Body).Decode(&body)
			rw.Header().Set("X-GPGAuth-Verify-Response", m1Decrypt(t, unitSrvKey.private, body.Req.Token))
			unitWriteAPI(rw, "success", 200, nil)
		},
		"POST /auth/login.json": func(rw http.ResponseWriter, r *http.Request) {
			var body struct {
				Auth struct {
					Token string `json:"user_token_result"`
				} `json:"gpg_auth"`
			}
			_ = json.NewDecoder(r.Body).Decode(&body)
			tokenMu.Lock()
			defer tokenMu.Unlock()
			if body.Auth.Token == "" {
				token = "gpgauthv1.3.0|36|" + uuid.NewString() + "|gpgauthv1.3.0"
				rw.Header().Set("X-GPGAuth-User-Auth-Token", url.QueryEscape(p4Encrypt(t, unitUserKey.public, token)))
				unitWriteAPI(rw, "success", 200, nil)
				return
			}
			if body.Auth.Token != token {
				unitWriteAPI(rw, "error", 400, nil)
				return
			}
			http.SetCookie(rw, &http.Cookie{Name: "passbolt_session", Value: "sessao-ficticia"})
			http.SetCookie(rw, &http.Cookie{Name: "csrfToken", Value: "csrf-ficticio"})
			unitWriteAPI(rw, "success", 200, nil)
		},
		"GET /users/me.json": ok(map[string]any{"id": p4MeID, "username": "ana@example.com", "active": true,
			"role": map[string]any{"name": "admin"}, "profile": map[string]any{"first_name": "Ana", "last_name": "Souza"}}),
		"GET /settings.json": ok(map[string]any{
			"app":      map[string]any{"url": "https://nao-pode-sair.test/", "version": map[string]any{"number": "5.10.0", "name": "x"}},
			"passbolt": map[string]any{"edition": "ce", "plugins": map[string]any{"metadata": map[string]any{"enabled": true}}},
		}),
		"GET /metadata/types/settings.json": ok(map[string]any{"default_resource_types": "v5", "allow_creation_of_v5_resources": true}),
		"GET /metadata/keys/settings.json":  ok(map[string]any{"allow_usage_of_personal_keys": true}),
		"GET /metadata/session-keys.json":   ok([]any{}),
		"GET /metadata/keys.json": func(rw http.ResponseWriter, r *http.Request) {
			data := p4Encrypt(t, unitUserKey.public, map[string]any{"object_type": "PASSBOLT_METADATA_PRIVATE_KEY",
				"domain": base(), "fingerprint": p4MetaK.fingerprint, "armored_key": p4MetaK.private, "passphrase": ""})
			unitWriteAPI(rw, "success", 200, []map[string]any{{"id": p4MetaKey, "fingerprint": p4MetaK.fingerprint,
				"armored_key": p4MetaK.public, "metadata_private_keys": []map[string]any{{"metadata_key_id": p4MetaKey, "user_id": p4MeID, "data": data}}}})
		},
		"GET /resource-types.json": ok(p4Types()),
		"GET /folders.json":        func(rw http.ResponseWriter, r *http.Request) { unitWriteAPI(rw, "success", 200, w.folders) },
		"GET /users.json": ok([]map[string]any{
			{"id": p4MeID, "username": "ana@example.com", "active": true, "role": map[string]any{"name": "admin"}, "profile": map[string]any{"first_name": "Ana", "last_name": "Souza"}},
			{"id": p4OtherID, "username": "bia@example.com", "active": true, "role": map[string]any{"name": "user"}, "profile": map[string]any{"first_name": "Bia", "last_name": "Lima"}},
		}),
		"GET /groups.json": ok([]map[string]any{{"id": p4GroupID, "name": "NOC"}}),
		"GET /resources.json": func(rw http.ResponseWriter, r *http.Request) {
			w.mu.Lock()
			w.queries = append(w.queries, r.URL.RawQuery)
			w.mu.Unlock()
			ids := r.URL.Query()["filter[has-id][]"]
			if len(ids) == 0 {
				unitWriteAPI(rw, "success", 200, w.resources)
				return
			}
			out := []map[string]any{}
			for _, id := range ids {
				if res := w.byID(id); res != nil {
					c := map[string]any{}
					for k, v := range res {
						c[k] = v
					}
					if r.URL.Query().Get("contain[secret]") == "true" && w.secrets[id] != "" {
						c["secrets"] = []map[string]any{{"resource_id": id, "user_id": p4MeID, "data": w.secrets[id]}}
					}
					out = append(out, c)
				}
			}
			unitWriteAPI(rw, "success", 200, out)
		},
	}
	for _, r := range w.resources {
		id := r["id"].(string)
		res := r
		h["GET /resources/"+id+".json"] = func(rw http.ResponseWriter, _ *http.Request) { unitWriteAPI(rw, "success", 200, res) }
		h["GET /secrets/resource/"+id+".json"] = func(rw http.ResponseWriter, _ *http.Request) {
			unitWriteAPI(rw, "success", 200, map[string]any{"resource_id": id, "user_id": p4MeID, "data": w.secrets[id]})
		}
		h["GET /permissions/resource/"+id+".json"] = func(rw http.ResponseWriter, _ *http.Request) {
			p := w.perms[id]
			if p == nil {
				p = []map[string]any{}
			}
			unitWriteAPI(rw, "success", 200, p)
		}
	}
	// Erros forçados e lentidão por rota (envolve as anteriores).
	for key, fn := range h {
		key, fn := key, fn
		h[key] = func(rw http.ResponseWriter, r *http.Request) {
			if w.slow[key] {
				select {
				case <-r.Context().Done():
				case <-time.After(5 * time.Second):
				}
				return
			}
			if st := w.status[key]; st != 0 {
				rw.WriteHeader(st)
				unitWriteAPI(rw, "error", st, map[string]string{"detalhe": "falso"})
				return
			}
			fn(rw, r)
		}
	}
	return h
}

// p4Login sobe o servidor falso e faz o login de verdade (GPGAuth + verificação
// do servidor + Login da go-passbolt, que pré-carrega as chaves de metadados).
func p4Login(t *testing.T, w *p4World) (*Session, *unitFakeServer) {
	t.Helper()
	var base string
	f := unitServer(t, w.handlersLazy(&base))
	base = f.srv.URL
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Login(unitSrvKey.fingerprint, ""); err != nil {
		t.Fatalf("login no servidor falso: %v", err)
	}
	t.Cleanup(s.Close)
	return s, f
}

// handlersLazy: os handlers são montados antes de o servidor ter URL.
func (w *p4World) handlersLazy(base *string) map[string]http.HandlerFunc {
	return w.handlers(func() string { return *base })
}

func p4Resources(t *testing.T, s *Session) (string, map[string]resourceView) {
	t.Helper()
	j, err := s.ListResources()
	if err != nil {
		t.Fatal("ListResources:", err)
	}
	var list []resourceView
	if err := json.Unmarshal([]byte(j), &list); err != nil {
		t.Fatal(err)
	}
	out := map[string]resourceView{}
	for _, r := range list {
		out[r.ID] = r
	}
	return j, out
}

func p4NoSecrets(t *testing.T, what, text string) {
	t.Helper()
	for _, sec := range []string{p4Pw1, p4Note1, p4Pw2, p4PwV4, p4NoteV4, p4PwV4Str, p4PwBad, p4Custom, p4PwCustom,
		b32(p4Seed1), b32(p4Seed256), b32(p4Seed512), strings.ToLower(b32(p4Seed256)), "BEGIN PGP", "sessao-ficticia", "csrf-ficticio"} {
		if strings.Contains(text, sec) {
			t.Fatalf("%s contém segredo fictício %q", what, sec)
		}
	}
}

// ---------------------------------------------------------------- testes

func TestPhase4SemLogin(t *testing.T) {
	s := &Session{readOnly: true}
	for name, call := range map[string]func() (string, error){
		"ListResources": s.ListResources, "ListFolders": s.ListFolders, "TotpCodes": s.TotpCodes, "ServerInfo": s.ServerInfo,
		"GetSecret":           func() (string, error) { return s.GetSecret(p4RShared) },
		"TotpCode":            func() (string, error) { return s.TotpCode(p4RShared) },
		"ResourcePermissions": func() (string, error) { return s.ResourcePermissions(p4RShared) },
	} {
		_, err := call()
		unitWantCode(t, err, codeNoSession, name)
	}
}

func TestPhase4ListResources(t *testing.T) {
	w := p4NewWorld(t)
	s, f := p4Login(t, w)
	if !s.readOnly {
		t.Fatal("sessão deveria estar em somente leitura")
	}
	j, got := p4Resources(t, s)
	p4NoSecrets(t, "JSON de listResources", j)
	if len(got) != len(w.resources) {
		t.Fatalf("esperava %d itens, veio %d", len(w.resources), len(got))
	}

	want := resourceView{ID: p4RShared, Name: "Wi-Fi escritório", Username: "admin",
		URIs: []string{"https://exemplo.test", "https://b.exemplo.test"}, Description: "texto dos metadados",
		FolderParentID: p4FGrand, Type: "v5-default", HasPassword: true, Favorite: true, Owned: true,
		GroupIDs: []string{p4GroupID}, Modified: "2026-12-27T10:00:00+00:00", Expired: "2026-12-01T00:00:00+00:00",
		Permission: "owner", FavoriteID: w.byID(p4RShared)["favorite"].(map[string]any)["id"].(string)} // Fase 5 (10.1)
	if !reflect.DeepEqual(got[p4RShared], want) {
		t.Fatalf("v5 compartilhado:\n veio %+v\nquer %+v", got[p4RShared], want)
	}
	if r := got[p4RPersonal]; r.Name != "Banco" || r.Username != "ana" || r.Type != "v5-default-with-totp" || !r.HasPassword || !r.HasTotp || r.Unreadable || r.Owned {
		t.Fatalf("v5 pessoal: %+v", r)
	}
	if r := got[p4RTotp]; r.Name != "VPN" || r.HasPassword || !r.HasTotp {
		t.Fatalf("v5 só TOTP: %+v", r)
	}
	if r := got[p4RV4]; r.Name != "Legado" || r.Username != "root" || !reflect.DeepEqual(r.URIs, []string{"https://legado.test"}) ||
		r.Description != "" || !r.HasPassword || r.HasTotp || r.Type != "password-and-description" || r.Modified != "2026-01-02T03:04:05+00:00" {
		t.Fatalf("v4 senha e descrição: %+v", r)
	}
	if r := got[p4RV4Str]; r.Description != "descrição em claro" || !r.HasPassword || r.Type != "password-string" {
		t.Fatalf("v4 senha simples: %+v", r)
	}
	if r := got[p4RV4Totp]; !r.HasTotp || r.HasPassword || r.Type != "totp" {
		t.Fatalf("v4 TOTP: %+v", r)
	}
	// Metadado ilegível e adulterado: nome vazio, marca, lista não cai.
	for _, id := range []string{p4RBad, p4RTamper} {
		if r := got[id]; !r.Unreadable || r.Name != "" || r.Username != "" || len(r.URIs) != 0 || r.Type != "v5-default" || !r.HasPassword {
			t.Fatalf("ilegível %s: %+v", id, r)
		}
	}
	if strings.Contains(j, "não deveria aparecer") || strings.Contains(j, "Trocado") {
		t.Fatal("metadado ilegível/adulterado vazou no JSON")
	}
	// Tipo desconhecido: tipo cru, sem senha nem TOTP, nome legível.
	if r := got[p4RUnknown]; r.Type != "v9-holograma" || r.HasPassword || r.HasTotp || r.Name != "Tipo novo" || r.Unreadable {
		t.Fatalf("tipo desconhecido: %+v", r)
	}
	// Uma carga só (sem chamada por item), com os contain esperados.
	if len(w.queries) != 1 {
		t.Fatalf("esperava 1 GET /resources.json, veio %d", len(w.queries))
	}
	q, _ := url.ParseQuery(w.queries[0])
	for _, k := range []string{"contain[favorite]", "contain[permission]", "contain[permissions]"} {
		if q.Get(k) != "true" { // go-querystring manda bool como "true", igual à biblioteca
			t.Fatalf("faltou %s na query: %s", k, w.queries[0])
		}
	}
	if q.Get("contain[secret]") != "" {
		t.Fatal("listResources não pode pedir contain[secret]")
	}
	for _, p := range f.seen() {
		if strings.HasPrefix(p, "GET /secrets/") || strings.HasPrefix(p, "GET /resources/") {
			t.Fatalf("listResources buscou item a item: %s", p)
		}
		if !strings.HasPrefix(p, "GET ") && p != "POST /auth/verify.json" && p != "POST /auth/login.json" {
			t.Fatalf("chamada de escrita: %s", p)
		}
	}
	if n := s.client.GetPendingSessionKeysCount(); n != 0 {
		t.Fatalf("chaves de sessão pendentes não descartadas: %d", n)
	}
}

func TestPhase4ListResourcesSemContainPermissions(t *testing.T) {
	// Servidor que recusa contain[permissions] com 400: repete sem ele.
	w2 := p4NewWorld(t)
	w2.resources = w2.resources[:1]
	var base string
	h := w2.handlersLazy(&base)
	inner := h["GET /resources.json"]
	h["GET /resources.json"] = func(rw http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("contain[permissions]") != "" {
			unitWriteAPI(rw, "error", 400, nil)
			return
		}
		delete(w2.resources[0], "permissions") // sem o contain, o servidor não manda
		inner(rw, r)
	}
	srv := unitServer(t, h)
	base = srv.srv.URL
	s3, err := NewSession(srv.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	defer s3.Close()
	if err := s3.Login(unitSrvKey.fingerprint, ""); err != nil {
		t.Fatal(err)
	}
	_, got := p4Resources(t, s3)
	if r := got[p4RShared]; r.Name != "Wi-Fi escritório" || len(r.GroupIDs) != 0 {
		t.Fatalf("sem contain[permissions]: %+v", r)
	}
}

func TestPhase4ZeroItens(t *testing.T) {
	w := p4NewWorld(t)
	w.resources, w.folders = nil, nil
	s, _ := p4Login(t, w)
	for name, call := range map[string]func() (string, error){"ListResources": s.ListResources, "ListFolders": s.ListFolders, "TotpCodes": s.TotpCodes} {
		j, err := call()
		if err != nil || j != "[]" {
			t.Fatalf("%s vazio: %q, %v", name, j, err)
		}
	}
}

func TestPhase4ListFolders(t *testing.T) {
	w := p4NewWorld(t)
	s, _ := p4Login(t, w)
	j, err := s.ListFolders()
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(j, "segredo") {
		t.Fatal("pasta ilegível vazou o nome")
	}
	var list []folderView
	if err := json.Unmarshal([]byte(j), &list); err != nil {
		t.Fatal(err)
	}
	want := []folderView{
		{ID: p4FRoot, Name: "Infra"},
		{ID: p4FChild, Name: "Redes", FolderParentID: p4FRoot},
		{ID: p4FGrand, Name: "Wi-Fi", FolderParentID: p4FChild},
		{ID: p4FCipher, Name: "Pasta cifrada", FolderParentID: p4FRoot},
		{ID: p4FBroken, Unreadable: true},
	}
	if !reflect.DeepEqual(list, want) {
		t.Fatalf("pastas:\n veio %+v\nquer %+v", list, want)
	}
	// Aninhamento: o item em Wi-Fi tem a trilha Infra > Redes > Wi-Fi.
	parent := map[string]string{}
	for _, f := range list {
		parent[f.ID] = f.FolderParentID
	}
	depth := 0
	for id := p4FGrand; id != ""; id = parent[id] {
		depth++
	}
	if depth != 3 {
		t.Fatalf("profundidade de Wi-Fi: %d", depth)
	}
}

func TestPhase4ResourcePermissions(t *testing.T) {
	w := p4NewWorld(t)
	s, _ := p4Login(t, w)
	j, err := s.ResourcePermissions(p4RShared)
	if err != nil {
		t.Fatal(err)
	}
	var got []permissionView
	_ = json.Unmarshal([]byte(j), &got)
	want := []permissionView{
		{Kind: "user", ID: p4MeID, Name: "Ana Souza", Email: "ana@example.com", Level: "owner"},
		{Kind: "group", ID: p4GroupID, Name: "NOC", Level: "read"},
		{Kind: "user", ID: p4OtherID, Name: "Bia Lima", Email: "bia@example.com", Level: "update"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("permissões:\n veio %+v\nquer %+v", got, want)
	}
	if strings.Contains(j, `"email":""`) {
		t.Fatal("grupo não deveria ter email")
	}
	// Sem os contain: nomes pelas listas de usuários e grupos.
	j, err = s.ResourcePermissions(p4RV4)
	if err != nil {
		t.Fatal(err)
	}
	got = nil
	_ = json.Unmarshal([]byte(j), &got)
	want = []permissionView{
		{Kind: "user", ID: p4OtherID, Name: "Bia Lima", Email: "bia@example.com", Level: "read"},
		{Kind: "group", ID: p4GroupID, Name: "NOC", Level: "update"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("permissões sem contain:\n veio %+v\nquer %+v", got, want)
	}
	_, err = s.ResourcePermissions("nao-e-uuid/../x")
	unitWantCode(t, err, codeInput, "id inválido")
}

func TestPhase4GetSecret(t *testing.T) {
	w := p4NewWorld(t)
	s, _ := p4Login(t, w)
	cases := map[string]secretView{
		p4RShared: {Password: p4Pw1, Description: p4Note1},
		p4RV4:     {Password: p4PwV4, Description: p4NoteV4},
		p4RV4Str:  {Password: p4PwV4Str},
		p4RCustom: {Password: p4PwCustom, CustomFields: []customFieldView{{Name: "PIN", Value: p4Custom}}},
	}
	for id, want := range cases {
		if want.CustomFields == nil {
			want.CustomFields = []customFieldView{}
		}
		j, err := s.GetSecret(id)
		if err != nil {
			t.Fatalf("GetSecret %s: %v", id, err)
		}
		var got secretView
		_ = json.Unmarshal([]byte(j), &got)
		if !reflect.DeepEqual(got, want) {
			t.Fatalf("GetSecret %s: veio %q", id, j)
		}
	}
	// Itens com TOTP: senha sim, segredo TOTP nunca.
	j, err := s.GetSecret(p4RPersonal)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(j, p4Pw2) || strings.Contains(strings.ToUpper(j), b32(p4Seed256)) || strings.Contains(j, "totp") {
		t.Fatalf("GetSecret com TOTP: %q", j)
	}
	j, err = s.GetSecret(p4RTotp)
	if err != nil || strings.Contains(j, b32(p4Seed512)) || strings.Contains(j, "totp") {
		t.Fatalf("GetSecret só TOTP: %q, %v", j, err)
	}
	// Segredo que não decifra / tipo desconhecido: DECRYPT_FAILED sem trecho.
	w.secrets[p4RShared] = p4Encrypt(t, p4AlienK.public, map[string]any{"password": p4Pw1})
	_, err = s.GetSecret(p4RShared)
	unitWantCode(t, err, codeDecrypt, "segredo para outra chave")
	p4NoSecrets(t, "erro", err.Error())
	_, err = s.GetSecret(p4RUnknown)
	unitWantCode(t, err, codeDecrypt, "tipo desconhecido")
	// Segredo fora do esquema (a validação da biblioteca citaria o valor).
	w.secrets[p4RV4] = p4Encrypt(t, unitUserKey.public, map[string]any{"password": strings.Repeat(p4PwV4, 400)})
	_, err = s.GetSecret(p4RV4)
	unitWantCode(t, err, codeDecrypt, "segredo fora do esquema")
	p4NoSecrets(t, "erro", err.Error())
	// String/fmt mascarados.
	v := secretView{Password: p4Pw1, Description: p4Note1, CustomFields: []customFieldView{{Name: "a", Value: p4Custom}}}
	for _, txt := range []string{fmt.Sprint(v), fmt.Sprintf("%+v %#v %s", v, v, v), fmt.Sprintf("%v", &v), fmt.Sprint(v.CustomFields)} {
		p4NoSecrets(t, "fmt de secretView", txt)
	}
}

func TestPhase4Erros(t *testing.T) {
	w := p4NewWorld(t)
	w.status["GET /resources/"+p4RV4+".json"] = 404
	w.status["GET /secrets/resource/"+p4RV4Str+".json"] = 403
	w.status["GET /permissions/resource/"+p4RShared+".json"] = 404
	w.status["GET /permissions/resource/"+p4RV4+".json"] = 403
	s, _ := p4Login(t, w)

	_, err := s.GetSecret(p4RV4)
	unitWantCode(t, err, codeGone, "GetSecret 404")
	_, err = s.GetSecret(p4RV4Str)
	unitWantCode(t, err, codeGone, "GetSecret 403")
	_, err = s.TotpCode(p4RV4)
	unitWantCode(t, err, codeGone, "TotpCode 404")
	_, err = s.ResourcePermissions(p4RShared)
	unitWantCode(t, err, codeGone, "permissões 404")
	_, err = s.ResourcePermissions(p4RV4)
	unitWantCode(t, err, codeGone, "permissões 403")
	_, err = s.GetSecret("x")
	unitWantCode(t, err, codeInput, "id inválido")

	// 403/404 na lista: sem código (o app trata como hoje).
	w.status["GET /resources.json"] = 403
	_, err = s.ListResources()
	if err == nil || strings.HasPrefix(err.Error(), codeGone) || strings.HasPrefix(err.Error(), codeNoSession) {
		t.Fatalf("403 na lista: %v", err)
	}
	w.status["GET /resources.json"] = 404
	_, err = s.ListResources()
	if err == nil || strings.HasPrefix(err.Error(), codeGone) {
		t.Fatalf("404 na lista: %v", err)
	}

	// 401 → NO_SESSION e a memória TOTP é apagada.
	delete(w.status, "GET /resources.json")
	if _, err := s.TotpCode(p4RPersonal); err != nil {
		t.Fatal(err)
	}
	if s.vault.get(p4RPersonal) == nil {
		t.Fatal("TOTP deveria estar na memória")
	}
	for _, path := range []string{"GET /resources.json", "GET /folders.json", "GET /settings.json", "GET /secrets/resource/" + p4RShared + ".json", "GET /permissions/resource/" + p4RCustom + ".json"} {
		w.status[path] = 401
	}
	for name, call := range map[string]func() (string, error){
		"ListResources": s.ListResources, "ListFolders": s.ListFolders, "ServerInfo": s.ServerInfo,
		"GetSecret":           func() (string, error) { return s.GetSecret(p4RShared) },
		"ResourcePermissions": func() (string, error) { return s.ResourcePermissions(p4RCustom) },
	} {
		_, err := call()
		unitWantCode(t, err, codeNoSession, name+" 401")
	}
	if s.vault.get(p4RPersonal) != nil {
		t.Fatal("401 deveria apagar a memória TOTP")
	}
}

func TestPhase4Timeout(t *testing.T) {
	w := p4NewWorld(t)
	old := timeout
	timeout = 2 * time.Second
	defer func() { timeout = old }()
	s, _ := p4Login(t, w)
	w.slow["GET /resources.json"] = true
	w.slow["GET /secrets/resource/"+p4RShared+".json"] = true
	_, _ = DrainCalls()
	for name, call := range map[string]func() (string, error){
		"ListResources": s.ListResources,
		"GetSecret":     func() (string, error) { return s.GetSecret(p4RShared) },
	} {
		_, err := call()
		if err == nil {
			t.Fatalf("%s: esperava timeout", name)
		}
		for _, code := range []string{codeGone, codeNoSession, codeDecrypt} {
			if strings.HasPrefix(err.Error(), code) {
				t.Fatalf("%s: timeout não pode virar %s: %v", name, code, err)
			}
		}
	}
	calls := clDrain(t)
	timeouts := 0
	for _, c := range calls {
		if c.Outcome == "timeout" {
			timeouts++
		}
	}
	if timeouts != 2 {
		t.Fatalf("esperava 2 timeouts no registro: %+v", calls)
	}
}

func TestPhase4Totp(t *testing.T) {
	w := p4NewWorld(t)
	s, f := p4Login(t, w)
	at := func(sec int64) { s.vault.clock = func() time.Time { return time.Unix(sec, 0) } }
	code := func(id string) totpView {
		t.Helper()
		j, err := s.TotpCode(id)
		if err != nil {
			t.Fatalf("TotpCode %s: %v", id, err)
		}
		p4NoSecrets(t, "JSON TotpCode", j)
		var v totpView
		_ = json.Unmarshal([]byte(j), &v)
		return v
	}
	// SHA256, 8 dígitos, 60 s (contador 1 e 37037036 do Apêndice B).
	at(60)
	if v := code(p4RPersonal); v != (totpView{ID: p4RPersonal, Code: "46119246", Digits: 8, Period: 60, Remaining: 60}) {
		t.Fatalf("SHA256/8/60 t=60: %s", p4Show(v))
	}
	at(2222222160 + 59)
	if v := code(p4RPersonal); v.Code != "68084774" || v.Remaining != 1 {
		t.Fatalf("SHA256/8/60 t=2222222219: %s", p4Show(v))
	}
	// SHA512, 7 dígitos, 30 s.
	at(59)
	if v := code(p4RTotp); v != (totpView{ID: p4RTotp, Code: "0693936", Digits: 7, Period: 30, Remaining: 1}) {
		t.Fatalf("SHA512/7/30 t=59: %s", p4Show(v))
	}
	// SHA1, 6 dígitos, 30 s (algoritmo explícito, período ausente, base32 com espaços),
	// conferido com o helper.GenerateOTPCode da biblioteca (cálculo independente).
	for _, sec := range []int64{59, 1111111109, 1111111111, 1234567890, 2000000000} {
		at(sec)
		ref, err := helper.GenerateOTPCode(b32(p4Seed1), time.Unix(sec, 0))
		if err != nil {
			t.Fatal(err)
		}
		if v := code(p4RV4Totp); v.Code != ref || v.Digits != 6 || v.Period != 30 {
			t.Fatalf("SHA1/6/30 t=%d: %s, helper %s", sec, p4Show(v), ref)
		}
	}
	at(1111111109)
	if v := code(p4RV4Totp); v.Code != "081804" {
		t.Fatalf("zero à esquerda: %s", p4Show(v))
	}
	// Inválido: TOTP_INVALID sem segredo.
	_, err := s.TotpCode(p4RBadTotp)
	unitWantCode(t, err, codeTotpInvalid, "algoritmo SHA3")
	p4NoSecrets(t, "erro TOTP", err.Error())
	// Item sem TOTP.
	_, err = s.TotpCode(p4RShared)
	unitWantCode(t, err, codeTotpInvalid, "item sem TOTP")

	// Memória: a segunda chamada não vai à rede.
	n := len(f.seen())
	at(90)
	code(p4RPersonal)
	if len(f.seen()) != n {
		t.Fatalf("TotpCode com parâmetros na memória foi à rede: %v", f.seen()[n:])
	}
	// String/fmt do parâmetro e do código mascarados.
	e := s.vault.get(p4RPersonal)
	for _, txt := range []string{fmt.Sprint(e.p), fmt.Sprintf("%+v %#v", e.p, e), fmt.Sprint(code(p4RPersonal))} {
		if strings.Contains(txt, "46119246") || strings.Contains(txt, p4Seed256) || strings.Contains(txt, "[") && strings.Contains(txt, "49 50") {
			t.Fatalf("fmt vazou: %s", txt)
		}
	}
	// Close apaga e zera.
	key := e.p.key
	s.Close()
	if s.vault.totp != nil || len(key) == 0 || strings.Trim(string(key), "\x00") != "" {
		t.Fatal("Close deveria apagar o mapa e zerar o segredo")
	}
}

func TestPhase4TotpCodes(t *testing.T) {
	w := p4NewWorld(t)
	s, f := p4Login(t, w)
	s.vault.clock = func() time.Time { return time.Unix(59, 0) }
	// Sem listResources antes: faz a carga sozinho.
	j, err := s.TotpCodes()
	if err != nil {
		t.Fatal(err)
	}
	p4NoSecrets(t, "JSON TotpCodes", j)
	var list []totpView
	_ = json.Unmarshal([]byte(j), &list)
	got := map[string]totpView{}
	for _, v := range list {
		got[v.ID] = v
	}
	ids := make([]string, 0, len(got))
	for id := range got {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	wantIDs := []string{p4RPersonal, p4RTotp, p4RV4Totp, p4RBadTotp}
	sort.Strings(wantIDs)
	if !reflect.DeepEqual(ids, wantIDs) {
		t.Fatalf("ids com TOTP: %v", ids)
	}
	if v := got[p4RTotp]; v.Code != "0693936" || v.Error != "" {
		t.Fatalf("SHA512: %s", j)
	}
	if v := got[p4RV4Totp]; v.Code != "287082" || v.Remaining != 1 {
		t.Fatalf("SHA1: %s", j)
	}
	single, err := s.TotpCode(p4RPersonal)
	if err != nil {
		t.Fatal(err)
	}
	if v := got[p4RPersonal]; !strings.Contains(single, `"code":"`+v.Code+`"`) || len(v.Code) != 8 || v.Period != 60 || v.Remaining != 1 {
		t.Fatalf("SHA256: %s / %s", j, single)
	}
	if v := got[p4RBadTotp]; v.Error != codeTotpInvalid || v.Code != "" {
		t.Fatalf("erro por linha: %s", j)
	}
	// Segredos numa carga só (filter[has-id][] + contain[secret]), nunca item a item.
	secretLoads := 0
	for _, q := range w.queries {
		if strings.Contains(q, "contain%5Bsecret%5D=true") {
			secretLoads++
			if !strings.Contains(q, "filter%5Bhas-id%5D%5B%5D=") {
				t.Fatalf("contain[secret] sem filtro por id: %s", q)
			}
		}
	}
	if secretLoads != 1 {
		t.Fatalf("esperava 1 carga de segredos, veio %d (%v)", secretLoads, w.queries)
	}
	for _, p := range f.seen() {
		if strings.HasPrefix(p, "GET /secrets/") {
			t.Fatalf("TotpCodes buscou item a item: %s", p)
		}
	}
	// Segunda chamada: nada de rede.
	n := len(f.seen())
	if _, err := s.TotpCodes(); err != nil {
		t.Fatal(err)
	}
	if len(f.seen()) != n {
		t.Fatalf("TotpCodes repetido foi à rede: %v", f.seen()[n:])
	}
	// Item que mudou na nova carga perde o parâmetro guardado.
	w.byID(p4RTotp)["modified"] = "2026-12-28T00:00:00+00:00"
	if _, _ = p4Resources(t, s); s.vault.get(p4RTotp) != nil || s.vault.get(p4RPersonal) == nil {
		t.Fatal("setListed deveria descartar só o item modificado")
	}
	// Logout apaga.
	s.vault.wipe()
	if s.vault.get(p4RPersonal) != nil {
		t.Fatal("wipe")
	}
}

func TestPhase4ServerInfo(t *testing.T) {
	w := p4NewWorld(t)
	s, _ := p4Login(t, w)
	j, err := s.ServerInfo()
	if err != nil {
		t.Fatal(err)
	}
	if j != `{"version":"5.10.0","edition":"ce"}` {
		t.Fatalf("ServerInfo: %s", j)
	}
}

// O registro de chamadas grava só a rota, com {id}.
func TestPhase4CallLog(t *testing.T) {
	w := p4NewWorld(t)
	s, _ := p4Login(t, w)
	_, _ = DrainCalls()
	_, _ = s.ListResources()
	_, _ = s.GetSecret(p4RShared)
	_, _ = s.ResourcePermissions(p4RShared)
	_, _ = s.TotpCodes()
	j, _ := DrainCalls()
	p4NoSecrets(t, "registro de chamadas", j)
	if uuidRe.MatchString(j) {
		t.Fatalf("UUID no registro: %s", j)
	}
	for _, path := range []string{`"/resources.json"`, `"/resources/{id}.json"`, `"/secrets/resource/{id}.json"`, `"/permissions/resource/{id}.json"`} {
		if !strings.Contains(j, path) {
			t.Fatalf("faltou %s no registro: %s", path, j)
		}
	}
	if strings.Contains(j, "contain") || strings.Contains(j, "filter") {
		t.Fatalf("query string no registro: %s", j)
	}
}

// p4Show mostra um totpView nos testes (o String() dele é mascarado).
func p4Show(v totpView) string {
	return fmt.Sprintf("id=%s code=%s digits=%d period=%d remaining=%d error=%s", v.ID, v.Code, v.Digits, v.Period, v.Remaining, v.Error)
}
