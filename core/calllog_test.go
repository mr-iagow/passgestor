package core

// Registro de chamadas à API (contrato 5.5). O buffer é do pacote: cada teste
// esvazia antes de começar. Não usar t.Parallel aqui.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

func clDrain(t *testing.T) []callEntry {
	t.Helper()
	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	var out []callEntry
	if err := json.Unmarshal([]byte(j), &out); err != nil {
		t.Fatalf("JSON inválido: %v\n%s", err, j)
	}
	return out
}

func TestCallLogRegistraChamada(t *testing.T) {
	clDrain(t)
	f := unitServer(t, map[string]http.HandlerFunc{
		"GET /users.json": func(w http.ResponseWriter, r *http.Request) {
			time.Sleep(20 * time.Millisecond)
			unitWriteAPI(w, "success", 200, []any{})
		},
		"PUT /users/abc.json": func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusBadRequest)
			unitWriteAPI(w, "error", 400, nil)
		},
	})
	s, err := NewSession(f.srv.URL, unitUserKey.private, unitPassphrase)
	if err != nil {
		t.Fatal(err)
	}
	s.loggedIn = true
	before := time.Now().UTC()
	if _, err := s.ListUsers(); err != nil {
		t.Fatal(err)
	}
	if err := s.Reactivate("x"); err == nil { // somente leitura: sem rede
		t.Fatal("esperava READ_ONLY")
	}
	s.SetReadOnly(false)
	_ = s.put(context.Background(), "abc", map[string]any{"passphrase": "NAO-PODE-APARECER"}) // 400

	got := clDrain(t)
	if len(got) != 2 {
		t.Fatalf("esperava 2 chamadas, veio %d: %+v", len(got), got)
	}
	e := got[0]
	if e.Method != "GET" || e.Path != "/users.json" || e.Status != 200 || e.Outcome != "ok" {
		t.Fatalf("entrada errada: %+v", e)
	}
	if e.DurationMs < 15 {
		t.Fatalf("duração %dms, esperava >= 20ms", e.DurationMs)
	}
	at, err := time.Parse("2006-01-02T15:04:05.000Z07:00", e.At)
	if err != nil || !strings.HasSuffix(e.At, "Z") || len(e.At) != len("2026-12-27T10:00:00.123Z") {
		t.Fatalf("at fora do formato RFC 3339 UTC com ms: %q", e.At)
	}
	if at.Before(before.Add(-time.Second)) || at.After(time.Now().Add(time.Second)) {
		t.Fatalf("at fora do intervalo: %v", at)
	}
	if e2 := got[1]; e2.Method != "PUT" || e2.Path != "/users/abc.json" || e2.Status != 400 || e2.Outcome != "http_error" {
		t.Fatalf("entrada do PUT errada: %+v", e2)
	}
}

// Query, fragmento, cabeçalhos, cookies e corpo nunca vão para o registro.
func TestCallLogSemDadosSensiveis(t *testing.T) {
	clDrain(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.SetCookie(w, &http.Cookie{Name: "passbolt_session", Value: "COOKIE-RESPOSTA"})
		_, _ = w.Write([]byte(`{"segredo":"CORPO-RESPOSTA"}`))
	}))
	defer srv.Close()
	c := &http.Client{Transport: &callRecorder{next: http.DefaultTransport}}
	req, _ := http.NewRequest("POST", srv.URL+"/auth/login.json?api-version=v2&contain[LastLoggedIn]=1&token=QUERY-SECRETA#frag-secreto",
		strings.NewReader(`{"passphrase":"PASSPHRASE-SECRETA"}`))
	req.Header.Set("Cookie", "passbolt_session=COOKIE-SECRETO")
	req.Header.Set("X-GPGAuth-User-Auth-Token", "TOKEN-SECRETO")
	res, err := c.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()

	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	for _, bad := range []string{"api-version", "contain", "QUERY", "frag", "?", "#", "COOKIE", "passphrase", "PASSPHRASE",
		"TOKEN", "CORPO", "segredo", "127.0.0.1", "http"} {
		if strings.Contains(j, bad) {
			t.Fatalf("registro contém %q: %s", bad, j)
		}
	}
	if !strings.Contains(j, `"path":"/auth/login.json"`) || !strings.Contains(j, `"method":"POST"`) {
		t.Fatalf("registro sem caminho/método: %s", j)
	}
}

