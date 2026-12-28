package core

// Fase 6 (contrato 12.1): grupos, membros, exclusão de grupo e de pasta. A
// exclusão de usuário (checkDelete/deleteUser) fica em users.go. Mesmas regras
// das escritas da Fase 5: begin(true) (somente leitura → READ_ONLY), marcador
// de envio (withWriteTrack/recoverWrite), dropPendingKeys, textos de erro fixos
// (nunca o nome digitado) e UNREACHABLE quando a escrita foi enviada sem
// resposta legível. Os dry-runs do servidor não gravam e não contam como envio.
//
// Comportamento do Passbolt 5.10 que orienta este arquivo (código do servidor
// conferido no container e ponta a ponta em fase6_e2e_test.go):
//   - PUT /groups/{id}.json: admin ou gerente. O nome só muda se quem pede é
//     admin. As ADIÇÕES de membro são ignoradas em silêncio se a conta não é
//     gerente do grupo; trocar papel e remover são permitidos ao admin.
//   - PUT /groups/{id}/dry-run.json só lista segredos a cifrar para gerente.
//     Os segredos da conta vêm só com resource_id e data.
//   - DELETE /folders/{id}.json exige "pode editar"; sem cascade, o conteúdo
//     (de todos os usuários) vai para a raiz. Por isso só pasta vazia.

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/passbolt/go-passbolt/api"
)

const (
	codeDeleteBlocked = "DELETE_BLOCKED" // dry-run do servidor recusou a exclusão
	codeNoManager     = "NO_MANAGER"     // o grupo ficaria sem gerente
	codeNotEmpty      = "NOT_EMPTY"      // pasta com conteúdo (só pasta vazia é excluída)
)

// groupNameMax: limite do Passbolt para o nome do grupo (caracteres).
const groupNameMax = 255

const textAddNeedsManager = "só um gerente do grupo com acesso às senhas dele pode adicionar membros"

var (
	errGroupGone     = fail(codeGone, "este grupo não está mais disponível")
	errNoManager     = fail(codeNoManager, "o grupo precisa ter pelo menos um gerente")
	errGroupBlocked  = fail(codeDeleteBlocked, "o grupo é o único dono de itens ou pastas compartilhados; transfira a propriedade na web antes")
	errGroupAccess   = fail(codeDeleteBlocked, "o grupo ainda tem acesso a senhas ou pastas; tire o compartilhamento na web antes (senão elas seriam apagadas junto)")
	errFolderNotEmpt = fail(codeNotEmpty, "a pasta não está vazia")
)

// checkGroupName apara os espaços e valida o nome (texto fixo, nunca o nome).
func checkGroupName(name string) (string, error) {
	name = strings.TrimSpace(name)
	switch {
	case name == "":
		return "", fail(codeInput, "informe o nome do grupo")
	case !utf8.ValidString(name):
		return "", fail(codeInput, "nome do grupo: texto inválido")
	case utf8.RuneCountInString(name) > groupNameMax:
		return "", fail(codeInput, "nome do grupo: muito longo (máx. 255 caracteres)")
	}
	for _, r := range name {
		if unicode.IsControl(r) {
			return "", fail(codeInput, "nome do grupo: caractere de controle não permitido")
		}
	}
	return name, nil
}

// ---------------------------------------------------------------- leitura do grupo

type pbGroupUser struct {
	ID      string `json:"id"`
	UserID  string `json:"user_id"`
	IsAdmin bool   `json:"is_admin"`
}

type pbGroup struct {
	ID          string        `json:"id"`
	Name        string        `json:"name"`
	Deleted     bool          `json:"deleted"`
	GroupsUsers []pbGroupUser `json:"groups_users"`
}

type groupQuery struct {
	ContainGroupsUsers bool `url:"contain[groups_users],omitempty"`
}

func viewGroup(g *pbGroup) groupView {
	v := groupView{ID: g.ID, Name: g.Name, Members: []member{}}
	for _, m := range g.GroupsUsers {
		v.Members = append(v.Members, member{UserID: m.UserID, Manager: m.IsAdmin})
	}
	return v
}

