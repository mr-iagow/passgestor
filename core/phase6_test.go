package core

// Fase 6 (contrato 12.1) contra o servidor falso (httptest) da Fase 5, com
// login de verdade e cifragem de verdade. Grupos, membros, exclusão de grupo,
// de pasta e de usuário: cada linha e cada erro da tabela. As rotas guardam o
// estado e registram cada escrita (os dry-runs ficam numa lista à parte). Usa o
// buffer do registro de chamadas: não usar t.Parallel aqui.

import (
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/google/uuid"
)

const (
	p6G1    = "a6a6a6a6-0000-4000-8000-000000000001" // Ana gerente, Bia membro
	p6GMem  = "a6a6a6a6-0000-4000-8000-000000000002" // Ana só membro, Bia gerente
	p6GOut  = "a6a6a6a6-0000-4000-8000-000000000003" // Ana fora, Bia gerente
	p6GNew  = "a6a6a6a6-0000-4000-8000-000000000009" // id que o servidor dá ao grupo novo
	p6GGone = "a6a6a6a6-0000-4000-8000-00000000000f" // 404
	p6LAna  = "b6b6b6b6-0000-4000-8000-000000000001"
	p6LBia  = "b6b6b6b6-0000-4000-8000-000000000002"
	p6Dani  = "11111111-1111-4111-8111-444444444444" // pendente (não ativou)
	p6Edu   = "11111111-1111-4111-8111-555555555555" // suspenso
	p6Fabi  = "11111111-1111-4111-8111-666666666666" // admin

	// Nome digitado fictício: nunca pode aparecer num texto de erro nem no
	// registro. Tem o formato de nome de campo, para testar o filtro.
	p6Name = "Diretoria-Nome-Digitado-9f2"
)

type p6Link struct {
	id, user string
	admin    bool
}

type p6World struct {
	*p5World
	gmu        sync.Mutex
	groups     map[string][]p6Link
	gnames     map[string]string
	gwrites    []p5Write
	drys       []p5Write
	gforced    map[string]int    // "MÉTODO /caminho" → status de erro
	gforcedB   map[string]string // corpo do erro forçado
	dryNeeded  []map[string]any
	drySecrets []map[string]any
	ignoreAdds bool
	breakRead  bool // escrita faz o GET seguinte do grupo dar 500
	badCreate  string
	slowWrite  bool
	users      []map[string]any
	children   map[string][]map[string]any // "/folders.json" ou "/resources.json" → lista
	access     []any                       // corpo do dry-run de exclusão de grupo liberado (itens do grupo)
	accessRaw  string                      // se não vazio, corpo cru no lugar de access
	queries    []string
}

func p6NewWorld(t *testing.T) *p6World {
	t.Helper()
	w := &p6World{p5World: p5NewWorld(t),
		groups: map[string][]p6Link{
			p6G1:   {{p6LAna, p4MeID, true}, {p6LBia, p4OtherID, false}},
			p6GMem: {{p6LAna, p4MeID, false}, {p6LBia, p4OtherID, true}},
			p6GOut: {{p6LBia, p4OtherID, true}},
		},
		gnames:   map[string]string{p6G1: "NOC", p6GMem: "Suporte", p6GOut: "Financeiro"},
		gforced:  map[string]int{},
		gforcedB: map[string]string{},
		children: map[string][]map[string]any{},
	}
	ana := p5User(p4MeID, "ana@example.com", "Ana", unitUserKey)
	ana["role"] = map[string]any{"name": "admin"}
	dani := p5User(p6Dani, "dani@example.com", "Dani", p5NewK)
	dani["active"], dani["gpgkey"] = false, nil
	edu := p5User(p6Edu, "edu@example.com", "Edu", p5NewK)
	edu["disabled"] = "2026-01-01T00:00:00+00:00"
	fabi := p5User(p6Fabi, "fabi@example.com", "Fabi", p5NewK)
	fabi["role"] = map[string]any{"name": "admin"}
	w.users = []map[string]any{ana, p5User(p4OtherID, "bia@example.com", "Bia", p5OtherK),
		p5User(p5NewUser, "caio@example.com", "Caio", p5NewK), dani, edu, fabi}
	return w
}

func (w *p6World) grecord(r *http.Request, dry bool) map[string]any {
	var body map[string]any
	_ = json.NewDecoder(r.Body).Decode(&body)
	w.gmu.Lock()
	if dry {
		w.drys = append(w.drys, p5Write{r.Method, r.URL.Path, body})
	} else {
		w.gwrites = append(w.gwrites, p5Write{r.Method, r.URL.Path, body})
	}
	w.gmu.Unlock()
	return body
}

// gonly confere as escritas desde a última chamada (e zera a lista e os dry-runs).
func (w *p6World) gonly(t *testing.T, want ...string) []p5Write {
	t.Helper()
	w.gmu.Lock()
	got := w.gwrites
	w.gwrites, w.drys = nil, nil
	w.gmu.Unlock()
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
	return got
}

func (w *p6World) dryList() []p5Write {
	w.gmu.Lock()
	defer w.gmu.Unlock()
	return append([]p5Write(nil), w.drys...)
}

func (w *p6World) render(id string) map[string]any {
	w.gmu.Lock()
	defer w.gmu.Unlock()
	links := []map[string]any{}
	for _, l := range w.groups[id] {
		links = append(links, map[string]any{"id": l.id, "user_id": l.user, "group_id": id, "is_admin": l.admin})
	}
	return map[string]any{"id": id, "name": w.gnames[id], "deleted": false, "groups_users": links}
}

