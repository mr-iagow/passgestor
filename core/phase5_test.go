package core

// Fase 5 (escrita de senhas) contra servidor falso (httptest), com o login
// GPGAuth completo e cifragem de verdade (chaves geradas na hora). Reaproveita
// o mundo da Fase 4 (p4NewWorld) e acrescenta as rotas de escrita, que só
// registram o pedido. Segredos fictícios. Usa o buffer do registro de chamadas:
// não usar t.Parallel aqui.

import (
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/google/uuid"
)

const (
	p5RNew     = "77777777-7777-4777-8777-000000000001" // id que o servidor falso dá ao item criado
	p5RExtra   = "77777777-7777-4777-8777-000000000002" // v5-default com campos desconhecidos e expirado
	p5RReadFav = "77777777-7777-4777-8777-000000000003" // só leitura, favorito
	p5FavID    = "88888888-8888-4888-8888-000000000001"
	p5FNoWrite = "44444444-4444-4444-8444-0000000000aa" // pasta só de leitura
	p5PermMe   = "99999999-9999-4999-8999-000000000001"
	p5PermGrp  = "99999999-9999-4999-8999-000000000002"
	p5PermBia  = "99999999-9999-4999-8999-000000000003"
	p5NewUser  = "11111111-1111-4111-8111-333333333333"
	p5TV4PDT   = "55555555-5555-4555-8555-000000000007"

	p5Pw      = "SENHA-NOVA-FICTICIA-5e1d"
	p5Note    = "NOTA-NOVA-FICTICIA-a3c2"
	p5PwExtra = "SENHA-EXTRA-FICTICIA-0b9f"
	p5Hidden  = "CAMPO-OCULTO-FICTICIO-d77e"
)

var (
	p5KeysOnce sync.Once
	p5OtherK   unitKeyPair // chave de p4OtherID (Bia)
	p5NewK     unitKeyPair // chave de p5NewUser
	p5KeysErr  error
)

func p5Keys(t *testing.T) {
	t.Helper()
	p4Keys(t)
	p5KeysOnce.Do(func() {
		if p5OtherK, p5KeysErr = unitGenKey("Bia", "bia@example.com", ""); p5KeysErr != nil {
			return
		}
		p5NewK, p5KeysErr = unitGenKey("Caio", "caio@example.com", "")
	})
	if p5KeysErr != nil {
		t.Fatal("gerar chaves de teste:", p5KeysErr)
	}
}

type p5Write struct {
	method, path string
	body         map[string]any
}

type p5World struct {
	*p4World
	mu         sync.Mutex
	writes     []p5Write
	created    map[string]any
	folders    map[string]int      // GET /folders/{id}.json → nível
	access     map[string][]string // item → usuários com acesso
	simAdded   []string
	forced     map[string]int    // "MÉTODO /caminho" → status de erro
	forcedErr  map[string]string // corpo do erro forçado (JSON)
	slowPut    bool
	metaKeys   func(base string) any // substitui GET /metadata/keys.json
	favOf      map[string]any        // favorito atual por item (nil = não)
	simRemoved []string              // "removed" da simulação (nil = Bia)
	secPatch   map[string]any        // sobrescreve campos do segredo devolvido (B2)
}

func p5NewWorld(t *testing.T) *p5World {
	t.Helper()
	p5Keys(t)
	w := &p5World{p4World: p4NewWorld(t), folders: map[string]int{p4FRoot: 15, p4FGrand: 7, p5FNoWrite: 1},
		access: map[string][]string{p4RShared: {p4MeID, p4OtherID}, p5RExtra: {p4MeID}, p4RV4: {p4MeID, p4OtherID},
			p4RPersonal: {p4MeID}},
		forced: map[string]int{}, forcedErr: map[string]string{}, favOf: map[string]any{}}
	// p4RShared: dono; p4RPersonal (v5-default-with-totp, user_key): dono.
	w.byID(p4RPersonal)["permission"] = map[string]any{"type": 15}
	w.byID(p4RPersonal)["folder_parent_id"] = p4FRoot
	w.addV5(p5RExtra, p4TDefault, "shared_key", p4Meta(p4TDefault, map[string]any{
		"name": "Com extras", "username": "u", "uris": []string{"https://x.test"}, "description": "descrição antiga",
		"icon": map[string]any{"type": "keepass-icon-set", "value": 3}, "x_futuro": "campo novo dos metadados",
	}), p4MetaK.public, map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": p5PwExtra,
		"description": "nota antiga", "x_segredo": p5Hidden},
		map[string]any{"permission": map[string]any{"type": 7}, "expired": "2026-12-01T00:00:00+00:00", "modified": "2026-12-20T08:00:00+00:00"})
	w.addV5(p5RReadFav, p4TDefault, "shared_key", p4Meta(p4TDefault, map[string]any{"name": "Leitura"}), p4MetaK.public,
		map[string]any{"object_type": "PASSBOLT_SECRET_DATA", "password": "x"},
		map[string]any{"permission": map[string]any{"type": 1}, "favorite": map[string]any{"id": p5FavID}})
	w.favOf[p5RReadFav] = map[string]any{"id": p5FavID}
	w.perms[p4RShared] = []map[string]any{
		{"id": p5PermMe, "aro": "User", "aro_foreign_key": p4MeID, "type": 15},
		{"id": p5PermGrp, "aro": "Group", "aro_foreign_key": p4GroupID, "type": 1},
		{"id": p5PermBia, "aro": "User", "aro_foreign_key": p4OtherID, "type": 7},
	}
	return w
}

// secretDoc: o segredo da conta no item, com os campos de secPatch por cima.
func (w *p5World) secretDoc(id string) map[string]any {
	d := map[string]any{"resource_id": id, "user_id": p4MeID, "data": w.secrets[id]}
	for k, v := range w.secPatch {
		d[k] = v
	}
	return d
}

func (w *p5World) record(r *http.Request) map[string]any {
	var body map[string]any
	_ = json.NewDecoder(r.Body).Decode(&body)
	w.mu.Lock()
	w.writes = append(w.writes, p5Write{r.Method, r.URL.Path, body})
	w.mu.Unlock()
	return body
}

func (w *p5World) writeList() []p5Write {
	w.mu.Lock()
	defer w.mu.Unlock()
	return append([]p5Write(nil), w.writes...)
}

func (w *p5World) reset() {
	w.mu.Lock()
	w.writes = nil
	w.mu.Unlock()
}

func p5User(id, email, first string, k unitKeyPair) map[string]any {
	return map[string]any{"id": id, "username": email, "active": true, "role": map[string]any{"name": "user"},
		"profile":                  map[string]any{"first_name": first, "last_name": "Teste"},
		"gpgkey":                   map[string]any{"armored_key": k.public, "fingerprint": strings.ToUpper(k.fingerprint)},
		"missing_metadata_key_ids": []string{}}
}

