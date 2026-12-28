package core

// Teste de ponta a ponta contra um Passbolt DESCARTÁVEL. Nunca use o da empresa.
// Requer PB_URL, PB_INVITE (link de ativação de um admin novo) e PB_TOKENDB
// (comando que imprime o link de ativação do usuário dado em $1).

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"strings"
	"testing"

	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

const pass = "frase-somente-de-teste"

func activate(t *testing.T, base, link string) string {
	t.Helper()
	uid, token, err := helper.ParseInviteURL(strings.TrimSpace(link))
	if err != nil {
		t.Fatal(err)
	}
	c, err := api.NewClient(nil, "", base, "", "")
	if err != nil {
		t.Fatal(err)
	}
	key, err := helper.SetupAccount(context.Background(), c, uid, token, pass)
	if err != nil {
		t.Fatal("ativação:", err)
	}
	return key
}

func must(t *testing.T, err error, what string) {
	t.Helper()
	if err != nil {
		t.Fatal(what+":", err)
	}
	t.Log("OK", what)
}

func refused(t *testing.T, err error, code, what string) {
	t.Helper()
	if err == nil || !strings.HasPrefix(err.Error(), code) {
		t.Fatalf("%s: esperava %s, veio %v", what, code, err)
	}
	t.Log("OK", what, "->", code)
}

func find(t *testing.T, s *Session, email string) userView {
	t.Helper()
	j, err := s.ListUsers()
	if err != nil {
		t.Fatal(err)
	}
	var l []userView
	if err := json.Unmarshal([]byte(j), &l); err != nil {
		t.Fatal(err)
	}
	for _, u := range l {
		if u.Email == email {
			return u
		}
	}
	return userView{}
}

func connect(t *testing.T, base, key string) (*Session, error) {
	t.Helper()
	s, err := NewSession(base, key, pass)
	if err != nil {
		t.Fatal(err)
	}
	fp, err := s.ServerFingerprint()
	if err != nil {
		t.Fatal(err)
	}
	return s, s.Login(fp, "")
}

