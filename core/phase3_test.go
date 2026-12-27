package core

// Fase 3: ResendInvite e ResetMFA contra servidor falso (httptest).
// Usa o buffer do registro de chamadas: não usar t.Parallel aqui.

import (
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

const (
	p3Me        = "0b1c2d3e-0000-4000-8000-000000000001" // admin logado
	p3Pending   = "0b1c2d3e-0000-4000-8000-000000000002"
	p3Active    = "0b1c2d3e-0000-4000-8000-000000000003"
	p3Suspended = "0b1c2d3e-0000-4000-8000-000000000004"
)

func p3Users(w http.ResponseWriter, r *http.Request) {
	past := time.Now().Add(-time.Hour).UTC().Format(time.RFC3339)
	unitWriteAPI(w, "success", 200, []map[string]any{
		{"id": p3Me, "username": "ana@example.com", "active": true, "role": map[string]string{"name": "admin"}},
		{"id": p3Pending, "username": "bruno@example.com", "active": false, "role": map[string]string{"name": "user"}},
		{"id": p3Active, "username": "carla@example.com", "active": true, "role": map[string]string{"name": "user"}},
		{"id": p3Suspended, "username": "davi@example.com", "active": false, "disabled": past, "role": map[string]string{"name": "user"}},
	})
}

// p3Capture guarda o corpo recebido e responde com status.
type p3Capture struct {
	mu     sync.Mutex
	calls  int
	body   string
	status int
}

func (c *p3Capture) handler(w http.ResponseWriter, r *http.Request) {
	b, _ := io.ReadAll(r.Body)
	c.mu.Lock()
	c.calls++
	c.body = string(b)
	st := c.status
	c.mu.Unlock()
	if st == 0 || st == 200 {
		unitWriteAPI(w, "success", 200, nil)
		return
	}
	w.WriteHeader(st)
	unitWriteAPI(w, "error", st, nil)
}

func p3Session(t *testing.T, status int) (*Session, *unitFakeServer, *p3Capture) {
	t.Helper()
	c := &p3Capture{status: status}
	s, f := p2Session(t, map[string]http.HandlerFunc{
		"GET /users.json":                            p3Users,
		"POST /users/recover.json":                   c.handler,
		"DELETE /mfa/setup/" + p3Pending + ".json":   c.handler,
		"DELETE /mfa/setup/" + p3Active + ".json":    c.handler,
		"DELETE /mfa/setup/" + p3Suspended + ".json": c.handler,
	}, p3Me)
	s.SetReadOnly(false)
	return s, f, c
}

type p3Op struct {
	name string
	call func(*Session, string) error
}

var p3Ops = []p3Op{
	{"ResendInvite", (*Session).ResendInvite},
	{"ResetMFA", (*Session).ResetMFA},
}

func TestPhase3SemLoginESomenteLeitura(t *testing.T) {
	for _, op := range p3Ops {
		unitWantCode(t, op.call(&Session{readOnly: true}, p3Pending), codeNoSession, op.name)

		s, f, c := p3Session(t, 200)
		s.SetReadOnly(true)
		unitWantCode(t, op.call(s, p3Pending), codeReadOnly, op.name)
		if len(f.seen()) != 0 || c.calls != 0 {
			t.Fatalf("%s: somente leitura chegou à rede: %v", op.name, f.seen())
		}
	}
}

func TestPhase3PropriaConta(t *testing.T) {
	for _, op := range p3Ops {
		s, f, c := p3Session(t, 200)
		unitWantCode(t, op.call(s, p3Me), codeSelf, op.name)
		if len(f.seen()) != 0 || c.calls != 0 {
			t.Fatalf("%s: própria conta chegou à rede: %v", op.name, f.seen())
		}
	}
}

func TestPhase3UsuarioInexistente(t *testing.T) {
	for _, op := range p3Ops {
		s, _, c := p3Session(t, 200)
		unitWantCode(t, op.call(s, "0b1c2d3e-0000-4000-8000-00000000ffff"), codeInput, op.name)
		if c.calls != 0 {
			t.Fatalf("%s: chamou a ação para usuário fora da lista", op.name)
		}
	}
}

func TestPhase3ResendInviteEstadoErrado(t *testing.T) {
	for name, id := range map[string]string{"ativo": p3Active, "suspenso": p3Suspended} {
		s, f, c := p3Session(t, 200)
		unitWantCode(t, s.ResendInvite(id), codeNotPending, name)
		if c.calls != 0 {
			t.Fatalf("%s: enviou recover: %v", name, f.seen())
		}
	}
}

func TestPhase3ResendInviteSucesso(t *testing.T) {
	s, f, c := p3Session(t, 200)
	if err := s.ResendInvite(p3Pending); err != nil {
		t.Fatal(err)
	}
	if got := f.seen(); got[len(got)-1] != "POST /users/recover.json" || c.calls != 1 {
		t.Fatalf("rota errada: %v", got)
	}
	var body map[string]any
	if err := json.Unmarshal([]byte(c.body), &body); err != nil {
		t.Fatalf("corpo não é JSON: %q", c.body)
	}
	if len(body) != 1 || body["username"] != "bruno@example.com" {
		t.Fatalf("corpo esperado só {username}, veio %v", body)
	}
}

// Ativo e suspenso também: o servidor aceita (admin) e responde 200 mesmo sem MFA.
func TestPhase3ResetMFASucesso(t *testing.T) {
	for name, id := range map[string]string{"ativo": p3Active, "suspenso": p3Suspended, "pendente": p3Pending} {
		s, f, c := p3Session(t, 200)
		if err := s.ResetMFA(id); err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		if got := f.seen(); got[len(got)-1] != "DELETE /mfa/setup/"+id+".json" || c.calls != 1 {
			t.Fatalf("%s: rota errada: %v", name, got)
		}
		if c.body != "" {
			t.Fatalf("%s: DELETE com corpo %q", name, c.body)
		}
	}
}

// 400 (e 404 no recover) vira INVALID_INPUT; 404 no reset de MFA vira
// ACTION_UNAVAILABLE; 401/403/500 seguem sem código,
// com o status no texto, para o CoreError.kt.
func TestPhase3ErroDoServidor(t *testing.T) {
	cases := []struct {
		op     p3Op
		id     string
		status int
		code   string
	}{
		{p3Ops[0], p3Pending, 400, codeInput},
		{p3Ops[0], p3Pending, 404, codeInput},
		{p3Ops[0], p3Pending, 401, ""},
		{p3Ops[0], p3Pending, 500, ""},
		{p3Ops[1], p3Active, 400, codeInput},
		{p3Ops[1], p3Active, 403, ""},
		{p3Ops[1], p3Active, 404, codeUnavailable},
		{p3Ops[1], p3Active, 500, ""},
	}
	for _, tc := range cases {
		s, _, _ := p3Session(t, tc.status)
		err := tc.op.call(s, tc.id)
		what := tc.op.name + " " + http.StatusText(tc.status)
		if tc.code != "" {
			unitWantCode(t, err, tc.code, what)
			continue
		}
		if err == nil || p3HasCode.MatchString(err.Error()) {
			t.Fatalf("%s: esperava erro sem código, veio %v", what, err)
		}
		if !strings.Contains(err.Error(), strconv.Itoa(tc.status)) {
			t.Fatalf("%s: texto sem o status (o app não classificaria): %v", what, err)
		}
	}
}

var p3HasCode = regexp.MustCompile(`^[A-Z_]+: `)

// Registro de chamadas: UUID no caminho vira {id}; e-mail do corpo nunca aparece.
func TestPhase3CallLogMascaraUUID(t *testing.T) {
	clDrain(t)
	s, _, _ := p3Session(t, 200)
	if err := s.ResetMFA(p3Active); err != nil {
		t.Fatal(err)
	}
	if err := s.ResendInvite(p3Pending); err != nil {
		t.Fatal(err)
	}
	got := clDrain(t)
	paths := []string{}
	for _, e := range got {
		paths = append(paths, e.Method+" "+e.Path)
	}
	all := strings.Join(paths, ",")
	for _, want := range []string{"DELETE /mfa/setup/{id}.json", "POST /users/recover.json", "GET /users.json"} {
		if !strings.Contains(all, want) {
			t.Fatalf("faltou %q no registro: %v", want, paths)
		}
	}
	j, _ := json.Marshal(got)
	for _, bad := range []string{"0b1c2d3e", "example.com", "bruno"} {
		if strings.Contains(string(j), bad) {
			t.Fatalf("registro contém %q: %s", bad, j)
		}
	}
}

func TestMaskPath(t *testing.T) {
	for in, want := range map[string]string{
		"/users/0B1C2D3E-0000-4000-8000-000000000001.json":                                       "/users/{id}.json",
		"/mfa/setup/0b1c2d3e-0000-4000-8000-000000000001.json":                                   "/mfa/setup/{id}.json",
		"/setup/start/0b1c2d3e-0000-4000-8000-000000000001/0b1c2d3e-0000-4000-8000-0000000000aa": "/setup/start/{id}/{id}",
		"/users/me.json":      "/users/me.json",
		"/users.json":         "/users.json",
		"/users/abc.json":     "/users/abc.json",
		"/groups/123-45.json": "/groups/123-45.json",
	} {
		if got := maskPath(in); got != want {
			t.Fatalf("maskPath(%q) = %q, esperava %q", in, got, want)
		}
	}
}