func (w *p5World) install(h map[string]http.HandlerFunc, base *string) {
	t := w.t
	users := map[string]map[string]any{
		p4MeID: p5User(p4MeID, "ana@example.com", "Ana", unitUserKey), p4OtherID: p5User(p4OtherID, "bia@example.com", "Bia", p5OtherK),
		p5NewUser: p5User(p5NewUser, "caio@example.com", "Caio", p5NewK),
	}
	users[p5NewUser]["missing_metadata_key_ids"] = []string{p4MetaKey}
	wrap := func(key string, fn http.HandlerFunc) {
		h[key] = func(rw http.ResponseWriter, r *http.Request) {
			if st := w.forced[key]; st != 0 {
				if r.Method != http.MethodGet {
					w.record(r)
				}
				rw.WriteHeader(st)
				body := json.RawMessage(`{"detalhe":"falso"}`)
				if b := w.forcedErr[key]; b != "" {
					body = json.RawMessage(b)
				}
				unitWriteAPI(rw, "error", st, body)
				return
			}
			fn(rw, r)
		}
	}
	resource := func(id string) map[string]any {
		if id == p5RNew {
			return w.created
		}
		return w.byID(id)
	}
	for _, id := range []string{p4RShared, p4RPersonal, p4RTotp, p4RV4, p4RV4Str, p4RBad, p5RExtra, p5RReadFav, p5RNew} {
		id := id
		wrap("GET /resources/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			res := resource(id)
			if res == nil {
				unitWriteAPI(rw, "error", 404, nil)
				return
			}
			c := map[string]any{}
			for k, v := range res {
				c[k] = v
			}
			w.mu.Lock()
			c["favorite"] = w.favOf[id]
			w.mu.Unlock()
			if r.URL.Query().Get("contain[secret]") == "true" && w.secrets[id] != "" {
				c["secrets"] = []map[string]any{w.secretDoc(id)}
			}
			unitWriteAPI(rw, "success", 200, c)
		})
		wrap("PUT /resources/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			if w.slowPut {
				select {
				case <-r.Context().Done():
				case <-time.After(5 * time.Second):
				}
				return
			}
			body := w.record(r)
			out := map[string]any{"id": id, "modified": "2026-12-27T12:00:00+00:00"}
			for k, v := range body {
				if k != "secrets" {
					out[k] = v
				}
			}
			unitWriteAPI(rw, "success", 200, out)
		})
		wrap("DELETE /resources/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.record(r)
			unitWriteAPI(rw, "success", 200, nil)
		})
		wrap("PUT /move/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.record(r)
			unitWriteAPI(rw, "success", 200, nil)
		})
		wrap("POST /favorites/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.record(r)
			fav := map[string]any{"id": p5FavID, "foreign_key": id}
			w.mu.Lock()
			w.favOf[id] = fav
			w.mu.Unlock()
			unitWriteAPI(rw, "success", 200, fav)
		})
		wrap("POST /share/simulate/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.record(r)
			added := []map[string]any{}
			for _, u := range w.simAdded {
				added = append(added, map[string]any{"User": map[string]any{"id": u}})
			}
			removedIDs := w.simRemoved
			if removedIDs == nil {
				removedIDs = []string{p4OtherID}
			}
			removed := []map[string]any{}
			for _, u := range removedIDs {
				removed = append(removed, map[string]any{"User": map[string]any{"id": u}})
			}
			unitWriteAPI(rw, "success", 200, map[string]any{"changes": map[string]any{"added": added, "removed": removed}})
		})
		wrap("PUT /share/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.record(r)
			unitWriteAPI(rw, "success", 200, nil)
		})
		if h["GET /permissions/resource/"+id+".json"] == nil {
			wrap("GET /permissions/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
				p := w.perms[id]
				if p == nil {
					p = []map[string]any{{"id": uuid.NewString(), "aro": "User", "aro_foreign_key": p4MeID, "type": 15}}
				}
				unitWriteAPI(rw, "success", 200, p)
			})
		}
		prevSec := h["GET /secrets/resource/"+id+".json"]
		wrap("GET /secrets/resource/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			if prevSec != nil && w.secPatch == nil {
				prevSec(rw, r)
				return
			}
			unitWriteAPI(rw, "success", 200, w.secretDoc(id))
		})
	}
	wrap("DELETE /favorites/"+p5FavID+".json", func(rw http.ResponseWriter, r *http.Request) {
		w.record(r)
		w.mu.Lock()
		for k := range w.favOf {
			w.favOf[k] = nil
		}
		w.mu.Unlock()
		unitWriteAPI(rw, "success", 200, nil)
	})
	wrap("POST /resources.json", func(rw http.ResponseWriter, r *http.Request) {
		body := w.record(r)
		res := map[string]any{"id": p5RNew, "modified": "2026-12-27T11:00:00+00:00", "permission": map[string]any{"type": 15}}
		for k, v := range body {
			if k != "secrets" {
				res[k] = v
			}
		}
		w.mu.Lock()
		w.created = res
		w.mu.Unlock()
		unitWriteAPI(rw, "success", 200, res)
	})
	for id, lvl := range w.folders {
		id, lvl := id, lvl
		wrap("GET /folders/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			unitWriteAPI(rw, "success", 200, map[string]any{"id": id, "name": "Pasta", "permission": map[string]any{"type": lvl}})
		})
	}
	wrap("GET /users.json", func(rw http.ResponseWriter, r *http.Request) {
		ids := r.URL.Query()["filter[has-access][]"]
		out := []map[string]any{}
		if len(ids) == 1 {
			for _, uid := range w.access[ids[0]] {
				out = append(out, users[uid])
			}
		} else {
			for _, uid := range []string{p4MeID, p4OtherID, p5NewUser} {
				out = append(out, users[uid])
			}
		}
		unitWriteAPI(rw, "success", 200, out)
	})
	// Tipos da Fase 4 + o v4 senha + TOTP (para trocar de tipo na v4).
	wrap("GET /resource-types.json", func(rw http.ResponseWriter, r *http.Request) {
		unitWriteAPI(rw, "success", 200, append(p4Types(), map[string]any{"id": p5TV4PDT, "slug": "password-description-totp"}))
	})
	p4Keys := h["GET /metadata/keys.json"]
	wrap("GET /metadata/keys.json", func(rw http.ResponseWriter, r *http.Request) {
		if w.metaKeys != nil {
			unitWriteAPI(rw, "success", 200, w.metaKeys(*base))
			return
		}
		p4Keys(rw, r)
	})
	_ = t
}

func p5Login(t *testing.T, w *p5World) (*Session, *unitFakeServer) {
	t.Helper()
	var base string
	h := w.handlersLazy(&base)
	w.install(h, &base)
	f := unitServer(t, h)
	base = f.srv.URL
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Login(unitSrvKey.fingerprint, ""); err != nil {
		t.Fatalf("login no servidor falso: %v", err)
	}
	t.Cleanup(s.Close)
	s.SetReadOnly(false)
	if err := s.TrustMetadataKey(p4MetaK.fingerprint); err != nil {
		t.Fatal(err)
	}
	return s, f
}

// p5Open decifra com a chave dada (destravando com pass, se houver).
func p5Open(t *testing.T, priv, pass, armored string) string {
	t.Helper()
	k, err := crypto.NewKeyFromArmored(priv)
	if err != nil {
		t.Fatal(err)
	}
	if pass != "" {
		if k, err = k.Unlock([]byte(pass)); err != nil {
			t.Fatal(err)
		}
	}
	dec, err := crypto.PGP().Decryption().DecryptionKey(k).New()
	if err != nil {
		t.Fatal(err)
	}
	res, err := dec.Decrypt([]byte(armored), crypto.Armor)
	if err != nil {
		t.Fatalf("não decifrou: %v", err)
	}
	return string(res.Bytes())
}

func p5JSON(t *testing.T, s string) map[string]any {
	t.Helper()
	var m map[string]any
	if err := json.Unmarshal([]byte(s), &m); err != nil {
		t.Fatalf("JSON inválido: %v", err)
	}
	return m
}

func p5NoSecrets(t *testing.T, what, text string) {
	t.Helper()
	p4NoSecrets(t, what, text)
	for _, sec := range []string{p5Pw, p5Note, p5PwExtra, p5Hidden, "BEGIN PGP"} {
		if strings.Contains(text, sec) {
			t.Fatalf("%s contém segredo fictício %q", what, sec)
		}
	}
}

func p5Only(t *testing.T, w *p5World, want ...string) []p5Write {
	t.Helper()
	got := w.writeList()
	if len(got) != len(want) {
		var seen []string
		for _, g := range got {
			seen = append(seen, g.method+" "+g.path)
		}
		t.Fatalf("escritas: esperava %v, veio %v", want, seen)
	}
	for i := range want {
		if got[i].method+" "+got[i].path != want[i] {
			t.Fatalf("escrita %d: esperava %s, veio %s %s", i, want[i], got[i].method, got[i].path)
		}
	}
	w.reset()
	return got
}

