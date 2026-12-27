package core

// Testes unitários do núcleo, sem Passbolt e sem rede externa.
// Chaves PGP são geradas em memória a cada execução, com passphrase fictícia;
// servidores são httptest em 127.0.0.1.

import (
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"reflect"
	"regexp"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/passbolt/go-passbolt/api"
)

// Passphrase fictícia, só para as chaves geradas aqui.
const unitPassphrase = "frase-ficticia-unit-test"

type unitKeyPair struct {
	private, public, fingerprint string
}

var (
	unitKeysOnce sync.Once
	unitUserKey  unitKeyPair // chave do "usuário", travada com unitPassphrase
	unitSrvKey   unitKeyPair // chave do "servidor" falso
	unitOpenKey  unitKeyPair // chave sem passphrase
	unitKeysErr  error
)

func unitGenKey(name, email, passphrase string) (unitKeyPair, error) {
	pgp := crypto.PGP()
	k, err := pgp.KeyGeneration().AddUserId(name, email).New().GenerateKey()
	if err != nil {
		return unitKeyPair{}, err
	}
	pub, err := k.GetArmoredPublicKey()
	if err != nil {
		return unitKeyPair{}, err
	}
	out := k
	if passphrase != "" {
		if out, err = pgp.LockKey(k, []byte(passphrase)); err != nil {
			return unitKeyPair{}, err
		}
	}
	priv, err := out.Armor()
	if err != nil {
		return unitKeyPair{}, err
	}
	return unitKeyPair{private: priv, public: pub, fingerprint: k.GetFingerprint()}, nil
}

func unitKeys(t *testing.T) {
	t.Helper()
	unitKeysOnce.Do(func() {
		if unitUserKey, unitKeysErr = unitGenKey("Usuario Teste", "usuario@example.com", unitPassphrase); unitKeysErr != nil {
			return
		}
		if unitSrvKey, unitKeysErr = unitGenKey("Servidor Teste", "servidor@example.com", ""); unitKeysErr != nil {
			return
		}
		unitOpenKey, unitKeysErr = unitGenKey("Sem Senha", "semsenha@example.com", "")
	})
	if unitKeysErr != nil {
		t.Fatal("gerar chave de teste:", unitKeysErr)
	}
}

func unitWantCode(t *testing.T, err error, code, what string) {
	t.Helper()
	if err == nil {
		t.Fatalf("%s: esperava %s, veio sucesso", what, code)
	}
	if !strings.HasPrefix(err.Error(), code+": ") {
		t.Fatalf("%s: esperava prefixo %q, veio %q", what, code+": ", err.Error())
	}
}

// ---------------------------------------------------------------- NewSession: URL

func TestUnitNewSessionURLInsegura(t *testing.T) {
	for _, u := range []string{
		"http://passbolt.example.com",
		"http://10.0.0.5",
		"http://192.168.0.10:8080",
		"http://localhost.example.com", // parece localhost, não é
		"http://127.0.0.1.nip.io",
		"ftp://passbolt.example.com",
		"ws://127.0.0.1",
	} {
		_, err := NewSession(u, "qualquer", "x")
		unitWantCode(t, err, codeInsecure, u)
	}
}

func TestUnitNewSessionURLSemHost(t *testing.T) {
	for _, u := range []string{
		"",
		"   ",
		"https://",
		"https:///caminho",
		"passbolt.example.com", // sem esquema vira caminho, sem host
		"://sem-esquema",
		"https://exa mple.com",
	} {
		_, err := NewSession(u, "qualquer", "x")
		unitWantCode(t, err, codeInsecure, "URL "+strconvQuote(u))
	}
}

func strconvQuote(s string) string { b, _ := json.Marshal(s); return string(b) }

// Loopback em http e https em qualquer host passam da checagem de URL: com chave
// inválida o erro deve ser BAD_KEY, não INSECURE_URL.
func TestUnitNewSessionURLAceita(t *testing.T) {
	for _, u := range []string{
		"http://127.0.0.1",
		"http://127.0.0.1:8080",
		"http://localhost",
		"http://localhost:8080/",
		"http://[::1]:8080",
		"https://passbolt.example.com",
		"  https://passbolt.example.com/  ",
		"HTTPS://passbolt.example.com",
	} {
		_, err := NewSession(u, "isto não é uma chave", "x")
		unitWantCode(t, err, codeKey, u)
	}
}

