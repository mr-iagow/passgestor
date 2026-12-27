package core

// Dados fictícios da Fase 4 (F4-14 item 2) no Passbolt DESCARTÁVEL (scripts/e2e.ps1).
// Nunca use o da empresa. Requer PB_URL, PB_INVITE_SEED (admin novo, só deste
// teste) e PB_TOKENDB. PB_SEED_N: quantos itens em massa (padrão 0; o script usa 500).
//
// Liga os metadados cifrados do Passbolt 5 como a extensão faz no primeiro
// acesso do admin (chave de metadados compartilhada, também entregue ao
// servidor), cria pastas aninhadas, um grupo, itens de cada tipo v4 e v5, TOTP
// SHA1/6/30, SHA256/8/60 e SHA512/7/30, um TOTP inválido, compartilhamentos,
// favorito, expirado e a massa. Todos os segredos são fictícios e conhecidos
// por este arquivo (seedTOTP, seedItems), para os testes de leitura compararem.
// Os dados ficam no servidor descartável depois do teste (para o app no aparelho).

import (
	"context"
	"encoding/base32"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/google/uuid"
	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

// Sementes do Apêndice B do RFC 6238 (fictícias e públicas), em base32.
var (
	seedSHA1   = base32.StdEncoding.EncodeToString([]byte("12345678901234567890"))
	seedSHA256 = base32.StdEncoding.EncodeToString([]byte("12345678901234567890123456789012"))
	seedSHA512 = base32.StdEncoding.EncodeToString([]byte("1234567890123456789012345678901234567890123456789012345678901234"))
)

type seedItem struct {
	slug, folder, name string
	meta, secret       map[string]any
	share              string // "group", "user" ou "" (só o admin)
	favorite, expired  bool
}

func totpField(key string, digits, period int, alg string) map[string]any {
	return map[string]any{"secret_key": key, "digits": digits, "period": period, "algorithm": alg}
}

// seedItems: os itens fixos. As pastas são "raiz", "infra" e "servidores".
func seedItems() []seedItem {
	cf1, cf2 := uuid.NewString(), uuid.NewString()
	return []seedItem{
		{slug: "v5-default", folder: "infra", name: "Roteador escritório",
			meta:   map[string]any{"name": "Roteador escritório", "username": "admin", "uris": []string{"https://roteador.example.com"}},
			secret: map[string]any{"password": "Senha-Ficticia-01", "description": "Nota cifrada fictícia 01"},
			share:  "group", favorite: true},
		{slug: "v5-default", folder: "raiz", name: "Wi-Fi visitantes", // o 5.10 recusa criar v5-password-string (legado)
			meta:   map[string]any{"name": "Wi-Fi visitantes", "username": "visitante", "uris": []string{"https://wifi.example.com"}, "description": "Descrição em metadados fictícia"},
			secret: map[string]any{"password": "Wifi-Ficticia-02"},
			share:  "user", expired: true},
		{slug: "v5-default-with-totp", folder: "servidores", name: "VPN com TOTP SHA1",
			meta:   map[string]any{"name": "VPN com TOTP SHA1", "username": "vpn.teste", "uris": []string{"https://vpn.example.com"}},
			secret: map[string]any{"password": "Vpn-Ficticia-03", "description": "TOTP SHA1/6/30", "totp": totpField(seedSHA1, 6, 30, "SHA1")}},
		{slug: "v5-totp-standalone", folder: "servidores", name: "Só TOTP SHA256",
			meta:   map[string]any{"name": "Só TOTP SHA256", "uris": []string{"https://painel.example.com"}},
			secret: map[string]any{"totp": totpField(seedSHA256, 8, 60, "SHA256")},
			share:  "group"},
		{slug: "v5-totp-standalone", folder: "servidores", name: "TOTP inválido",
			meta:   map[string]any{"name": "TOTP inválido"},
			secret: map[string]any{"totp": totpField("0189-INVALIDO!", 6, 30, "SHA1")}},
		{slug: "v5-note", folder: "raiz", name: "Nota fictícia",
			meta:   map[string]any{"name": "Nota fictícia"},
			secret: map[string]any{"description": "Texto da nota fictícia 04"}},
		{slug: "v5-custom-fields", folder: "infra", name: "Campos extras",
			meta: map[string]any{"name": "Campos extras", "custom_fields": []any{
				map[string]any{"id": cf1, "type": "text", "metadata_key": "Servidor"},
				map[string]any{"id": cf2, "type": "password", "metadata_key": "PIN"}}},
			secret: map[string]any{"custom_fields": []any{
				map[string]any{"id": cf1, "type": "text", "secret_value": "srv01.example.com"},
				map[string]any{"id": cf2, "type": "password", "secret_value": "0000-ficticio"}}}},
		{slug: "password-string", folder: "raiz", name: "V4 só senha",
			meta:   map[string]any{"name": "V4 só senha", "username": "v4.user", "uri": "https://v4.example.com", "description": "Descrição v4 em claro"},
			secret: map[string]any{"password": "V4-Ficticia-05"}},
		{slug: "password-and-description", folder: "raiz", name: "V4 senha e descrição",
			meta:   map[string]any{"name": "V4 senha e descrição", "username": "v4.desc", "uri": "https://v4desc.example.com"},
			secret: map[string]any{"password": "V4-Ficticia-06", "description": "Descrição v4 cifrada"}},
		{slug: "password-description-totp", folder: "servidores", name: "V4 senha + TOTP SHA512",
			meta:   map[string]any{"name": "V4 senha + TOTP SHA512", "username": "v4.totp", "uri": "https://v4totp.example.com"},
			secret: map[string]any{"password": "V4-Ficticia-07", "description": "TOTP SHA512/7/30", "totp": totpField(seedSHA512, 7, 30, "SHA512")}},
		{slug: "totp", folder: "raiz", name: "V4 só TOTP",
			meta:   map[string]any{"name": "V4 só TOTP", "uri": "https://v4so.example.com"},
			secret: map[string]any{"totp": totpField(seedSHA1, 6, 30, "SHA1")}},
	}
}

func seedClient(t *testing.T, base, key string) *api.Client {
	t.Helper()
	c, err := api.NewClient(nil, "", base, key, pass)
	if err != nil {
		t.Fatal(err)
	}
	if err := c.Login(context.Background()); err != nil {
		t.Fatal("login go-passbolt:", err)
	}
	return c
}

// seedMetadataV5 cria a chave de metadados compartilhada (cópia para o admin e
// para o servidor) e liga a criação de itens v5, mantendo a de v4.
func seedMetadataV5(t *testing.T, ctx context.Context, c *api.Client, base string) {
	t.Helper()
	k, err := crypto.PGP().KeyGeneration().AddUserId("Passbolt Metadata Key", "no-reply@passbolt.com").New().GenerateKey()
	must(t, err, "gerar chave de metadados")
	pub, err := k.GetArmoredPublicKey()
	must(t, err, "chave pública de metadados")
	priv, err := k.Armor()
	must(t, err, "chave privada de metadados")
	fp := strings.ToUpper(k.GetFingerprint())
	k.ClearPrivateParams()
	// Mapa, não api.MetadataPrivateKeyData: o omitempty tiraria "passphrase", que o
	// servidor exige (vazia) para repassar a chave aos usuários novos.
	data, err := json.Marshal(map[string]string{"object_type": "PASSBOLT_METADATA_PRIVATE_KEY", "domain": base, "fingerprint": fp, "armored_key": priv, "passphrase": ""})
	must(t, err, "montar chave privada")
	serverKey, _, err := c.GetPublicKey(ctx)
	must(t, err, "chave do servidor")
	forServer, err := c.EncryptMessageWithPublicKey(serverKey, string(data))
	must(t, err, "cifrar para o servidor")
	forMe, err := c.EncryptMessage(string(data))
	must(t, err, "cifrar para o admin")
	me := c.GetUserID()
	_, err = c.DoCustomRequestV5(ctx, "POST", "/metadata/keys.json", map[string]any{
		"armored_key": pub, "fingerprint": fp,
		"metadata_private_keys": []map[string]any{{"user_id": nil, "data": forServer}, {"user_id": me, "data": forMe}},
	}, nil)
	must(t, err, "enviar chave de metadados")
	_, err = c.DoCustomRequestV5(ctx, "POST", "/metadata/keys/settings.json", map[string]any{
		"allow_usage_of_personal_keys": false, "zero_knowledge_key_share": false}, nil)
	must(t, err, "configurar chaves de metadados")
	_, err = c.DoCustomRequestV5(ctx, "POST", "/metadata/types/settings.json", map[string]any{
		"default_resource_types": "v5", "default_folder_type": "v4", "default_tag_type": "v4", "default_comment_type": "v4",
		"allow_creation_of_v5_resources": true, "allow_creation_of_v5_folders": false, "allow_creation_of_v5_tags": false, "allow_creation_of_v5_comments": false,
		"allow_creation_of_v4_resources": true, "allow_creation_of_v4_folders": true, "allow_creation_of_v4_tags": true, "allow_creation_of_v4_comments": true,
		"allow_v4_v5_upgrade": false, "allow_v5_v4_downgrade": false}, nil)
	must(t, err, "ligar recursos v5")
}

// seedExpire marca o item como expirado (data no passado), se o servidor aceitar.
func seedExpire(ctx context.Context, c *api.Client, id string) error {
	res, err := c.DoCustomRequestV5(ctx, "GET", "/resources/"+id+".json", nil, nil)
	if err != nil {
		return err
	}
	var r map[string]any
	if err := json.Unmarshal(res.Body, &r); err != nil {
		return err
	}
	body := map[string]any{"expired": time.Now().UTC().Add(-48 * time.Hour).Format(time.RFC3339)}
	for _, f := range []string{"resource_type_id", "metadata", "metadata_key_id", "metadata_key_type", "folder_parent_id"} {
		if v, ok := r[f]; ok && v != nil {
			body[f] = v
		}
	}
	_, err = c.DoCustomRequestV5(ctx, "PUT", "/resources/"+id+".json", body, nil)
	return err
}

func TestE2EFase4Dados(t *testing.T) {
	base, invite, tokens := os.Getenv("PB_URL"), os.Getenv("PB_INVITE_SEED"), os.Getenv("PB_TOKENDB")
	if base == "" || invite == "" || tokens == "" {
		t.Skip("defina PB_URL, PB_INVITE_SEED e PB_TOKENDB (scripts/e2e.ps1)")
	}
	ctx := context.Background()
	adminKey := activate(t, base, invite)
	s, err := connect(t, base, adminKey)
	must(t, err, "login do admin dos dados")
	defer s.Close()

	ac := seedClient(t, base, adminKey)
	seedMetadataV5(t, ctx, ac, base)
	ac = seedClient(t, base, adminKey) // relê as configurações de metadados
	if st := ac.MetadataTypeSettings(); !st.AllowCreationOfV5Resources || !st.AllowCreationOfV4Resources {
		t.Fatalf("configuração de tipos não aplicada: %+v", st)
	}

	// Usuário de teste, ativado depois da chave de metadados.
	s.SetReadOnly(false)
	uid, err := s.InviteUser("usuario@example.com", "Usuario", "Teste", "user")
	must(t, err, "convidar usuário de teste")
	out, err := exec.Command(tokens, "usuario@example.com").Output()
	must(t, err, "link do usuário")
	userKey := activate(t, base, string(out))
	s.SetReadOnly(true)

	g, err := ac.CreateGroup(ctx, api.Group{Name: "Equipe Teste", GroupUsers: []api.GroupMembership{
		{UserID: ac.GetUserID(), IsAdmin: true}, {UserID: uid}}})
	must(t, err, "criar grupo Equipe Teste")

	folders := map[string]string{}
	folders["raiz"], err = helper.CreateFolder(ctx, ac, "", "Teste PassGestor")
	must(t, err, "pasta Teste PassGestor")
	folders["infra"], err = helper.CreateFolder(ctx, ac, folders["raiz"], "Infra")
	must(t, err, "pasta Infra")
	folders["servidores"], err = helper.CreateFolder(ctx, ac, folders["infra"], "Servidores")
	must(t, err, "pasta Servidores")

	ids := map[string]string{}
	for _, it := range seedItems() {
		id, err := helper.CreateResourceGeneric(ctx, ac, it.slug, folders[it.folder], it.meta, it.secret)
		must(t, seedDetail(err), fmt.Sprintf("criar %s (%s)", it.name, it.slug))
		ids[it.name] = id
		switch it.share {
		case "group":
			must(t, helper.ShareResourceWithUsersAndGroups(ctx, ac, id, nil, []string{g.ID}, 1), "compartilhar com o grupo: "+it.name)
		case "user":
			must(t, helper.ShareResourceWithUsersAndGroups(ctx, ac, id, []string{uid}, nil, 1), "compartilhar com o usuário: "+it.name)
		}
		if it.favorite {
			_, err := ac.CreateFavorite(ctx, id)
			must(t, err, "favoritar "+it.name)
		}
		if it.expired {
			if err := seedExpire(ctx, ac, id); err != nil {
				t.Logf("AVISO: servidor não aceitou marcar %q como expirado: %v", it.name, err)
			} else {
				t.Log("OK marcar como expirado:", it.name)
			}
		}
	}

	// Releitura pelo admin: a senha conhecida volta igual.
	_, name, _, _, pw, _, err := helper.GetResource(ctx, ac, ids["Roteador escritório"])
	must(t, err, "reler item v5")
	if name != "Roteador escritório" || pw != "Senha-Ficticia-01" {
		t.Fatal("releitura v5 diferente do esperado")
	}
	_, _, _, _, pw, _, err = helper.GetResource(ctx, ac, ids["V4 senha e descrição"])
	must(t, err, "reler item v4")
	if pw != "V4-Ficticia-06" {
		t.Fatal("releitura v4 diferente do esperado")
	}

	// O usuário de teste vê o do grupo e o dele, não o só do admin.
	uc := seedClient(t, base, userKey)
	res, err := uc.GetResources(ctx, nil)
	must(t, err, "usuário lista itens")
	seen := map[string]bool{}
	for _, r := range res {
		seen[r.ID] = true
	}
	if !seen[ids["Roteador escritório"]] || !seen[ids["Wi-Fi visitantes"]] || !seen[ids["Só TOTP SHA256"]] || seen[ids["VPN com TOTP SHA1"]] {
		t.Fatalf("visibilidade errada para o usuário: %d itens", len(res))
	}
	_, _, _, _, pw, _, err = helper.GetResource(ctx, uc, ids["Roteador escritório"])
	must(t, err, "usuário decifra item do grupo")
	if pw != "Senha-Ficticia-01" {
		t.Fatal("usuário leu senha diferente")
	}
	_ = uc.Logout(ctx)
	t.Logf("OK %d itens fixos, 3 pastas, grupo e compartilhamentos", len(ids))

	// Estado para TestE2EFase4Nucleo (fase4_nucleo_e2e_test.go), só na memória.
	state := &fase4SeedState{adminKey: adminKey, userKey: userKey, adminID: ac.GetUserID(),
		userID: uid, groupID: g.ID, folders: folders, ids: ids}

	if n, _ := strconv.Atoi(os.Getenv("PB_SEED_N")); n > 0 {
		mass, err := helper.CreateFolder(ctx, ac, folders["raiz"], "Massa")
		must(t, err, "pasta Massa")
		state.folders["massa"], state.massN = mass, n
		start := time.Now()
		for i := 1; i <= n; i++ {
			name := fmt.Sprintf("Item em massa %03d", i)
			if _, err := helper.CreateResourceGeneric(ctx, ac, "v5-default", mass,
				map[string]any{"name": name, "username": fmt.Sprintf("massa%03d", i), "uris": []string{"https://massa.example.com"}},
				map[string]any{"password": fmt.Sprintf("Massa-Ficticia-%03d", i)}); err != nil {
				t.Fatalf("criar %s: %v", name, err)
			}
		}
		t.Logf("OK %d itens em massa em %s", n, time.Since(start).Round(time.Second))
	}
	fase4Seed = state
	_ = ac.Logout(ctx)
	must(t, s.Logout(), "logoff")
}

// seedDetail junta o corpo da recusa do servidor (só nomes de campos e regras;
// os dados são fictícios) para diagnosticar o tipo de recurso.
func seedDetail(err error) error {
	var apiErr *api.APIError
	if errors.As(err, &apiErr) {
		return fmt.Errorf("%w: %s", err, apiErr.Body)
	}
	return err
}