func (w *p6World) installP6(h map[string]http.HandlerFunc) {
	wrap := func(key string, fn http.HandlerFunc) {
		h[key] = func(rw http.ResponseWriter, r *http.Request) {
			if st := w.gforced[key]; st != 0 {
				if r.Method != http.MethodGet {
					w.grecord(r, strings.Contains(r.URL.Path, "dry-run"))
				}
				rw.WriteHeader(st)
				body := json.RawMessage(`{"detalhe":"falso"}`)
				if b := w.gforcedB[key]; b != "" {
					body = json.RawMessage(b)
				}
				unitWriteAPI(rw, "error", st, body)
				return
			}
			if w.slowWrite && r.Method != http.MethodGet && !strings.Contains(r.URL.Path, "dry-run") {
				select {
				case <-r.Context().Done():
				case <-time.After(5 * time.Second):
				}
				return
			}
			fn(rw, r)
		}
	}
	wrap("GET /users.json", func(rw http.ResponseWriter, _ *http.Request) { unitWriteAPI(rw, "success", 200, w.users) })
	for _, path := range []string{"/folders.json", "/resources.json"} {
		path := path
		wrap("GET "+path, func(rw http.ResponseWriter, r *http.Request) {
			w.gmu.Lock()
			w.queries = append(w.queries, path+"?"+r.URL.RawQuery)
			list := w.children[path]
			w.gmu.Unlock()
			if list == nil {
				list = []map[string]any{}
			}
			unitWriteAPI(rw, "success", 200, list)
		})
	}
	for _, id := range []string{p6G1, p6GMem, p6GOut, p6GNew, p6GGone} {
		id := id
		wrap("GET /groups/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.gmu.Lock()
			_, ok := w.groups[id]
			w.queries = append(w.queries, "/groups/{id}.json?"+r.URL.RawQuery)
			w.gmu.Unlock()
			if !ok {
				rw.WriteHeader(404)
				unitWriteAPI(rw, "error", 404, nil)
				return
			}
			unitWriteAPI(rw, "success", 200, w.render(id))
		})
		wrap("PUT /groups/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			body := w.grecord(r, false)
			w.gmu.Lock()
			if _, ok := w.groups[id]; !ok {
				w.gmu.Unlock()
				rw.WriteHeader(404)
				unitWriteAPI(rw, "error", 404, nil)
				return
			}
			if n, ok := body["name"].(string); ok && n != "" {
				w.gnames[id] = n
			}
			ops, _ := body["groups_users"].([]any)
			links := w.groups[id]
			for _, o := range ops {
				op, _ := o.(map[string]any)
				if lid, ok := op["id"].(string); ok {
					for i := range links {
						if links[i].id == lid {
							if op["delete"] == true {
								links = append(links[:i], links[i+1:]...)
							} else if a, ok := op["is_admin"].(bool); ok {
								links[i].admin = a
							}
							break
						}
					}
				} else if u, ok := op["user_id"].(string); ok && !w.ignoreAdds {
					a, _ := op["is_admin"].(bool)
					links = append(links, p6Link{uuid.NewString(), u, a})
				}
			}
			w.groups[id] = links
			if w.breakRead {
				w.gforced["GET /groups/"+id+".json"] = 500
			}
			w.gmu.Unlock()
			unitWriteAPI(rw, "success", 200, w.render(id))
		})
		wrap("PUT /groups/"+id+"/dry-run.json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, true)
			w.gmu.Lock()
			needed, secrets := w.dryNeeded, w.drySecrets
			w.gmu.Unlock()
			if needed == nil {
				needed = []map[string]any{}
			}
			out := map[string]any{"SecretsNeeded": []any{}, "Secrets": []any{}}
			var sn, ss []any
			for _, n := range needed {
				sn = append(sn, map[string]any{"Secret": n})
			}
			for _, s := range secrets {
				ss = append(ss, map[string]any{"Secret": []any{s}})
			}
			if sn != nil {
				out["SecretsNeeded"] = sn
			}
			if ss != nil {
				out["Secrets"] = ss
			}
			unitWriteAPI(rw, "success", 200, map[string]any{"dry-run": out})
		})
		wrap("DELETE /groups/"+id+"/dry-run.json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, true)
			w.gmu.Lock()
			list, rawBody := w.access, w.accessRaw
			w.gmu.Unlock()
			if rawBody != "" {
				unitWriteAPI(rw, "success", 200, json.RawMessage(rawBody))
				return
			}
			if list == nil {
				list = []any{}
			}
			unitWriteAPI(rw, "success", 200, list)
		})
		wrap("DELETE /groups/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, false)
			w.gmu.Lock()
			delete(w.groups, id)
			w.gmu.Unlock()
			unitWriteAPI(rw, "success", 200, nil)
		})
	}
	wrap("POST /groups.json", func(rw http.ResponseWriter, r *http.Request) {
		body := w.grecord(r, false)
		w.gmu.Lock()
		w.gnames[p6GNew], _ = body["name"].(string)
		var links []p6Link
		ops, _ := body["groups_users"].([]any)
		for _, o := range ops {
			op, _ := o.(map[string]any)
			u, _ := op["user_id"].(string)
			a, _ := op["is_admin"].(bool)
			links = append(links, p6Link{uuid.NewString(), u, a})
		}
		w.groups[p6GNew] = links
		if w.breakRead {
			w.gforced["GET /groups/"+p6GNew+".json"] = 500
		}
		w.gmu.Unlock()
		switch w.badCreate {
		case "noid":
			unitWriteAPI(rw, "success", 200, map[string]any{"name": body["name"]})
		case "garbage":
			unitWriteAPI(rw, "success", 200, json.RawMessage(`"texto solto"`))
		default:
			unitWriteAPI(rw, "success", 200, w.render(p6GNew))
		}
	})
	for _, uid := range []string{p4MeID, p4OtherID, p5NewUser, p6Dani, p6Edu, p6Fabi} {
		uid := uid
		wrap("DELETE /users/"+uid+"/dry-run.json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, true)
			unitWriteAPI(rw, "success", 200, nil)
		})
		wrap("DELETE /users/"+uid+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, false)
			unitWriteAPI(rw, "success", 200, nil)
		})
	}
	for _, fid := range []string{p4FRoot, p4FGrand, p5FNoWrite} {
		fid := fid
		wrap("DELETE /folders/"+fid+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.grecord(r, false)
			w.gmu.Lock()
			w.queries = append(w.queries, "DELETE /folders/{id}.json?"+r.URL.RawQuery)
			w.gmu.Unlock()
			unitWriteAPI(rw, "success", 200, nil)
		})
	}
}

func p6Login(t *testing.T, w *p6World) (*Session, *unitFakeServer) {
	t.Helper()
	var base string
	h := w.handlersLazy(&base)
	w.install(h, &base)
	w.installP6(h)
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
	return s, f
}

// p6Code confere o código e que o texto não traz o nome digitado nem segredo.
func p6Code(t *testing.T, err error, code, what string, typed ...string) {
	t.Helper()
	unitWantCode(t, err, code, what)
	p6Clean(t, what, err.Error(), typed...)
}

func p6Clean(t *testing.T, what, text string, typed ...string) {
	t.Helper()
	for _, n := range append(typed, p6Name) {
		if n = strings.TrimSpace(n); n != "" && strings.Contains(text, n) {
			t.Fatalf("%s: o texto traz o nome digitado: %q", what, text)
		}
	}
	p5NoSecrets(t, what, text)
}

func p6Group(t *testing.T, what string) func(string, error) groupView {
	return func(out string, err error) groupView {
		t.Helper()
		if err != nil {
			t.Fatalf("%s: %v", what, err)
		}
		p5NoSecrets(t, what, out)
		var v groupView
		if err := json.Unmarshal([]byte(out), &v); err != nil {
			t.Fatalf("%s: JSON inválido: %v", what, err)
		}
		m := p5JSON(t, out)
		for _, k := range []string{"id", "name", "members"} {
			if _, ok := m[k]; !ok {
				t.Fatalf("%s: Group sem %q: %s", what, k, out)
			}
		}
		return v
	}
}

func p6Mem(v groupView) map[string]bool {
	out := map[string]bool{}
	for _, m := range v.Members {
		out[m.UserID] = m.Manager
	}
	return out
}

func p6Want(t *testing.T, what string, got, want map[string]bool) {
	t.Helper()
	if len(got) != len(want) {
		t.Fatalf("%s: membros %v, esperava %v", what, got, want)
	}
	for k, v := range want {
		if g, ok := got[k]; !ok || g != v {
			t.Fatalf("%s: membros %v, esperava %v", what, got, want)
		}
	}
}

func p6Ch(t *testing.T, kv ...any) string {
	t.Helper()
	list := []map[string]any{}
	for i := 0; i+1 < len(kv); i += 2 {
		list = append(list, map[string]any{"userId": kv[i], "manager": kv[i+1]})
	}
	b, _ := json.Marshal(list)
	return string(b)
}

var p6NoCode = regexp.MustCompile(`^[A-Z_]+: `)