func TestUnitNewSessionLoopbackComChaveValida(t *testing.T) {
	unitKeys(t)
	for _, u := range []string{"http://127.0.0.1", "http://localhost:8080"} {
		s, err := NewSession(u, unitUserKey.private, unitPassphrase)
		if err != nil {
			t.Fatalf("%s: esperava sucesso, veio %v", u, err)
		}
		if !s.readOnly || s.loggedIn {
			t.Fatalf("%s: sessão nova deve começar somente leitura e sem login", u)
		}
	}
}

// ---------------------------------------------------------------- NewSession: chave

func TestUnitNewSessionChaveInvalida(t *testing.T) {
	unitKeys(t)
	for name, key := range map[string]string{
		"texto qualquer":   "isto não é uma chave",
		"bloco truncado":   "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\nabc\n-----END PGP PRIVATE KEY BLOCK-----\n",
		"metade da chave":  unitUserKey.private[:len(unitUserKey.private)/2],
		"chave só pública": unitUserKey.public,
	} {
		_, err := NewSession("https://passbolt.example.com", key, unitPassphrase)
		unitWantCode(t, err, codeKey, name)
	}
}

func TestUnitNewSessionPassphrase(t *testing.T) {
	unitKeys(t)
	const srv = "https://passbolt.example.com"

	for _, wrong := range []string{"", "errada", unitPassphrase + " ", strings.ToUpper(unitPassphrase)} {
		_, err := NewSession(srv, unitUserKey.private, wrong)
		unitWantCode(t, err, codeKey, "passphrase errada "+strconvQuote(wrong))
		// A mensagem nunca carrega a passphrase nem a chave.
		if wrong != "" && strings.Contains(err.Error(), wrong) {
			t.Fatalf("mensagem de erro contém a passphrase: %q", err.Error())
		}
		if strings.Contains(err.Error(), "PGP") {
			t.Fatalf("mensagem de erro parece conter a chave: %q", err.Error())
		}
	}

	s, err := NewSession(srv, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal("passphrase certa:", err)
	}
	if s == nil || s.client == nil {
		t.Fatal("passphrase certa: sessão sem cliente")
	}
}

// Achado: chave privada SEM passphrase é aceita com qualquer passphrase
// (a biblioteca só destrava se a chave estiver travada). Documenta o comportamento.
func TestUnitNewSessionChaveSemPassphraseAceitaQualquer(t *testing.T) {
	unitKeys(t)
	if _, err := NewSession("https://passbolt.example.com", unitOpenKey.private, "qualquer-coisa"); err != nil {
		t.Fatalf("comportamento mudou: chave sem passphrase agora dá %v (atualize o relatório)", err)
	}
}

// BUG conhecido (relatado ao orquestrador): NewSession com chave vazia não dá
// BAD_KEY (api.NewClient aceita cliente sem chave); o Login seguinte devolve
// AUTH_REFUSED ("conta suspensa ou removida"), mensagem enganosa.
func TestUnitNewSessionChaveVazia(t *testing.T) {
	_, err := NewSession("https://passbolt.example.com", "", "")
	unitWantCode(t, err, codeKey, "chave vazia")
}

// ---------------------------------------------------------------- view(): status

func TestUnitViewStatus(t *testing.T) {
	past := &api.Time{Time: time.Now().Add(-time.Hour)}
	future := &api.Time{Time: time.Now().Add(24 * time.Hour)}
	zero := &api.Time{}

	cases := []struct {
		name string
		u    api.User
		want string
	}{
		{"ativo", api.User{Active: true}, "active"},
		{"pendente", api.User{Active: false}, "pending"},
		{"suspenso no passado", api.User{Active: true, Disabled: past}, "suspended"},
		{"suspensão no futuro ainda não vale", api.User{Active: true, Disabled: future}, "active"},
		{"suspensão futura e não ativado", api.User{Active: false, Disabled: future}, "pending"},
		{"suspenso e não ativado: suspenso vence", api.User{Active: false, Disabled: past}, "suspended"},
		{"disabled zero não suspende", api.User{Active: true, Disabled: zero}, "active"},
		{"disabled nil", api.User{Active: true, Disabled: nil}, "active"},
	}
	for _, c := range cases {
		if got := view(c.u).Status; got != c.want {
			t.Errorf("%s: status %q, esperava %q", c.name, got, c.want)
		}
	}
}

