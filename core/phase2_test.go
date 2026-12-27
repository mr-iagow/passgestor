package core

// Fase 2: Me() e HealthCheck() contra servidor falso (httptest).

import (
	"encoding/json"
	"net/http"
	"reflect"
	"sort"
	"strings"
	"testing"
	"time"
)

// p2Session: sessão "logada" como meID apontando para o servidor falso
// (o login real exige GPGAuth; aqui só as chamadas da Fase 2).
func p2Session(t *testing.T, extra map[string]http.HandlerFunc, meID string) (*Session, *unitFakeServer) {
	t.Helper()
	f := unitServer(t, extra)
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn, s.me = true, meID
	return s, f
}

func TestPhase2SemLogin(t *testing.T) {
	s := &Session{readOnly: true}
	_, err := s.Me()
	unitWantCode(t, err, codeNoSession, "Me")
	_, err = s.HealthCheck()
	unitWantCode(t, err, codeNoSession, "HealthCheck")
}

var p2Users = func(w http.ResponseWriter, r *http.Request) {
	unitWriteAPI(w, "success", 200, []map[string]any{
		{"id": "u1", "username": "bruno@example.com", "active": true,
			"profile": map[string]string{"first_name": "Bruno", "last_name": "Lima"}, "role": map[string]string{"name": "user"}},
		{"id": "u2", "username": "ana@example.com", "active": true, "last_logged_in": "2026-12-26T17:40:00+00:00",
			"profile": map[string]string{"first_name": "Ana", "last_name": "Souza"}, "role": map[string]string{"name": "admin"}},
	})
}

func TestPhase2Me(t *testing.T) {
	s, f := p2Session(t, map[string]http.HandlerFunc{"GET /users.json": p2Users}, "u2")
	j, err := s.Me()
	if err != nil {
		t.Fatal(err)
	}
	var got map[string]any
	if err := json.Unmarshal([]byte(j), &got); err != nil {
		t.Fatalf("JSON inválido: %v\n%s", err, j)
	}
	keys := make([]string, 0, len(got))
	for k := range got {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	if want := []string{"email", "firstName", "id", "lastLogin", "lastName", "role", "status"}; !reflect.DeepEqual(keys, want) {
		t.Fatalf("chaves %v, contrato pede %v", keys, want)
	}
	want := map[string]any{"id": "u2", "email": "ana@example.com", "firstName": "Ana", "lastName": "Souza",
		"role": "admin", "status": "active", "lastLogin": "2026-12-26T17:40:00+00:00"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("Me:\n got %v\nwant %v", got, want)
	}
	if !strings.Contains(strings.Join(f.seen(), ","), "GET /users.json") {
		t.Fatal("não chamou /users.json")
	}
}

// Usuário logado fora da listagem: cai para /users/me.json.
func TestPhase2MeFallbackGetMe(t *testing.T) {
	s, _ := p2Session(t, map[string]http.HandlerFunc{
		"GET /users.json": func(w http.ResponseWriter, r *http.Request) { unitWriteAPI(w, "success", 200, []any{}) },
		"GET /users/me.json": func(w http.ResponseWriter, r *http.Request) {
			unitWriteAPI(w, "success", 200, map[string]any{"id": "u9", "username": "eu@example.com", "active": true,
				"role": map[string]string{"name": "admin"}})
		},
	}, "u9")
	j, err := s.Me()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(j, `"id":"u9"`) || !strings.Contains(j, `"role":"admin"`) {
		t.Fatalf("fallback GetMe: %s", j)
	}
}

func p2Health(body any) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) { unitWriteAPI(w, "success", 200, body) }
}

func p2HealthyBody() map[string]any {
	return map[string]any{
		"ssl":          map[string]any{"peerValid": true, "hostValid": true, "notSelfSigned": true, "info": "certificado ok"},
		"application":  map[string]any{"latestVersion": true, "sslForce": true, "schema": true, "info": map[string]any{"remoteVersion": "5.0.0"}},
		"core":         map[string]any{"cache": true, "debugDisabled": true, "fullBaseUrl": true},
		"environment":  map[string]any{"phpVersion": true, "tmpWritable": true},
		"database":     map[string]any{"connect": true, "supportedBackend": true, "tablesCount": true, "info": map[string]any{"tablesCount": 30}},
		"gpg":          map[string]any{"lib": true, "gpgKey": true, "canEncrypt": true},
		"smtpSettings": map[string]any{"isEnabled": true, "errorMessage": nil, "source": "db"},
	}
}

func p2DecodeHealth(t *testing.T, j string) healthView {
	t.Helper()
	var h healthView
	if err := json.Unmarshal([]byte(j), &h); err != nil {
		t.Fatalf("JSON inválido: %v\n%s", err, j)
	}
	at, err := time.Parse(time.RFC3339, h.CheckedAt)
	if err != nil || !strings.HasSuffix(h.CheckedAt, "Z") || time.Since(at) > time.Minute {
		t.Fatalf("checkedAt fora do formato RFC 3339 UTC: %q", h.CheckedAt)
	}
	var m map[string]any
	_ = json.Unmarshal([]byte(j), &m)
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	if want := []string{"application", "checkedAt", "database", "details", "gpg", "smtp", "ssl"}; !reflect.DeepEqual(keys, want) {
		t.Fatalf("chaves %v, contrato pede %v", keys, want)
	}
	return h
}