// ---------------------------------------------------------------- sem login, somente leitura, pânico

func TestPhase6SemLoginESomenteLeitura(t *testing.T) {
	s := &Session{readOnly: false}
	_, err := s.CreateGroup(p6Name)
	p6Code(t, err, codeNoSession, "CreateGroup sem login")
	_, err = s.RenameGroup(p6G1, p6Name)
	p6Code(t, err, codeNoSession, "RenameGroup sem login")
	_, err = s.SimulateGroupDelete(p6G1)
	p6Code(t, err, codeNoSession, "SimulateGroupDelete sem login")
	p6Code(t, s.DeleteGroup(p6G1), codeNoSession, "DeleteGroup sem login")
	_, err = s.UpdateGroupMembers(p6G1, `[]`)
	p6Code(t, err, codeNoSession, "UpdateGroupMembers sem login")
	p6Code(t, s.DeleteFolder(p4FRoot), codeNoSession, "DeleteFolder sem login")
	_, err = s.CheckDelete(p4OtherID)
	p6Code(t, err, codeNoSession, "CheckDelete sem login")
	p6Code(t, s.DeleteUser(p4OtherID, "bia@example.com"), codeNoSession, "DeleteUser sem login")

	// Somente leitura vem antes da validação local.
	s = &Session{loggedIn: true, readOnly: true}
	_, err = s.CreateGroup("")
	p6Code(t, err, codeReadOnly, "CreateGroup")
	_, err = s.RenameGroup("x", "")
	p6Code(t, err, codeReadOnly, "RenameGroup")
	p6Code(t, s.DeleteGroup("x"), codeReadOnly, "DeleteGroup")
	_, err = s.UpdateGroupMembers("x", "lixo")
	p6Code(t, err, codeReadOnly, "UpdateGroupMembers")
	p6Code(t, s.DeleteFolder("x"), codeReadOnly, "DeleteFolder")
	p6Code(t, s.DeleteUser("x", ""), codeReadOnly, "DeleteUser")
}

func TestPhase6RecuperaPanico(t *testing.T) {
	s := &Session{loggedIn: true} // sem cliente: a biblioteca entraria em pânico
	// CreateGroup: a primeira chamada de rede já é a escrita (marcador ligado
	// antes de chamar a biblioteca) → "pode ou não ter sido feita".
	_, err := s.CreateGroup(p6Name)
	p6Code(t, err, "UNREACHABLE", "CreateGroup")
	_, err = s.RenameGroup(p6G1, p6Name)
	p6Code(t, err, codeInput, "RenameGroup")
	_, err = s.SimulateGroupDelete(p6G1)
	p6Code(t, err, codeInput, "SimulateGroupDelete")
	p6Code(t, s.DeleteGroup(p6G1), codeInput, "DeleteGroup")
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p4OtherID, true))
	p6Code(t, err, codeInput, "UpdateGroupMembers")
	p6Code(t, s.DeleteFolder(p4FRoot), codeInput, "DeleteFolder")
	_, err = s.CheckDelete(p4OtherID)
	p6Code(t, err, codeInput, "CheckDelete")
	p6Code(t, s.DeleteUser(p4OtherID, "bia@example.com"), codeInput, "DeleteUser")
}

// ---------------------------------------------------------------- criar e renomear

func TestPhase6CriarGrupo(t *testing.T) {
	w := p6NewWorld(t)
	s, f := p6Login(t, w)
	v := p6Group(t, "criar")(s.CreateGroup("  " + p6Name + " \t"))
	if v.ID != p6GNew || v.Name != p6Name {
		t.Fatalf("Group criado: %+v", v)
	}
	p6Want(t, "criar", p6Mem(v), map[string]bool{p4MeID: true})
	body := w.gonly(t, "POST /groups.json")[0].body
	gu, _ := body["groups_users"].([]any)
	if len(body) != 2 || body["name"] != p6Name || len(gu) != 1 {
		t.Fatalf("corpo do POST: %v", body)
	}
	if op := gu[0].(map[string]any); op["user_id"] != p4MeID || op["is_admin"] != true || len(op) != 2 {
		t.Fatalf("a conta deveria entrar como única gerente: %v", op)
	}

	before := len(f.seen())
	r255, r256 := strings.Repeat("ç", 255), strings.Repeat("ç", 256)
	for name, typed := range map[string]string{
		"vazio": "", "só espaços": " \t ", "tab no meio": p6Name + "\tx", "NUL": p6Name + "\x00",
		"quebra de linha": p6Name + "\nx", "C1": p6Name + "\u0085x", "DEL": p6Name + "\x7f",
		"UTF-8 inválido": p6Name + "\xff", "256 caracteres": r256,
	} {
		_, err := s.CreateGroup(typed)
		p6Code(t, err, codeInput, "criar: "+name, typed)
		_, err = s.RenameGroup(p6G1, typed)
		p6Code(t, err, codeInput, "renomear: "+name, typed)
	}
	if len(f.seen()) != before {
		t.Fatal("validação local não deveria ir ao servidor")
	}
	v = p6Group(t, "255 caracteres")(s.CreateGroup(r255))
	if v.Name != r255 {
		t.Fatal("nome de 255 caracteres alterado")
	}
	w.gonly(t, "POST /groups.json")

	// Releitura falhou depois do POST: devolve o que foi gravado.
	w.breakRead = true
	v = p6Group(t, "releitura falha")(s.CreateGroup("Outro"))
	if v.ID != p6GNew || v.Name != "Outro" {
		t.Fatalf("fallback: %+v", v)
	}
	p6Want(t, "fallback", p6Mem(v), map[string]bool{p4MeID: true})
	w.gonly(t, "POST /groups.json")
	p5Pending(t, s)
}

func TestPhase6CriarGrupoRespostaIlegivel(t *testing.T) {
	for _, mode := range []string{"noid", "garbage"} {
		w := p6NewWorld(t)
		s, _ := p6Login(t, w)
		w.badCreate = mode
		_, err := s.CreateGroup(p6Name)
		p6Code(t, err, "UNREACHABLE", "criar com resposta "+mode)
		w.gonly(t, "POST /groups.json")
	}
}

func TestPhase6RenomearGrupo(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	v := p6Group(t, "renomear")(s.RenameGroup(p6G1, " "+p6Name+" "))
	if v.ID != p6G1 || v.Name != p6Name {
		t.Fatalf("renomeado: %+v", v)
	}
	p6Want(t, "renomear não muda membros", p6Mem(v), map[string]bool{p4MeID: true, p4OtherID: false})
	body := w.gonly(t, "PUT /groups/"+p6G1+".json")[0].body
	if len(body) != 1 || body["name"] != p6Name {
		t.Fatalf("corpo do PUT: esperava só name, veio %v", body)
	}
	for _, q := range w.queries {
		if strings.HasPrefix(q, "/groups/{id}.json?") && !strings.Contains(q, "contain%5Bgroups_users%5D=") {
			t.Fatalf("GET do grupo sem contain[groups_users]: %q", q)
		}
	}
	// Mesmo nome → sem escrita; só maiúsculas gravam.
	p6Group(t, "mesmo nome")(s.RenameGroup(p6G1, p6Name))
	w.gonly(t)
	p6Group(t, "só maiúsculas")(s.RenameGroup(p6G1, strings.ToUpper(p6Name)))
	w.gonly(t, "PUT /groups/"+p6G1+".json")
	// Admin que não é membro renomeia (o servidor permite ao admin).
	p6Group(t, "não-membro")(s.RenameGroup(p6GOut, "Fin 2"))
	w.gonly(t, "PUT /groups/"+p6GOut+".json")

	_, err := s.RenameGroup("nao-e-uuid", "x")
	p6Code(t, err, codeInput, "id inválido")
	_, err = s.RenameGroup(p6GGone, p6Name)
	p6Code(t, err, codeGone, "grupo inexistente")
	w.gonly(t)

	w.breakRead = true
	v = p6Group(t, "releitura falha")(s.RenameGroup(p6G1, "Novo nome"))
	if v.Name != "Novo nome" {
		t.Fatalf("fallback da releitura: %+v", v)
	}
	w.gonly(t, "PUT /groups/"+p6G1+".json")
}