func TestCallLogPortaFechada(t *testing.T) {
	clDrain(t)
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
	if _, err := s.ServerFingerprint(); err == nil {
		t.Fatal("esperava erro de rede")
	}
	got := clDrain(t)
	if len(got) != 1 || got[0].Status != 0 || got[0].Outcome != "network_error" || got[0].Path != "/auth/verify.json" {
		t.Fatalf("esperava 1 network_error com status 0: %+v", got)
	}
}

func TestCallLogTimeoutETLS(t *testing.T) {
	clDrain(t)
	block := make(chan struct{})
	slow := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-block:
		case <-r.Context().Done():
		}
	}))
	defer slow.Close()
	defer close(block)
	c := &http.Client{Timeout: 50 * time.Millisecond, Transport: &callRecorder{next: http.DefaultTransport}}
	if _, err := c.Get(slow.URL + "/lento.json"); err == nil {
		t.Fatal("esperava timeout")
	}

	// Certificado autoassinado do httptest sem confiar nele: erro de TLS.
	tlsSrv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	defer tlsSrv.Close()
	c = &http.Client{Transport: &callRecorder{next: http.DefaultTransport}}
	if _, err := c.Get(tlsSrv.URL + "/seguro.json"); err == nil {
		t.Fatal("esperava erro de certificado")
	}

	got := clDrain(t)
	if len(got) != 2 || got[0].Outcome != "timeout" || got[0].Status != 0 || got[1].Outcome != "tls_error" || got[1].Status != 0 {
		t.Fatalf("esperava timeout e tls_error: %+v", got)
	}
	if callOutcome(context.Background(), errors.New("x509: certificate signed by unknown authority")) != "tls_error" {
		t.Fatal("texto x509 deveria ser tls_error")
	}
	if callOutcome(context.Background(), context.DeadlineExceeded) != "timeout" {
		t.Fatal("deadline deveria ser timeout")
	}
}

func TestCallLogLimiteEDrain(t *testing.T) {
	clDrain(t)
	j, err := DrainCalls()
	if err != nil || j != "[]" {
		t.Fatalf("vazio deve ser [], veio %q (%v)", j, err)
	}
	total := maxCalls + 234
	for i := 0; i < total; i++ {
		recordCall(callEntry{Method: "GET", Path: fmt.Sprintf("/c/%d", i), Outcome: "ok"})
	}
	got := clDrain(t)
	if len(got) != maxCalls {
		t.Fatalf("buffer com %d entradas, máximo %d", len(got), maxCalls)
	}
	// Mantém as mais recentes, em ordem.
	for i, e := range got {
		if want := fmt.Sprintf("/c/%d", total-maxCalls+i); e.Path != want {
			t.Fatalf("posição %d: %s, esperava %s", i, e.Path, want)
		}
	}
	if j, _ := DrainCalls(); j != "[]" {
		t.Fatalf("DrainCalls não esvaziou: %s", j)
	}
}

func TestCallLogConcorrencia(t *testing.T) {
	clDrain(t)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	defer srv.Close()
	c := &http.Client{Transport: &callRecorder{next: http.DefaultTransport}}
	var wg sync.WaitGroup
	var mu sync.Mutex
	drained := 0
	for g := 0; g < 8; g++ {
		wg.Add(2)
		go func() {
			defer wg.Done()
			for i := 0; i < 25; i++ {
				if res, err := c.Get(srv.URL + "/x.json"); err == nil {
					res.Body.Close()
				}
			}
		}()
		go func() {
			defer wg.Done()
			for i := 0; i < 10; i++ {
				j, _ := DrainCalls()
				var out []callEntry
				_ = json.Unmarshal([]byte(j), &out)
				mu.Lock()
				drained += len(out)
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	drained += len(clDrain(t))
	if drained != 8*25 {
		t.Fatalf("registradas %d, esperava %d", drained, 8*25)
	}
}