func p5Pending(t *testing.T, s *Session) {
	t.Helper()
	if n := s.client.GetPendingSessionKeysCount(); n != 0 {
		t.Fatalf("fila de chaves de sessão com %d itens", n)
	}
}

// ---------------------------------------------------------------- testes

func TestPhase5SemLoginESomenteLeitura(t *testing.T) {
	s := &Session{readOnly: true}
	_, err := s.CreateResource(`{}`)
	unitWantCode(t, err, codeNoSession, "CreateResource sem login")
	unitWantCode(t, s.TrustMetadataKey(""), codeNoSession, "TrustMetadataKey sem cliente")
	_, err = s.MetadataKeyInfo()
	unitWantCode(t, err, codeNoSession, "MetadataKeyInfo sem login")

	s = &Session{loggedIn: true, readOnly: true}
	_, err = s.CreateResource(`{"kind":"password"}`)
	unitWantCode(t, err, codeReadOnly, "CreateResource")
	_, err = s.UpdateResource(p4RShared, "x", `{}`)
	unitWantCode(t, err, codeReadOnly, "UpdateResource")
	unitWantCode(t, s.DeleteResource(p4RShared), codeReadOnly, "DeleteResource")
	unitWantCode(t, s.MoveResource(p4RShared, ""), codeReadOnly, "MoveResource")
	_, err = s.SetFavorite(p4RShared, true)
	unitWantCode(t, err, codeReadOnly, "SetFavorite")
	_, err = s.SimulateShare(p4RShared, `[]`)
	unitWantCode(t, err, codeReadOnly, "SimulateShare")
	_, err = s.ShareResource(p4RShared, `[]`)
	unitWantCode(t, err, codeReadOnly, "ShareResource")
}

func TestPhase5Criar(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	in := `{"kind":"password","folderParentId":"` + p4FGrand + `","name":"  Novo item ","username":"ana",
		"uris":["https://a.test"," ","https://b.test"],"password":"` + p5Pw + `","note":"` + p5Note + `"}`
	out, err := s.CreateResource(in)
	if err != nil {
		t.Fatal("CreateResource:", err)
	}
	p5NoSecrets(t, "saída de createResource", out)
	v := p5JSON(t, out)
	if v["id"] != p5RNew || v["name"] != "Novo item" || v["type"] != "v5-default" || v["permission"] != "owner" || v["folderParentId"] != p4FGrand {
		t.Fatalf("Resource criado inesperado: %v", v)
	}
	ws := p5Only(t, w, "POST /resources.json")
	body := ws[0].body
	if body["resource_type_id"] != p4TDefault || body["metadata_key_id"] != p4MetaKey || body["metadata_key_type"] != "shared_key" || body["folder_parent_id"] != p4FGrand {
		t.Fatalf("corpo do POST inesperado: tipo/chave/pasta")
	}
	for _, k := range []string{"name", "username", "uri", "description"} {
		if _, ok := body[k]; ok {
			t.Fatalf("POST v5 com campo v4 %q", k)
		}
	}
	meta := p5JSON(t, p5Open(t, p4MetaK.private, "", body["metadata"].(string)))
	if meta["name"] != "Novo item" || meta["username"] != "ana" || meta["object_type"] != "PASSBOLT_RESOURCE_METADATA" ||
		meta["resource_type_id"] != p4TDefault || len(meta["uris"].([]any)) != 2 {
		t.Fatalf("metadados cifrados inesperados: %v", meta)
	}
	if _, ok := meta["description"]; ok {
		t.Fatal("notas foram para os metadados (decisão 5)")
	}
	secs := body["secrets"].([]any)
	if len(secs) != 1 {
		t.Fatalf("criar cifra só para a conta, veio %d", len(secs))
	}
	sec := p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, secs[0].(map[string]any)["data"].(string)))
	if sec["password"] != p5Pw || sec["description"] != p5Note || sec["object_type"] != "PASSBOLT_SECRET_DATA" {
		t.Fatal("segredo cifrado inesperado")
	}
	p5Pending(t, s)

	// Só TOTP: segredo normalizado, sem usuário nem senha.
	out, err = s.CreateResource(`{"kind":"totp","name":"Token","totp":{"secretKey":"` + strings.ToLower(b32Pad(p4Seed1)) + `","algorithm":"sha256","digits":8,"period":60}}`)
	if err != nil {
		t.Fatal("criar Só TOTP:", err)
	}
	ws = p5Only(t, w, "POST /resources.json")
	if ws[0].body["resource_type_id"] != p4TTotp {
		t.Fatal("Só TOTP com tipo errado")
	}
	sec = p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, ws[0].body["secrets"].([]any)[0].(map[string]any)["data"].(string)))
	totp := sec["totp"].(map[string]any)
	if totp["secret_key"] != b32(p4Seed1) || totp["algorithm"] != "SHA256" || totp["digits"].(float64) != 8 || totp["period"].(float64) != 60 {
		t.Fatalf("TOTP não normalizado: algoritmo=%v dígitos=%v período=%v", totp["algorithm"], totp["digits"], totp["period"])
	}
	if _, ok := sec["password"]; ok {
		t.Fatal("Só TOTP com senha")
	}
	meta = p5JSON(t, p5Open(t, p4MetaK.private, "", ws[0].body["metadata"].(string)))
	if _, ok := meta["username"]; ok {
		t.Fatal("Só TOTP com usuário nos metadados (fora do esquema)")
	}
	_ = out
}

func TestPhase5CriarRecusas(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	long := strings.Repeat("a", 256)
	for _, c := range []struct{ in, code, what string }{
		{`nada`, codeInput, "JSON inválido"},
		{`{"kind":"nota","name":"x"}`, codeInput, "tipo desconhecido"},
		{`{"kind":"password","name":"  ","password":"x"}`, codeInput, "nome vazio"},
		{`{"kind":"password","name":"` + long + `","password":"x"}`, codeInput, "nome longo"},
		{`{"kind":"password","name":"x"}`, codeInput, "sem senha"},
		{`{"kind":"password","name":"x","password":""}`, codeInput, "senha vazia"},
		{`{"kind":"password","name":"x","password":"` + p5Pw + `","totp":{"secretKey":"` + b32(p4Seed1) + `"}}`, codeInput, "Senha com TOTP"},
		{`{"kind":"password_totp","name":"x","password":"` + p5Pw + `"}`, codeTotpInvalid, "Senha + TOTP sem TOTP"},
		{`{"kind":"totp","name":"x","totp":{"secretKey":"0189!"}}`, codeTotpInvalid, "base32 inválido"},
		{`{"kind":"totp","name":"x","totp":{"secretKey":"` + b32(p4Seed1) + `","digits":9}}`, codeTotpInvalid, "9 dígitos"},
		{`{"kind":"totp","name":"x","totp":{"secretKey":"` + b32(p4Seed1) + `","algorithm":"MD5"}}`, codeTotpInvalid, "algoritmo"},
		{`{"kind":"totp","name":"x","note":"` + p5Note + `","totp":{"secretKey":"` + b32(p4Seed1) + `"}}`, codeInput, "Só TOTP com notas"},
		{`{"kind":"totp","name":"x","username":"u","totp":{"secretKey":"` + b32(p4Seed1) + `"}}`, codeInput, "Só TOTP com usuário"},
		{`{"kind":"password","name":"x","password":"` + p5Pw + `","folderParentId":"nao-uuid"}`, codeInput, "pasta inválida"},
		{`{"kind":"password","name":"x","password":"` + p5Pw + `","folderParentId":"` + p5FNoWrite + `"}`, codePermission, "pasta só de leitura"},
	} {
		_, err := s.CreateResource(c.in)
		unitWantCode(t, err, c.code, c.what)
		p5NoSecrets(t, "erro "+c.what, err.Error())
	}
	p5Only(t, w)
}