func TestUnitViewCamposOpcionais(t *testing.T) {
	v := view(api.User{ID: "u1", Username: "sem.perfil@example.com", Active: true})
	if v.FirstName != "" || v.LastName != "" || v.Role != "" {
		t.Fatalf("sem Profile/Role deveria ficar vazio: %+v", v)
	}
	if v.ID != "u1" || v.Email != "sem.perfil@example.com" || v.Status != "active" {
		t.Fatalf("campos básicos errados: %+v", v)
	}

	v = view(api.User{
		ID: "u2", Username: "ana@example.com", Active: true, LastLoggedIn: "2026-12-26T17:40:00+00:00",
		Profile: &api.Profile{FirstName: "Ana", LastName: "Souza"},
		Role:    &api.Role{Name: "admin"},
	})
	want := userView{ID: "u2", Email: "ana@example.com", FirstName: "Ana", LastName: "Souza",
		Role: "admin", Status: "active", LastLogin: "2026-12-26T17:40:00+00:00"}
	if v != want {
		t.Fatalf("view: %+v, esperava %+v", v, want)
	}
}

// ---------------------------------------------------------------- JSON do contrato

func TestUnitUserViewJSONChaves(t *testing.T) {
	b, err := json.Marshal(userView{})
	if err != nil {
		t.Fatal(err)
	}
	var m map[string]any
	if err := json.Unmarshal(b, &m); err != nil {
		t.Fatal(err)
	}
	got := make([]string, 0, len(m))
	for k := range m {
		got = append(got, k)
	}
	sort.Strings(got)
	want := []string{"email", "firstName", "id", "lastLogin", "lastName", "role", "status"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("chaves do JSON %v, contrato pede %v", got, want)
	}
	// Campos vazios saem como "" (sem omitempty): o app usa optString.
	for _, k := range want {
		if m[k] != "" {
			t.Fatalf("chave %s deveria sair como string vazia, veio %#v", k, m[k])
		}
	}
}

// ---------------------------------------------------------------- begin()

func TestUnitBegin(t *testing.T) {
	_, _, err := (&Session{}).begin(false)
	unitWantCode(t, err, codeNoSession, "leitura sem login")
	_, _, err = (&Session{readOnly: false}).begin(true)
	unitWantCode(t, err, codeNoSession, "escrita sem login")

	_, _, err = (&Session{loggedIn: true, readOnly: true}).begin(true)
	unitWantCode(t, err, codeReadOnly, "escrita em somente leitura")

	for _, s := range []*Session{
		{loggedIn: true, readOnly: true},  // leitura em somente leitura
		{loggedIn: true, readOnly: false}, // leitura com escrita liberada
	} {
		ctx, cancel, err := s.begin(false)
		if err != nil || ctx == nil || cancel == nil {
			t.Fatalf("leitura logada: %v", err)
		}
		cancel()
	}
	s := &Session{loggedIn: true, readOnly: true}
	s.SetReadOnly(false)
	ctx, cancel, err := s.begin(true)
	if err != nil || ctx == nil {
		t.Fatalf("escrita liberada: %v", err)
	}
	cancel()
}

// Todas as escritas respeitam a trava antes de qualquer rede (client nil).
func TestUnitEscritasSomenteLeitura(t *testing.T) {
	s := &Session{loggedIn: true, readOnly: true}
	_, err := s.InviteUser("novo@example.com", "Novo", "Teste", "user")
	unitWantCode(t, err, codeReadOnly, "InviteUser")
	unitWantCode(t, s.UpdateUser("id", "A", "B", "user"), codeReadOnly, "UpdateUser")
	unitWantCode(t, s.Suspend("id"), codeReadOnly, "Suspend")
	unitWantCode(t, s.Reactivate("id"), codeReadOnly, "Reactivate")
	unitWantCode(t, s.DeleteUser("id", "x@example.com"), codeReadOnly, "DeleteUser")
}

