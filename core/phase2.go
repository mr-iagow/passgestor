package core

import (
	"encoding/json"
	"errors"
	"net/http"
	"sort"
	"strings"
	"time"

	"github.com/passbolt/go-passbolt/api"
)

// Me devolve o usuário logado em JSON, no mesmo formato de ListUsers.
//
// Busca na listagem (GetUsers com contain[LastLoggedIn]) e não em GetMe: o
// /users/me.json da go-passbolt não pede o último acesso, então lastLogin
// viria vazio. A listagem traz role e last_logged_in como em ListUsers.
// Se o próprio usuário não aparecer na lista (não deveria), cai para GetMe.
func (s *Session) Me() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	list, err := s.users(ctx)
	if err != nil {
		return "", err
	}
	for _, u := range list {
		if u.ID == s.me {
			return toJSON(u)
		}
	}
	u, err := s.client.GetMe(ctx)
	if err != nil {
		return "", err
	}
	return toJSON(view(*u))
}

type healthView struct {
	Application string            `json:"application"`
	Database    string            `json:"database"`
	GPG         string            `json:"gpg"`
	SSL         string            `json:"ssl"`
	SMTP        string            `json:"smtp"`
	CheckedAt   string            `json:"checkedAt"`
	Details     map[string]string `json:"details"`
}

const (
	hOK      = "ok"
	hWarn    = "warn"
	hFail    = "fail"
	hUnknown = "unknown"
)

// healthChecks: para cada item do contrato, as seções da resposta do Passbolt
// e as verificações (booleanos, true = saudável) que contam, com a gravidade
// quando falham. **[validar]** no servidor real: os nomes vêm do healthcheck do
// Passbolt (passbolt_api, Utility/Healthchecks) e podem mudar entre versões.
//
// A go-passbolt v0.8.5 só tem PerformHealthCheck, que devolve o corpo cru
// (json.RawMessage), sem tipos; por isso a tabela abaixo.
//
// Regra de cada item:
//   - nenhuma das seções existe, ou nenhuma verificação conhecida veio como
//     booleano → "unknown";
//   - alguma verificação de gravidade fail veio false → "fail";
//   - senão, alguma de gravidade warn veio false → "warn";
//   - senão → "ok".
//
// Só as chaves desta tabela são lidas; o resto (inclusive "info", com caminhos
// de chave, URLs e configuração) é ignorado. details[item] lista só os nomes
// das verificações que falharam (tirados desta tabela, nunca texto livre do
// servidor), ex.: "fail: peerValid; warn: notSelfSigned".
var healthChecks = []struct {
	item     string
	sections []string
	checks   map[string]string // chave -> gravidade se false
}{
	{"application", []string{"application", "core", "environment", "configFile"}, map[string]string{
		// application
		"latestVersion": hWarn, "sslForce": hWarn, "sslFullBaseUrl": hWarn, "seleniumDisabled": hFail,
		"robotsIndexDisabled": hWarn, "jsProd": hWarn, "schema": hWarn, "emailNotificationEnabled": hWarn,
		// core
		"cache": hFail, "debugDisabled": hWarn, "salt": hFail, "fullBaseUrl": hFail,
		"validFullBaseUrl": hFail, "fullBaseUrlReachable": hWarn,
		// environment
		"phpVersion": hFail, "pcre": hFail, "mbstring": hFail, "gnupg": hFail, "intl": hFail,
		"image": hFail, "tmpWritable": hFail, "logWritable": hFail,
		// configFile
		"app": hWarn, "passbolt": hWarn,
	}},
	{"database", []string{"database"}, map[string]string{
		"connect": hFail, "supportedBackend": hFail, "tablesCount": hFail, "defaultContent": hFail,
	}},
	{"gpg", []string{"gpg"}, map[string]string{
		"lib": hFail, "gpgHome": hFail, "gpgHomeWritable": hFail, "gpgKey": hFail, "gpgKeyNotDefault": hFail,
		"gpgKeyPublic": hFail, "gpgKeyPrivate": hFail, "gpgKeyPublicReadable": hFail, "gpgKeyPrivateReadable": hFail,
		"gpgKeyPublicFingerprint": hFail, "gpgKeyPrivateFingerprint": hFail, "gpgKeyPublicEmail": hWarn,
		"gpgKeyPublicInKeyring": hFail, "canEncrypt": hFail, "canSign": hFail, "canEncryptSign": hFail,
		"canDecrypt": hFail, "canDecryptVerify": hFail, "canVerify": hFail,
	}},
	{"ssl", []string{"ssl"}, map[string]string{
		"peerValid": hFail, "hostValid": hFail, "notSelfSigned": hWarn,
	}},
	// smtpSettings: isEnabled false = e-mails (convites) não saem. errorMessage
	// é tratado à parte (não booleano) e seu texto nunca é copiado.
	{"smtp", []string{"smtpSettings"}, map[string]string{
		"isEnabled": hFail,
	}},
}