func TestPhase6GrupoErrosDoServidor(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	post, put := "POST /groups.json", "PUT /groups/"+p6G1+".json"
	create := func() error { _, err := s.CreateGroup(p6Name); return err }
	rename := func() error { _, err := s.RenameGroup(p6G1, p6Name); return err }
	for _, c := range []struct {
		route string
		call  func() error
	}{{post, create}, {put, rename}} {
		for _, e := range []struct {
			status int
			body   string
			code   string
			text   string
		}{
			{400, `{"name":{"group_unique":"O nome ` + p6Name + ` já existe"}}`, codeInput, "já existe um grupo com esse nome"},
			{400, `{"name":{"maxLength":"` + p6Name + `"},"` + p6Name + `":{"_empty":"x"}}`, codeInput, "(name, maxLength)"},
			{400, `{"groups_users":{"at_least_one_group_manager":"x"}}`, codeNoManager, ""},
			{422, `{"name":{"_required":"x"}}`, codeInput, ""},
			{403, ``, codePermission, ""},
			{401, ``, codeNoSession, ""},
		} {
			w.gforced[c.route], w.gforcedB[c.route] = e.status, e.body
			err := c.call()
			p6Code(t, err, e.code, c.route+" "+http.StatusText(e.status))
			if e.text != "" && !strings.Contains(err.Error(), e.text) {
				t.Fatalf("%s: texto %q, esperava conter %q", c.route, err.Error(), e.text)
			}
			w.gonly(t, c.route)
		}
		w.gforced[c.route], w.gforcedB[c.route] = 500, `{"name":"`+p6Name+`"}`
		err := c.call()
		if err == nil || p6NoCode.MatchString(err.Error()) {
			t.Fatalf("500 deveria voltar sem código: %v", err)
		}
		p6Clean(t, "500", err.Error())
		w.gonly(t, c.route)
		delete(w.gforced, c.route)
		delete(w.gforcedB, c.route)
	}
	w.gforced[put] = 404
	p6Code(t, rename(), codeGone, "PUT 404")
	w.gonly(t, put)
	delete(w.gforced, put)
	w.gforced["GET /groups/"+p6G1+".json"] = 403
	p6Code(t, rename(), codePermission, "GET 403")
	w.gforced["GET /groups/"+p6G1+".json"] = 401
	p6Code(t, rename(), codeNoSession, "GET 401")
	w.gonly(t)
}

// ---------------------------------------------------------------- excluir grupo

func TestPhase6ExcluirGrupo(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	dry := "DELETE /groups/" + p6G1 + "/dry-run.json"

	j, err := s.SimulateGroupDelete(p6G1)
	if err != nil || j != `{"deletable":true,"reason":"","resourceCount":0,"folderCount":0}` {
		t.Fatalf("simular liberado: %s %v", j, err)
	}
	for _, q := range w.queries {
		if strings.HasPrefix(q, "/folders.json?") && !strings.Contains(q, "contain%5Bpermissions%5D=") {
			t.Fatalf("pastas do grupo sem contain[permissions]: %q", q)
		}
	}
	w.gonly(t)
	s.SetReadOnly(true)
	if _, err := s.SimulateGroupDelete(p6G1); err != nil {
		t.Fatal("simular é leitura e deveria funcionar com somente leitura:", err)
	}
	s.SetReadOnly(false)

	// 400 do servidor: o grupo é o único dono de algo compartilhado.
	blocked := map[string]string{
		`{"errors":{"resources":{"sole_owner":[{"id":"x","name":"segredo-nome"},{"id":"y"}]},"folders":{"sole_owner":[{"id":"z"}]}}}`: `{"deletable":false,"reason":"sole_owner","resourceCount":2,"folderCount":1}`,
		`{"errors":{"resources":{"sole_owner":[{"id":"x"}]}}}`:                                                                        `{"deletable":false,"reason":"sole_owner","resourceCount":1,"folderCount":0}`,
		`{"errors":{"folders":{"sole_owner":{"a":{},"b":{}}}}}`:                                                                       `{"deletable":false,"reason":"sole_owner","resourceCount":0,"folderCount":2}`,
	}
	for body, want := range blocked {
		w.gforced[dry], w.gforcedB[dry] = 400, body
		j, err := s.SimulateGroupDelete(p6G1)
		if err != nil || j != want {
			t.Fatalf("simular bloqueado: %s %v (esperava %s)", j, err, want)
		}
		if strings.Contains(j, "segredo-nome") {
			t.Fatal("a simulação não deve trazer nomes de itens")
		}
		err = s.DeleteGroup(p6G1)
		p6Code(t, err, codeDeleteBlocked, "excluir bloqueado (sole_owner)")
		if !strings.Contains(err.Error(), "único dono") {
			t.Fatalf("texto sole_owner: %q", err.Error())
		}
		w.gonly(t) // só o dry-run: nada enviado
	}
	delete(w.gforced, dry)

	// 200 com itens do grupo e/ou pastas com permissão do grupo → has_access.
	w.access = []any{map[string]any{"id": p4RShared, "name": "nome-de-item-secreto"}, map[string]any{"id": p4RV4}}
	w.children["/folders.json"] = []map[string]any{
		{"id": p4FRoot, "permissions": []any{map[string]any{"aro": "User", "aro_foreign_key": p4MeID}, map[string]any{"aro": "Group", "aro_foreign_key": strings.ToUpper(p6G1)}}},
		{"id": p4FGrand, "permissions": []any{map[string]any{"aro": "Group", "aro_foreign_key": p6GMem}}},
		{"id": p4FChild, "permissions": []any{map[string]any{"aro": "User", "aro_foreign_key": p6G1}}},
	}
	for _, c := range []struct {
		access []any
		want   string
	}{
		{w.access, `{"deletable":false,"reason":"has_access","resourceCount":2,"folderCount":1}`},
		{[]any{}, `{"deletable":false,"reason":"has_access","resourceCount":0,"folderCount":1}`},
	} {
		w.access = c.access
		j, err := s.SimulateGroupDelete(p6G1)
		if err != nil || j != c.want {
			t.Fatalf("simular com acesso: %s %v (esperava %s)", j, err, c.want)
		}
		if strings.Contains(j, "nome-de-item") {
			t.Fatal("a simulação não deve trazer nomes de itens")
		}
		err = s.DeleteGroup(p6G1)
		p6Code(t, err, codeDeleteBlocked, "excluir com acesso (has_access)")
		if !strings.Contains(err.Error(), "ainda tem acesso") {
			t.Fatalf("texto has_access: %q", err.Error())
		}
		w.gonly(t)
	}
	w.access = []any{map[string]any{"id": p4RShared}}
	w.children["/folders.json"] = nil
	j, _ = s.SimulateGroupDelete(p6G1)
	if j != `{"deletable":false,"reason":"has_access","resourceCount":1,"folderCount":0}` {
		t.Fatal("só itens:", j)
	}
	// Sem itens e sem pastas do grupo → exclui.
	w.access = nil
	must(t, s.DeleteGroup(p6G1), "excluir grupo sem acesso a nada")
	w.gonly(t, "DELETE /groups/"+p6G1+".json")
	w.gforced["GET /folders.json"] = 401
	_, err = s.SimulateGroupDelete(p6GMem)
	p6Code(t, err, codeNoSession, "pastas do grupo 401")
	p6Code(t, s.DeleteGroup(p6GMem), codeNoSession, "excluir: pastas do grupo 401")
	delete(w.gforced, "GET /folders.json")
	w.gonly(t)

	// Erros do dry-run e da exclusão.
	for st, code := range map[int]string{404: codeGone, 403: codePermission, 401: codeNoSession} {
		w.gforced["DELETE /groups/"+p6GMem+"/dry-run.json"] = st
		_, err := s.SimulateGroupDelete(p6GMem)
		p6Code(t, err, code, "dry-run "+http.StatusText(st))
		p6Code(t, s.DeleteGroup(p6GMem), code, "excluir: dry-run "+http.StatusText(st))
		w.gonly(t)
	}
	w.gforced["DELETE /groups/"+p6GMem+"/dry-run.json"], w.gforcedB["DELETE /groups/"+p6GMem+"/dry-run.json"] = 400, `{"id":{"uuid":"x"}}`
	_, err = s.SimulateGroupDelete(p6GMem)
	p6Code(t, err, codeInput, "dry-run 400 sem bloqueio")
	delete(w.gforced, "DELETE /groups/"+p6GMem+"/dry-run.json")
	// Corrida: dry-run liberou, o DELETE encontrou bloqueio.
	w.gforced["DELETE /groups/"+p6GMem+".json"], w.gforcedB["DELETE /groups/"+p6GMem+".json"] = 400, `{"errors":{"resources":{"sole_owner":[{}]}}}`
	p6Code(t, s.DeleteGroup(p6GMem), codeDeleteBlocked, "corrida no DELETE")
	w.gonly(t, "DELETE /groups/"+p6GMem+".json")
	w.gforced["DELETE /groups/"+p6GMem+".json"] = 404
	p6Code(t, s.DeleteGroup(p6GMem), codeGone, "DELETE 404")
	w.gonly(t, "DELETE /groups/"+p6GMem+".json")
	_, err = s.SimulateGroupDelete("x")
	p6Code(t, err, codeInput, "simular id inválido")
	p6Code(t, s.DeleteGroup("x"), codeInput, "excluir id inválido")
}

