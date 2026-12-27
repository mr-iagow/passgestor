package core

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"net"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"
)

// CallEntry é uma chamada HTTP feita ao servidor (contrato, seção 5.5).
// Nunca guarda corpo, cabeçalhos, cookies, query string nem fragmento.
type callEntry struct {
	At         string `json:"at"` // UTC, RFC 3339 com milissegundos
	Method     string `json:"method"`
	Path       string `json:"path"`   // req.URL.Path com UUIDs trocados por {id}
	Status     int    `json:"status"` // 0 sem resposta
	DurationMs int64  `json:"durationMs"`
	Outcome    string `json:"outcome"` // ok | http_error | timeout | tls_error | network_error
}

const maxCalls = 1000

// callLog é o buffer circular do pacote, compartilhado por todas as Session.
// Cheio, descarta a entrada mais antiga.
var callLog struct {
	mu    sync.Mutex
	buf   [maxCalls]callEntry
	start int // índice da mais antiga
	n     int
}

var uuidRe = regexp.MustCompile(`(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}`)

// maskPath troca os UUIDs (usuário, grupo, token) por {id}: o registro mostra a
// rota, não quem foi afetado.
func maskPath(p string) string { return uuidRe.ReplaceAllString(p, "{id}") }

func recordCall(e callEntry) {
	callLog.mu.Lock()
	defer callLog.mu.Unlock()
	if callLog.n < maxCalls {
		callLog.buf[(callLog.start+callLog.n)%maxCalls] = e
		callLog.n++
		return
	}
	callLog.buf[callLog.start] = e
	callLog.start = (callLog.start + 1) % maxCalls
}

// DrainCalls devolve as chamadas registradas (mais antigas primeiro) em JSON
// [CallEntry] e esvazia o buffer. Vazio: "[]".
func DrainCalls() (string, error) {
	callLog.mu.Lock()
	out := make([]callEntry, callLog.n)
	for i := range out {
		out[i] = callLog.buf[(callLog.start+i)%maxCalls]
	}
	callLog.buf = [maxCalls]callEntry{}
	callLog.start, callLog.n = 0, 0
	callLog.mu.Unlock()
	return toJSON(out)
}

// callRecorder envolve o transporte HTTP e registra cada ida ao servidor
// (inclusive cada salto de redirecionamento). A duração vai até chegarem os
// cabeçalhos da resposta.
type callRecorder struct {
	next http.RoundTripper
}

func (c *callRecorder) RoundTrip(req *http.Request) (*http.Response, error) {
	start := time.Now()
	res, err := c.next.RoundTrip(req)
	e := callEntry{
		At:         start.UTC().Format("2006-01-02T15:04:05.000Z07:00"),
		Method:     req.Method,
		Path:       maskPath(req.URL.Path),
		DurationMs: time.Since(start).Milliseconds(),
	}
	switch {
	case err != nil:
		e.Outcome = callOutcome(req.Context(), err)
	case res.StatusCode >= 400:
		e.Status, e.Outcome = res.StatusCode, "http_error"
	default:
		e.Status, e.Outcome = res.StatusCode, "ok"
	}
	recordCall(e)
	return res, err
}

func callOutcome(ctx context.Context, err error) string {
	var netErr net.Error
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded) ||
		(errors.As(err, &netErr) && netErr.Timeout()) {
		return "timeout"
	}
	// Com transporte próprio (este callRecorder), o http.Client.Timeout cancela
	// por um timer (Request.Cancel, "request canceled") e o contexto pode ainda
	// não ter vencido: prazo do contexto alcançado também conta como timeout.
	if d, ok := ctx.Deadline(); ok && !time.Now().Add(10*time.Millisecond).Before(d) {
		return "timeout"
	}
	var (
		certErr    *tls.CertificateVerificationError
		unknownCA  x509.UnknownAuthorityError
		hostErr    x509.HostnameError
		invalidErr x509.CertificateInvalidError
		recordErr  tls.RecordHeaderError
		alertErr   tls.AlertError
	)
	msg := err.Error()
	if errors.As(err, &certErr) || errors.As(err, &unknownCA) || errors.As(err, &hostErr) ||
		errors.As(err, &invalidErr) || errors.As(err, &recordErr) || errors.As(err, &alertErr) ||
		strings.Contains(msg, "x509") || strings.Contains(msg, "tls:") {
		return "tls_error"
	}
	return "network_error"
}