func TestPhase5ChaveDeMetadados(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	fp := strings.ToUpper(p4MetaK.fingerprint)
	j, err := s.MetadataKeyInfo()
	if err != nil {
		t.Fatal(err)
	}
	if v := p5JSON(t, j); v["fingerprint"] != fp || v["trusted"] != true {
		t.Fatalf("metadataKeyInfo: %v", v)
	}
	s.SetReadOnly(true)
	if _, err := s.MetadataKeyInfo(); err != nil {
		t.Fatal("metadataKeyInfo com modo leitura:", err)
	}
	s.SetReadOnly(false)
	unitWantCode(t, s.TrustMetadataKey("xyz"), codeInput, "impressão inválida")
	// Em blocos de 4 e minúsculas também vale.
	if err := s.TrustMetadataKey(strings.ToLower(groupFP(fp))); err != nil {
		t.Fatal(err)
	}
	create := `{"kind":"password","name":"x","password":"` + p5Pw + `"}`

	// Nenhuma confiada.
	_ = s.TrustMetadataKey("")
	j, _ = s.MetadataKeyInfo()
	if p5JSON(t, j)["trusted"] != false {
		t.Fatal("trusted deveria ser falso sem impressão confiada")
	}
	_, err = s.CreateResource(create)
	unitWantCode(t, err, codeMetaUntrusted, "sem impressão confiada")
	if !strings.Contains(err.Error(), groupFP(fp)) {
		t.Fatalf("UNTRUSTED sem a impressão atual: %v", err)
	}
	// Outra confiada.
	_ = s.TrustMetadataKey(strings.Repeat("AB", 20))
	_, err = s.CreateResource(create)
	unitWantCode(t, err, codeMetaUntrusted, "impressão diferente")
	// Editar v5 também cifra metadados.
	_, err = s.UpdateResource(p4RShared, "2026-12-27T10:00:00+00:00", `{"name":"y"}`)
	unitWantCode(t, err, codeMetaUntrusted, "editar com impressão diferente")
	p5Only(t, w)

	// Indisponível: sem cópia para a conta, lista vazia, só chave expirada, cópia de outro.
	_ = s.TrustMetadataKey(fp)
	for _, c := range []struct {
		what string
		keys func(base string) any
	}{
		{"lista vazia", func(string) any { return []any{} }},
		{"sem cópia da conta", func(string) any {
			return []map[string]any{{"id": p4MetaKey, "armored_key": p4MetaK.public, "metadata_private_keys": []any{}}}
		}},
		{"user_id nulo", func(string) any {
			return []map[string]any{{"id": p4MetaKey, "armored_key": p4MetaK.public, "metadata_private_keys": []map[string]any{{"user_id": nil, "data": "x"}}}}
		}},
		{"só expirada", func(base string) any {
			data := p4Encrypt(t, unitUserKey.public, map[string]any{"object_type": "PASSBOLT_METADATA_PRIVATE_KEY", "armored_key": p4MetaK.private, "passphrase": ""})
			return []map[string]any{{"id": p4MetaKey, "armored_key": p4MetaK.public, "expired": "2026-01-01T00:00:00+00:00",
				"metadata_private_keys": []map[string]any{{"user_id": p4MeID, "data": data}}}}
		}},
		{"pública diferente da privada", func(base string) any {
			data := p4Encrypt(t, unitUserKey.public, map[string]any{"object_type": "PASSBOLT_METADATA_PRIVATE_KEY", "armored_key": p4MetaK.private, "passphrase": ""})
			return []map[string]any{{"id": p4MetaKey, "armored_key": p4AlienK.public,
				"metadata_private_keys": []map[string]any{{"user_id": p4MeID, "data": data}}}}
		}},
	} {
		w.metaKeys = c.keys
		_, err = s.CreateResource(create)
		unitWantCode(t, err, codeMetaUnavailable, c.what)
		_, err = s.MetadataKeyInfo()
		unitWantCode(t, err, codeMetaUnavailable, "info: "+c.what)
	}
	p5Only(t, w)

	// Cópia assinada por outra chave (como a do servidor com zero_knowledge_key_share=false):
	// aceita se a impressão for a confiada. A chave mais nova ativa vence a expirada.
	w.metaKeys = func(base string) any {
		k, _ := crypto.NewKeyFromArmored(unitSrvKey.private)
		priv, _ := json.Marshal(map[string]any{"object_type": "PASSBOLT_METADATA_PRIVATE_KEY", "armored_key": p4MetaK.private, "passphrase": ""})
		pub, _ := crypto.NewKeyFromArmored(unitUserKey.public)
		enc, _ := crypto.PGP().Encryption().Recipient(pub).SigningKey(k).New()
		msg, _ := enc.Encrypt(priv)
		data, _ := msg.Armor()
		return []map[string]any{
			{"id": uuid.NewString(), "armored_key": p4AlienK.public, "created": "2026-12-20T00:00:00+00:00", "deleted": "2026-12-21T00:00:00+00:00"},
			{"id": p4MetaKey, "armored_key": p4MetaK.public, "created": "2026-01-01T00:00:00+00:00",
				"metadata_private_keys": []map[string]any{{"user_id": p4MeID, "data": data}}},
		}
	}
	if _, err := s.CreateResource(create); err != nil {
		t.Fatal("cópia assinada pelo servidor com impressão confiada:", err)
	}
	p5Only(t, w, "POST /resources.json")
	p5Pending(t, s)
}