func TestPhase2HealthSaudavel(t *testing.T) {
	s, f := p2Session(t, map[string]http.HandlerFunc{"GET /healthcheck.json": p2Health(p2HealthyBody())}, "u2")
	j, err := s.HealthCheck()
	if err != nil {
		t.Fatal(err)
	}
	h := p2DecodeHealth(t, j)
	if h.Application != "ok" || h.Database != "ok" || h.GPG != "ok" || h.SSL != "ok" || h.SMTP != "ok" {
		t.Fatalf("tudo deveria estar ok: %s", j)
	}
	if len(h.Details) != 0 {
		t.Fatalf("sem detalhes quando tudo ok: %v", h.Details)
	}
	if !strings.Contains(strings.Join(f.seen(), ","), "GET /healthcheck.json") {
		t.Fatal("não chamou /healthcheck.json")
	}
}

func TestPhase2HealthAlertasEFalhas(t *testing.T) {
	b := p2HealthyBody()
	b["ssl"] = map[string]any{"peerValid": true, "hostValid": true, "notSelfSigned": false} // warn
	b["database"] = map[string]any{"connect": false, "tablesCount": true}                   // fail
	b["core"] = map[string]any{"cache": true, "debugDisabled": false}                       // warn (application)
	b["smtpSettings"] = map[string]any{"isEnabled": true, "errorMessage": "falhou"}         // fail
	delete(b, "gpg")                                                                        // unknown
	s, _ := p2Session(t, map[string]http.HandlerFunc{"GET /healthcheck.json": p2Health(b)}, "u2")
	j, err := s.HealthCheck()
	if err != nil {
		t.Fatal(err)
	}
	h := p2DecodeHealth(t, j)
	got := map[string]string{"application": h.Application, "database": h.Database, "gpg": h.GPG, "ssl": h.SSL, "smtp": h.SMTP}
	want := map[string]string{"application": "warn", "database": "fail", "gpg": "unknown", "ssl": "warn", "smtp": "fail"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("status %v, esperava %v", got, want)
	}
	wantDetails := map[string]string{
		"application": "warn: debugDisabled",
		"database":    "fail: connect",
		"ssl":         "warn: notSelfSigned",
		"smtp":        "fail: errorMessage",
	}
	if !reflect.DeepEqual(h.Details, wantDetails) {
		t.Fatalf("details %v, esperava %v", h.Details, wantDetails)
	}
}

// Nada sensível que o servidor mande (senha SMTP, caminhos de chave, URLs,
// texto de erro livre) aparece no JSON devolvido.
func TestPhase2HealthSemCamposSensiveis(t *testing.T) {
	b := p2HealthyBody()
	b["smtpSettings"] = map[string]any{"isEnabled": true, "password": "SEGREDO-SMTP-123", "username": "smtp-user@example.com",
		"errorMessage": "auth falhou com SEGREDO-SMTP-123", "host": "smtp.interno.example.com"}
	b["gpg"] = map[string]any{"lib": true, "gpgKey": false, "info": map[string]any{
		"gpgHome": "/var/lib/passbolt/.gnupg", "gpgKeyPrivate": "/etc/passbolt/gpg/serverkey_private.asc"}}
	b["core"] = map[string]any{"cache": true, "info": map[string]any{"fullBaseUrl": "https://interno.example.com"}}
	b["configFile"] = map[string]any{"app": true, "passbolt": true, "info": map[string]any{"datasource": "mysql://root:SEGREDO-DB@db"}}
	s, _ := p2Session(t, map[string]http.HandlerFunc{"GET /healthcheck.json": p2Health(b)}, "u2")
	j, err := s.HealthCheck()
	if err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{"SEGREDO", "smtp-user", "smtp.interno", "/etc/", "/var/", "serverkey", "gnupg", "interno.example", "mysql", "auth falhou"} {
		if strings.Contains(j, bad) {
			t.Fatalf("JSON devolvido contém %q: %s", bad, j)
		}
	}
	h := p2DecodeHealth(t, j)
	if h.SMTP != "fail" || h.GPG != "fail" || h.Details["gpg"] != "fail: gpgKey" {
		t.Fatalf("status inesperado: %s", j)
	}
}

func TestPhase2HealthIndisponivel(t *testing.T) {
	cases := map[string]http.HandlerFunc{
		"403 JSON": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusForbidden)
			unitWriteAPI(w, "error", 403, nil)
		},
		"404 HTML": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusNotFound)
			_, _ = w.Write([]byte("<html>not found</html>"))
		},
		"404 JSON": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusNotFound)
			unitWriteAPI(w, "error", 404, nil)
		},
		"200 HTML":             func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write([]byte("<html>ok</html>")) },
		"corpo lista":          p2Health([]any{"a", "b"}),
		"corpo texto":          p2Health("tudo certo"),
		"objeto sem nada útil": p2Health(map[string]any{"foo": map[string]any{"bar": true}, "ssl": "sim"}),
		"seções sem booleanos": p2Health(map[string]any{"ssl": map[string]any{"peerValid": "yes"}, "database": map[string]any{}}),
	}
	for name, h := range cases {
		s, _ := p2Session(t, map[string]http.HandlerFunc{"GET /healthcheck.json": h}, "u2")
		_, err := s.HealthCheck()
		unitWantCode(t, err, codeHealth, name)
	}
}

// 401 (sessão expirada) continua sem código, para o app voltar ao Login.
func TestPhase2Health401SemCodigo(t *testing.T) {
	s, _ := p2Session(t, map[string]http.HandlerFunc{"GET /healthcheck.json": func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnauthorized)
		unitWriteAPI(w, "error", 401, nil)
	}}, "u2")
	_, err := s.HealthCheck()
	if err == nil || !strings.Contains(err.Error(), "401") || strings.HasPrefix(err.Error(), codeHealth) {
		t.Fatalf("esperava erro sem código com 401, veio %v", err)
	}
}