// group busca o grupo com os membros. 400/404 → RESOURCE_GONE; 403 →
// PERMISSION_DENIED.
func (s *Session) group(ctx context.Context, id string) (*pbGroup, error) {
	var g pbGroup
	status, err := s.get(ctx, "/groups/"+id+".json", groupQuery{ContainGroupsUsers: true}, &g)
	if err != nil {
		switch status {
		case http.StatusNotFound, http.StatusBadRequest:
			return nil, errGroupGone
		case http.StatusForbidden:
			return nil, fail(codePermission, "você não tem permissão para ver este grupo")
		}
		return nil, s.mapErr(status, err, false)
	}
	if !strings.EqualFold(g.ID, id) || g.Deleted {
		return nil, errGroupGone
	}
	return &g, nil
}

// groupErr traduz a falha de uma escrita de grupo: 401 → NO_SESSION; 403 →
// PERMISSION_DENIED; 404 → RESOURCE_GONE; 400 com regras conhecidas → código
// próprio; outro 400 → INVALID_INPUT só com nomes de campos e regras (sem o
// nome digitado, mesmo que o servidor o use como chave). Sem resposta volta
// como veio (UNREACHABLE no app).
func (s *Session) groupErr(err error, typed string, adding bool) error {
	var apiErr *api.APIError
	if err == nil || !errors.As(err, &apiErr) {
		return err
	}
	switch apiErr.StatusCode {
	case http.StatusUnauthorized:
		return s.mapErr(apiErr.StatusCode, err, false)
	case http.StatusForbidden:
		if adding {
			return fail(codePermission, textAddNeedsManager)
		}
		return fail(codePermission, "você não tem permissão para alterar este grupo")
	case http.StatusNotFound:
		return errGroupGone
	case http.StatusBadRequest, http.StatusUnprocessableEntity, http.StatusConflict:
		var names []string
		for _, n := range errorNames(apiErr.Body) {
			switch n {
			case "group_unique":
				return fail(codeInput, "já existe um grupo com esse nome")
			case "at_least_one_group_manager":
				return errNoManager
			case "user_exists":
				return fail(codeInput, "só usuários ativos podem entrar no grupo")
			case "sole_owner":
				return errGroupBlocked
			case "all_missing", "all_missing_only", "only_missing", "same_user":
				return fail(codeInput, "as senhas do grupo mudaram durante a alteração; tente de novo")
			}
			if typed == "" || !strings.EqualFold(n, typed) {
				names = append(names, n)
			}
		}
		if len(names) > 6 {
			names = names[:6]
		}
		if len(names) == 0 {
			return fail(codeInput, "o servidor recusou o pedido")
		}
		return fail(codeInput, "o servidor recusou o pedido ("+strings.Join(names, ", ")+")")
	}
	return err
}

// groupResult relê o grupo depois de gravar; se a releitura falhar, devolve
// fallback (para não dizer "falhou" a uma escrita que aconteceu).
func (s *Session) groupResult(ctx context.Context, id string, fallback groupView) (string, error) {
	if g, err := s.group(ctx, id); err == nil {
		return toJSON(viewGroup(g))
	}
	return toJSON(fallback)
}

// ---------------------------------------------------------------- criar e renomear

// CreateGroup cria um grupo com a conta logada como único gerente; devolve
// JSON Group (contrato 12.1).
func (s *Session) CreateGroup(name string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	name, err = checkGroupName(name)
	if err != nil {
		return "", err
	}
	body := map[string]any{"name": name, "groups_users": []map[string]any{{"user_id": s.me, "is_admin": true}}}
	var created pbGroup
	if err := s.send(ctx, http.MethodPost, "/groups.json", body, &created); err != nil {
		return "", s.groupErr(err, name, false)
	}
	if !validID(created.ID) {
		return "", errMaybeDone // aceito, mas sem id legível
	}
	return s.groupResult(ctx, created.ID, groupView{ID: created.ID, Name: name, Members: []member{{UserID: s.me, Manager: true}}})
}

// RenameGroup renomeia o grupo; devolve JSON Group relido. Mesmo nome =
// sucesso sem escrita. Membros e gerentes não mudam (o PUT só leva name).
func (s *Session) RenameGroup(id, name string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return "", fail(codeInput, "id de grupo inválido")
	}
	name, err = checkGroupName(name)
	if err != nil {
		return "", err
	}
	g, err := s.group(ctx, id)
	if err != nil {
		return "", err
	}
	if g.Name == name {
		return toJSON(viewGroup(g)) // nada a gravar
	}
	if err := s.send(ctx, http.MethodPut, "/groups/"+id+".json", map[string]any{"name": name}, nil); err != nil {
		return "", s.groupErr(err, name, false)
	}
	fallback := viewGroup(g)
	fallback.Name = name
	return s.groupResult(ctx, id, fallback)
}

