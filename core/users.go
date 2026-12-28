package core

import (
	"context"
	"errors"
	"net/http"
	"net/mail"
	"strings"
	"time"

	"github.com/passbolt/go-passbolt/api"
)

type userView struct {
	ID        string `json:"id"`
	Email     string `json:"email"`
	FirstName string `json:"firstName"`
	LastName  string `json:"lastName"`
	Role      string `json:"role"`
	// active, pending (não ativou) ou suspended
	Status    string `json:"status"`
	LastLogin string `json:"lastLogin"`
}

func view(u api.User) userView {
	v := userView{ID: u.ID, Email: u.Username, LastLogin: u.LastLoggedIn, Status: "active"}
	if u.Profile != nil {
		v.FirstName, v.LastName = u.Profile.FirstName, u.Profile.LastName
	}
	if u.Role != nil {
		v.Role = u.Role.Name
	}
	switch {
	case u.Disabled != nil && !u.Disabled.IsZero() && !u.Disabled.After(time.Now()):
		v.Status = "suspended"
	case !u.Active:
		v.Status = "pending"
	}
	return v
}

func (s *Session) users(ctx context.Context) ([]userView, error) {
	list, err := s.client.GetUsers(ctx, &api.GetUsersOptions{ContainLastLoggedIn: true})
	if err != nil {
		return nil, err
	}
	out := make([]userView, 0, len(list))
	for _, u := range list {
		out = append(out, view(u))
	}
	return out, nil
}

// ListUsers devolve todos os usuários em JSON.
func (s *Session) ListUsers() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	list, err := s.users(ctx)
	if err != nil {
		return "", err
	}
	return toJSON(list)
}

func (s *Session) roleID(ctx context.Context, name string) (string, error) {
	roles, err := s.client.GetRoles(ctx)
	if err != nil {
		return "", err
	}
	for _, r := range roles {
		if r.Name == name && name != "guest" {
			return r.ID, nil
		}
	}
	return "", fail(codeRole, "papel inexistente")
}

// ListRoles devolve os nomes dos papéis atribuíveis, em JSON.
func (s *Session) ListRoles() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	roles, err := s.client.GetRoles(ctx)
	if err != nil {
		return "", err
	}
	names := []string{}
	for _, r := range roles {
		if r.Name != "guest" {
			names = append(names, r.Name)
		}
	}
	return toJSON(names)
}

// InviteUser cria o usuário; o Passbolt envia o e-mail de ativação.
// Devolve o id criado.
func (s *Session) InviteUser(email, firstName, lastName, role string) (string, error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	email, firstName, lastName = strings.TrimSpace(email), strings.TrimSpace(firstName), strings.TrimSpace(lastName)
	if a, err := mail.ParseAddress(email); err != nil || a.Address != email || firstName == "" || lastName == "" {
		return "", fail(codeInput, "informe e-mail válido, nome e sobrenome")
	}
	rid, err := s.roleID(ctx, role)
	if err != nil {
		return "", err
	}
	u, err := s.client.CreateUser(ctx, api.User{Username: email, RoleID: rid,
		Profile: &api.Profile{FirstName: firstName, LastName: lastName}})
	if err != nil {
		return "", err
	}
	return u.ID, nil
}

// target busca o usuário e conta os outros administradores ativos.
func (s *Session) target(ctx context.Context, id string) (userView, int, error) {
	list, err := s.users(ctx)
	if err != nil {
		return userView{}, 0, err
	}
	var found *userView
	others := 0
	for i, u := range list {
		if u.ID == id {
			found = &list[i]
		} else if u.Role == "admin" && u.Status == "active" {
			others++
		}
	}
	if found == nil {
		return userView{}, 0, fail(codeInput, "usuário não encontrado")
	}
	return *found, others, nil
}

// guard impede agir sobre a própria conta ou sobre o último admin ativo.
func (s *Session) guard(ctx context.Context, id string) (userView, error) {
	if id == s.me {
		return userView{}, fail(codeSelf, "não é permitido na própria conta")
	}
	u, others, err := s.target(ctx, id)
	if err != nil {
		return u, err
	}
	if u.Role == "admin" && others == 0 {
		return u, fail(codeLastAdmin, "é o último administrador ativo")
	}
	return u, nil
}

