package core

// Ponta a ponta do núcleo da Fase 6 (contrato 12.1) no Passbolt CE 5.10
// DESCARTÁVEL do Docker local (scripts/e2e.ps1). Nunca use o da empresa. Roda
// logo depois de TestE2EFase5, no mesmo processo: usa as chaves e ids de
// fase4Seed (só na memória). Sozinho, pula. Requer PB_URL (só loopback) e
// PB_TOKENDB (links de ativação dos usuários novos).
//
// A fachada Session escreve; a leitura independente e as escritas "cruas" usam
// clientes go-passbolt separados (fora do registro de chamadas), para ver o que
// o servidor faz nos casos que o núcleo barra antes ([validar] da 12.1). Os
// corpos dos dry-runs são registrados só como forma (chaves e tamanhos de
// lista), nunca valores. Todos os segredos são fictícios.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"os/exec"
	"sort"
	"strings"
	"testing"

	"github.com/google/uuid"
	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

const (
	f6Pw     = "Fase6-Senha-Ficticia-01"
	f6PwM    = "Fase6-Senha-Membro-02"
	f6PwOnly = "Fase6-Senha-SoGrupo-03"
	f6PwG    = "Fase6-Senha-DonoGrupo-04"
	f6PwU    = "Fase6-Senha-Usuario-05"
)

func f6Secrets() []string {
	return []string{f6Pw, f6PwM, f6PwOnly, f6PwG, f6PwU, "BEGIN PGP"}
}