func TestPhase5Editar(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	extraMod := "2026-12-20T08:00:00+00:00"

	// Só metadados: sem secrets; descrição, ícone e campo desconhecido preservados.
	out, err := s.UpdateResource(p5RExtra, extraMod, `{"kind":"password","name":"Renomeado","uris":[]}`)
	if err != nil {
		t.Fatal("editar só metadados:", err)
	}
	p5NoSecrets(t, "saída de updateResource", out)
	ws := p5Only(t, w, "PUT /resources/"+p5RExtra+".json")
	body := ws[0].body
	if _, ok := body["secrets"]; ok {
		t.Fatal("segredo enviado sem mudança de senha, notas ou TOTP")
	}
	if _, ok := body["expired"]; ok {
		t.Fatal("expiração mexida sem trocar a senha")
	}
	if body["resource_type_id"] != p4TDefault || body["metadata_key_type"] != "shared_key" {
		t.Fatal("PUT sem tipo/chave")
	}
	meta := p5JSON(t, p5Open(t, p4MetaK.private, "", body["metadata"].(string)))
	if meta["name"] != "Renomeado" || meta["username"] != "u" || meta["description"] != "descrição antiga" ||
		meta["x_futuro"] != "campo novo dos metadados" || meta["icon"] == nil || len(meta["uris"].([]any)) != 0 {
		t.Fatalf("metadados não preservados: %v", meta)
	}

	// Troca de senha: recifra para todos com acesso, preserva campo desconhecido, limpa expiração.
	w.access[p5RExtra] = []string{p4MeID, p4OtherID}
	_, err = s.UpdateResource(p5RExtra, extraMod, `{"password":"`+p5Pw+`"}`)
	if err != nil {
		t.Fatal("trocar senha:", err)
	}
	ws = p5Only(t, w, "PUT /resources/"+p5RExtra+".json")
	body = ws[0].body
	if v, ok := body["expired"]; !ok || v != nil {
		t.Fatalf("trocar a senha deveria mandar expired=null, veio %v (%v)", v, ok)
	}
	secs := body["secrets"].([]any)
	if len(secs) != 2 {
		t.Fatalf("esperava segredo para 2 pessoas, veio %d", len(secs))
	}
	for _, x := range secs {
		e := x.(map[string]any)
		var plain string
		switch e["user_id"] {
		case p4MeID:
			plain = p5Open(t, unitUserKey.private, unitPassphrase, e["data"].(string))
		case p4OtherID:
			plain = p5Open(t, p5OtherK.private, "", e["data"].(string))
		default:
			t.Fatalf("segredo para usuário inesperado")
		}
		sec := p5JSON(t, plain)
		if sec["password"] != p5Pw || sec["description"] != "nota antiga" || sec["x_segredo"] != p5Hidden {
			t.Fatal("segredo recifrado não preservou os campos")
		}
	}

	// Notas "" limpam a descrição do segredo; senha igual não conta como troca.
	_, err = s.UpdateResource(p5RExtra, extraMod, `{"password":"`+p5PwExtra+`","note":""}`)
	if err != nil {
		t.Fatal(err)
	}
	ws = p5Only(t, w, "PUT /resources/"+p5RExtra+".json")
	if _, ok := ws[0].body["expired"]; ok {
		t.Fatal("senha igual não deveria limpar a expiração")
	}
	sec := p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, ws[0].body["secrets"].([]any)[0].(map[string]any)["data"].(string)))
	if _, ok := sec["description"]; ok {
		t.Fatal("notas vazias deveriam sair do segredo")
	}

	// Conflito, permissão, tipo não editável, nome vazio: nada gravado.
	_, err = s.UpdateResource(p5RExtra, "2026-12-19T08:00:00+00:00", `{"name":"x"}`)
	unitWantCode(t, err, codeConflict, "modified diferente")
	_, err = s.UpdateResource(p4RTotp, "2026-12-27T10:00:00+00:00", `{"name":"x"}`)
	unitWantCode(t, err, codePermission, "só leitura")
	_, err = s.UpdateResource(p4RV4Str, "2026-01-02T03:04:05+00:00", `{"name":"x"}`)
	unitWantCode(t, err, codeInput, "password-string não editável")
	_, err = s.UpdateResource(p5RExtra, extraMod, `{"name":""}`)
	unitWantCode(t, err, codeInput, "nome vazio")
	_, err = s.UpdateResource(p5RExtra, "", `{"name":"x"}`)
	unitWantCode(t, err, codeInput, "sem modified")
	_, err = s.UpdateResource("nao-uuid", extraMod, `{"name":"x"}`)
	unitWantCode(t, err, codeInput, "id inválido")
	_, err = s.UpdateResource(p5RExtra, extraMod, `{"totp":null}`)
	if err != nil { // v5-default sem TOTP: remover é nada a remover (mantém o tipo)
		t.Fatal(err)
	}
	p5Only(t, w, "PUT /resources/"+p5RExtra+".json")
	p5Pending(t, s)
}

func TestPhase5EditarTrocaDeTipo(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	mod := "2026-12-27T10:00:00+00:00"
	// Acrescentar TOTP: v5-default → v5-default-with-totp.
	if _, err := s.UpdateResource(p4RShared, mod, `{"totp":{"secretKey":"`+b32Pad(p4Seed1)+`","algorithm":"SHA1","digits":6,"period":30}}`); err != nil {
		t.Fatal("acrescentar TOTP:", err)
	}
	ws := p5Only(t, w, "PUT /resources/"+p4RShared+".json")
	if ws[0].body["resource_type_id"] != p4TDefTotp {
		t.Fatal("tipo não mudou para v5-default-with-totp")
	}
	meta := p5JSON(t, p5Open(t, p4MetaK.private, "", ws[0].body["metadata"].(string)))
	if meta["resource_type_id"] != p4TDefTotp {
		t.Fatal("metadados com resource_type_id antigo")
	}
	sec := p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, ws[0].body["secrets"].([]any)[0].(map[string]any)["data"].(string)))
	if sec["password"] != p4Pw1 || sec["totp"].(map[string]any)["secret_key"] != b32(p4Seed1) {
		t.Fatal("segredo com TOTP inesperado")
	}

	// Retirar TOTP do item pessoal (user_key, chave pessoal permitida): v5-default-with-totp → v5-default.
	_, _ = s.TotpCode(p4RPersonal) // enche a memória TOTP
	if s.vault.get(p4RPersonal) == nil {
		t.Fatal("pré-condição: TOTP na memória")
	}
	if _, err := s.UpdateResource(p4RPersonal, mod, `{"totp":null}`); err != nil {
		t.Fatal("retirar TOTP:", err)
	}
	if s.vault.get(p4RPersonal) != nil {
		t.Fatal("a memória TOTP do item editado não saiu")
	}
	ws = p5Only(t, w, "PUT /resources/"+p4RPersonal+".json")
	body := ws[0].body
	if body["resource_type_id"] != p4TDefault || body["metadata_key_type"] != "user_key" {
		t.Fatalf("retirar TOTP: tipo %v, chave %v", body["resource_type_id"], body["metadata_key_type"])
	}
	meta = p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, body["metadata"].(string)))
	if meta["name"] != "Banco" || meta["resource_type_id"] != p4TDefault {
		t.Fatal("metadados pessoais inesperados")
	}
	sec = p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, body["secrets"].([]any)[0].(map[string]any)["data"].(string)))
	if _, ok := sec["totp"]; ok || sec["password"] != p4Pw2 {
		t.Fatal("TOTP não saiu do segredo")
	}
	// Só TOTP não fica sem TOTP.
	w.byID(p4RTotp)["permission"] = map[string]any{"type": 15}
	_, err := s.UpdateResource(p4RTotp, mod, `{"totp":null}`)
	unitWantCode(t, err, codeInput, "Só TOTP sem TOTP")
	p5Only(t, w)
}

func TestPhase5EditarV4(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	mod := "2026-01-02T03:04:05+00:00"
	if _, err := s.UpdateResource(p4RV4, mod, `{"username":"","uris":["https://novo.test"]}`); err != nil {
		t.Fatal("editar v4:", err)
	}
	ws := p5Only(t, w, "PUT /resources/"+p4RV4+".json")
	b := ws[0].body
	if b["name"] != "Legado" || b["username"] != "" || b["uri"] != "https://novo.test" || b["resource_type_id"] != p4TV4PD {
		t.Fatalf("corpo v4 inesperado: %v", b)
	}
	if _, ok := b["metadata"]; ok {
		t.Fatal("v4 com metadata")
	}
	_, err := s.UpdateResource(p4RV4, mod, `{"uris":["https://a.test","https://b.test"]}`)
	unitWantCode(t, err, codeInput, "v4 com duas URLs")
	// Senha + TOTP na v4: password-and-description → password-description-totp.
	if _, err := s.UpdateResource(p4RV4, mod, `{"note":"`+p5Note+`","totp":{"secretKey":"`+b32(p4Seed512)+`","algorithm":"SHA512","digits":7}}`); err != nil {
		t.Fatal(err)
	}
	ws = p5Only(t, w, "PUT /resources/"+p4RV4+".json")
	if ws[0].body["resource_type_id"] != p5TV4PDT {
		t.Fatal("tipo v4 não mudou para password-description-totp")
	}
	sec := p5JSON(t, p5Open(t, unitUserKey.private, unitPassphrase, ws[0].body["secrets"].([]any)[0].(map[string]any)["data"].(string)))
	if sec["password"] != p4PwV4 || sec["description"] != p5Note || sec["totp"].(map[string]any)["digits"].(float64) != 7 {
		t.Fatal("segredo v4 com TOTP inesperado")
	}
	if _, ok := sec["object_type"]; ok {
		t.Fatal("v4 com object_type no segredo")
	}
}