// O corpo do dry-run liberado ilegível bloqueia (errFormat), nunca libera.
func TestPhase6ExcluirGrupoCorpoIlegivel(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	w.accessRaw = `{"x":1}` // 200 com objeto em vez da lista de itens
	_, err := s.SimulateGroupDelete(p6G1)
	if err == nil {
		t.Fatal("corpo ilegível deveria falhar")
	}
	if err := s.DeleteGroup(p6G1); err == nil {
		t.Fatal("excluir com corpo ilegível deveria falhar")
	}
	w.gonly(t)
}

// ---------------------------------------------------------------- membros

func TestPhase6MembrosEntradaInvalida(t *testing.T) {
	w := p6NewWorld(t)
	s, f := p6Login(t, w)
	before := len(f.seen())
	for name, raw := range map[string]string{
		"JSON inválido":  `{`,
		"lista vazia":    `[]`,
		"objeto":         `{"userId":"` + p4OtherID + `","manager":true}`,
		"id inválido":    `[{"userId":"bia","manager":true}]`,
		"duplicado":      `[{"userId":"` + p4OtherID + `","manager":true},{"userId":"` + strings.ToUpper(p4OtherID) + `","manager":null}]`,
		"sem manager":    `[{"userId":"` + p4OtherID + `"}]`,
		"manager string": `[{"userId":"` + p4OtherID + `","manager":"true"}]`,
		"manager número": `[{"userId":"` + p4OtherID + `","manager":1}]`,
	} {
		_, err := s.UpdateGroupMembers(p6G1, raw)
		p6Code(t, err, codeInput, name)
	}
	_, err := s.UpdateGroupMembers("nao-e-uuid", p6Ch(t, p4OtherID, true))
	p6Code(t, err, codeInput, "id de grupo inválido")
	if len(f.seen()) != before {
		t.Fatal("entrada inválida não deveria ir ao servidor")
	}
	_, err = s.UpdateGroupMembers(p6GGone, p6Ch(t, p4OtherID, true))
	p6Code(t, err, codeGone, "grupo inexistente")
	w.gonly(t)
}

func TestPhase6MembrosPapelERemocao(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	v := p6Group(t, "promover")(s.UpdateGroupMembers(p6G1, p6Ch(t, p4OtherID, true)))
	p6Want(t, "promover", p6Mem(v), map[string]bool{p4MeID: true, p4OtherID: true})
	body := w.gonly(t, "PUT /groups/"+p6G1+".json")[0].body
	if len(body) != 1 {
		t.Fatalf("PUT de membros deveria levar só groups_users: %v", body)
	}
	if ops := body["groups_users"].([]any); len(ops) != 1 || ops[0].(map[string]any)["id"] != p6LBia || ops[0].(map[string]any)["is_admin"] != true {
		t.Fatalf("operação de papel: %v", ops)
	}
	if len(w.dryList()) != 0 {
		t.Fatal("sem adição não precisa de dry-run")
	}
	// trocar gerente numa chamada só
	v = p6Group(t, "trocar gerente")(s.UpdateGroupMembers(p6G1, p6Ch(t, p4MeID, false, p4OtherID, true)))
	p6Want(t, "trocar gerente", p6Mem(v), map[string]bool{p4MeID: false, p4OtherID: true})
	w.gonly(t, "PUT /groups/"+p6G1+".json")
	// remover
	v = p6Group(t, "remover")(s.UpdateGroupMembers(p6G1, p6Ch(t, p4MeID, nil)))
	p6Want(t, "remover", p6Mem(v), map[string]bool{p4OtherID: true})
	ops := w.gonly(t, "PUT /groups/"+p6G1+".json")[0].body["groups_users"].([]any)
	if op := ops[0].(map[string]any); op["id"] != p6LAna || op["delete"] != true || len(op) != 2 {
		t.Fatalf("operação de remoção: %v", op)
	}
	// Admin que não é membro troca papel e remove (o servidor permite).
	v = p6Group(t, "não-membro")(s.UpdateGroupMembers(p6GMem, p6Ch(t, p4MeID, true)))
	w.gonly(t, "PUT /groups/"+p6GMem+".json")
	// nada muda: papel igual e sair de quem não é membro
	p6Group(t, "nada muda")(s.UpdateGroupMembers(p6G1, p6Ch(t, p4OtherID, true, p6Fabi, nil)))
	w.gonly(t)
	// releitura falha depois do PUT: devolve o resultado calculado
	w.breakRead = true
	v = p6Group(t, "releitura falha")(s.UpdateGroupMembers(p6GOut, p6Ch(t, p4MeID, nil, p4OtherID, true, p6Fabi, nil)))
	w.gonly(t) // nada muda: sem PUT, sem releitura quebrada
	v = p6Group(t, "releitura falha")(s.UpdateGroupMembers(p6GMem, p6Ch(t, p4MeID, false)))
	p6Want(t, "fallback", p6Mem(v), map[string]bool{p4MeID: false, p4OtherID: true})
	w.gonly(t, "PUT /groups/"+p6GMem+".json")
}

