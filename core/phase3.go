package core

// Fase 3: reenviar convite e redefinir MFA (contrato, seção 6).

import (
	"errors"

	"github.com/passbolt/go-passbolt/api"
)

// serverRefusal dá INVALID_INPUT às recusas do servidor que dependem do pedido
// (statuses). 401/403, 5xx e erros de rede seguem sem código (CoreError.kt).
// O texto do servidor não é repassado.
func serverRefusal(err error, statuses ...int) error {
	var apiErr *api.APIError
	if err == nil || !errors.As(err, &apiErr) {
		return err
	}
	for _, st := range statuses {
		if apiErr.StatusCode == st {
			return fail(codeInput, "o servidor recusou o pedido para este usuário")
		}
	}
	return err
}

// ResendInvite reenvia o e-mail de ativação. Só para usuário pendente (não
// ativou a conta e não está suspenso); outro estado dá NOT_PENDING.
// Com admin logado, o Passbolt gera um novo token de cadastro e manda o mesmo
// e-mail do convite ("Welcome to passbolt").
func (s *Session) ResendInvite(id string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	u, err := s.guard(ctx, id)
	if err != nil {
		return err
	}
	// Ativo receberia o e-mail de recuperação de conta; suspenso, nada (com 200).
	if u.Status != "pending" {
		return fail(codeNotPending, "só é possível reenviar o convite a quem ainda não ativou a conta")
	}
	_, err = s.client.DoCustomRequestV5(ctx, "POST", "/users/recover.json", map[string]string{"username": u.Email}, nil)
	return serverRefusal(err, 400, 404)
}

// ResetMFA apaga a configuração de MFA do usuário; no próximo login ele
// configura de novo. Sem MFA configurado, o servidor responde sucesso.
func (s *Session) ResetMFA(id string) error {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return err
	}
	defer cancel()
	if _, err := s.guard(ctx, id); err != nil {
		return err
	}
	// id já conferido contra a listagem do servidor (guard → target).
	_, err = s.client.DoCustomRequestV5(ctx, "DELETE", "/mfa/setup/"+id+".json", nil, nil)
	// 404: rota inexistente (plugin de MFA desligado). Não é sessão expirada.
	var apiErr *api.APIError
	if errors.As(err, &apiErr) && apiErr.StatusCode == 404 {
		return fail(codeUnavailable, "o servidor não oferece a redefinição de MFA")
	}
	return serverRefusal(err, 400)
}