func TestPhase5ExcluirMoverFavoritar(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	// Excluir.
	unitWantCode(t, s.DeleteResource(p4RTotp), codePermission, "excluir com leitura")
	if err := s.DeleteResource(p5RExtra); err != nil {
		t.Fatal("excluir com pode editar:", err)
	}
	p5Only(t, w, "DELETE /resources/"+p5RExtra+".json")
	w.forced["DELETE /resources/"+p4RShared+".json"] = 404
	unitWantCode(t, s.DeleteResource(p4RShared), codeGone, "excluir 404")
	w.forced["DELETE /resources/"+p4RShared+".json"] = 403
	unitWantCode(t, s.DeleteResource(p4RShared), codePermission, "excluir 403")
	p5Only(t, w, "DELETE /resources/"+p4RShared+".json", "DELETE /resources/"+p4RShared+".json")

	// Mover.
	if err := s.MoveResource(p4RShared, ""); err != nil {
		t.Fatal("mover para a raiz:", err)
	}
	ws := p5Only(t, w, "PUT /move/resource/"+p4RShared+".json")
	if v, ok := ws[0].body["folder_parent_id"]; !ok || v != nil {
		t.Fatalf("raiz deveria ir como null, veio %v (%v)", v, ok)
	}
	if err := s.MoveResource(p4RShared, p4FRoot); err != nil {
		t.Fatal("mover para pasta:", err)
	}
	ws = p5Only(t, w, "PUT /move/resource/"+p4RShared+".json")
	if ws[0].body["folder_parent_id"] != p4FRoot {
		t.Fatal("pasta de destino errada")
	}
	if err := s.MoveResource(p4RShared, p4FGrand); err != nil { // já está lá: nada a fazer
		t.Fatal(err)
	}
	unitWantCode(t, s.MoveResource(p4RShared, p5FNoWrite), codePermission, "pasta sem pode editar")
	unitWantCode(t, s.MoveResource(p4RTotp, ""), codePermission, "item só leitura")
	unitWantCode(t, s.MoveResource(p4RShared, "x"), codeInput, "pasta inválida")
	p5Only(t, w)
	w.forced["PUT /move/resource/"+p4RShared+".json"] = 400
	w.forcedErr["PUT /move/resource/"+p4RShared+".json"] = `{"folder_parent_id":{"has_folder_access":"msg"}}`
	unitWantCode(t, s.MoveResource(p4RShared, ""), codePermission, "400 has_folder_access")
	p5Only(t, w, "PUT /move/resource/"+p4RShared+".json")

	// Favoritar (qualquer nível, idempotente).
	out, err := s.SetFavorite(p5RReadFav, true)
	if err != nil {
		t.Fatal(err)
	}
	if v := p5JSON(t, out); v["favorite"] != true || v["favoriteId"] != p5FavID || v["permission"] != "read" {
		t.Fatalf("já favorito: %v", v)
	}
	p5Only(t, w)
	out, err = s.SetFavorite(p5RReadFav, false)
	if err != nil {
		t.Fatal("desfavoritar:", err)
	}
	if v := p5JSON(t, out); v["favorite"] != false || v["favoriteId"] != "" {
		t.Fatalf("desfavoritar: %v", v)
	}
	p5Only(t, w, "DELETE /favorites/"+p5FavID+".json")
	out, err = s.SetFavorite(p5RReadFav, true)
	if err != nil {
		t.Fatal("favoritar:", err)
	}
	if v := p5JSON(t, out); v["favorite"] != true {
		t.Fatalf("favoritar: %v", v)
	}
	p5Only(t, w, "POST /favorites/resource/"+p5RReadFav+".json")
	w.forced["GET /resources/"+p4RTotp+".json"] = 404
	_, err = s.SetFavorite(p4RTotp, true)
	unitWantCode(t, err, codeGone, "favoritar item excluído")
	p5Pending(t, s)
}

func TestPhase5Compartilhar(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	// Só dono.
	_, err := s.SimulateShare(p5RExtra, `[{"kind":"user","id":"`+p5NewUser+`","level":"read"}]`)
	unitWantCode(t, err, codePermission, "simular sem ser dono")
	// Própria linha (decisão 7).
	_, err = s.ShareResource(p4RShared, `[{"kind":"user","id":"`+p4MeID+`","level":"read"}]`)
	unitWantCode(t, err, codeSelf, "rebaixar a si mesmo")
	// Sem dono.
	w.perms[p4RShared][0]["aro_foreign_key"] = p5NewUser // o dono passa a ser outro usuário
	_, err = s.ShareResource(p4RShared, `[{"kind":"user","id":"`+p5NewUser+`","level":"update"}]`)
	unitWantCode(t, err, codeNoOwner, "tirar o último dono")
	w.perms[p4RShared][0]["aro_foreign_key"] = p4MeID
	for _, bad := range []string{`x`, `[]`, `[{"kind":"robo","id":"` + p5NewUser + `","level":"read"}]`,
		`[{"kind":"user","id":"` + p5NewUser + `","level":"admin"}]`,
		`[{"kind":"user","id":"` + p5NewUser + `","level":"read"},{"kind":"user","id":"` + p5NewUser + `","level":"owner"}]`} {
		_, err = s.SimulateShare(p4RShared, bad)
		unitWantCode(t, err, codeInput, "mudanças inválidas")
	}
	p5Only(t, w)

	changes := `[{"kind":"user","id":"` + p5NewUser + `","level":"read"},{"kind":"group","id":"` + p4GroupID + `","level":"update"},{"kind":"user","id":"` + p4OtherID + `","level":"none"}]`
	w.simAdded = []string{p5NewUser}
	j, err := s.SimulateShare(p4RShared, changes)
	if err != nil {
		t.Fatal("simular:", err)
	}
	var sim shareSimulationView
	if err := json.Unmarshal([]byte(j), &sim); err != nil {
		t.Fatal(err)
	}
	if len(sim.Added) != 1 || sim.Added[0].ID != p5NewUser || sim.Added[0].Email != "caio@example.com" || !sim.Added[0].MissingMetadataKey ||
		len(sim.Removed) != 1 || sim.Removed[0].Name != "Bia Teste" {
		t.Fatalf("simulação inesperada: %s", j)
	}
	ws := p5Only(t, w, "POST /share/simulate/resource/"+p4RShared+".json")
	perms := ws[0].body["permissions"].([]any)
	if len(perms) != 3 {
		t.Fatalf("esperava 3 mudanças, veio %d", len(perms))
	}
	got := map[string]map[string]any{}
	for _, p := range perms {
		m := p.(map[string]any)
		key, _ := m["id"].(string)
		if key == "" {
			key = m["aro_foreign_key"].(string)
		}
		got[key] = m
	}
	if got[p5NewUser]["is_new"] != true || got[p5NewUser]["aro"] != "User" || got[p5NewUser]["type"].(float64) != 1 ||
		got[p5PermGrp]["type"].(float64) != 7 || got[p5PermBia]["delete"] != true {
		t.Fatalf("permissões montadas erradas: %v", got)
	}

	out, err := s.ShareResource(p4RShared, changes)
	if err != nil {
		t.Fatal("compartilhar:", err)
	}
	p5NoSecrets(t, "saída de shareResource", out)
	ws = p5Only(t, w, "POST /share/simulate/resource/"+p4RShared+".json", "PUT /share/resource/"+p4RShared+".json")
	secs := ws[1].body["secrets"].([]any)
	if len(secs) != 1 || secs[0].(map[string]any)["user_id"] != p5NewUser {
		t.Fatal("segredo deveria ir só para quem ganha acesso")
	}
	sec := p5JSON(t, p5Open(t, p5NewK.private, "", secs[0].(map[string]any)["data"].(string)))
	if sec["password"] != p4Pw1 {
		t.Fatal("quem ganha acesso não lê a senha")
	}
	// 400 at_least_one_owner do servidor.
	w.forced["PUT /share/resource/"+p4RShared+".json"] = 400
	w.forcedErr["PUT /share/resource/"+p4RShared+".json"] = `{"permissions":{"at_least_one_owner":"msg"}}`
	_, err = s.ShareResource(p4RShared, changes)
	unitWantCode(t, err, codeNoOwner, "400 at_least_one_owner")
	p5Pending(t, s)
}

