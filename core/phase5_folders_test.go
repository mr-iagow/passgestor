package core

// Complemento da Fase 5 (contrato 10.9): criar e renomear pastas contra o
// servidor falso (httptest) da Fase 5, com login de verdade. As rotas de pasta
// guardam o estado num mapa e registram cada escrita. Usa o buffer do registro
// de chamadas: não usar t.Parallel aqui.

import (
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	pfOwn  = "44444444-4444-4444-8444-0000000000f1" // dono
	pfEdit = "44444444-4444-4444-8444-0000000000f2" // pode editar
	pfRead = "44444444-4444-4444-8444-0000000000f3" // só leitura
	pfV5   = "44444444-4444-4444-8444-0000000000f4" // dono, metadados cifrados
	pfGone = "44444444-4444-4444-8444-0000000000f5" // 404
	pfNew  = "44444444-4444-4444-8444-0000000000f9" // id que o servidor dá à pasta nova

	// Nome digitado fictício: nunca pode aparecer num texto de erro nem no
	// registro. Tem o formato de nome de campo, para testar o filtro de folderErr.
	pfName = "Financeiro-Nome-Digitado-7c1"
)

type pfWorld struct {
	*p5World
	fmu         sync.Mutex
	store       map[string]map[string]any // pasta → JSON do servidor (sem permission)
	perm        map[string]int
	fwrites     []p5Write
	fforced     map[string]int    // "MÉTODO /caminho" → status de erro
	fforcedB    map[string]string // corpo do erro forçado
	slowWrite   bool
	breakReread bool           // PUT faz o GET seguinte da pasta dar 500
	badCreate   string         // "" normal; "noid" = 200 sem id; "garbage" = corpo ilegível
	settings    map[string]any // GET /metadata/types/settings.json
	queries     []string       // query dos GET /folders/{id}.json
}

func pfNewWorld(t *testing.T) *pfWorld {
	t.Helper()
	return &pfWorld{p5World: p5NewWorld(t),
		store: map[string]map[string]any{
			pfOwn:  {"id": pfOwn, "name": "Minha", "folder_parent_id": nil},
			pfEdit: {"id": pfEdit, "name": "Equipe", "folder_parent_id": pfOwn},
			pfRead: {"id": pfRead, "name": "Leitura", "folder_parent_id": nil},
			pfV5: {"id": pfV5, "name": "", "folder_parent_id": nil, "metadata": "-----BEGIN PGP MESSAGE-----x",
				"metadata_key_id": p4MetaKey, "metadata_key_type": "shared_key"},
		},
		perm:     map[string]int{pfOwn: 15, pfEdit: 7, pfRead: 1, pfV5: 15},
		fforced:  map[string]int{},
		fforcedB: map[string]string{},
		settings: map[string]any{"default_resource_types": "v5", "default_folder_type": "v4",
			"allow_creation_of_v5_resources": true, "allow_creation_of_v4_resources": true,
			"allow_creation_of_v4_folders": true, "allow_creation_of_v5_folders": false},
	}
}

func (w *pfWorld) frecord(r *http.Request) map[string]any {
	var body map[string]any
	_ = json.NewDecoder(r.Body).Decode(&body)
	w.fmu.Lock()
	w.fwrites = append(w.fwrites, p5Write{r.Method, r.URL.Path, body})
	w.fmu.Unlock()
	return body
}