// Sem login, nenhuma chamada usa a rede (client nil não é tocado).
func TestUnitSemLogin(t *testing.T) {
	s := &Session{readOnly: true}
	_, err := s.ListUsers()
	unitWantCode(t, err, codeNoSession, "ListUsers")
	_, err = s.ListGroups()
	unitWantCode(t, err, codeNoSession, "ListGroups")
	_, err = s.ListRoles()
	unitWantCode(t, err, codeNoSession, "ListRoles")
	_, err = s.CheckDelete("id")
	unitWantCode(t, err, codeNoSession, "CheckDelete")
	if err := s.Logout(); err != nil {
		t.Fatalf("Logout sem login deveria ser nil, veio %v", err)
	}
}

// ---------------------------------------------------------------- servidor falso (httptest)

type unitFakeServer struct {
	mu    sync.Mutex
	paths []string
	srv   *httptest.Server
}

func (f *unitFakeServer) seen() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.paths...)
}

func unitWriteAPI(w http.ResponseWriter, status string, code int, body any) {
	b, _ := json.Marshal(body)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"header": map[string]any{"status": status, "code": code, "message": "falso"},
		"body":   json.RawMessage(b),
	})
}

// unitServer responde /auth/verify.json (GET) com a chave pública do servidor falso;
// demais rotas vêm de extra; o resto devolve erro 400.
func unitServer(t *testing.T, extra map[string]http.HandlerFunc) *unitFakeServer {
	t.Helper()
	unitKeys(t)
	f := &unitFakeServer{}
	f.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		f.paths = append(f.paths, r.Method+" "+r.URL.Path)
		f.mu.Unlock()
		if h, ok := extra[r.Method+" "+r.URL.Path]; ok {
			h(w, r)
			return
		}
		if r.Method == http.MethodGet && r.URL.Path == "/auth/verify.json" {
			unitWriteAPI(w, "success", 200, map[string]string{
				"fingerprint": "ignorado-o-cliente-calcula", "keydata": unitSrvKey.public,
			})
			return
		}
		unitWriteAPI(w, "error", 400, nil)
	}))
	t.Cleanup(f.srv.Close)
	return f
}

func TestUnitServerFingerprint(t *testing.T) {
	f := unitServer(t, nil)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	fp, err := s.ServerFingerprint()
	if err != nil {
		t.Fatal(err)
	}
	if !regexp.MustCompile(`^[0-9a-f]{40}$`).MatchString(fp) {
		t.Fatalf("impressão digital fora do formato (40 hex): %q", fp)
	}
	if fp != unitSrvKey.fingerprint {
		t.Fatalf("impressão digital %s, esperava a calculada da chave %s", fp, unitSrvKey.fingerprint)
	}
}

func TestUnitLoginServidorDiferente(t *testing.T) {
	for name, pinned := range map[string]string{
		"sem impressão confirmada": "",
		"impressão de outra chave": strings.Repeat("ab", 20),
	} {
		f := unitServer(t, nil)
		s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
		if err != nil {
			t.Fatal(err)
		}
		unitWantCode(t, s.Login(pinned, ""), codeServer, name)
		// Parou antes de qualquer autenticação: só buscou a chave pública.
		for _, p := range f.seen() {
			if p != "GET /auth/verify.json" {
				t.Fatalf("%s: chamou %s depois da impressão digital errada", name, p)
			}
		}
		if s.loggedIn {
			t.Fatalf("%s: sessão ficou logada", name)
		}
	}
}

// Impressão digital certa (em maiúsculas) passa da conferência; o servidor falso
// recusa a verificação, então o resultado é AUTH_REFUSED, nunca SERVER_MISMATCH.
func TestUnitLoginImpressaoMaiusculaPassa(t *testing.T) {
	f := unitServer(t, nil)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	unitWantCode(t, s.Login(strings.ToUpper(unitSrvKey.fingerprint), ""), codeRefused, "verificação recusada")
	if s.loggedIn {
		t.Fatal("sessão ficou logada")
	}
}