func TestPhase5Totp(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	j, err := s.TotpInfo(p4RTotp)
	if err != nil {
		t.Fatal(err)
	}
	if v := p5JSON(t, j); v["algorithm"] != "SHA512" || v["digits"].(float64) != 7 || v["period"].(float64) != 30 || len(v) != 3 {
		t.Fatalf("totpInfo: %s", j)
	}
	p5NoSecrets(t, "totpInfo", j)
	_, err = s.TotpInfo(p4RShared)
	unitWantCode(t, err, codeTotpInvalid, "item sem TOTP")

	s.vault.clock = func() time.Time { return time.Unix(59, 0) }
	j, err = s.TotpPreview(`{"secretKey":"` + strings.ToLower(b32(p4Seed1)) + `","algorithm":"SHA1","digits":8,"period":30}`)
	if err != nil {
		t.Fatal(err)
	}
	if v := p5JSON(t, j); v["code"] != "94287082" || v["remaining"].(float64) != 1 || v["id"] != nil {
		t.Fatalf("prévia RFC 6238 (T=59, SHA1, 8 dígitos): %s", j)
	}
	_, err = s.TotpPreview(`{"secretKey":"!!","digits":6}`)
	unitWantCode(t, err, codeTotpInvalid, "prévia inválida")
	_, err = s.TotpPreview(`x`)
	unitWantCode(t, err, codeTotpInvalid, "prévia JSON inválido")
}

func TestPhase5ErrosDeRede(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	mod := "2026-12-20T08:00:00+00:00"
	w.forced["PUT /resources/"+p5RExtra+".json"] = 403
	_, err := s.UpdateResource(p5RExtra, mod, `{"name":"x"}`)
	unitWantCode(t, err, codePermission, "PUT 403")
	w.forced["PUT /resources/"+p5RExtra+".json"] = 400
	w.forcedErr["PUT /resources/"+p5RExtra+".json"] = `{"metadata":{"isValidEncryptedResourceMetadata":"` + p5Pw + `"}}`
	_, err = s.UpdateResource(p5RExtra, mod, `{"name":"x"}`)
	unitWantCode(t, err, codeInput, "PUT 400")
	if !strings.Contains(err.Error(), "metadata") || strings.Contains(err.Error(), p5Pw) {
		t.Fatalf("400 deveria citar só o nome do campo: %v", err)
	}
	w.forced["PUT /resources/"+p5RExtra+".json"] = 401
	_, err = s.UpdateResource(p5RExtra, mod, `{"name":"x"}`)
	unitWantCode(t, err, codeNoSession, "PUT 401")
	delete(w.forced, "PUT /resources/"+p5RExtra+".json")
	w.forced["GET /resources/"+p5RExtra+".json"] = 404
	_, err = s.UpdateResource(p5RExtra, mod, `{"name":"x"}`)
	unitWantCode(t, err, codeGone, "item excluído")
	delete(w.forced, "GET /resources/"+p5RExtra+".json")

	old := timeout
	timeout = 300 * time.Millisecond
	defer func() { timeout = old }()
	s2, _ := p5Login(t, w)
	w.slowPut = true
	_, err = s2.UpdateResource(p5RExtra, mod, `{"name":"x"}`)
	if err == nil {
		t.Fatal("PUT sem resposta deveria falhar")
	}
	if regexp.MustCompile(`^[A-Z_]+: `).MatchString(err.Error()) || !strings.Contains(err.Error(), "deadline exceeded") {
		t.Fatalf("PUT sem resposta deveria voltar sem código e com 'deadline exceeded' (UNREACHABLE no app): %q", err.Error())
	}
}

func TestPhase5CallLogENenhumSegredo(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	_, _ = DrainCalls()
	w.simAdded = []string{p5NewUser}
	w.favOf[p4RShared] = map[string]any{"id": p5FavID}
	outs := []string{}
	add := func(o string, err error) {
		if err != nil {
			outs = append(outs, err.Error())
		}
		outs = append(outs, o)
	}
	add(s.CreateResource(`{"kind":"password","name":"x","password":"` + p5Pw + `","note":"` + p5Note + `"}`))
	add(s.UpdateResource(p5RExtra, "2026-12-20T08:00:00+00:00", `{"password":"`+p5Pw+`"}`))
	add(s.SimulateShare(p4RShared, `[{"kind":"user","id":"`+p5NewUser+`","level":"read"}]`))
	add(s.ShareResource(p4RShared, `[{"kind":"user","id":"`+p5NewUser+`","level":"read"}]`))
	add(s.SetFavorite(p4RShared, false))
	add("", s.MoveResource(p4RShared, ""))
	add("", s.DeleteResource(p5RExtra))
	add(s.MetadataKeyInfo())
	add(s.UpdateResource(p5RExtra, "2026-01-01T00:00:00+00:00", `{"password":"`+p5Pw+`"}`))
	for _, o := range outs {
		p5NoSecrets(t, "saída/erro", o)
	}
	j, _ := DrainCalls()
	p5NoSecrets(t, "registro de chamadas", j)
	if uuidRe.MatchString(j) {
		t.Fatalf("UUID no registro: %s", j)
	}
	for _, path := range []string{`"POST","path":"/resources.json"`, `"PUT","path":"/resources/{id}.json"`, `"DELETE","path":"/resources/{id}.json"`,
		`"/share/simulate/resource/{id}.json"`, `"PUT","path":"/share/resource/{id}.json"`, `"/move/resource/{id}.json"`,
		`"DELETE","path":"/favorites/{id}.json"`, `"/metadata/keys.json"`, `"/folders/{id}.json"`} {
		if !strings.Contains(j, path) && !strings.Contains(j, strings.ReplaceAll(path, `","path":"`, `","path": "`)) {
			if path == `"/folders/{id}.json"` {
				continue // só com pasta de destino
			}
			t.Fatalf("faltou %s no registro: %s", path, j)
		}
	}
	if strings.Contains(j, "contain") || strings.Contains(j, "filter") {
		t.Fatalf("query string no registro: %s", j)
	}
	// String/GoString mascarados.
	in, _ := parseResourceInput(`{"kind":"password","name":"x","password":"` + p5Pw + `","totp":{"secretKey":"` + b32(p4Seed1) + `"}}`)
	ti := totpInput{SecretKey: b32(p4Seed1)}
	for _, txt := range []string{in.String(), in.GoString(), ti.String(), ti.GoString(), totpPreviewView{Code: "123456"}.String()} {
		p5NoSecrets(t, "String()", txt)
		if strings.Contains(txt, "123456") {
			t.Fatal("código no String()")
		}
	}
	p5Pending(t, s)
}

// ---------------------------------------------------------------- revisão da Fase 5 (B1, B2, B7, B8)

const p5Stranger = "11111111-1111-4111-8111-444444444444" // fora da simulação mostrada