// fonly confere as escritas desde a última chamada (e zera a lista).
func (w *pfWorld) fonly(t *testing.T, want ...string) []p5Write {
	t.Helper()
	w.fmu.Lock()
	got := w.fwrites
	w.fwrites = nil
	w.fmu.Unlock()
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

func (w *pfWorld) installFolders(h map[string]http.HandlerFunc) {
	wrap := func(key string, fn http.HandlerFunc) {
		h[key] = func(rw http.ResponseWriter, r *http.Request) {
			if st := w.fforced[key]; st != 0 {
				if r.Method != http.MethodGet {
					w.frecord(r)
				}
				rw.WriteHeader(st)
				body := json.RawMessage(`{"detalhe":"falso"}`)
				if b := w.fforcedB[key]; b != "" {
					body = json.RawMessage(b)
				}
				unitWriteAPI(rw, "error", st, body)
				return
			}
			if w.slowWrite && r.Method != http.MethodGet {
				select {
				case <-r.Context().Done():
				case <-time.After(5 * time.Second):
				}
				return
			}
			fn(rw, r)
		}
	}
	h["GET /metadata/types/settings.json"] = func(rw http.ResponseWriter, _ *http.Request) {
		unitWriteAPI(rw, "success", 200, w.settings)
	}
	view := func(id string, withPerm bool) map[string]any {
		w.fmu.Lock()
		defer w.fmu.Unlock()
		c := map[string]any{}
		for k, v := range w.store[id] {
			c[k] = v
		}
		if withPerm {
			c["permission"] = map[string]any{"type": w.perm[id]}
		}
		return c
	}
	for _, id := range []string{pfOwn, pfEdit, pfRead, pfV5} {
		id := id
		wrap("GET /folders/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			w.fmu.Lock()
			w.queries = append(w.queries, r.URL.RawQuery)
			w.fmu.Unlock()
			unitWriteAPI(rw, "success", 200, view(id, r.URL.Query().Get("contain[permission]") != ""))
		})
		wrap("PUT /folders/"+id+".json", func(rw http.ResponseWriter, r *http.Request) {
			body := w.frecord(r)
			w.fmu.Lock()
			if n, ok := body["name"].(string); ok {
				w.store[id]["name"] = n
			}
			if w.breakReread {
				w.fforced["GET /folders/"+id+".json"] = 500
			}
			w.fmu.Unlock()
			unitWriteAPI(rw, "success", 200, view(id, false))
		})
	}
	wrap("GET /folders/"+pfGone+".json", func(rw http.ResponseWriter, _ *http.Request) {
		rw.WriteHeader(404)
		unitWriteAPI(rw, "error", 404, nil)
	})
	wrap("PUT /folders/"+pfGone+".json", func(rw http.ResponseWriter, r *http.Request) {
		w.frecord(r)
		rw.WriteHeader(404)
		unitWriteAPI(rw, "error", 404, nil)
	})
	wrap("POST /folders.json", func(rw http.ResponseWriter, r *http.Request) {
		body := w.frecord(r)
		f := map[string]any{"id": pfNew, "name": body["name"], "folder_parent_id": body["folder_parent_id"],
			"created": "2026-12-27T12:00:00+00:00"}
		w.fmu.Lock()
		w.store[pfNew] = f
		w.perm[pfNew] = 15
		w.fmu.Unlock()
		switch w.badCreate {
		case "noid":
			unitWriteAPI(rw, "success", 200, map[string]any{"name": body["name"]})
		case "garbage":
			unitWriteAPI(rw, "success", 200, json.RawMessage(`"texto solto"`))
		default:
			unitWriteAPI(rw, "success", 200, f)
		}
	})
}