// ---------------------------------------------------------------- excluir grupo

// groupDeleteCheck: resultado de simulateGroupDelete. Só grupo sem acesso a
// nenhum item ou pasta pode ser excluído: o 5.10 apaga junto o que só o grupo
// acessa, e o dry-run do servidor libera mesmo assim (contrato 12.1).
// Reason: "sole_owner" (o servidor recusou), "has_access" (o grupo ainda tem
// acesso a itens ou pastas) ou "" (liberado).
type groupDeleteCheck struct {
	Deletable     bool   `json:"deletable"`
	Reason        string `json:"reason"`
	ResourceCount int    `json:"resourceCount"`
	FolderCount   int    `json:"folderCount"`
}

type folderPermsQuery struct {
	ContainPermissions bool `url:"contain[permissions],omitempty"`
}

// groupFolders conta as pastas a que o grupo tem permissão entre as que a
// conta vê (o servidor não lista as pastas do grupo no dry-run; pastas que a
// conta não vê não entram na conta).
func (s *Session) groupFolders(ctx context.Context, id string) (int, error) {
	var list []struct {
		ID          string `json:"id"`
		Permissions []struct {
			ARO           string `json:"aro"`
			AROForeignKey string `json:"aro_foreign_key"`
		} `json:"permissions"`
	}
	if status, err := s.get(ctx, "/folders.json", folderPermsQuery{ContainPermissions: true}, &list); err != nil {
		return 0, s.mapErr(status, err, false)
	}
	n := 0
	for _, f := range list {
		for _, p := range f.Permissions {
			if p.ARO == "Group" && strings.EqualFold(p.AROForeignKey, id) {
				n++
				break
			}
		}
	}
	return n, nil
}

// soleBlocks lê o corpo de recusa de um dry-run de exclusão (usuário ou grupo):
// errors.groups.sole_manager, errors.resources.sole_owner e
// errors.folders.sole_owner. Só contagens e ids/nomes de grupo; nunca nomes de
// itens. ok = algum dos três veio.
type soleBlocks struct {
	groups             []struct{ ID, Name string }
	hasGroups          bool
	resources, folders int
	hasRes, hasFolders bool
}

func parseSoleBlocks(body string) (soleBlocks, bool) {
	var b soleBlocks
	var top struct {
		Errors map[string]json.RawMessage `json:"errors"`
	}
	if json.Unmarshal([]byte(body), &top) != nil || top.Errors == nil {
		return b, false
	}
	rule := func(group, name string) (json.RawMessage, bool) {
		var m map[string]json.RawMessage
		if json.Unmarshal(top.Errors[group], &m) != nil {
			return nil, false
		}
		r, ok := m[name]
		return r, ok
	}
	count := func(r json.RawMessage) int {
		var arr []json.RawMessage
		if json.Unmarshal(r, &arr) == nil {
			return len(arr)
		}
		var obj map[string]json.RawMessage
		if json.Unmarshal(r, &obj) == nil {
			return len(obj)
		}
		return 0
	}
	if r, ok := rule("groups", "sole_manager"); ok {
		b.hasGroups = true
		var list []struct {
			ID   string `json:"id"`
			Name string `json:"name"`
		}
		if json.Unmarshal(r, &list) != nil {
			var obj map[string]struct {
				ID   string `json:"id"`
				Name string `json:"name"`
			}
			if json.Unmarshal(r, &obj) == nil {
				for _, g := range obj {
					list = append(list, g)
				}
			}
		}
		for _, g := range list {
			if validID(g.ID) {
				b.groups = append(b.groups, struct{ ID, Name string }{g.ID, g.Name})
			}
		}
	}
	if r, ok := rule("resources", "sole_owner"); ok {
		b.hasRes, b.resources = true, count(r)
	}
	if r, ok := rule("folders", "sole_owner"); ok {
		b.hasFolders, b.folders = true, count(r)
	}
	return b, b.hasGroups || b.hasRes || b.hasFolders
}