func TestPhase6MembrosSemGerente(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	for name, ch := range map[string]string{
		"rebaixar o único gerente":             p6Ch(t, p4MeID, false),
		"remover o único gerente":              p6Ch(t, p4MeID, nil),
		"remover todos":                        p6Ch(t, p4MeID, nil, p4OtherID, nil),
		"remover gerente e adicionar membro":   p6Ch(t, p4MeID, nil, p5NewUser, false),
		"rebaixar gerente de grupo não-membro": "",
	} {
		if ch == "" {
			_, err := s.UpdateGroupMembers(p6GOut, p6Ch(t, p4OtherID, false))
			p6Code(t, err, codeNoManager, name)
			continue
		}
		_, err := s.UpdateGroupMembers(p6G1, ch)
		p6Code(t, err, codeNoManager, name)
	}
	w.gonly(t)
	if len(w.dryList()) != 0 {
		t.Fatal("NO_MANAGER antes do dry-run")
	}
	// O servidor também recusa (corrida): 400 at_least_one_group_manager → NO_MANAGER.
	w.gforced["PUT /groups/"+p6G1+".json"], w.gforcedB["PUT /groups/"+p6G1+".json"] = 400,
		`{"groups_users":{"0":{"is_admin":{"at_least_one_group_manager":"Cannot delete the last group manager."}}}}`
	_, err := s.UpdateGroupMembers(p6G1, p6Ch(t, p4OtherID, true, p4MeID, false))
	p6Code(t, err, codeNoManager, "servidor sem gerente")
	w.gonly(t, "PUT /groups/"+p6G1+".json")
}

func TestPhase6MembrosAdicionar(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	w.dryNeeded = []map[string]any{{"resource_id": p4RShared, "user_id": p5NewUser}}
	w.drySecrets = []map[string]any{{"resource_id": p4RShared, "data": w.secrets[p4RShared]}}
	v := p6Group(t, "adicionar")(s.UpdateGroupMembers(p6G1, p6Ch(t, " "+strings.ToUpper(p5NewUser)+" ", false)))
	p6Want(t, "adicionar", p6Mem(v), map[string]bool{p4MeID: true, p4OtherID: false, p5NewUser: false})
	drys := w.dryList()
	if len(drys) != 1 || drys[0].path != "/groups/"+p6G1+"/dry-run.json" || drys[0].method != "PUT" {
		t.Fatalf("dry-run: %v", drys)
	}
	put := w.gonly(t, "PUT /groups/"+p6G1+".json")[0].body
	ops := put["groups_users"].([]any)
	if op := ops[0].(map[string]any); len(ops) != 1 || op["user_id"] != p5NewUser || op["is_admin"] != false {
		t.Fatalf("operação de adição: %v", ops)
	}
	if dops := drys[0].body["groups_users"].([]any); len(dops) != 1 {
		t.Fatalf("o dry-run deveria levar as mesmas mudanças: %v", dops)
	}
	secs, _ := put["secrets"].([]any)
	if len(secs) != 1 {
		t.Fatalf("segredos: %v", secs)
	}
	sec := secs[0].(map[string]any)
	if sec["resource_id"] != p4RShared || sec["user_id"] != p5NewUser {
		t.Fatalf("segredo para quem: %v", sec)
	}
	got := p5Open(t, p5NewK.private, "", sec["data"].(string))
	orig := p5Open(t, unitUserKey.private, unitPassphrase, w.secrets[p4RShared])
	if got != orig || !strings.Contains(got, p4Pw1) {
		t.Fatal("o novo membro não recebe a mesma senha")
	}
	p5Pending(t, s)

	// Sem segredos a cifrar: PUT sem "secrets".
	w.dryNeeded, w.drySecrets = nil, nil
	p6Group(t, "adicionar gerente sem senhas")(s.UpdateGroupMembers(p6G1, p6Ch(t, p6Fabi, true)))
	if _, ok := w.gonly(t, "PUT /groups/"+p6G1+".json")[0].body["secrets"]; ok {
		t.Fatal("sem segredos pedidos, o PUT não leva secrets")
	}
}

func TestPhase6MembrosAdicionarRecusas(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	// Usuário que não pode entrar: pendente, suspenso, inexistente.
	for name, u := range map[string]string{"pendente": p6Dani, "suspenso": p6Edu, "inexistente": uuid.NewString()} {
		_, err := s.UpdateGroupMembers(p6G1, p6Ch(t, u, false))
		p6Code(t, err, codeInput, name)
	}
	w.gonly(t)
	// A conta não é gerente (membro comum ou fora do grupo): recusa antes do dry-run.
	for _, g := range []string{p6GMem, p6GOut} {
		_, err := s.UpdateGroupMembers(g, p6Ch(t, p5NewUser, false))
		p6Code(t, err, codePermission, "não gerente adiciona")
		if !strings.Contains(err.Error(), textAddNeedsManager) {
			t.Fatalf("texto: %q", err.Error())
		}
	}
	if len(w.dryList()) != 0 {
		t.Fatal("não gerente: nem o dry-run deveria ir")
	}
	w.gonly(t)
	// O dry-run pede senha que a conta não tem.
	w.dryNeeded = []map[string]any{{"resource_id": p4RShared, "user_id": p5NewUser}}
	_, err := s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codePermission, "sem a cópia da senha")
	// O dry-run pede senha para quem não está entrando.
	w.dryNeeded = []map[string]any{{"resource_id": p4RShared, "user_id": p4OtherID}}
	w.drySecrets = []map[string]any{{"resource_id": p4RShared, "data": w.secrets[p4RShared]}}
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codeInput, "pedido para outra pessoa")
	// Cópia da conta que não decifra.
	w.dryNeeded = []map[string]any{{"resource_id": p4RShared, "user_id": p5NewUser}}
	w.drySecrets = []map[string]any{{"resource_id": p4RShared, "data": "-----BEGIN PGP MESSAGE-----\nlixo\n-----END PGP MESSAGE-----"}}
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codeDecrypt, "cópia que não decifra")
	// Cópia de outro usuário (user_id diferente) é ignorada.
	w.drySecrets = []map[string]any{{"resource_id": p4RShared, "user_id": p4OtherID, "data": w.secrets[p4RShared]}}
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codePermission, "cópia de outro usuário")
	w.gonly(t)
	// Erros do dry-run.
	dry := "PUT /groups/" + p6G1 + "/dry-run.json"
	for st, code := range map[int]string{403: codePermission, 404: codeGone, 401: codeNoSession} {
		w.gforced[dry] = st
		_, err := s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
		p6Code(t, err, code, "dry-run "+http.StatusText(st))
	}
	w.gforced[dry], w.gforcedB[dry] = 400, `{"groups_users":{"0":{"user_id":{"user_exists":"Cannot find the user."}}}}`
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codeInput, "dry-run usuário inexistente")
	delete(w.gforced, dry)
	w.gonly(t)
	// PUT 403 ao adicionar → texto do gerente.
	w.dryNeeded, w.drySecrets = nil, nil
	w.gforced["PUT /groups/"+p6G1+".json"] = 403
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codePermission, "PUT 403 ao adicionar")
	if !strings.Contains(err.Error(), textAddNeedsManager) {
		t.Fatalf("texto: %q", err.Error())
	}
	w.gforced["PUT /groups/"+p6G1+".json"], w.gforcedB["PUT /groups/"+p6G1+".json"] = 400, `{"groups_users":{"0":{"secrets":{"all_missing":"x"}}}}`
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codeInput, "PUT segredos faltando")
	delete(w.gforced, "PUT /groups/"+p6G1+".json")
	w.gonly(t, "PUT /groups/"+p6G1+".json", "PUT /groups/"+p6G1+".json")
	// O servidor ignorou a adição (como faz com quem não é gerente).
	w.ignoreAdds = true
	_, err = s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false))
	p6Code(t, err, codePermission, "adição ignorada pelo servidor")
	w.gonly(t, "PUT /groups/"+p6G1+".json")
}