func TestE2E(t *testing.T) {
	base, invite, tokens := os.Getenv("PB_URL"), os.Getenv("PB_INVITE"), os.Getenv("PB_TOKENDB")
	if base == "" || invite == "" || tokens == "" {
		t.Skip("defina PB_URL, PB_INVITE e PB_TOKENDB")
	}
	link := func(email string) string {
		out, err := exec.Command(tokens, email).Output()
		if err != nil {
			t.Fatal(err)
		}
		return string(out)
	}
	adminKey := activate(t, base, invite)

	_, err := NewSession("http://pass.example.com", adminKey, pass)
	refused(t, err, codeInsecure, "http fora do localhost")
	_, err = NewSession(base, adminKey, "errada")
	refused(t, err, codeKey, "passphrase errada")
	bad, err := NewSession(base, adminKey, pass)
	must(t, err, "abrir chave")
	refused(t, bad.Login(strings.Repeat("0", 40), ""), codeServer, "impressão digital errada")
	_, err = bad.ListUsers()
	refused(t, err, codeNoSession, "listar sem login")

	s, err := connect(t, base, adminKey)
	must(t, err, "login do admin")
	me := find(t, s, "admin@example.com")
	if me.Role != "admin" || me.Status != "active" {
		t.Fatalf("admin listado errado: %+v", me)
	}

	_, err = s.InviteUser("bruno@example.com", "Bruno", "Teste", "user")
	refused(t, err, codeReadOnly, "convite em modo leitura")
	s.SetReadOnly(false)
	_, err = s.InviteUser("sem-arroba", "A", "B", "user")
	refused(t, err, codeInput, "e-mail inválido")
	_, err = s.InviteUser("x@example.com", "A", "B", "guest")
	refused(t, err, codeRole, "papel guest")

	bid, err := s.InviteUser("bruno@example.com", "Bruno", "Teste", "user")
	must(t, err, "convidar")
	if u := find(t, s, "bruno@example.com"); u.ID != bid || u.Status != "pending" || u.Role != "user" {
		t.Fatalf("pendente errado: %+v", u)
	}
	brunoKey := activate(t, base, link("bruno@example.com"))
	if u := find(t, s, "bruno@example.com"); u.Status != "active" {
		t.Fatalf("deveria estar ativo: %+v", u)
	}
	t.Log("OK pendente -> ativo")

	_, err = connect(t, base, brunoKey)
	refused(t, err, codeNotAdmin, "login de não admin")

	must(t, s.UpdateUser(bid, "Bruninho", "", ""), "editar só o nome")
	if u := find(t, s, "bruno@example.com"); u.FirstName != "Bruninho" || u.LastName != "Teste" || u.Role != "user" {
		t.Fatalf("edição errada: %+v", u)
	}

	must(t, s.Suspend(bid), "suspender")
	if u := find(t, s, "bruno@example.com"); u.Status != "suspended" {
		t.Fatalf("deveria estar suspenso: %+v", u)
	}
	_, err = connect(t, base, brunoKey)
	refused(t, err, codeRefused, "suspenso não autentica")
	must(t, s.Reactivate(bid), "reativar")
	if u := find(t, s, "bruno@example.com"); u.Status != "active" {
		t.Fatalf("deveria estar ativo: %+v", u)
	}
	_, err = connect(t, base, brunoKey)
	refused(t, err, codeNotAdmin, "reativado volta a autenticar")

	refused(t, s.Suspend(me.ID), codeSelf, "suspender a si mesmo")
	refused(t, s.UpdateUser(me.ID, "", "", "user"), codeSelf, "rebaixar a si mesmo")
	refused(t, s.DeleteUser(me.ID, me.Email), codeSelf, "excluir a si mesmo")

	must(t, s.UpdateUser(bid, "", "", "admin"), "promover a admin")
	b, err := connect(t, base, brunoKey)
	must(t, err, "novo admin faz login")
	_ = b.Logout()
	must(t, s.UpdateUser(bid, "", "", "user"), "voltar a user")

	// Bloqueio: Bruno como único gerente de um grupo com outro membro.
	ctx := context.Background()
	g, err := s.client.CreateGroup(ctx, api.Group{Name: "NOC", GroupUsers: []api.GroupMembership{
		{UserID: bid, IsAdmin: true}, {UserID: me.ID}}})
	must(t, err, "criar grupo de teste")
	groups, err := s.ListGroups()
	must(t, err, "listar grupos")
	if !strings.Contains(groups, `"name":"NOC"`) || !strings.Contains(groups, `"userId":"`+bid+`","manager":true`) {
		t.Fatal("grupo errado:", groups)
	}
	chk, err := s.CheckDelete(bid)
	must(t, err, "simular exclusão")
	if chk != `{"deletable":false,"reasons":["group_manager"],"groups":[{"id":"`+g.ID+`","name":"NOC"}],"resourceCount":0,"folderCount":0}` {
		t.Fatal("simulação errada:", chk)
	}
	t.Log("OK exclusão bloqueada:", chk)
	refused(t, s.DeleteUser(bid, "bruno@example.com"), codeDeleteBlocked, "excluir o gerente único")
	t.Log("OK o núcleo recusou excluir o gerente único (dry-run antes do DELETE)")

	cid, err := s.InviteUser("carla@example.com", "Carla", "Teste", "user")
	must(t, err, "convidar segundo usuário")
	chk, err = s.CheckDelete(cid)
	must(t, err, "simular exclusão livre")
	if chk != `{"deletable":true,"reasons":[],"groups":[],"resourceCount":0,"folderCount":0}` {
		t.Fatal(chk)
	}
	refused(t, s.DeleteUser(cid, "outro@example.com"), codeConfirm, "confirmação errada")
	must(t, s.DeleteUser(cid, "carla@example.com"), "excluir")
	if find(t, s, "carla@example.com").ID != "" {
		t.Fatal("ainda aparece na lista")
	}
	t.Log("OK excluído sumiu da lista")

	must(t, s.Logout(), "logoff")
	_, err = s.ListUsers()
	refused(t, err, codeNoSession, "depois do logoff")
}
