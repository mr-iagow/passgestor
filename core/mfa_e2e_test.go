package core

// Liga o MFA por TOTP no servidor descartável. Rodar em banco limpo: PB_MFA=1.

import (
	"context"
	"encoding/json"
	"net/url"
	"os"
	"testing"
	"time"

	"github.com/passbolt/go-passbolt/helper"
)

func TestE2EMFA(t *testing.T) {
	base, invite := os.Getenv("PB_URL"), os.Getenv("PB_INVITE")
	if os.Getenv("PB_MFA") == "" || base == "" || invite == "" {
		t.Skip("defina PB_MFA, PB_URL e PB_INVITE")
	}
	key := activate(t, base, invite)
	s, err := connect(t, base, key)
	must(t, err, "login sem MFA")
	ctx := context.Background()
	_, err = s.client.DoCustomRequestV5(ctx, "POST", "/mfa/settings.json", map[string]any{"providers": []string{"totp"}}, nil)
	must(t, err, "ligar TOTP na organização")
	res, err := s.client.DoCustomRequestV5(ctx, "GET", "/mfa/setup/totp.json", nil, nil)
	must(t, err, "iniciar cadastro TOTP")
	var setup struct {
		URI string `json:"otpProvisioningUri"`
	}
	must(t, json.Unmarshal(res.Body, &setup), "ler cadastro")
	u, err := url.Parse(setup.URI)
	must(t, err, "ler URI")
	secret := u.Query().Get("secret")
	code, err := helper.GenerateOTPCode(secret, time.Now())
	must(t, err, "gerar código")
	_, err = s.client.DoCustomRequestV5(ctx, "POST", "/mfa/setup/totp.json", map[string]string{"otpProvisioningUri": setup.URI, "totp": code}, nil)
	must(t, err, "cadastrar TOTP")

	login := func(totp string) (*Session, error) {
		n, err := NewSession(base, key, pass)
		must(t, err, "abrir chave")
		fp, err := n.ServerFingerprint()
		must(t, err, "impressão digital")
		return n, n.Login(fp, totp)
	}
	_, err = login("")
	refused(t, err, codeMFARequired, "sem código")
	_, err = login("000000")
	refused(t, err, codeMFAInvalid, "código errado")
	// O servidor não aceita reutilizar o código do cadastro: esperar o próximo.
	time.Sleep(time.Duration(31-time.Now().Unix()%30) * time.Second)
	code, err = helper.GenerateOTPCode(secret, time.Now())
	must(t, err, "gerar código novo")
	n, err := login(code)
	must(t, err, "login com código certo")
	_, err = n.ListUsers()
	must(t, err, "listar com MFA")
	must(t, n.Logout(), "logoff com MFA")
}