// groupDeleteDryRun pergunta ao servidor se o grupo pode ser excluído. Não
// grava e não marca envio.
func (s *Session) groupDeleteDryRun(ctx context.Context, id string) (groupDeleteCheck, error) {
	res := groupDeleteCheck{}
	_, raw, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, http.MethodDelete, "/groups/"+id+"/dry-run.json", nil, nil)
	if err != nil {
		var apiErr *api.APIError
		if errors.As(err, &apiErr) && apiErr.StatusCode == http.StatusBadRequest {
			if b, ok := parseSoleBlocks(apiErr.Body); ok {
				res.Reason, res.ResourceCount, res.FolderCount = "sole_owner", b.resources, b.folders
				return res, nil
			}
		}
		return res, s.groupErr(err, "", false)
	}
	// Liberado pelo servidor: o corpo é a lista dos itens a que o grupo tem
	// acesso (só a contagem interessa). Ilegível → erro (nunca liberar às cegas).
	var items []json.RawMessage
	if raw == nil || json.Unmarshal(raw.Body, &items) != nil {
		return res, errFormat
	}
	folders, err := s.groupFolders(ctx, id)
	if err != nil {
		return res, err
	}
	res.ResourceCount, res.FolderCount = len(items), folders
	if len(items) > 0 || folders > 0 {
		res.Reason = "has_access"
		return res, nil
	}
	res.Deletable = true
	return res, nil
}

// SimulateGroupDelete devolve JSON {"deletable","reason","resourceCount",
// "folderCount"} sem excluir (dry-run do servidor + pastas do grupo que a conta
// vê). Leitura: não exige o modo de alterações.
func (s *Session) SimulateGroupDelete(id string) (out string, err error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	defer recoverWrite(&err, nil)
	if !validID(id) {
		return "", fail(codeInput, "id de grupo inválido")
	}
	res, err := s.groupDeleteDryRun(ctx, id)
	if err != nil {
		return "", err
	}
	return toJSON(res)
}

// DeleteGroup exclui o grupo. Refaz a simulação antes: único dono de algo
// compartilhado ou ainda com acesso a itens/pastas → DELETE_BLOCKED, nada
// enviado.
func (s *Session) DeleteGroup(id string) (err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return fail(codeInput, "id de grupo inválido")
	}
	chk, err := s.groupDeleteDryRun(ctx, id)
	if err != nil {
		return err
	}
	if !chk.Deletable {
		if chk.Reason == "sole_owner" {
			return errGroupBlocked
		}
		return errGroupAccess
	}
	return s.groupErr(s.send(ctx, http.MethodDelete, "/groups/"+id+".json", nil, nil), "", false)
}

// ---------------------------------------------------------------- membros

type memberChange struct {
	userID  string
	manager *bool // nil = sair do grupo
}

func parseMemberChanges(raw string) ([]memberChange, error) {
	var list []struct {
		UserID  string          `json:"userId"`
		Manager json.RawMessage `json:"manager"`
	}
	if json.Unmarshal([]byte(raw), &list) != nil {
		return nil, fail(codeInput, "mudanças de membros em formato inválido")
	}
	if len(list) == 0 {
		return nil, fail(codeInput, "nenhuma mudança de membros")
	}
	out := make([]memberChange, 0, len(list))
	seen := map[string]bool{}
	for _, c := range list {
		uid := strings.ToLower(strings.TrimSpace(c.UserID))
		if !validID(uid) {
			return nil, fail(codeInput, "usuário inválido")
		}
		if seen[uid] {
			return nil, fail(codeInput, "o mesmo usuário aparece duas vezes")
		}
		seen[uid] = true
		mc := memberChange{userID: uid}
		switch strings.TrimSpace(string(c.Manager)) {
		case "null":
		case "true", "false":
			b := string(c.Manager) == "true"
			mc.manager = &b
		default: // ausente ou outro valor
			return nil, fail(codeInput, "papel do membro inválido")
		}
		out = append(out, mc)
	}
	return out, nil
}

// pbUserState: usuário da lista com o que decide se pode entrar no grupo.
type pbUserState struct {
	pbUser
	Disabled *api.Time `json:"disabled"`
	Deleted  bool      `json:"deleted"`
}

func (u *pbUserState) usable() bool {
	if !u.Active || u.Deleted || u.GPGKey == nil || u.GPGKey.ArmoredKey == "" {
		return false
	}
	return view(api.User{Active: u.Active, Disabled: u.Disabled}).Status == "active"
}