// put envia só os campos informados, para não sobrescrever os demais.
func (s *Session) put(ctx context.Context, id string, body map[string]any) error {
	_, err := s.client.DoCustomRequestV5(ctx, "PUT", "/users/"+id+".json", body, nil)
	return err
}

// UpdateUser altera nome e papel. Campo vazio não é alterado.
func (s *Session) UpdateUser(id, firstName, lastName, role string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	u, _, err := s.target(ctx, id)
	if err != nil {
		return err
	}
	body := map[string]any{}
	firstName, lastName = strings.TrimSpace(firstName), strings.TrimSpace(lastName)
	if firstName != "" || lastName != "" {
		if firstName == "" {
			firstName = u.FirstName
		}
		if lastName == "" {
			lastName = u.LastName
		}
		body["profile"] = map[string]string{"first_name": firstName, "last_name": lastName}
	}
	if role != "" && role != u.Role {
		if _, err := s.guard(ctx, id); err != nil {
			return err
		}
		rid, err := s.roleID(ctx, role)
		if err != nil {
			return err
		}
		body["role_id"] = rid
	}
	if len(body) == 0 {
		return nil
	}
	return s.put(ctx, id, body)
}

// Suspend bloqueia o acesso sem apagar nada.
func (s *Session) Suspend(id string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	if _, err := s.guard(ctx, id); err != nil {
		return err
	}
	// O Passbolt recusa fuso na data (RFC 3339 dá erro 400): enviar UTC sem sufixo.
	// Um minuto atrás, para valer na hora mesmo com o relógio do celular adiantado.
	return s.put(ctx, id, map[string]any{"disabled": time.Now().Add(-time.Minute).UTC().Format("2006-01-02 15:04:05")})
}

// Reactivate remove a suspensão.
func (s *Session) Reactivate(id string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	// Mesmo cuidado das outras escritas: o id só vai para o caminho depois de conferido.
	if _, _, err := s.target(ctx, id); err != nil {
		return err
	}
	return s.put(ctx, id, map[string]any{"disabled": nil})
}

type groupRef struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type deleteCheck struct {
	Deletable bool `json:"deletable"`
	// motivos: group_manager, resource_owner, folder_owner
	Reasons []string `json:"reasons"`
	// Fase 6 (contrato 12.1): grupos de que ele é o único gerente e quantos
	// itens e pastas compartilhados só ele é dono (contagem, nunca nomes).
	Groups        []groupRef `json:"groups"`
	ResourceCount int        `json:"resourceCount"`
	FolderCount   int        `json:"folderCount"`
}

var errUserGone = fail(codeGone, "este usuário não está mais disponível")