func pfLogin(t *testing.T, w *pfWorld) (*Session, *unitFakeServer) {
	t.Helper()
	var base string
	h := w.handlersLazy(&base)
	w.install(h, &base)
	w.installFolders(h)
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

// pfCode confere o código e que o texto do erro não traz nenhum nome digitado.
func pfCode(t *testing.T, err error, code, what string, typed ...string) {
	t.Helper()
	unitWantCode(t, err, code, what)
	pfNoName(t, what, err.Error(), typed...)
}

func pfNoName(t *testing.T, what, text string, typed ...string) {
	t.Helper()
	for _, n := range append(typed, pfName) {
		if n = strings.TrimSpace(n); n != "" && strings.Contains(text, n) {
			t.Fatalf("%s: o texto traz o nome digitado: %q", what, text)
		}
	}
}

func pfFolder(t *testing.T, out string, err error, what string) folderView {
	t.Helper()
	if err != nil {
		t.Fatalf("%s: %v", what, err)
	}
	var v folderView
	if err := json.Unmarshal([]byte(out), &v); err != nil {
		t.Fatalf("%s: JSON inválido: %v", what, err)
	}
	m := p5JSON(t, out)
	for _, k := range []string{"id", "name", "folderParentId", "unreadable", "permission"} {
		if _, ok := m[k]; !ok {
			t.Fatalf("%s: Folder sem %q: %s", what, k, out)
		}
	}
	return v
}

func pfFolderGets(f *unitFakeServer) int {
	n := 0
	for _, p := range f.seen() {
		if strings.HasPrefix(p, "GET /folders/") {
			n++
		}
	}
	return n
}

// ---------------------------------------------------------------- testes

func TestPhase5FoldersSemLoginESomenteLeitura(t *testing.T) {
	s := &Session{readOnly: false}
	_, err := s.CreateFolder(pfName, "")
	pfCode(t, err, codeNoSession, "CreateFolder sem login")
	_, err = s.RenameFolder(pfOwn, pfName)
	pfCode(t, err, codeNoSession, "RenameFolder sem login")

	s = &Session{loggedIn: true, readOnly: true}
	_, err = s.CreateFolder(pfName, "")
	pfCode(t, err, codeReadOnly, "CreateFolder com somente leitura")
	_, err = s.RenameFolder(pfOwn, pfName)
	pfCode(t, err, codeReadOnly, "RenameFolder com somente leitura")
	// Ordem: READ_ONLY antes da validação local.
	_, err = s.CreateFolder("", "x")
	pfCode(t, err, codeReadOnly, "CreateFolder inválido com somente leitura")
}

func TestPhase5FoldersCriarNaRaiz(t *testing.T) {
	w := pfNewWorld(t)
	s, f := pfLogin(t, w)
	before := pfFolderGets(f)
	v := pfFolder(t, firstOf(s.CreateFolder("  "+pfName+" \t", ""))(t), nil, "criar na raiz")
	if v.ID != pfNew || v.Name != pfName || v.FolderParentID != "" || v.Unreadable || v.Permission != "owner" {
		t.Fatalf("Folder criado: %+v", v)
	}
	body := w.fonly(t, "POST /folders.json")[0].body
	if len(body) != 2 || body["name"] != pfName {
		t.Fatalf("corpo do POST: esperava só name e folder_parent_id, veio %d campos", len(body))
	}
	if p, ok := body["folder_parent_id"]; !ok || p != nil {
		t.Fatalf("raiz: folder_parent_id deveria ir como null, veio %v (presente=%v)", p, ok)
	}
	if pfFolderGets(f) != before {
		t.Fatal("criar na raiz não precisa ler pasta nenhuma")
	}
	p5Pending(t, s)
}

func TestPhase5FoldersCriarEmSubpasta(t *testing.T) {
	w := pfNewWorld(t)
	s, _ := pfLogin(t, w)
	for _, parent := range []string{pfOwn, pfEdit} {
		v := pfFolder(t, firstOf(s.CreateFolder("Sub", " "+parent+" "))(t), nil, "criar em "+parent)
		if v.FolderParentID != parent || v.Permission != "owner" || v.Name != "Sub" {
			t.Fatalf("Folder criado em subpasta: %+v", v)
		}
		body := w.fonly(t, "POST /folders.json")[0].body
		if body["folder_parent_id"] != parent {
			t.Fatalf("folder_parent_id: %v", body["folder_parent_id"])
		}
	}
	for _, q := range w.queries {
		if !strings.Contains(q, "contain%5Bpermission%5D=") && !strings.Contains(q, "contain[permission]=") {
			t.Fatalf("GET da pasta-mãe sem contain[permission]: %q", q)
		}
	}
	_, err := s.CreateFolder(pfName, pfRead)
	pfCode(t, err, codePermission, "criar em pasta só de leitura")
	_, err = s.CreateFolder(pfName, pfGone)
	pfCode(t, err, codeGone, "criar em pasta inexistente")
	_, err = s.CreateFolder(pfName, "nao-e-uuid")
	pfCode(t, err, codeInput, "pasta-mãe com id inválido")
	w.fonly(t)
}

func TestPhase5FoldersNome(t *testing.T) {
	w := pfNewWorld(t)
	s, f := pfLogin(t, w)
	r256, r257 := strings.Repeat("ç", 256), strings.Repeat("ç", 257)
	before := len(f.seen())
	for name, typed := range map[string]string{
		"vazio": "", "só espaços": "  \t ", "tab no meio": pfName + "\tx", "NUL": pfName + "\x00",
		"quebra de linha": pfName + "\nx", "C1 (U+0085)": pfName + "\u0085x", "DEL": pfName + "\x7f",
		"UTF-8 inválido": pfName + "\xff", "257 caracteres": r257,
	} {
		_, err := s.CreateFolder(typed, "")
		pfCode(t, err, codeInput, "criar: "+name, typed)
		_, err = s.RenameFolder(pfOwn, typed)
		pfCode(t, err, codeInput, "renomear: "+name, typed)
	}
	if len(f.seen()) != before {
		t.Fatal("validação local não deveria ir ao servidor")
	}
	_, err := s.RenameFolder("nao-e-uuid", "x")
	pfCode(t, err, codeInput, "renomear com id inválido")
	w.fonly(t)

	// 256 caracteres (runas, não bytes) passam; espaços em volta não contam.
	v := pfFolder(t, firstOf(s.CreateFolder(" "+r256+" ", ""))(t), nil, "criar com 256 caracteres")
	if v.Name != r256 {
		t.Fatal("nome de 256 caracteres alterado")
	}
	w.fonly(t, "POST /folders.json")
	v = pfFolder(t, firstOf(s.RenameFolder(pfOwn, r256))(t), nil, "renomear com 256 caracteres")
	if v.Name != r256 {
		t.Fatal("nome de 256 caracteres alterado ao renomear")
	}
	w.fonly(t, "PUT /folders/"+pfOwn+".json")
}

func TestPhase5FoldersConfiguracaoSoV5(t *testing.T) {
	w := pfNewWorld(t)
	w.settings["allow_creation_of_v4_folders"] = false
	w.settings["allow_creation_of_v5_folders"] = true
	w.settings["default_folder_type"] = "v5"
	s, f := pfLogin(t, w)
	before := len(f.seen())
	_, err := s.CreateFolder(pfName, pfOwn)
	pfCode(t, err, codeInput, "servidor só com pastas v5")
	if len(f.seen()) != before {
		t.Fatal("recusa por configuração deveria acontecer antes de ir ao servidor")
	}
	w.fonly(t)
	// Renomear pasta v4 que já existe continua permitido (não cria pasta).
	pfFolder(t, firstOf(s.RenameFolder(pfOwn, "Outro"))(t), nil, "renomear com servidor só v5")
	w.fonly(t, "PUT /folders/"+pfOwn+".json")
}

func TestPhase5FoldersRenomear(t *testing.T) {
	w := pfNewWorld(t)
	s, _ := pfLogin(t, w)
	v := pfFolder(t, firstOf(s.RenameFolder(pfOwn, "  "+pfName+" "))(t), nil, "renomear (dono)")
	if v.ID != pfOwn || v.Name != pfName || v.Permission != "owner" || v.FolderParentID != "" || v.Unreadable {
		t.Fatalf("Folder renomeado: %+v", v)
	}
	body := w.fonly(t, "PUT /folders/"+pfOwn+".json")[0].body
	if len(body) != 1 || body["name"] != pfName {
		t.Fatalf("corpo do PUT: esperava só name, veio %d campos", len(body))
	}
	v = pfFolder(t, firstOf(s.RenameFolder(pfEdit, "Equipe 2"))(t), nil, "renomear (pode editar)")
	if v.Name != "Equipe 2" || v.Permission != "update" || v.FolderParentID != pfOwn {
		t.Fatalf("Folder renomeado com pode editar: %+v", v)
	}
	w.fonly(t, "PUT /folders/"+pfEdit+".json")

	// Mesmo nome (depois do trim) → sucesso sem escrita; maiúsculas contam.
	v = pfFolder(t, firstOf(s.RenameFolder(pfEdit, " Equipe 2 "))(t), nil, "mesmo nome")
	if v.Name != "Equipe 2" || v.Permission != "update" {
		t.Fatalf("mesmo nome: %+v", v)
	}
	w.fonly(t)
	pfFolder(t, firstOf(s.RenameFolder(pfEdit, "EQUIPE 2"))(t), nil, "só maiúsculas")
	w.fonly(t, "PUT /folders/"+pfEdit+".json")

	_, err := s.RenameFolder(pfRead, pfName)
	pfCode(t, err, codePermission, "renomear com leitura")
	_, err = s.RenameFolder(pfGone, pfName)
	pfCode(t, err, codeGone, "renomear pasta inexistente")
	_, err = s.RenameFolder(pfV5, pfName)
	pfCode(t, err, codeInput, "renomear pasta v5")
	w.fonly(t)

	// Releitura falhou depois do PUT: devolve o que foi gravado, sem erro.
	w.breakReread = true
	v = pfFolder(t, firstOf(s.RenameFolder(pfOwn, "Releitura falha"))(t), nil, "releitura falhou")
	if v.Name != "Releitura falha" || v.Permission != "owner" {
		t.Fatalf("fallback da releitura: %+v", v)
	}
	w.fonly(t, "PUT /folders/"+pfOwn+".json")
	p5Pending(t, s)
}

func TestPhase5FoldersErrosDoServidor(t *testing.T) {
	w := pfNewWorld(t)
	s, _ := pfLogin(t, w)
	post, put := "POST /folders.json", "PUT /folders/"+pfOwn+".json"
	create := func() error { _, err := s.CreateFolder(pfName, ""); return err }
	rename := func() error { _, err := s.RenameFolder(pfOwn, pfName); return err }
	for _, c := range []struct {
		route string
		call  func() error
	}{{post, create}, {put, rename}} {
		for _, e := range []struct {
			status int
			body   string
			code   string
		}{
			{400, `{"name":{"maxLength":"` + pfName + ` é longo demais"},"` + pfName + `":{"_empty":"` + pfName + `"}}`, codeInput},
			{400, `{"folder_parent_id":{"has_folder_access":"sem acesso a ` + pfName + `"}}`, codePermission},
			{422, `{"name":{"_required":"x"}}`, codeInput},
			{403, ``, codePermission},
			{404, ``, codeGone},
			{401, ``, codeNoSession},
		} {
			w.fforced[c.route], w.fforcedB[c.route] = e.status, e.body
			err := c.call()
			pfCode(t, err, e.code, c.route+" "+http.StatusText(e.status))
			if e.status == 400 && e.code == codeInput && !strings.Contains(err.Error(), "(name, maxLength)") {
				t.Fatalf("400: esperava os nomes dos campos sem o nome digitado: %q", err.Error())
			}
			w.fonly(t, c.route)
		}
		w.fforced[c.route], w.fforcedB[c.route] = 500, `{"name":"`+pfName+`"}`
		err := c.call()
		if err == nil || regexp.MustCompile(`^[A-Z_]+: `).MatchString(err.Error()) {
			t.Fatalf("500 deveria voltar como veio (sem código): %v", err)
		}
		pfNoName(t, "500", err.Error())
		w.fonly(t, c.route)
		delete(w.fforced, c.route)
		delete(w.fforcedB, c.route)
	}
	// Pasta-mãe: 401 na leitura → NO_SESSION; 403 → RESOURCE_GONE.
	w.fforced["GET /folders/"+pfOwn+".json"] = 401
	_, err := s.CreateFolder(pfName, pfOwn)
	pfCode(t, err, codeNoSession, "pasta-mãe 401")
	_, err = s.RenameFolder(pfOwn, pfName)
	pfCode(t, err, codeNoSession, "renomear: leitura 401")
	w.fforced["GET /folders/"+pfOwn+".json"] = 403
	_, err = s.CreateFolder(pfName, pfOwn)
	pfCode(t, err, codeGone, "pasta-mãe 403")
	_, err = s.RenameFolder(pfOwn, pfName)
	pfCode(t, err, codeGone, "renomear: leitura 403")
	w.fonly(t)
}

func TestPhase5FoldersSemResposta(t *testing.T) {
	old := timeout
	timeout = 300 * time.Millisecond
	defer func() { timeout = old }()
	w := pfNewWorld(t)
	s, _ := pfLogin(t, w)
	w.slowWrite = true
	_, err1 := s.CreateFolder(pfName, "")
	_, err2 := s.RenameFolder(pfOwn, pfName)
	for _, err := range []error{err1, err2} {
		if err == nil {
			t.Fatal("escrita sem resposta deveria falhar")
		}
		if regexp.MustCompile(`^[A-Z_]+: `).MatchString(err.Error()) || !strings.Contains(err.Error(), "deadline exceeded") {
			t.Fatalf("sem resposta deveria voltar sem código e com 'deadline exceeded' (UNREACHABLE no app): %q", err.Error())
		}
		pfNoName(t, "sem resposta", err.Error())
	}
}

func TestPhase5FoldersRecuperaPanico(t *testing.T) {
	s := &Session{loggedIn: true} // sem cliente: a biblioteca entraria em pânico
	_, err := s.CreateFolder(pfName, "")
	pfCode(t, err, codeInput, "CreateFolder com pânico antes do envio")
	_, err = s.RenameFolder(pfOwn, pfName)
	pfCode(t, err, codeInput, "RenameFolder com pânico antes do envio")
}

func TestPhase5FoldersRegistroDeChamadas(t *testing.T) {
	w := pfNewWorld(t)
	s, _ := pfLogin(t, w)
	_, _ = DrainCalls()
	outs := []string{}
	add := func(o string, err error) {
		if err != nil {
			outs = append(outs, err.Error())
		}
		outs = append(outs, o)
	}
	add(s.CreateFolder(pfName, ""))
	add(s.CreateFolder(pfName, pfOwn))
	add(s.RenameFolder(pfEdit, pfName))
	add(s.RenameFolder(pfGone, pfName))
	add(s.CreateFolder(pfName, pfRead))
	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	for _, o := range outs {
		if strings.HasPrefix(o, codeGone) || strings.HasPrefix(o, codePermission) {
			pfNoName(t, "erro", o)
		}
		p5NoSecrets(t, "saída/erro", o)
	}
	pfNoName(t, "registro de chamadas", j)
	if uuidRe.MatchString(j) || strings.Contains(j, "contain") || strings.Contains(j, "?") {
		t.Fatalf("UUID ou query no registro: %s", j)
	}
	var calls []callEntry
	if err := json.Unmarshal([]byte(j), &calls); err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"POST /folders.json", "GET /folders/{id}.json", "PUT /folders/{id}.json"} {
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
	w.fonly(t, "POST /folders.json", "POST /folders.json", "PUT /folders/"+pfEdit+".json")
}

// P1 da revisão de pastas: o servidor aceitou o POST mas a resposta não se lê
// (sem id ou corpo em formato inesperado) → UNREACHABLE ("pode ou não ter sido
// feita"), nunca erro comum que convide a repetir e duplicar a pasta.
func TestPhase5FoldersRespostaIlegivelDepoisDoEnvio(t *testing.T) {
	for _, mode := range []string{"noid", "garbage"} {
		w := pfNewWorld(t)
		s, _ := pfLogin(t, w)
		w.badCreate = mode
		_, err := s.CreateFolder(pfName, "")
		pfCode(t, err, "UNREACHABLE", "criar com resposta "+mode)
		pfNoName(t, "resposta "+mode, err.Error())
		w.fonly(t, "POST /folders.json")
	}
}