// groupDryRun é o corpo de PUT /groups/{id}/dry-run.json (formato v1).
type groupDryRun struct {
	DryRun struct {
		SecretsNeeded []struct {
			Secret struct {
				ResourceID string `json:"resource_id"`
				UserID     string `json:"user_id"`
			} `json:"Secret"`
		} `json:"SecretsNeeded"`
		Secrets []struct {
			Secret []struct {
				ResourceID string `json:"resource_id"`
				UserID     string `json:"user_id"`
				Data       string `json:"data"`
			} `json:"Secret"`
		} `json:"Secrets"`
	} `json:"dry-run"`
}

// groupSecrets pede ao servidor (dry-run, não grava) os segredos que os novos
// membros precisam e os cifra para cada um a partir da cópia da conta.
func (s *Session) groupSecrets(ctx context.Context, id string, ops []map[string]any, adds map[string]*pbUserState) ([]map[string]any, error) {
	_, res, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, http.MethodPut, "/groups/"+id+"/dry-run.json", map[string]any{"groups_users": ops}, nil)
	if err != nil {
		return nil, s.groupErr(err, "", true)
	}
	var dr groupDryRun
	if json.Unmarshal(res.Body, &dr) != nil {
		return nil, errFormat
	}
	mine := map[string]string{} // item → segredo cifrado para a conta
	for _, c := range dr.DryRun.Secrets {
		for _, sec := range c.Secret {
			if !validID(sec.ResourceID) || sec.Data == "" || (sec.UserID != "" && !strings.EqualFold(sec.UserID, s.me)) {
				continue
			}
			mine[strings.ToLower(sec.ResourceID)] = sec.Data
		}
	}
	plain := map[string]string{}
	defer func() {
		for k := range plain {
			delete(plain, k)
		}
	}()
	out := []map[string]any{}
	seen := map[string]bool{}
	for _, n := range dr.DryRun.SecretsNeeded {
		rid, uid := strings.ToLower(n.Secret.ResourceID), strings.ToLower(n.Secret.UserID)
		if !validID(rid) || !validID(uid) {
			return nil, errFormat
		}
		u := adds[uid]
		if u == nil {
			// O servidor pediu cifragem para quem não está entrando: não cifrar.
			return nil, fail(codeInput, "o servidor pediu senhas para quem não está entrando no grupo")
		}
		if seen[rid+"|"+uid] {
			continue
		}
		seen[rid+"|"+uid] = true
		data, ok := mine[rid]
		if !ok {
			return nil, fail(codePermission, textAddNeedsManager)
		}
		p, ok := plain[rid]
		if !ok {
			p, err = s.client.DecryptMessage(data)
			if err != nil {
				return nil, fail(codeDecrypt, "não foi possível decifrar uma senha do grupo")
			}
			plain[rid] = p
		}
		enc, err := s.encryptFor(&u.pbUser, p)
		if err != nil {
			return nil, err
		}
		out = append(out, map[string]any{"resource_id": n.Secret.ResourceID, "user_id": u.ID, "data": enc})
	}
	return out, nil
}