// B1: shareResource só grava se a simulação final for a mesma que o usuário viu.
func TestPhase5CompartilharConfereSimulacao(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	sim := "POST /share/simulate/resource/" + p4RShared + ".json"
	put := "PUT /share/resource/" + p4RShared + ".json"
	add := `{"kind":"user","id":"` + p5NewUser + `","level":"read"}`
	rm := `{"kind":"user","id":"` + p4OtherID + `","level":"none"}`
	changes := "[" + add + "," + rm + "]"
	w.simAdded = []string{p5NewUser}
	wantChanged := func(err error, what string) {
		t.Helper()
		unitWantCode(t, err, codeInput, what)
		if !strings.Contains(err.Error(), "revise de novo") {
			t.Fatalf("%s: texto inesperado %q", what, err.Error())
		}
	}

	// Sem simulação antes: não grava.
	_, err := s.ShareResource(p4RShared, changes)
	wantChanged(err, "compartilhar sem simular")
	p5Only(t, w, sim)

	// O servidor põe mais alguém na simulação final.
	if _, err := s.SimulateShare(p4RShared, changes); err != nil {
		t.Fatal("simular:", err)
	}
	w.simAdded = []string{p5NewUser, p5Stranger}
	_, err = s.ShareResource(p4RShared, changes)
	wantChanged(err, "alguém a mais ganha acesso")
	// Alguém a menos também é outra lista.
	w.simAdded = []string{}
	_, err = s.ShareResource(p4RShared, changes)
	wantChanged(err, "alguém a menos ganha acesso")
	// Quem perde acesso mudou.
	w.simAdded, w.simRemoved = []string{p5NewUser}, []string{}
	_, err = s.ShareResource(p4RShared, changes)
	wantChanged(err, "quem perde acesso mudou")
	w.simRemoved = nil
	// Mudanças diferentes das simuladas.
	_, err = s.ShareResource(p4RShared, "["+add+"]")
	wantChanged(err, "mudanças diferentes das simuladas")
	p5Only(t, w, sim, sim, sim, sim, sim)

	// Mesmas mudanças em outra ordem (e id em maiúsculas): grava.
	if _, err := s.ShareResource(p4RShared, "["+rm+","+strings.Replace(add, p5NewUser, strings.ToUpper(p5NewUser), 1)+"]"); err != nil {
		t.Fatal("compartilhar com a simulação confirmada:", err)
	}
	p5Only(t, w, sim, put)

	// Simulação que falha apaga a anterior.
	w.forced[sim] = 500
	_, err = s.SimulateShare(p4RShared, changes)
	if err == nil {
		t.Fatal("simulação com 500 deveria falhar")
	}
	delete(w.forced, sim)
	_, err = s.ShareResource(p4RShared, changes)
	wantChanged(err, "depois de uma simulação que falhou")
	p5Only(t, w, sim, sim)

	// Logout/Close esquece a simulação.
	if _, err := s.SimulateShare(p4RShared, changes); err != nil {
		t.Fatal(err)
	}
	if s.lastShareSim == nil {
		t.Fatal("a simulação deveria ficar na memória da sessão")
	}
	s.Close()
	if s.lastShareSim != nil {
		t.Fatal("Close deveria esquecer a simulação")
	}
}

// B7: a conta não pode perder o próprio acesso, nem quando ele vem de um grupo.
func TestPhase5CompartilharSemPerderOProprioAcesso(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	sim := "POST /share/simulate/resource/" + p4RShared + ".json"
	changes := `[{"kind":"group","id":"` + p4GroupID + `","level":"none"}]`
	w.simRemoved = []string{p4MeID}
	_, err := s.SimulateShare(p4RShared, changes)
	unitWantCode(t, err, codeSelf, "simular a perda do próprio acesso pelo grupo")
	if s.lastShareSim != nil {
		t.Fatal("simulação recusada não pode valer para o compartilhar")
	}
	_, err = s.ShareResource(p4RShared, changes)
	unitWantCode(t, err, codeSelf, "compartilhar tirando o próprio acesso pelo grupo")
	p5Only(t, w, sim, sim)

	// A simulação mostrada não tirava a conta; a final tira.
	w.simRemoved = []string{}
	if _, err := s.SimulateShare(p4RShared, changes); err != nil {
		t.Fatal("simular:", err)
	}
	w.simRemoved = []string{p4MeID}
	_, err = s.ShareResource(p4RShared, changes)
	unitWantCode(t, err, codeSelf, "simulação final tira a conta")
	p5Only(t, w, sim, sim)
	p5Pending(t, s)
}

// B2: o segredo decifrado na escrita tem de ser do item e da conta.
func TestPhase5SegredoDoItemEDaConta(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	sim := "POST /share/simulate/resource/" + p4RShared + ".json"
	changes := `[{"kind":"user","id":"` + p5NewUser + `","level":"read"}]`
	w.simAdded, w.simRemoved = []string{p5NewUser}, []string{}
	patches := []map[string]any{{"resource_id": p4RTotp}, {"resource_id": ""}, {"resource_id": nil},
		{"user_id": p4OtherID}, {"user_id": ""}, {"user_id": nil}}
	for _, patch := range patches {
		w.secPatch = patch
		if _, err := s.SimulateShare(p4RShared, changes); err != nil {
			t.Fatal("simular:", err)
		}
		_, err := s.ShareResource(p4RShared, changes)
		unitWantCode(t, err, codeDecrypt, "compartilhar com segredo alheio")
		p5Only(t, w, sim, sim)

		_, err = s.UpdateResource(p5RExtra, "2026-12-20T08:00:00+00:00", `{"note":"`+p5Note+`"}`)
		unitWantCode(t, err, codeDecrypt, "editar com segredo alheio")
		p5NoSecrets(t, "erro", err.Error())
		p5Only(t, w)
	}
	// Com os campos certos, volta a funcionar.
	w.secPatch = map[string]any{"resource_id": strings.ToUpper(p4RShared)}
	if _, err := s.SimulateShare(p4RShared, changes); err != nil {
		t.Fatal(err)
	}
	if _, err := s.ShareResource(p4RShared, changes); err != nil {
		t.Fatal("compartilhar com o segredo certo:", err)
	}
	p5Only(t, w, sim, sim, "PUT /share/resource/"+p4RShared+".json")
	p5Pending(t, s)
}

// B8: pânico depois do envio vira "pode ou não ter sido feita" (sem código,
// com a dica que o CoreError.kt classifica como UNREACHABLE).
func TestPhase5PanicoDepoisDoEnvio(t *testing.T) {
	w := p5NewWorld(t)
	s, _ := p5Login(t, w)
	run := func(method, path string) (err error) {
		ctx, cancel, berr := s.begin(true)
		if berr != nil {
			t.Fatal(berr)
		}
		defer cancel()
		ctx, wt := withWriteTrack(ctx)
		defer recoverWrite(&err, wt)
		if path != "" {
			_ = s.send(ctx, method, path, map[string]any{"permissions": []any{}}, nil)
		}
		panic("dados inesperados")
	}
	unitWantCode(t, run("", ""), codeInput, "pânico antes do envio")
	unitWantCode(t, run(http.MethodPost, "/share/simulate/resource/"+p4RShared+".json"), codeInput, "pânico depois só da simulação")
	for _, err := range []error{
		run(http.MethodPut, "/move/resource/"+p4RShared+".json"),
		func() error {
			w.forced["PUT /resources/"+p4RShared+".json"] = 500
			return run(http.MethodPut, "/resources/"+p4RShared+".json")
		}(),
	} {
		msg := err.Error()
		if !strings.HasPrefix(msg, "UNREACHABLE: ") || !strings.Contains(msg, "pode ou não ter sido feita") {
			t.Fatalf("pânico depois do envio deveria dizer 'pode ou não ter sido feita' (UNREACHABLE): %q", msg)
		}
		for _, hint := range []string{"x509", "certificate", "tls:", "401", "403", "unauthorized", "forbidden"} {
			if strings.Contains(strings.ToLower(msg), hint) {
				t.Fatalf("texto cairia em outra classe no app (%s): %q", hint, msg)
			}
		}
	}
	w.reset()
}

// B8: as leituras novas recuperam pânico (o gomobile derrubaria o app).
func TestPhase5LeiturasRecuperamPanico(t *testing.T) {
	s := &Session{loggedIn: true} // sem cliente: a biblioteca entraria em pânico
	_, err := s.MetadataKeyInfo()
	unitWantCode(t, err, codeInput, "MetadataKeyInfo")
	_, err = s.TotpInfo(p4RTotp)
	unitWantCode(t, err, codeInput, "TotpInfo")
	s.vault.clock = func() time.Time { panic("relógio") }
	_, err = s.TotpPreview(`{"secretKey":"` + b32(p4Seed1) + `"}`)
	unitWantCode(t, err, codeInput, "TotpPreview")
	var nilSession *Session
	unitWantCode(t, nilSession.TrustMetadataKey(""), codeInput, "TrustMetadataKey")
}
