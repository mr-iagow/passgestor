package core

// Ponta a ponta das Fases 2 e 3 contra o Passbolt DESCARTÁVEL (scripts/e2e.ps1).
// Nunca use o da empresa. Requer:
//   PB_URL, PB_INVITE_P3 (link de ativação de um admin novo, só deste teste),
//   PB_TOKENDB (link de ativação mais recente do e-mail $1),
//   PB_TOKENS  (todos os links de ativação ativos do e-mail $1, um por linha),
//   PB_MAILQ   (fila email_queue do e-mail $1: "assunto<TAB>template" por linha).
// Também cobre o [validar] do contrato 6.4 (reenvio de convite) e ResetMFA com
// MFA de verdade. O caso "plugin de MFA desligado" fica em TestE2EMFAOff.

import (
	"context"
	"encoding/json"
	"net/url"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"

	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

func e2eLines(t *testing.T, env, email string) []string {
	t.Helper()
	out, err := exec.Command(os.Getenv(env), email).Output()
	if err != nil && len(out) == 0 {
		return nil // sem linhas (por exemplo, nenhum token ativo)
	}
	var l []string
	for _, s := range strings.Split(strings.ReplaceAll(string(out), "\r", ""), "\n") {
		if s = strings.TrimSpace(s); s != "" {
			l = append(l, s)
		}
	}
	return l
}

// rawLogin entra com a go-passbolt direto (conta não admin, sem o núcleo).
func rawLogin(t *testing.T, base, key string) (*api.Client, error) {
	t.Helper()
	c, err := api.NewClient(nil, "", base, key, pass)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := c.Login(ctx); err != nil {
		return c, err
	}
	_, err = c.GetMe(ctx)
	return c, err
}

// mfaEnabled lê is_mfa_enabled do usuário pela visão do admin.
func mfaEnabled(t *testing.T, s *Session, id string) bool {
	t.Helper()
	res, err := s.client.DoCustomRequestV5(context.Background(), "GET", "/users/"+id+".json", nil, nil)
	if err != nil {
		t.Fatal("ler usuário:", err)
	}
	var u struct {
		MFA *bool `json:"is_mfa_enabled"`
	}
	if err := json.Unmarshal(res.Body, &u); err != nil || u.MFA == nil {
		t.Fatalf("is_mfa_enabled ausente (%v)", err)
	}
	return *u.MFA
}

func TestE2EFase3(t *testing.T) {
	base, invite := os.Getenv("PB_URL"), os.Getenv("PB_INVITE_P3")
	for _, v := range []string{"PB_TOKENDB", "PB_TOKENS", "PB_MAILQ"} {
		if os.Getenv(v) == "" {
			invite = ""
		}
	}
	if base == "" || invite == "" {
		t.Skip("defina PB_URL, PB_INVITE_P3, PB_TOKENDB, PB_TOKENS e PB_MAILQ (scripts/e2e.ps1)")
	}
	ctx := context.Background()
	key := activate(t, base, invite)
	s, err := connect(t, base, key)
	must(t, err, "login do admin da Fase 3")
	defer s.Close()
	_, _ = DrainCalls()

	// ---- Fase 2: Me, HealthCheck, registro de chamadas ----
	mj, err := s.Me()
	must(t, err, "me()")
	var me userView
	must(t, json.Unmarshal([]byte(mj), &me), "ler me()")
	if me.Email != "admin3@example.com" || me.Role != "admin" || me.Status != "active" || me.ID == "" {
		t.Fatalf("me() errado: %+v", me)
	}
	hj, err := s.HealthCheck()
	must(t, err, "healthcheck")
	var h healthView
	must(t, json.Unmarshal([]byte(hj), &h), "ler healthcheck")
	if h.Application == "" || h.Database == "" || h.GPG == "" || h.CheckedAt == "" {
		t.Fatalf("healthcheck incompleto: %s", hj)
	}
	t.Logf("healthcheck: application=%s database=%s gpg=%s ssl=%s smtp=%s", h.Application, h.Database, h.GPG, h.SSL, h.SMTP)
	calls, err := DrainCalls()
	must(t, err, "drainCalls")
	if !strings.Contains(calls, `"path":"/healthcheck.json"`) || strings.Contains(calls, "@example.com") || uuidRe.MatchString(calls) {
		t.Fatal("registro de chamadas inesperado:", calls)
	}
	t.Log("OK registro de chamadas só com rotas, sem e-mail nem UUID")

	// ---- Fase 3: modo leitura ----
	did, err := func() (string, error) {
		s.SetReadOnly(false)
		defer s.SetReadOnly(true)
		return s.InviteUser("dora@example.com", "Dora", "Teste", "user")
	}()
	must(t, err, "convidar pendente")
	refused(t, s.ResendInvite(did), codeReadOnly, "reenviar em modo leitura")
	refused(t, s.ResetMFA(did), codeReadOnly, "redefinir MFA em modo leitura")
	s.SetReadOnly(false)

	// ---- [validar] 6.4: reenvio de convite ----
	tok0 := e2eLines(t, "PB_TOKENS", "dora@example.com")
	mail0 := e2eLines(t, "PB_MAILQ", "dora@example.com")
	if len(tok0) != 1 || len(mail0) != 1 {
		t.Fatalf("convite: esperava 1 token e 1 e-mail, veio %d e %d", len(tok0), len(mail0))
	}
	must(t, s.ResendInvite(did), "reenviar convite")
	tok1 := e2eLines(t, "PB_TOKENS", "dora@example.com")
	mail1 := e2eLines(t, "PB_MAILQ", "dora@example.com")
	if len(tok1) != 2 || tok1[0] != tok0[0] || tok1[1] == tok0[0] {
		t.Fatalf("reenvio: esperava o token antigo mais um novo, veio %d tokens", len(tok1))
	}
	if len(mail1) != 2 {
		t.Fatalf("reenvio: esperava 2 e-mails na fila, veio %d", len(mail1))
	}
	t.Logf("OK reenvio gerou token novo (o antigo continua ativo) e e-mail novo na fila: %q (primeiro: %q)", mail1[1], mail1[0])
	if strings.TrimSpace(e2eLines(t, "PB_TOKENDB", "dora@example.com")[0]) != tok1[1] {
		t.Fatal("PB_TOKENDB deveria devolver o token mais novo")
	}
	// O link ANTIGO ainda ativa a conta (contrato 6.4: os dois valem até expirar).
	doraKey := activate(t, base, tok1[0])
	if u := find(t, s, "dora@example.com"); u.Status != "active" {
		t.Fatalf("deveria estar ativa: %+v", u)
	}
	t.Logf("OK link antigo ativou a conta; tokens ativos depois da ativação: %d", len(e2eLines(t, "PB_TOKENS", "dora@example.com")))
	mailA := len(e2eLines(t, "PB_MAILQ", "dora@example.com"))
	refused(t, s.ResendInvite(did), codeNotPending, "reenviar a ativo")
	if n := len(e2eLines(t, "PB_MAILQ", "dora@example.com")); n != mailA {
		t.Fatalf("reenvio recusado (ativo) não deveria gerar e-mail: %d -> %d", mailA, n)
	}
	refused(t, s.ResendInvite(me.ID), codeSelf, "reenviar a si mesmo")
	refused(t, s.ResendInvite("00000000-0000-4000-8000-000000000000"), codeInput, "reenviar a id inexistente")

	// ---- ResetMFA sem MFA configurado: sucesso ----
	if mfaEnabled(t, s, did) {
		t.Fatal("Dora não deveria ter MFA")
	}
	must(t, s.ResetMFA(did), "redefinir MFA de quem não tem")

	// ---- ResetMFA com MFA TOTP de verdade ----
	_, err = s.client.DoCustomRequestV5(ctx, "POST", "/mfa/settings.json", map[string]any{"providers": []string{"totp"}}, nil)
	must(t, err, "ligar TOTP na organização")
	dc, err := rawLogin(t, base, doraKey)
	must(t, err, "login da Dora sem MFA")
	res, err := dc.DoCustomRequestV5(ctx, "GET", "/mfa/setup/totp.json", nil, nil)
	must(t, err, "Dora inicia cadastro TOTP")
	var setup struct {
		URI string `json:"otpProvisioningUri"`
	}
	must(t, json.Unmarshal(res.Body, &setup), "ler cadastro")
	pu, err := url.Parse(setup.URI)
	must(t, err, "ler URI")
	code, err := helper.GenerateOTPCode(pu.Query().Get("secret"), time.Now())
	must(t, err, "gerar código")
	_, err = dc.DoCustomRequestV5(ctx, "POST", "/mfa/setup/totp.json", map[string]string{"otpProvisioningUri": setup.URI, "totp": code}, nil)
	must(t, err, "Dora cadastra TOTP")
	_ = dc.Logout(ctx)
	if !mfaEnabled(t, s, did) {
		t.Fatal("Dora deveria ter MFA")
	}
	if _, err := rawLogin(t, base, doraKey); err == nil {
		t.Fatal("login sem código deveria pedir MFA")
	}
	t.Log("OK Dora com MFA: login sem código barrado")
	mailM := len(e2eLines(t, "PB_MAILQ", "dora@example.com"))
	must(t, s.ResetMFA(did), "redefinir MFA da Dora")
	if m := e2eLines(t, "PB_MAILQ", "dora@example.com"); len(m) != mailM+1 || !strings.Contains(m[len(m)-1], "mfa_user_settings_reset_admin") {
		t.Fatalf("redefinir MFA deveria avisar a usuária por e-mail: %q", m)
	}
	if mfaEnabled(t, s, did) {
		t.Fatal("MFA deveria ter sido apagado")
	}
	dc, err = rawLogin(t, base, doraKey)
	must(t, err, "Dora entra sem MFA depois da redefinição")
	_ = dc.Logout(ctx)
	refused(t, s.ResetMFA(me.ID), codeSelf, "redefinir o próprio MFA")
	_, err = s.client.DoCustomRequestV5(ctx, "POST", "/mfa/settings.json", map[string]any{"providers": []string{}}, nil)
	must(t, err, "desligar TOTP na organização")

	// ---- Suspenso: ResendInvite recusado sem e-mail novo ----
	must(t, s.Suspend(did), "suspender")
	mailS := len(e2eLines(t, "PB_MAILQ", "dora@example.com"))
	refused(t, s.ResendInvite(did), codeNotPending, "reenviar a suspenso")
	if n := len(e2eLines(t, "PB_MAILQ", "dora@example.com")); n != mailS {
		t.Fatalf("reenvio recusado (suspenso) não deveria gerar e-mail: %d -> %d", mailS, n)
	}
	t.Log("OK recusas (ativo, suspenso) não geraram e-mail")
	must(t, s.Reactivate(did), "reativar")
	must(t, s.Logout(), "logoff")
}

// TestE2EMFAOff: [validar] 6.4, DELETE /mfa/setup/{id}.json com o plugin de MFA
// desligado. scripts/e2e.ps1 recria o container com test/e2e/compose.mfa-off.yml.
func TestE2EMFAOff(t *testing.T) {
	base, invite := os.Getenv("PB_URL"), os.Getenv("PB_INVITE")
	if os.Getenv("PB_MFA_OFF") == "" || base == "" || invite == "" {
		t.Skip("defina PB_MFA_OFF, PB_URL e PB_INVITE (servidor com o plugin de MFA desligado)")
	}
	ctx := context.Background()
	key := activate(t, base, invite)
	s, err := connect(t, base, key)
	must(t, err, "login com o plugin de MFA desligado")
	defer s.Close()
	s.SetReadOnly(false)
	l, err := s.ListUsers()
	must(t, err, "listar")
	var users []userView
	must(t, json.Unmarshal([]byte(l), &users), "ler lista")
	var other string
	for _, u := range users {
		if u.ID != s.me && u.Status == "active" {
			other = u.ID
			break
		}
	}
	if other == "" {
		t.Fatal("sem outro usuário ativo para o teste")
	}
	// Resposta crua da rota, para registrar no contrato.
	r, res, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, "DELETE", "/mfa/setup/"+other+".json", nil, nil)
	status, ctype := 0, ""
	if r != nil {
		status, ctype = r.StatusCode, r.Header.Get("Content-Type")
		_ = r.Body.Close()
	}
	msg := ""
	if res != nil {
		msg = res.Header.Message
	}
	t.Logf("DELETE /mfa/setup/{id}.json com plugin desligado: status=%d content-type=%q mensagem=%q err=%v", status, ctype, msg, err)
	refused(t, s.ResetMFA(other), codeUnavailable, "redefinir MFA com plugin desligado")
	must(t, s.Logout(), "logoff")
}