// ---------------------------------------------------------------- excluir pasta

func TestPhase6ExcluirPasta(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	must(t, s.DeleteFolder(p4FRoot), "excluir pasta vazia (dono)")
	w.gonly(t, "DELETE /folders/"+p4FRoot+".json")
	must(t, s.DeleteFolder(p4FGrand), "excluir pasta vazia (pode editar)")
	w.gonly(t, "DELETE /folders/"+p4FGrand+".json")
	var sawFolders, sawResources, sawDelete bool
	for _, q := range w.queries {
		switch {
		case strings.HasPrefix(q, "/folders.json?"):
			sawFolders = strings.Contains(q, "filter%5Bhas-parent%5D%5B%5D=")
		case strings.HasPrefix(q, "/resources.json?"):
			sawResources = strings.Contains(q, "filter%5Bhas-parent%5D%5B%5D=")
		case strings.HasPrefix(q, "DELETE /folders/{id}.json?"):
			sawDelete = true
			if strings.Contains(q, "cascade") {
				t.Fatalf("DELETE não pode levar cascade: %q", q)
			}
		}
	}
	if !sawFolders || !sawResources || !sawDelete {
		t.Fatalf("consultas de conteúdo sem filter[has-parent]: %v", w.queries)
	}

	p6Code(t, s.DeleteFolder(p5FNoWrite), codePermission, "só leitura")
	p6Code(t, s.DeleteFolder(p4FChild), codeGone, "pasta sem acesso")
	p6Code(t, s.DeleteFolder("x"), codeInput, "id inválido")
	w.children["/folders.json"] = []map[string]any{{"id": p4FGrand, "folder_parent_id": p4FRoot}}
	p6Code(t, s.DeleteFolder(p4FRoot), codeNotEmpty, "com subpasta")
	w.children["/folders.json"] = nil
	w.children["/resources.json"] = []map[string]any{{"id": p4RShared, "folder_parent_id": strings.ToUpper(p4FRoot)}}
	p6Code(t, s.DeleteFolder(p4FRoot), codeNotEmpty, "com item")
	w.gonly(t)
	// Servidor ignorou o filtro: itens de outras pastas não contam.
	w.children["/resources.json"] = []map[string]any{{"id": p4RShared, "folder_parent_id": p4FGrand}, {"id": p4RV4, "folder_parent_id": nil}}
	w.children["/folders.json"] = []map[string]any{{"id": p4FRoot, "folder_parent_id": nil}}
	must(t, s.DeleteFolder(p4FRoot), "filtro ignorado")
	w.gonly(t, "DELETE /folders/"+p4FRoot+".json")
	// Erros do DELETE.
	del := "DELETE /folders/" + p4FRoot + ".json"
	for st, code := range map[int]string{403: codePermission, 404: codeGone, 401: codeNoSession} {
		w.gforced[del] = st
		p6Code(t, s.DeleteFolder(p4FRoot), code, "DELETE "+http.StatusText(st))
		w.gonly(t, del)
	}
	w.gforced[del] = 500
	if err := s.DeleteFolder(p4FRoot); err == nil || p6NoCode.MatchString(err.Error()) {
		t.Fatalf("500 sem código: %v", err)
	}
	w.gonly(t, del)
	delete(w.gforced, del)
	w.gforced["GET /resources.json"] = 401
	p6Code(t, s.DeleteFolder(p4FRoot), codeNoSession, "lista de itens 401")
	w.gonly(t)
}

// ---------------------------------------------------------------- excluir usuário

func TestPhase6CheckDelete(t *testing.T) {
	w := p6NewWorld(t)
	s, f := p6Login(t, w)
	before := len(f.seen())
	_, err := s.CheckDelete(strings.ToUpper(p4MeID))
	p6Code(t, err, codeSelf, "própria conta")
	_, err = s.CheckDelete("nao-e-uuid")
	p6Code(t, err, codeInput, "id inválido")
	if len(f.seen()) != before {
		t.Fatal("recusa local não deveria ir ao servidor")
	}
	s.SetReadOnly(true) // leitura: funciona com somente leitura
	j, err := s.CheckDelete(p4OtherID)
	if err != nil || j != `{"deletable":true,"reasons":[],"groups":[],"resourceCount":0,"folderCount":0}` {
		t.Fatalf("liberado: %s %v", j, err)
	}
	dry := "DELETE /users/" + p4OtherID + "/dry-run.json"
	w.gforced[dry], w.gforcedB[dry] = 400, `{"errors":{"groups":{"sole_manager":[{"id":"`+p4GroupID+`","name":"nome do corpo","groups_users":[{"id":"x"}]}]},`+
		`"resources":{"sole_owner":[{"id":"a","name":"nome-de-item-secreto"},{"id":"b"},{"id":"c"}]},"folders":{"sole_owner":[{"id":"d"}]}},"groups_to_delete":[{"id":"e"}]}`
	j, err = s.CheckDelete(p4OtherID)
	want := `{"deletable":false,"reasons":["group_manager","resource_owner","folder_owner"],"groups":[{"id":"` + p4GroupID + `","name":"NOC"}],"resourceCount":3,"folderCount":1}`
	if err != nil || j != want {
		t.Fatalf("bloqueado:\n%s %v\nesperava\n%s", j, err, want)
	}
	if strings.Contains(j, "nome-de-item") {
		t.Fatal("checkDelete não traz nomes de itens")
	}
	// Só o motivo do grupo; nome da lista indisponível → o do corpo.
	w.gforcedB[dry] = `{"errors":{"groups":{"sole_manager":[{"id":"` + p4OtherID + `","name":"Grupo do corpo"}]}}}`
	j, _ = s.CheckDelete(p4OtherID)
	if j != `{"deletable":false,"reasons":["group_manager"],"groups":[{"id":"`+p4OtherID+`","name":"Grupo do corpo"}],"resourceCount":0,"folderCount":0}` {
		t.Fatal("só grupo:", j)
	}
	for st, code := range map[int]string{404: codeGone, 403: codePermission, 401: codeNoSession} {
		w.gforced[dry], w.gforcedB[dry] = st, ""
		_, err := s.CheckDelete(p4OtherID)
		p6Code(t, err, code, "dry-run "+http.StatusText(st))
	}
	w.gforced[dry], w.gforcedB[dry] = 400, `{"id":{"uuid":"x"}}`
	_, err = s.CheckDelete(p4OtherID)
	p6Code(t, err, codeInput, "400 sem motivo conhecido")
	w.gforced[dry] = 500
	if _, err := s.CheckDelete(p4OtherID); err == nil || p6NoCode.MatchString(err.Error()) {
		t.Fatalf("500 sem código: %v", err)
	}
	w.gonly(t)
}

