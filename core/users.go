package core

import (
	"context"
	"encoding/json"
	"errors"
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

type deleteCheck struct {
	Deletable bool `json:"deletable"`
	// motivos: group_manager, resource_owner, folder_owner
	Reasons []string `json:"reasons"`
}

func (s *Session) checkDelete(ctx context.Context, id string) (deleteCheck, error) {
	res := deleteCheck{Reasons: []string{}}
	err := s.client.DeleteUserDryrun(ctx, id)
	if err == nil {
		res.Deletable = true
		return res, nil
	}
	var apiErr *api.APIError
	if !errors.As(err, &apiErr) || apiErr.StatusCode != 400 {
		return res, err
	}
	var body struct {
		Errors map[string]map[string]json.RawMessage `json:"errors"`
	}
	if json.Unmarshal([]byte(apiErr.Body), &body) != nil {
		return res, err
	}
	for _, k := range []struct{ group, rule, reason string }{
		{"groups", "sole_manager", "group_manager"},
		{"resources", "sole_owner", "resource_owner"},
		{"folders", "sole_owner", "folder_owner"},
	} {
		if _, ok := body.Errors[k.group][k.rule]; ok {
			res.Reasons = append(res.Reasons, k.reason)
		}
	}
	if len(res.Reasons) == 0 {
		return res, err
	}
	return res, nil
}

// CheckDelete simula a exclusão e devolve {"deletable":bool,"reasons":[...]}.
func (s *Session) CheckDelete(id string) (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	res, err := s.checkDelete(ctx, id)
	if err != nil {
		return "", err
	}
	return toJSON(res)
}

// DeleteUser exclui em definitivo. confirmEmail deve ser o e-mail do usuário.
// Se houver bloqueio, o servidor recusa; não há transferência de propriedade aqui.
func (s *Session) DeleteUser(id, confirmEmail string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	u, err := s.guard(ctx, id)
	if err != nil {
		return err
	}
	if !strings.EqualFold(strings.TrimSpace(confirmEmail), u.Email) {
		return fail(codeConfirm, "o e-mail digitado não confere")
	}
	return s.client.DeleteUser(ctx, id)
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