// f6Shape descreve a forma de um JSON (chaves e tamanhos de lista), sem valores.
func f6Shape(raw []byte) string {
	var v any
	if json.Unmarshal(raw, &v) != nil {
		return "(ilegível)"
	}
	var walk func(any, int) string
	walk = func(x any, d int) string {
		switch t := x.(type) {
		case map[string]any:
			if d > 3 {
				return "{…}"
			}
			keys := make([]string, 0, len(t))
			for k := range t {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			parts := make([]string, 0, len(keys))
			for _, k := range keys {
				parts = append(parts, k+":"+walk(t[k], d+1))
			}
			return "{" + strings.Join(parts, ",") + "}"
		case []any:
			if len(t) == 0 {
				return "[]"
			}
			return fmt.Sprintf("[%d×%s]", len(t), walk(t[0], d+1))
		case string:
			return "s"
		case float64:
			return "n"
		case bool:
			return "b"
		case nil:
			return "null"
		}
		return "?"
	}
	return walk(v, 0)
}

// f6Raw: pedido direto por um cliente de preparação. Devolve status (0 = 2xx), corpo e erro.
func f6Raw(ctx context.Context, c *api.Client, method, path string, body any) (int, []byte, error) {
	res, err := c.DoCustomRequestV5(ctx, method, path, body, nil)
	var apiErr *api.APIError
	if errors.As(err, &apiErr) {
		return apiErr.StatusCode, []byte(apiErr.Body), err
	}
	if err != nil {
		return -1, nil, err
	}
	return 0, res.Body, nil
}

func f6GroupView(t *testing.T, j string, err error, what string) groupView {
	t.Helper()
	if err != nil {
		t.Fatalf("%s: %v", what, err)
	}
	n4NoSecret(t, what, j, f6Secrets())
	var v groupView
	if err := json.Unmarshal([]byte(j), &v); err != nil {
		t.Fatal(err)
	}
	t.Log("OK", what)
	return v
}

func f6Members(v groupView) map[string]bool {
	out := map[string]bool{}
	for _, m := range v.Members {
		out[strings.ToLower(m.UserID)] = m.Manager
	}
	return out
}

// f6ServerGroup: membros do grupo lidos por um cliente independente (nil = não existe).
func f6ServerGroup(t *testing.T, ctx context.Context, c *api.Client, id string) map[string]bool {
	t.Helper()
	list, err := c.GetGroups(ctx, &api.GetGroupsOptions{ContainGroupsUsers: true})
	if err != nil {
		t.Fatal("listar grupos (cliente independente):", err)
	}
	for _, g := range list {
		if strings.EqualFold(g.ID, id) {
			out := map[string]bool{}
			for _, m := range g.GroupUsers {
				out[strings.ToLower(m.UserID)] = m.IsAdmin
			}
			return out
		}
	}
	return nil
}

func f6GroupName(t *testing.T, ctx context.Context, c *api.Client, id string) string {
	t.Helper()
	list, err := c.GetGroups(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	for _, g := range list {
		if strings.EqualFold(g.ID, id) {
			return g.Name
		}
	}
	return ""
}

func f6SameMembers(t *testing.T, what string, got, want map[string]bool) {
	t.Helper()
	if len(got) != len(want) {
		t.Fatalf("%s: membros %v, esperava %v", what, got, want)
	}
	for k, v := range want {
		if g, ok := got[strings.ToLower(k)]; !ok || g != v {
			t.Fatalf("%s: membros %v, esperava %v", what, got, want)
		}
	}
}

// f6ReadSecret decifra o segredo do item com o cliente c (só a parte do segredo).
func f6ReadSecret(ctx context.Context, c *api.Client, rid string) (string, error) {
	sec, err := c.GetSecret(ctx, rid)
	if err != nil {
		return "", err
	}
	return c.DecryptMessage(sec.Data)
}

func f6V4(t *testing.T, ctx context.Context, c *api.Client, folder, name, pw string) string {
	t.Helper()
	id, err := helper.CreateResourceGeneric(ctx, c, "password-and-description", folder,
		map[string]any{"name": name, "username": "fase6", "uri": "https://fase6.example.com"},
		map[string]any{"password": pw, "description": "Fase6 nota fictícia"})
	must(t, seedDetail(err), "criar item v4 "+name)
	return id
}

func f6Changes(t *testing.T, kv ...any) string {
	t.Helper()
	var list []map[string]any
	for i := 0; i+1 < len(kv); i += 2 {
		list = append(list, map[string]any{"userId": kv[i], "manager": kv[i+1]})
	}
	return f5JSON(t, list)
}

func f6Drain(t *testing.T, all *[]callEntry) []callEntry {
	t.Helper()
	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	if uuidRe.MatchString(j) || strings.Contains(j, "?") || strings.Contains(j, "contain") {
		t.Fatalf("UUID ou query no registro de chamadas: %s", j)
	}
	n4NoSecret(t, "registro de chamadas", j, f6Secrets())
	var calls []callEntry
	if err := json.Unmarshal([]byte(j), &calls); err != nil {
		t.Fatal(err)
	}
	*all = append(*all, calls...)
	return calls
}

func TestE2EFase6(t *testing.T) {
	base, tokens := os.Getenv("PB_URL"), os.Getenv("PB_TOKENDB")
	seed := fase4Seed
	if base == "" || tokens == "" || seed == nil {
		t.Skip("rode com scripts/e2e.ps1 (depois de TestE2EFase4Dados, no mesmo processo)")
	}
	if u, err := url.Parse(base); err != nil || !isLoopback(u.Hostname()) {
		t.Fatal("PB_URL precisa ser o Passbolt descartável em loopback")
	}
	ctx := context.Background()
	s, err := connect(t, base, seed.adminKey)
	must(t, err, "login do admin dos dados")
	defer s.Close()
	ac := seedClient(t, base, seed.adminKey)
	defer func() { _ = ac.Logout(ctx) }()
	me := strings.ToLower(seed.adminID)
	uid := strings.ToLower(seed.userID)
	var all []callEntry
	_, _ = DrainCalls()

	// ------------------------------------------------ usuários de teste
	s.SetReadOnly(false)
	invite := func(email, first, role string) (string, string) {
		id, err := s.InviteUser(email, first, "Fase6", role)
		must(t, err, "convidar "+email)
		out, err := exec.Command(tokens, email).Output()
		must(t, err, "link de "+email)
		return strings.ToLower(id), activate(t, base, string(out))
	}
	mID, mKey := invite("membro6@example.com", "Membro", "user")
	a6ID, a6Key := invite("admin6@example.com", "Admin6", "admin")
	pendID, err := s.InviteUser("pendente6@example.com", "Pendente", "Fase6", "user")
	must(t, err, "convidar usuário que não ativa")
	mc := seedClient(t, base, mKey)
	a6c := seedClient(t, base, a6Key)
	uc := seedClient(t, base, seed.userKey)
	s6, err := connect(t, base, a6Key)
	must(t, err, "login do admin6 (não é membro dos grupos)")
	defer s6.Close()
	s6.SetReadOnly(false)

	// ------------------------------------------------ somente leitura
	s.SetReadOnly(true)
	_, err = s.CreateGroup("PG Grupo Fase6")
	refused(t, err, codeReadOnly, "criar grupo com somente leitura")
	_, err = s.RenameGroup(seed.groupID, "x")
	refused(t, err, codeReadOnly, "renomear grupo com somente leitura")
	_, err = s.UpdateGroupMembers(seed.groupID, f6Changes(t, mID, false))
	refused(t, err, codeReadOnly, "membros com somente leitura")
	refused(t, s.DeleteGroup(seed.groupID), codeReadOnly, "excluir grupo com somente leitura")
	refused(t, s.DeleteFolder(seed.folders["raiz"]), codeReadOnly, "excluir pasta com somente leitura")
	refused(t, s.DeleteUser(mID, "membro6@example.com"), codeReadOnly, "excluir usuário com somente leitura")
	j, err := s.CheckDelete(mID)
	must(t, err, "checkDelete funciona com somente leitura")
	if j != `{"deletable":true,"reasons":[],"groups":[],"resourceCount":0,"folderCount":0}` {
		t.Fatal("checkDelete de usuário livre:", j)
	}
	_, err = s.SimulateGroupDelete(seed.groupID)
	must(t, err, "simulateGroupDelete funciona com somente leitura")
	_, err = s.CheckDelete(me)
	refused(t, err, codeSelf, "checkDelete da própria conta")
	s.SetReadOnly(false)
	f6Drain(t, &all)

	// ------------------------------------------------ criar e renomear grupo
	gv := f6G(t, "criar grupo")(s.CreateGroup("  PG Grupo Fase6  "))
	gid := gv.ID
	if gv.Name != "PG Grupo Fase6" {
		t.Fatalf("nome do grupo criado: %q", gv.Name)
	}
	f6SameMembers(t, "grupo criado (núcleo)", f6Members(gv), map[string]bool{me: true})
	f6SameMembers(t, "grupo criado (servidor)", f6ServerGroup(t, ctx, ac, gid), map[string]bool{me: true})
	_, err = s.CreateGroup("PG Grupo Fase6")
	refused(t, err, codeInput, "nome de grupo repetido")
	if strings.Contains(err.Error(), "PG Grupo") {
		t.Fatal("o texto do erro traz o nome digitado")
	}
	if dup, err := s.CreateGroup("pg grupo fase6"); err != nil {
		t.Logf("VALIDADO: nome repetido só com maiúsculas diferentes também é recusado (%v)", err)
	} else {
		v := f6GroupView(t, dup, nil, "nome com outras maiúsculas")
		t.Log("VALIDADO: o servidor aceita o mesmo nome com outras maiúsculas")
		must(t, s.DeleteGroup(v.ID), "apagar o grupo de maiúsculas")
	}
	gv = f6G(t, "renomear grupo")(s.RenameGroup(gid, "PG Grupo Fase6 B"))
	if gv.Name != "PG Grupo Fase6 B" || f6GroupName(t, ctx, ac, gid) != "PG Grupo Fase6 B" {
		t.Fatal("renomear não gravou")
	}
	f6SameMembers(t, "renomear não muda membros", f6ServerGroup(t, ctx, ac, gid), map[string]bool{me: true})
	f6Drain(t, &all)
	f6G(t, "renomear com o mesmo nome")(s.RenameGroup(gid, " PG Grupo Fase6 B "))
	if f5HasCall(f6Drain(t, &all), "PUT", "/groups/{id}.json") {
		t.Fatal("mesmo nome não deveria gravar")
	}
	_, err = s.RenameGroup(uuid.NewString(), "PG Inexistente")
	refused(t, err, codeGone, "renomear grupo inexistente")

	// ------------------------------------------------ adicionar membro a grupo com senha
	rid := f6V4(t, ctx, ac, "", "PG Fase6 senha do grupo", f6Pw)
	must(t, helper.ShareResourceWithUsersAndGroups(ctx, ac, rid, nil, []string{gid}, 1), "compartilhar item com o grupo")
	if _, err := f6ReadSecret(ctx, mc, rid); err == nil {
		t.Fatal("membro6 já lê a senha antes de entrar no grupo")
	}
	_, err = s.UpdateGroupMembers(gid, f6Changes(t, pendID, false))
	refused(t, err, codeInput, "adicionar usuário que não ativou")
	_, err = s.UpdateGroupMembers(gid, f6Changes(t, uuid.NewString(), false))
	refused(t, err, codeInput, "adicionar usuário inexistente")
	f6Drain(t, &all)
	gv = f6G(t, "adicionar membro (cifra a senha do grupo para ele)")(s.UpdateGroupMembers(gid, f6Changes(t, mID, false)))
	calls := f6Drain(t, &all)
	if !f5HasCall(calls, "PUT", "/groups/{id}/dry-run.json") || !f5HasCall(calls, "PUT", "/groups/{id}.json") {
		t.Fatal("adicionar deveria fazer o dry-run e o PUT")
	}
	f6SameMembers(t, "depois de adicionar (núcleo)", f6Members(gv), map[string]bool{me: true, mID: false})
	f6SameMembers(t, "depois de adicionar (servidor)", f6ServerGroup(t, ctx, ac, gid), map[string]bool{me: true, mID: false})
	plain, err := f6ReadSecret(ctx, mc, rid)
	must(t, err, "novo membro decifra a senha do grupo")
	if !strings.Contains(plain, f6Pw) {
		t.Fatal("novo membro leu outra senha")
	}

	// ------------------------------------------------ [validar] admin que não é membro
	gv = f6G(t, "admin não-membro renomeia")(s6.RenameGroup(gid, "PG Grupo Fase6 C"))
	if f6GroupName(t, ctx, ac, gid) != "PG Grupo Fase6 C" {
		t.Fatal("renomear pelo admin não-membro não gravou")
	}
	t.Log("VALIDADO: admin que não é membro renomeia o grupo")
	f6Drain(t, &all)
	_, err = s6.UpdateGroupMembers(gid, f6Changes(t, uid, false))
	refused(t, err, codePermission, "admin não-membro adiciona pelo núcleo")
	if !strings.Contains(err.Error(), textAddNeedsManager) {
		t.Fatalf("texto do PERMISSION_DENIED: %q", err.Error())
	}
	if calls := f6Drain(t, &all); f5HasCall(calls, "PUT", "/groups/{id}.json") || f5HasCall(calls, "PUT", "/groups/{id}/dry-run.json") {
		t.Fatal("o núcleo deveria recusar antes de enviar")
	}
	add := map[string]any{"groups_users": []map[string]any{{"user_id": uid, "is_admin": false}}}
	st, raw, err := f6Raw(ctx, a6c, "PUT", "/groups/"+gid+"/dry-run.json", add)
	t.Logf("VALIDADO: dry-run de adição pelo admin não-membro (grupo com senha): status=%d forma=%s", st, f6Shape(raw))
	if err == nil {
		var dr groupDryRun
		_ = json.Unmarshal(raw, &dr)
		if len(dr.DryRun.SecretsNeeded) != 0 {
			t.Fatal("dry-run do não-membro pediu segredos")
		}
	}
	st, _, err = f6Raw(ctx, a6c, "PUT", "/groups/"+gid+".json", add)
	if mem := f6ServerGroup(t, ctx, ac, gid); mem[uid] {
		t.Fatal("o servidor aceitou a adição do admin não-membro")
	}
	t.Logf("VALIDADO: admin não-membro adicionando (grupo com senha, sem segredos): status=%d err=%v; adição ignorada em silêncio", st, err != nil)
	emptyG := f6G(t, "criar grupo sem senhas")(s.CreateGroup("PG Grupo Vazio Fase6"))
	st, _, err = f6Raw(ctx, a6c, "PUT", "/groups/"+emptyG.ID+".json", add)
	if mem := f6ServerGroup(t, ctx, ac, emptyG.ID); mem[uid] {
		t.Fatal("o servidor aceitou a adição do admin não-membro (grupo vazio)")
	}
	t.Logf("VALIDADO: admin não-membro adicionando (grupo sem senhas): status=%d err=%v; adição ignorada em silêncio", st, err != nil)
	_, err = s6.UpdateGroupMembers(emptyG.ID, f6Changes(t, uid, false))
	refused(t, err, codePermission, "admin não-membro adiciona em grupo sem senhas pelo núcleo")

	// trocar gerente pelo admin não-membro
	gv = f6G(t, "admin não-membro promove membro a gerente")(s6.UpdateGroupMembers(gid, f6Changes(t, mID, true)))
	f6SameMembers(t, "promover", f6ServerGroup(t, ctx, ac, gid), map[string]bool{me: true, mID: true})
	gv = f6G(t, "admin não-membro rebaixa o gerente antigo")(s6.UpdateGroupMembers(gid, f6Changes(t, me, false)))
	f6SameMembers(t, "trocar gerente", f6ServerGroup(t, ctx, ac, gid), map[string]bool{me: false, mID: true})
	t.Log("VALIDADO: admin que não é membro troca gerente (promover e rebaixar)")
	// A conta (agora só membro) não adiciona.
	_, err = s.UpdateGroupMembers(gid, f6Changes(t, uid, false))
	refused(t, err, codePermission, "membro comum (admin) adiciona")

	// NO_MANAGER sem enviar; o servidor também recusa.
	f6Drain(t, &all)
	_, err = s.UpdateGroupMembers(gid, f6Changes(t, mID, false))
	refused(t, err, codeNoManager, "rebaixar o único gerente")
	_, err = s6.UpdateGroupMembers(gid, f6Changes(t, mID, nil))
	refused(t, err, codeNoManager, "remover o único gerente")
	if f5HasCall(f6Drain(t, &all), "PUT", "/groups/{id}.json") {
		t.Fatal("NO_MANAGER deveria ser recusado antes de enviar")
	}
	g, err := ac.GetGroups(ctx, &api.GetGroupsOptions{ContainGroupsUsers: true})
	must(t, err, "ler vínculos")
	var mLink string
	for _, x := range g {
		if strings.EqualFold(x.ID, gid) {
			for _, m := range x.GroupUsers {
				if strings.EqualFold(m.UserID, mID) {
					mLink = m.ID
				}
			}
		}
	}
	st, raw, _ = f6Raw(ctx, ac, "PUT", "/groups/"+gid+".json", map[string]any{"groups_users": []map[string]any{{"id": mLink, "is_admin": false}}})
	names := errorNames(string(raw))
	if st != 400 || !strings.Contains(strings.Join(names, ","), "at_least_one_group_manager") {
		t.Fatalf("servidor ao rebaixar o único gerente: %d %v", st, names)
	}
	t.Logf("VALIDADO: servidor recusa rebaixar o único gerente: 400 %v", names)

	// remover pelo admin não-membro; gerente não-admin adiciona de volta
	gv = f6G(t, "admin não-membro remove membro")(s6.UpdateGroupMembers(gid, f6Changes(t, me, nil)))
	f6SameMembers(t, "remover", f6ServerGroup(t, ctx, ac, gid), map[string]bool{mID: true})
	t.Log("VALIDADO: admin que não é membro remove membro")
	must(t, helper.UpdateGroup(ctx, mc, gid, "", []helper.GroupMembershipOperation{{UserID: me, IsGroupManager: true}}),
		"gerente (usuário comum) adiciona a conta de volta como gerente")
	f6SameMembers(t, "gerente comum adiciona", f6ServerGroup(t, ctx, ac, gid), map[string]bool{mID: true, me: true})

	// remover: perde a senha
	gv = f6G(t, "remover membro")(s.UpdateGroupMembers(gid, f6Changes(t, mID, nil)))
	f6SameMembers(t, "depois de remover", f6Members(gv), map[string]bool{me: true})
	if _, err := f6ReadSecret(ctx, mc, rid); err == nil {
		t.Fatal("membro removido ainda lê a senha do grupo")
	}
	t.Log("OK membro removido não lê mais a senha")
	// nada muda → sem escrita
	f6Drain(t, &all)
	f6G(t, "mudanças que não mudam nada")(s.UpdateGroupMembers(gid, f6Changes(t, me, true, mID, nil)))
	if f5HasCall(f6Drain(t, &all), "PUT", "/groups/{id}.json") {
		t.Fatal("nada muda: não deveria gravar")
	}

	// ------------------------------------------------ excluir usuário (bloqueado e liberado)
	g3 := f6G(t, "criar grupo do gerente único")(s.CreateGroup("PG Grupo Gerente Fase6"))
	f6G(t, "membro6 gerente e usuário membro")(s.UpdateGroupMembers(g3.ID, f6Changes(t, mID, true, uid, false)))
	f6G(t, "a conta sai do grupo")(s.UpdateGroupMembers(g3.ID, f6Changes(t, me, nil)))
	rm := f6V4(t, ctx, mc, "", "PG Fase6 item do membro", f6PwM)
	must(t, helper.ShareResourceWithUsersAndGroups(ctx, mc, rm, []string{uid}, nil, 1), "membro6 compartilha item (leitura)")
	fm, err := helper.CreateFolder(ctx, mc, "", "PG Fase6 pasta do membro")
	must(t, err, "membro6 cria pasta")
	must(t, helper.ShareFolderWithUsersAndGroups(ctx, mc, fm, []string{uid}, nil, 1), "membro6 compartilha pasta (leitura)")
	st, raw, _ = f6Raw(ctx, ac, "DELETE", "/users/"+mID+"/dry-run.json", nil)
	t.Logf("VALIDADO: corpo real do dry-run de usuário bloqueado: status=%d forma=%s", st, f6Shape(raw))
	j, err = s.CheckDelete(mID)
	must(t, err, "checkDelete bloqueado")
	n4NoSecret(t, "checkDelete", j, f6Secrets())
	want := fmt.Sprintf(`{"deletable":false,"reasons":["group_manager","resource_owner","folder_owner"],"groups":[{"id":"%s","name":"PG Grupo Gerente Fase6"}],"resourceCount":1,"folderCount":1}`, g3.ID)
	if !strings.EqualFold(j, want) {
		t.Fatalf("checkDelete bloqueado:\n%s\nesperava\n%s", j, want)
	}
	if strings.Contains(j, "PG Fase6 item") || strings.Contains(j, "PG Fase6 pasta") {
		t.Fatal("checkDelete traz nomes de itens")
	}
	t.Log("OK checkDelete:", j)
	refused(t, s.DeleteUser(mID, "outro@example.com"), codeConfirm, "e-mail que não confere")
	f6Drain(t, &all)
	refused(t, s.DeleteUser(mID, " MEMBRO6@example.com "), codeDeleteBlocked, "excluir usuário bloqueado")
	if calls := f6Drain(t, &all); f5HasCall(calls, "DELETE", "/users/{id}.json") || !f5HasCall(calls, "DELETE", "/users/{id}/dry-run.json") {
		t.Fatal("bloqueado: deveria fazer só o dry-run")
	}
	if find(t, s, "membro6@example.com").ID == "" {
		t.Fatal("usuário bloqueado sumiu")
	}
	refused(t, s.DeleteUser(me, "admin@example.com"), codeSelf, "excluir a própria conta")
	// liberar: outro gerente no grupo (admin não-membro), usuário dono do item e da pasta
	f6G(t, "admin não-membro dá gerente ao usuário")(s6.UpdateGroupMembers(g3.ID, f6Changes(t, uid, true)))
	must(t, helper.ShareResource(ctx, mc, rm, []helper.ShareOperation{{Type: 15, ARO: "User", AROID: uid}}), "transferir item")
	must(t, helper.ShareFolder(ctx, mc, fm, []helper.ShareOperation{{Type: 15, ARO: "User", AROID: uid}}), "transferir pasta")
	j, err = s.CheckDelete(mID)
	must(t, err, "checkDelete liberado")
	if j != `{"deletable":true,"reasons":[],"groups":[],"resourceCount":0,"folderCount":0}` {
		t.Fatal("checkDelete liberado:", j)
	}
	must(t, s.DeleteUser(mID, "membro6@example.com"), "excluir usuário liberado")
	if find(t, s, "membro6@example.com").ID != "" {
		t.Fatal("usuário excluído ainda aparece")
	}
	refused(t, s.DeleteUser(mID, "membro6@example.com"), codeGone, "excluir de novo")
	_, err = s.CheckDelete(mID)
	refused(t, err, codeGone, "checkDelete de excluído")
	if _, err := f6ReadSecret(ctx, uc, rm); err != nil {
		t.Fatal("o item transferido deveria continuar com o usuário:", err)
	}

	// ------------------------------------------------ excluir grupo (bloqueado e liberado)
	rg := f6V4(t, ctx, ac, "", "PG Fase6 item dono grupo", f6PwG)
	must(t, helper.ShareResource(ctx, ac, rg, []helper.ShareOperation{{Type: 15, ARO: "Group", AROID: gid}, {Type: 1, ARO: "User", AROID: uid}}), "grupo dono + usuário leitura")
	must(t, helper.ShareResource(ctx, ac, rg, []helper.ShareOperation{{Type: -1, ARO: "User", AROID: me}}), "tirar o dono direto")
	fg, err := helper.CreateFolder(ctx, ac, "", "PG Fase6 pasta dono grupo")
	must(t, err, "pasta para o grupo")
	must(t, helper.ShareFolder(ctx, ac, fg, []helper.ShareOperation{{Type: 15, ARO: "Group", AROID: gid}, {Type: 1, ARO: "User", AROID: uid}}), "pasta: grupo dono + usuário leitura")
	must(t, helper.ShareFolder(ctx, ac, fg, []helper.ShareOperation{{Type: -1, ARO: "User", AROID: me}}), "pasta: tirar o dono direto")
	rOnly := f6V4(t, ctx, ac, "", "PG Fase6 item só do grupo", f6PwOnly)
	must(t, helper.ShareResource(ctx, ac, rOnly, []helper.ShareOperation{{Type: 15, ARO: "Group", AROID: gid}}), "item só do grupo")
	must(t, helper.ShareResource(ctx, ac, rOnly, []helper.ShareOperation{{Type: -1, ARO: "User", AROID: me}}), "item só do grupo: tirar o dono direto")
	st, raw, _ = f6Raw(ctx, ac, "DELETE", "/groups/"+gid+"/dry-run.json", nil)
	t.Logf("VALIDADO: corpo real do dry-run de grupo bloqueado: status=%d forma=%s", st, f6Shape(raw))
	j, err = s.SimulateGroupDelete(gid)
	must(t, err, "simular exclusão bloqueada")
	if j != `{"deletable":false,"reason":"sole_owner","resourceCount":1,"folderCount":1}` {
		t.Fatal("simulateGroupDelete bloqueado:", j)
	}
	f6Drain(t, &all)
	refused(t, s.DeleteGroup(gid), codeDeleteBlocked, "excluir grupo bloqueado")
	if calls := f6Drain(t, &all); f5HasCall(calls, "DELETE", "/groups/{id}.json") {
		t.Fatal("bloqueado: não deveria enviar o DELETE")
	}
	if f6ServerGroup(t, ctx, ac, gid) == nil {
		t.Fatal("grupo bloqueado sumiu")
	}
	must(t, helper.ShareResource(ctx, ac, rg, []helper.ShareOperation{{Type: 15, ARO: "User", AROID: me}}), "devolver dono do item")
	must(t, helper.ShareFolder(ctx, ac, fg, []helper.ShareOperation{{Type: 15, ARO: "User", AROID: me}}), "devolver dono da pasta")
	st, raw, _ = f6Raw(ctx, ac, "DELETE", "/groups/"+gid+"/dry-run.json", nil)
	t.Logf("VALIDADO: corpo real do dry-run de grupo liberado: status=%d forma=%s", st, f6Shape(raw))
	// O servidor liberaria, mas o grupo ainda tem acesso a itens e a uma pasta
	// (o 5.10 apagaria junto o que só ele acessa): o núcleo bloqueia.
	j, err = s.SimulateGroupDelete(gid)
	must(t, err, "simular exclusão de grupo com acesso")
	if j != `{"deletable":false,"reason":"has_access","resourceCount":3,"folderCount":1}` {
		t.Fatal("simulateGroupDelete com acesso:", j)
	}
	f6Drain(t, &all)
	err = s.DeleteGroup(gid)
	refused(t, err, codeDeleteBlocked, "excluir grupo que ainda tem acesso")
	if !strings.Contains(err.Error(), "ainda tem acesso") {
		t.Fatalf("texto has_access: %q", err.Error())
	}
	if calls := f6Drain(t, &all); f5HasCall(calls, "DELETE", "/groups/{id}.json") {
		t.Fatal("has_access: não deveria enviar o DELETE")
	}
	if f6ServerGroup(t, ctx, ac, gid) == nil {
		t.Fatal("grupo com acesso sumiu")
	}
	for _, id := range []string{rid, rg, rOnly} {
		if _, err := f6ReadSecret(ctx, ac, id); err != nil {
			t.Fatal("item do grupo deveria continuar:", err)
		}
	}
	t.Log("OK grupo com acesso bloqueado (has_access) e os itens continuam")
	// Tirar o acesso do grupo (o item só do grupo volta para a conta antes).
	must(t, helper.ShareResource(ctx, ac, rOnly, []helper.ShareOperation{{Type: 15, ARO: "User", AROID: me}, {Type: -1, ARO: "Group", AROID: gid}}), "item só do grupo volta para a conta")
	must(t, helper.ShareResource(ctx, ac, rg, []helper.ShareOperation{{Type: -1, ARO: "Group", AROID: gid}}), "tirar o grupo do item")
	must(t, helper.ShareResource(ctx, ac, rid, []helper.ShareOperation{{Type: -1, ARO: "Group", AROID: gid}}), "tirar o grupo do item compartilhado")
	must(t, helper.ShareFolder(ctx, ac, fg, []helper.ShareOperation{{Type: -1, ARO: "Group", AROID: gid}}), "tirar o grupo da pasta")
	j, err = s.SimulateGroupDelete(gid)
	must(t, err, "simular exclusão liberada")
	if j != `{"deletable":true,"reason":"","resourceCount":0,"folderCount":0}` {
		t.Fatal("simulateGroupDelete liberado:", j)
	}
	must(t, s.DeleteGroup(gid), "excluir grupo sem acesso a nada")
	if f6ServerGroup(t, ctx, ac, gid) != nil {
		t.Fatal("grupo excluído ainda aparece")
	}
	refused(t, s.DeleteGroup(gid), codeGone, "excluir grupo de novo")
	_, err = s.SimulateGroupDelete(gid)
	refused(t, err, codeGone, "simular grupo excluído")
	for _, id := range []string{rid, rg, rOnly} {
		if _, err := f6ReadSecret(ctx, ac, id); err != nil {
			t.Fatal("item deveria continuar depois de excluir o grupo:", err)
		}
	}
	must(t, s.DeleteGroup(emptyG.ID), "excluir grupo vazio")

	// ------------------------------------------------ excluir pasta
	fe := f6F(t)(s.CreateFolder("PG Pasta vazia Fase6", ""))
	must(t, s.DeleteFolder(fe), "excluir pasta vazia")
	if lf, _ := s.ListFolders(); strings.Contains(lf, fe) {
		t.Fatal("pasta excluída ainda aparece")
	}
	refused(t, s.DeleteFolder(fe), codeGone, "excluir pasta de novo")
	fp := f6F(t)(s.CreateFolder("PG Pasta cheia Fase6", ""))
	sub := f6F(t)(s.CreateFolder("PG Sub Fase6", fp))
	f6Drain(t, &all)
	refused(t, s.DeleteFolder(fp), codeNotEmpty, "excluir pasta com subpasta")
	must(t, s.DeleteFolder(sub), "excluir subpasta vazia")
	f6V4(t, ctx, ac, fp, "PG Fase6 item na pasta", f6Pw)
	refused(t, s.DeleteFolder(fp), codeNotEmpty, "excluir pasta com item")
	calls = f6Drain(t, &all)
	n := 0
	for _, c := range calls {
		if c.Method == "DELETE" && c.Path == "/folders/{id}.json" {
			n++
		}
	}
	if n != 1 {
		t.Fatalf("pasta cheia não deveria enviar DELETE (só a subpasta): %d", n)
	}
	// nível exigido
	fr, err := helper.CreateFolder(ctx, ac, "", "PG Pasta leitura Fase6")
	must(t, err, "pasta compartilhada")
	must(t, helper.ShareFolderWithUsersAndGroups(ctx, ac, fr, []string{a6ID}, nil, 1), "admin6 com leitura na pasta")
	refused(t, s6.DeleteFolder(fr), codePermission, "excluir pasta só de leitura (núcleo)")
	st, _, _ = f6Raw(ctx, a6c, "DELETE", "/folders/"+fr+".json", nil)
	if st != 403 {
		t.Fatalf("servidor ao excluir pasta só de leitura: %d", st)
	}
	t.Log("VALIDADO: excluir pasta com leitura → 403")
	must(t, helper.ShareFolder(ctx, ac, fr, []helper.ShareOperation{{Type: 7, ARO: "User", AROID: a6ID}}), "admin6 com pode editar")
	must(t, s6.DeleteFolder(fr), "excluir pasta com pode editar")
	t.Log("VALIDADO: \"pode editar\" basta para excluir a pasta")
	// conteúdo que a conta não vê
	fv, err := helper.CreateFolder(ctx, ac, "", "PG Pasta conteúdo oculto Fase6")
	must(t, err, "pasta com conteúdo oculto")
	must(t, helper.ShareFolderWithUsersAndGroups(ctx, ac, fv, []string{uid}, nil, 7), "usuário pode editar a pasta")
	hidden := f6V4(t, ctx, uc, fv, "PG Fase6 item oculto", f6PwU)
	must(t, s.DeleteFolder(fv), "excluir pasta que parece vazia para a conta")
	if st, body, err := n4Raw(ctx, uc, "/resources/"+hidden+".json", nil); err != nil {
		t.Fatalf("item oculto depois de excluir a pasta: %d", st)
	} else {
		var r struct {
			FolderParentID *string `json:"folder_parent_id"`
		}
		_ = json.Unmarshal(body, &r)
		t.Logf("VALIDADO: o item que a conta não via continua e foi para a raiz do dono (folder_parent_id nulo=%v); o servidor não avisa", r.FolderParentID == nil)
	}

	// ------------------------------------------------ registro e chaves
	f6Drain(t, &all)
	for _, want := range []string{"POST /groups.json", "PUT /groups/{id}.json", "GET /groups/{id}.json", "PUT /groups/{id}/dry-run.json",
		"DELETE /groups/{id}/dry-run.json", "DELETE /groups/{id}.json", "DELETE /users/{id}/dry-run.json", "DELETE /users/{id}.json",
		"DELETE /folders/{id}.json", "GET /folders.json", "GET /resources.json"} {
		p := strings.SplitN(want, " ", 2)
		if !f5HasCall(all, p[0], p[1]) {
			t.Fatalf("faltou %s no registro de chamadas", want)
		}
	}
	t.Logf("OK registro de chamadas: %d entradas, sem UUID, query nem segredo", len(all))
	f5Pending(t, s, "admin")
	f5Pending(t, s6, "admin6")
	_ = mc.Logout(ctx)
	_ = a6c.Logout(ctx)
	_ = uc.Logout(ctx)
}

// f6F: id da pasta criada (uso: f6F(t)(s.CreateFolder(...))).
func f6F(t *testing.T) func(string, error) string {
	return func(out string, err error) string {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		var v folderView
		if err := json.Unmarshal([]byte(out), &v); err != nil || !validID(v.ID) {
			t.Fatal("Folder inválido:", out)
		}
		return v.ID
	}
}

// f6G: Group da chamada (uso: f6G(t, "o que")(s.CreateGroup(...))).
func f6G(t *testing.T, what string) func(string, error) groupView {
	return func(j string, err error) groupView {
		t.Helper()
		return f6GroupView(t, j, err, what)
	}
}