// UpdateGroupMembers aplica de uma vez as mudanças de membros e gerentes
// (contrato 12.1) e devolve JSON Group relido. changesJSON =
// [{"userId","manager":true|false|null}] (null = sair). Sair de quem não é
// membro e papel igual ao atual não mudam nada; se nada muda, não grava.
func (s *Session) UpdateGroupMembers(id, changesJSON string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return "", fail(codeInput, "id de grupo inválido")
	}
	changes, err := parseMemberChanges(changesJSON)
	if err != nil {
		return "", err
	}
	g, err := s.group(ctx, id)
	if err != nil {
		return "", err
	}
	cur := map[string]pbGroupUser{}
	result := map[string]bool{} // usuário → gerente, depois das mudanças
	order := []string{}
	for _, m := range g.GroupsUsers {
		uid := strings.ToLower(m.UserID)
		cur[uid] = m
		result[uid] = m.IsAdmin
		order = append(order, uid)
	}
	ops := []map[string]any{}
	var addIDs []string
	for _, c := range changes {
		m, isMember := cur[c.userID]
		switch {
		case c.manager == nil:
			if isMember {
				if !validID(m.ID) {
					return "", errFormat
				}
				ops = append(ops, map[string]any{"id": m.ID, "delete": true})
				delete(result, c.userID)
			}
		case isMember:
			if m.IsAdmin != *c.manager {
				if !validID(m.ID) {
					return "", errFormat
				}
				ops = append(ops, map[string]any{"id": m.ID, "is_admin": *c.manager})
				result[c.userID] = *c.manager
			}
		default:
			addIDs = append(addIDs, c.userID)
			result[c.userID] = *c.manager
			order = append(order, c.userID)
		}
	}
	if len(ops) == 0 && len(addIDs) == 0 {
		return toJSON(viewGroup(g)) // nada muda
	}
	managers := 0
	for _, isMgr := range result {
		if isMgr {
			managers++
		}
	}
	if managers == 0 {
		return "", errNoManager
	}
	adds := map[string]*pbUserState{}
	if len(addIDs) > 0 {
		// O 5.10 ignora em silêncio a adição pedida por quem não é gerente.
		if me, ok := cur[strings.ToLower(s.me)]; !ok || !me.IsAdmin {
			return "", fail(codePermission, textAddNeedsManager)
		}
		var users []pbUserState
		if status, err := s.get(ctx, "/users.json", usersQuery{}, &users); err != nil {
			return "", s.mapErr(status, err, false)
		}
		byID := map[string]*pbUserState{}
		for i := range users {
			byID[strings.ToLower(users[i].ID)] = &users[i]
		}
		for _, uid := range addIDs {
			u := byID[uid]
			if u == nil || !u.usable() {
				return "", fail(codeInput, "só usuários ativos podem entrar no grupo")
			}
			adds[uid] = u
			ops = append(ops, map[string]any{"user_id": u.ID, "is_admin": result[uid]})
		}
	}
	body := map[string]any{"groups_users": ops}
	if len(adds) > 0 {
		secrets, err := s.groupSecrets(ctx, id, ops, adds)
		if err != nil {
			return "", err
		}
		if len(secrets) > 0 {
			body["secrets"] = secrets
		}
	}
	if err := s.send(ctx, http.MethodPut, "/groups/"+id+".json", body, nil); err != nil {
		return "", s.groupErr(err, "", len(adds) > 0)
	}
	fallback := groupView{ID: g.ID, Name: g.Name, Members: []member{}}
	for _, uid := range order {
		if isMgr, ok := result[uid]; ok {
			userID := uid
			if m, ok := cur[uid]; ok {
				userID = m.UserID
			} else if u := adds[uid]; u != nil {
				userID = u.ID
			}
			fallback.Members = append(fallback.Members, member{UserID: userID, Manager: isMgr})
			delete(result, uid) // ids repetidos em order
		}
	}
	again, rerr := s.group(ctx, id)
	if rerr != nil {
		return toJSON(fallback)
	}
	for uid := range adds {
		found := false
		for _, m := range again.GroupsUsers {
			if strings.EqualFold(m.UserID, uid) {
				found = true
			}
		}
		if !found {
			// O servidor ignorou a adição (a conta deixou de ser gerente no meio).
			return "", fail(codePermission, textAddNeedsManager+" (as outras mudanças foram gravadas)")
		}
	}
	return toJSON(viewGroup(again))
}

// ---------------------------------------------------------------- excluir pasta

type childrenQuery struct {
	HasParent []string `url:"filter[has-parent][],omitempty"`
}

type pbChild struct {
	ID             string `json:"id"`
	FolderParentID string `json:"folder_parent_id"`
}

// DeleteFolder exclui uma pasta vazia (contrato 12.1). Exige "pode editar" ou
// "dono" (regra do servidor). Com subpastas ou itens visíveis para a conta →
// NOT_EMPTY sem enviar. DELETE sem cascade.
func (s *Session) DeleteFolder(id string) (err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return fail(codeInput, "id de pasta inválido")
	}
	f, err := s.folder(ctx, id)
	if err != nil {
		return err
	}
	if folderPerm(f) < permUpdate {
		return fail(codePermission, "você não pode excluir esta pasta")
	}
	// O filtro vem do servidor; a conferência do folder_parent_id aqui vale
	// mesmo se ele for ignorado.
	for _, path := range []string{"/folders.json", "/resources.json"} {
		var list []pbChild
		if status, err := s.get(ctx, path, childrenQuery{HasParent: []string{id}}, &list); err != nil {
			return s.mapErr(status, err, false)
		}
		for _, c := range list {
			if strings.EqualFold(c.FolderParentID, id) && !strings.EqualFold(c.ID, id) {
				return errFolderNotEmpt
			}
		}
	}
	return s.folderErr(s.send(ctx, http.MethodDelete, "/folders/"+id+".json", nil, nil), "")
}