func TestPhase6DeleteUser(t *testing.T) {
	w := p6NewWorld(t)
	s, f := p6Login(t, w)
	before := len(f.seen())
	p6Code(t, s.DeleteUser(strings.ToUpper(p4MeID), "ana@example.com"), codeSelf, "própria conta")
	p6Code(t, s.DeleteUser("nao-e-uuid", ""), codeInput, "id inválido")
	if len(f.seen()) != before {
		t.Fatal("recusa local não deveria ir ao servidor")
	}
	p6Code(t, s.DeleteUser(uuid.NewString(), "x@example.com"), codeGone, "fora da lista")
	p6Code(t, s.DeleteUser(p4OtherID, "outra@example.com"), codeConfirm, "e-mail errado", "outra@example.com")
	w.gonly(t)
	if len(w.dryList()) != 0 {
		t.Fatal("e-mail errado: nem o dry-run")
	}
	// Dry-run bloqueado → DELETE_BLOCKED sem enviar.
	dry := "DELETE /users/" + p4OtherID + "/dry-run.json"
	w.gforced[dry], w.gforcedB[dry] = 400, `{"errors":{"resources":{"sole_owner":[{"id":"a"}]}}}`
	p6Code(t, s.DeleteUser(p4OtherID, " BIA@example.com "), codeDeleteBlocked, "bloqueado")
	w.gonly(t)
	w.gforced[dry] = 404
	p6Code(t, s.DeleteUser(p4OtherID, "bia@example.com"), codeGone, "dry-run 404")
	delete(w.gforced, dry)
	w.gonly(t)
	must(t, s.DeleteUser(p4OtherID, " BIA@example.com "), "excluir liberado")
	w.gonly(t, "DELETE /users/"+p4OtherID+".json")
	if d := w.dryList(); len(d) != 0 {
		t.Fatal("gonly deveria ter limpado os dry-runs")
	}
	// Erros do DELETE.
	del := "DELETE /users/" + p5NewUser + ".json"
	for _, e := range []struct {
		st         int
		body, code string
	}{
		{404, "", codeGone}, {403, "", codePermission}, {401, "", codeNoSession},
		{400, `{"errors":{"groups":{"sole_manager":[{"id":"` + p4GroupID + `"}]}}}`, codeDeleteBlocked},
		{400, `{"id":{"uuid":"x"}}`, codeInput},
	} {
		w.gforced[del], w.gforcedB[del] = e.st, e.body
		p6Code(t, s.DeleteUser(p5NewUser, "caio@example.com"), e.code, "DELETE "+http.StatusText(e.st))
		w.gonly(t, del)
	}
	delete(w.gforced, del)
	// Último admin ativo (Ana passa a não ser admin na lista).
	w.users[0]["role"] = map[string]any{"name": "user"}
	p6Code(t, s.DeleteUser(p6Fabi, "fabi@example.com"), codeLastAdmin, "último admin")
	w.gonly(t)
}

// ---------------------------------------------------------------- sem resposta e registro

func TestPhase6SemResposta(t *testing.T) {
	old := timeout
	timeout = 400 * time.Millisecond
	defer func() { timeout = old }()
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	w.slowWrite = true
	_, e1 := s.CreateGroup(p6Name)
	_, e2 := s.RenameGroup(p6G1, p6Name)
	e3 := s.DeleteGroup(p6G1)
	_, e4 := s.UpdateGroupMembers(p6G1, p6Ch(t, p4OtherID, true))
	e5 := s.DeleteFolder(p4FRoot)
	e6 := s.DeleteUser(p4OtherID, "bia@example.com")
	for i, err := range []error{e1, e2, e3, e4, e5, e6} {
		if err == nil {
			t.Fatalf("%d: escrita sem resposta deveria falhar", i)
		}
		// "deadline exceeded" (contexto) ou "Client.Timeout" (cliente HTTP): os
		// dois viram UNREACHABLE no CoreError.kt ("timeout"/"deadline exceeded").
		low := strings.ToLower(err.Error())
		if p6NoCode.MatchString(err.Error()) || !(strings.Contains(low, "deadline exceeded") || strings.Contains(low, "timeout")) {
			t.Fatalf("%d: sem resposta deveria voltar sem código e com 'deadline exceeded'/'timeout': %q", i, err.Error())
		}
		p6Clean(t, "sem resposta", err.Error())
	}
}

func TestPhase6RegistroDeChamadas(t *testing.T) {
	w := p6NewWorld(t)
	s, _ := p6Login(t, w)
	w.dryNeeded = []map[string]any{{"resource_id": p4RShared, "user_id": p5NewUser}}
	w.drySecrets = []map[string]any{{"resource_id": p4RShared, "data": w.secrets[p4RShared]}}
	_, _ = DrainCalls()
	var outs []string
	add := func(o string, err error) {
		if err != nil {
			outs = append(outs, err.Error())
		}
		p5NoSecrets(t, "saída", o) // a saída pode trazer o nome do grupo; o erro não
	}
	add(s.CreateGroup(p6Name))
	add(s.RenameGroup(p6G1, p6Name))
	add(s.UpdateGroupMembers(p6G1, p6Ch(t, p5NewUser, false)))
	add(s.SimulateGroupDelete(p6GMem))
	add("", s.DeleteGroup(p6GMem))
	add("", s.DeleteFolder(p4FGrand))
	add(s.CheckDelete(p4OtherID))
	add("", s.DeleteUser(p4OtherID, "bia@example.com"))
	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	for _, o := range outs {
		p6Clean(t, "erro", o)
	}
	p6Clean(t, "registro de chamadas", j)
	if uuidRe.MatchString(j) || strings.Contains(j, "contain") || strings.Contains(j, "?") || strings.Contains(j, "has-parent") {
		t.Fatalf("UUID ou query no registro: %s", j)
	}
	var calls []callEntry
	if err := json.Unmarshal([]byte(j), &calls); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"POST /groups.json", "GET /groups/{id}.json", "PUT /groups/{id}.json", "PUT /groups/{id}/dry-run.json",
		"DELETE /groups/{id}/dry-run.json", "DELETE /groups/{id}.json", "GET /folders/{id}.json", "GET /folders.json", "GET /resources.json",
		"DELETE /folders/{id}.json", "DELETE /users/{id}/dry-run.json", "DELETE /users/{id}.json"} {
		found := false
		for _, c := range calls {
			if c.Method+" "+c.Path == want {
				found = true
			}
		}
		if !found {
			t.Fatalf("faltou %s no registro: %s", want, j)
		}
	}
}