// HealthCheck consulta GET /healthcheck.json (só admin) e devolve o JSON Health
// do contrato. Formato **[validar]** no servidor real.
//
// Erros: 403/404 ou corpo em formato inesperado → HEALTH_UNAVAILABLE.
// 401 e falhas de rede voltam sem código, como nas outras chamadas.
func (s *Session) HealthCheck() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	raw, res, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, "GET", "/healthcheck.json", nil, nil)
	if err != nil {
		var apiErr *api.APIError
		switch {
		case res != nil && strings.HasSuffix(res.Header.URL, "/mfa/verify/error.json"):
			// Desafio de MFA (403): não é falta de permissão do healthcheck.
		case errors.As(err, &apiErr) && (apiErr.StatusCode == http.StatusForbidden || apiErr.StatusCode == http.StatusNotFound):
			return "", fail(codeHealth, "verificação de saúde indisponível para esta conta ou servidor")
		case raw != nil && (raw.StatusCode == http.StatusForbidden || raw.StatusCode == http.StatusNotFound):
			return "", fail(codeHealth, "verificação de saúde indisponível para esta conta ou servidor")
		case raw != nil && raw.StatusCode == http.StatusOK && apiErr == nil:
			// 200 com corpo que não é a resposta JSON do Passbolt.
			return "", fail(codeHealth, "resposta do servidor em formato inesperado")
		}
		return "", err
	}
	h, ok := mapHealth(res.Body)
	if !ok {
		return "", fail(codeHealth, "resposta do servidor em formato inesperado")
	}
	h.CheckedAt = time.Now().UTC().Format(time.RFC3339)
	return toJSON(h)
}

// mapHealth aplica healthChecks ao corpo. ok=false se o corpo não for um objeto
// ou se nenhum item puder ser avaliado (tudo "unknown").
func mapHealth(body json.RawMessage) (healthView, bool) {
	h := healthView{Details: map[string]string{}}
	var sections map[string]json.RawMessage
	if json.Unmarshal(body, &sections) != nil || sections == nil {
		return h, false
	}
	known := false
	for _, hc := range healthChecks {
		failed := map[string][]string{}
		seen := false
		for _, name := range hc.sections {
			var fields map[string]json.RawMessage
			if json.Unmarshal(sections[name], &fields) != nil {
				continue
			}
			for key, sev := range hc.checks {
				var v bool
				if json.Unmarshal(fields[key], &v) != nil {
					continue // ausente, null ou não booleano
				}
				seen = true
				if !v {
					failed[sev] = append(failed[sev], key)
				}
			}
			if hc.item == "smtp" {
				var msg string
				if json.Unmarshal(fields["errorMessage"], &msg) == nil {
					seen = true
					if strings.TrimSpace(msg) != "" {
						failed[hFail] = append(failed[hFail], "errorMessage")
					}
				}
			}
		}
		status := hUnknown
		switch {
		case !seen:
		case len(failed[hFail]) > 0:
			status = hFail
		case len(failed[hWarn]) > 0:
			status = hWarn
		default:
			status = hOK
		}
		if seen {
			known = true
		}
		var parts []string
		for _, sev := range []string{hFail, hWarn} {
			if keys := failed[sev]; len(keys) > 0 {
				sort.Strings(keys)
				parts = append(parts, sev+": "+strings.Join(keys, ", "))
			}
		}
		if len(parts) > 0 {
			h.Details[hc.item] = strings.Join(parts, "; ")
		}
		switch hc.item {
		case "application":
			h.Application = status
		case "database":
			h.Database = status
		case "gpg":
			h.GPG = status
		case "ssl":
			h.SSL = status
		case "smtp":
			h.SMTP = status
		}
	}
	return h, known
}