// Erro de rede chega sem código, com texto que o app classifica (CoreError.kt).
func TestUnitServidorInacessivelSemCodigo(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	ln.Close()

	unitKeys(t)
	s, err := NewSession("http://"+addr, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	_, err = s.ServerFingerprint()
	unitNetworkErr(t, err, "ServerFingerprint")
	err = s.Login("qualquer", "")
	unitNetworkErr(t, err, "Login")
}

func unitNetworkErr(t *testing.T, err error, what string) {
	t.Helper()
	if err == nil {
		t.Fatalf("%s: esperava erro de rede", what)
	}
	if regexp.MustCompile(`^[A-Z_]+: `).MatchString(err.Error()) {
		t.Fatalf("%s: erro de rede não deveria ter código: %q", what, err.Error())
	}
	if !strings.Contains(err.Error(), "dial tcp") {
		t.Fatalf("%s: texto sem 'dial tcp' (o app não classificaria como inacessível): %q", what, err.Error())
	}
}

// ListUsers de ponta a ponta contra o servidor falso: formato do contrato e status.
func TestUnitListUsersJSON(t *testing.T) {
	past := time.Now().Add(-time.Hour).UTC().Format(time.RFC3339)
	f := unitServer(t, map[string]http.HandlerFunc{
		"GET /users.json": func(w http.ResponseWriter, r *http.Request) {
			unitWriteAPI(w, "success", 200, []map[string]any{
				{"id": "u1", "username": "ana@example.com", "active": true, "last_logged_in": "2026-12-26T17:40:00+00:00",
					"profile": map[string]string{"first_name": "Ana", "last_name": "Souza"}, "role": map[string]string{"name": "admin"}},
				{"id": "u2", "username": "bruno@example.com", "active": false,
					"profile": map[string]string{"first_name": "Bruno", "last_name": "Lima"}, "role": map[string]string{"name": "user"}},
				{"id": "u3", "username": "carla@example.com", "active": true, "disabled": past},
			})
		},
	})
	unitKeys(t)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn = true // login real exige o protocolo GPGAuth; aqui só a listagem.

	j, err := s.ListUsers()
	if err != nil {
		t.Fatal(err)
	}
	var got []map[string]string
	if err := json.Unmarshal([]byte(j), &got); err != nil {
		t.Fatalf("JSON inválido: %v\n%s", err, j)
	}
	want := []map[string]string{
		{"id": "u1", "email": "ana@example.com", "firstName": "Ana", "lastName": "Souza", "role": "admin", "status": "active", "lastLogin": "2026-12-26T17:40:00+00:00"},
		{"id": "u2", "email": "bruno@example.com", "firstName": "Bruno", "lastName": "Lima", "role": "user", "status": "pending", "lastLogin": ""},
		{"id": "u3", "email": "carla@example.com", "firstName": "", "lastName": "", "role": "", "status": "suspended", "lastLogin": ""},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("ListUsers:\n got %v\nwant %v", got, want)
	}
	// Pediu o último acesso.
	if !strings.Contains(strings.Join(f.seen(), ","), "GET /users.json") {
		t.Fatal("não chamou /users.json")
	}
}

func TestUnitListUsersVazia(t *testing.T) {
	f := unitServer(t, map[string]http.HandlerFunc{
		"GET /users.json": func(w http.ResponseWriter, r *http.Request) {
			unitWriteAPI(w, "success", 200, []any{})
		},
	})
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn = true
	j, err := s.ListUsers()
	if err != nil {
		t.Fatal(err)
	}
	if j != "[]" {
		t.Fatalf("lista vazia deve ser [] (não null), veio %s", j)
	}
}

// Sessão expirada no servidor: erro sem código, com "401" no texto (o app volta ao Login).
func TestUnitListUsers401(t *testing.T) {
	f := unitServer(t, map[string]http.HandlerFunc{
		"GET /users.json": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusUnauthorized)
			unitWriteAPI(w, "error", 401, nil)
		},
	})
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn = true
	_, err = s.ListUsers()
	if err == nil || !strings.Contains(err.Error(), "401") {
		t.Fatalf("esperava erro com 401, veio %v", err)
	}
	if regexp.MustCompile(`^[A-Z_]+: `).MatchString(err.Error()) {
		t.Fatalf("401 não deveria vir com código: %q", err.Error())
	}
}