// userErr traduz a falha do dry-run ou da exclusão de usuário: 401 →
// NO_SESSION; 403 → PERMISSION_DENIED; 404 → RESOURCE_GONE; 400 com
// sole_manager/sole_owner → DELETE_BLOCKED; outro 400 → INVALID_INPUT só com
// nomes. Sem resposta volta como veio (UNREACHABLE no app).
func (s *Session) userErr(err error) error {
	var apiErr *api.APIError
	if err == nil || !errors.As(err, &apiErr) {
		return err
	}
	switch apiErr.StatusCode {
	case http.StatusUnauthorized:
		return s.mapErr(apiErr.StatusCode, err, false)
	case http.StatusForbidden:
		return fail(codePermission, "você não tem permissão para excluir este usuário")
	case http.StatusNotFound:
		return errUserGone
	case http.StatusBadRequest, http.StatusUnprocessableEntity, http.StatusConflict:
		if _, ok := parseSoleBlocks(apiErr.Body); ok {
			return fail(codeDeleteBlocked, "o servidor recusou a exclusão: ainda é o único gerente de grupo ou o único dono de itens ou pastas compartilhados")
		}
		names := errorNames(apiErr.Body)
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

// checkDelete roda o dry-run do servidor (não grava, não marca envio).
func (s *Session) checkDelete(ctx context.Context, id string) (deleteCheck, error) {
	res := deleteCheck{Reasons: []string{}, Groups: []groupRef{}}
	err := s.client.DeleteUserDryrun(ctx, id)
	if err == nil {
		res.Deletable = true
		return res, nil
	}
	var apiErr *api.APIError
	if !errors.As(err, &apiErr) || apiErr.StatusCode != http.StatusBadRequest {
		return res, s.userErr(err)
	}
	b, ok := parseSoleBlocks(apiErr.Body)
	if !ok {
		return res, s.userErr(err)
	}
	if b.hasGroups {
		res.Reasons = append(res.Reasons, "group_manager")
		names, nerr := s.groupNames(ctx) // nomes pela lista de grupos
		for _, g := range b.groups {
			name := g.Name
			if nerr == nil {
				for gid, n := range names {
					if strings.EqualFold(gid, g.ID) {
						name = n
					}
				}
			}
			res.Groups = append(res.Groups, groupRef{ID: g.ID, Name: name})
		}
	}
	if b.hasRes {
		res.Reasons = append(res.Reasons, "resource_owner")
		res.ResourceCount = b.resources
	}
	if b.hasFolders {
		res.Reasons = append(res.Reasons, "folder_owner")
		res.FolderCount = b.folders
	}
	return res, nil
}

// CheckDelete simula a exclusão e devolve {"deletable","reasons","groups",
// "resourceCount","folderCount"} (contrato 12.1). Só leitura: não exige o modo.
// Própria conta → SELF_ACTION.
func (s *Session) CheckDelete(id string) (out string, err error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	defer recoverWrite(&err, nil)
	id = strings.TrimSpace(id)
	if strings.EqualFold(id, s.me) {
		return "", fail(codeSelf, "não é permitido na própria conta")
	}
	if !validID(id) {
		return "", fail(codeInput, "id de usuário inválido")
	}
	res, err := s.checkDelete(ctx, id)
	if err != nil {
		return "", err
	}
	return toJSON(res)
}

// DeleteUser exclui em definitivo (contrato 12.1). Ordem: READ_ONLY → própria
// conta (SELF_ACTION) e último admin ativo (LAST_ADMIN) → e-mail
// (CONFIRMATION_MISMATCH) → dry-run de novo (bloqueado → DELETE_BLOCKED, nada
// enviado) → DELETE. Não há transferência de propriedade aqui.
func (s *Session) DeleteUser(id, confirmEmail string) (err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()
	id = strings.TrimSpace(id)
	if strings.EqualFold(id, s.me) {
		return fail(codeSelf, "não é permitido na própria conta")
	}
	if !validID(id) {
		return fail(codeInput, "id de usuário inválido")
	}
	u, others, err := s.target(ctx, id)
	if err != nil {
		if strings.HasPrefix(err.Error(), codeInput+":") {
			return errUserGone // não está mais na lista
		}
		return s.mapErr(0, err, false)
	}
	if u.Role == "admin" && others == 0 {
		return fail(codeLastAdmin, "é o último administrador ativo")
	}
	if !strings.EqualFold(strings.TrimSpace(confirmEmail), u.Email) {
		return fail(codeConfirm, "o e-mail digitado não confere")
	}
	chk, err := s.checkDelete(ctx, u.ID)
	if err != nil {
		return err
	}
	if !chk.Deletable {
		return fail(codeDeleteBlocked, "o servidor recusou a exclusão: ainda é o único gerente de grupo ou o único dono de itens ou pastas compartilhados")
	}
	return s.userErr(s.send(ctx, http.MethodDelete, "/users/"+u.ID+".json", nil, nil))
}

type groupView struct {
	ID      string   `json:"id"`
	Name    string   `json:"name"`
	Members []member `json:"members"`
}

type member struct {
	UserID  string `json:"userId"`
	Manager bool   `json:"manager"`
}

// ListGroups devolve os grupos e seus membros em JSON.
func (s *Session) ListGroups() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	list, err := s.client.GetGroups(ctx, &api.GetGroupsOptions{ContainGroupsUsers: true})
	if err != nil {
		return "", err
	}
	out := []groupView{}
	for _, g := range list {
		v := groupView{ID: g.ID, Name: g.Name, Members: []member{}}
		for _, m := range g.GroupUsers {
			v.Members = append(v.Members, member{UserID: m.UserID, Manager: m.IsAdmin})
		}
		out = append(out, v)
	}
	return toJSON(out)
}
