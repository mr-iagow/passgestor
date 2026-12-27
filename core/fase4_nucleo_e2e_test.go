package core

// Ponta a ponta do núcleo da Fase 4 (F4-15 item 1) no Passbolt CE 5.10
// DESCARTÁVEL do Docker local (scripts/e2e.ps1). Nunca use o da empresa.
// Requer PB_URL, PB_INVITE_SEED e PB_TOKENDB (como TestE2EFase4Dados) e roda
// logo depois dele, no mesmo processo: usa as chaves e os ids que ele deixa em
// fase4Seed (só na memória). Sozinho, pula.
//
// Só a fachada Session em modo leitura é testada. As poucas escritas de
// preparação (item ilegível, item para excluir, pasta cifrada) usam um cliente
// go-passbolt separado (seedClient), fora do registro de chamadas, e só no
// servidor descartável. Segredos: os fictícios de seedItems.

import (
	"context"
	"crypto/hmac"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/sha512"
	"encoding/base32"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"hash"
	"maps"
	"os"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

// fase4SeedState é preenchido por TestE2EFase4Dados.
type fase4SeedState struct {
	adminKey, userKey string
	adminID, userID   string
	groupID           string
	folders           map[string]string // raiz, infra, servidores, massa
	ids               map[string]string // nome do item → id
	massN             int
}

func (*fase4SeedState) String() string { return "fase4Seed{***}" }

var fase4Seed *fase4SeedState

// n4Want é o que cada item fictício deve mostrar na lista.
type n4Want struct {
	slug, folder, username, description string
	uris                                []string
	hasPassword, hasTotp                bool
	favorite, group, user, expired      bool
}

// Parâmetros TOTP fictícios de cada item (seedItems).
type n4Totp struct {
	key, algo      string
	digits, period int
}

var n4TotpItems = map[string]n4Totp{
	"VPN com TOTP SHA1":      {seedSHA1, "SHA1", 6, 30},
	"Só TOTP SHA256":         {seedSHA256, "SHA256", 8, 60},
	"V4 senha + TOTP SHA512": {seedSHA512, "SHA512", 7, 30},
	"V4 só TOTP":             {seedSHA1, "SHA1", 6, 30},
}

const (
	n4UnreadablePw = "Ilegivel-Ficticia-99"
	n4GonePw       = "Excluir-Ficticia-98"
	n4GoneSeed     = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" // base32 de "1234567890" x2 (fictício)
)

// n4Expected deriva de seedItems, para o teste não divergir dos dados.
func n4Expected() map[string]n4Want {
	out := map[string]n4Want{}
	for _, it := range seedItems() {
		w := n4Want{slug: it.slug, folder: it.folder, favorite: it.favorite, expired: it.expired,
			group: it.share == "group", user: it.share == "user", uris: []string{}}
		w.username, _ = it.meta["username"].(string)
		w.description, _ = it.meta["description"].(string)
		if u, ok := it.meta["uris"].([]string); ok {
			w.uris = u
		} else if u, ok := it.meta["uri"].(string); ok {
			w.uris = []string{u}
		}
		_, w.hasPassword = it.secret["password"]
		_, w.hasTotp = it.secret["totp"]
		out[it.name] = w
	}
	return out
}

// n4Secrets: todo texto secreto conhecido (nunca pode aparecer em lista, erro ou registro).
func n4Secrets(seed *fase4SeedState) []string {
	out := []string{seedSHA1, seedSHA256, seedSHA512, strings.TrimRight(seedSHA256, "="), strings.TrimRight(seedSHA512, "="),
		"0189-INVALIDO!", n4UnreadablePw, n4GonePw, n4GoneSeed, "srv01.example.com", "0000-ficticio"}
	for _, it := range seedItems() {
		if p, ok := it.secret["password"].(string); ok {
			out = append(out, p)
		}
		if d, ok := it.secret["description"].(string); ok {
			out = append(out, d)
		}
	}
	for i := 1; i <= seed.massN; i++ {
		out = append(out, fmt.Sprintf("Massa-Ficticia-%03d", i))
	}
	return out
}

// n4RFC6238 é um cálculo independente do totp.go (RFC 6238 / 4226).
func n4RFC6238(t *testing.T, b32 string, algo string, digits, period int, at time.Time) (string, int) {
	t.Helper()
	key, err := base32.StdEncoding.DecodeString(b32)
	if err != nil {
		t.Fatal("semente fictícia inválida")
	}
	var h func() hash.Hash
	switch algo {
	case "SHA256":
		h = sha256.New
	case "SHA512":
		h = sha512.New
	default:
		h = sha1.New
	}
	var msg [8]byte
	binary.BigEndian.PutUint64(msg[:], uint64(at.Unix()/int64(period)))
	m := hmac.New(h, key)
	m.Write(msg[:])
	sum := m.Sum(nil)
	off := int(sum[len(sum)-1] & 0x0f)
	bin := binary.BigEndian.Uint32(sum[off:off+4]) & 0x7fffffff
	mod := uint32(1)
	for i := 0; i < digits; i++ {
		mod *= 10
	}
	return fmt.Sprintf("%0*d", digits, bin%mod), period - int(at.Unix()%int64(period))
}

// n4UserSession abre uma Session com conta comum (Login exige admin): mesmo
// cliente e transporte com registro, login GPGAuth da biblioteca. Só para
// testar a leitura com a visibilidade de um usuário comum.
func n4UserSession(t *testing.T, base, key string) *Session {
	t.Helper()
	s, err := NewSession(base, key, pass)
	must(t, err, "abrir chave do usuário comum")
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	must(t, s.client.Login(ctx), "login GPGAuth do usuário comum")
	me, err := s.client.GetMe(ctx)
	must(t, err, "me do usuário comum")
	s.me, s.loggedIn = me.ID, true
	return s
}

func n4Drain(t *testing.T) []callEntry {
	t.Helper()
	j, err := DrainCalls()
	if err != nil {
		t.Fatal(err)
	}
	var l []callEntry
	if err := json.Unmarshal([]byte(j), &l); err != nil {
		t.Fatal(err)
	}
	return l
}

func n4Resources(t *testing.T, s *Session) (string, map[string]resourceView, time.Duration) {
	t.Helper()
	start := time.Now()
	j, err := s.ListResources()
	d := time.Since(start)
	if err != nil {
		t.Fatal("listResources:", err)
	}
	var l []resourceView
	if err := json.Unmarshal([]byte(j), &l); err != nil {
		t.Fatal(err)
	}
	m := make(map[string]resourceView, len(l))
	for _, r := range l {
		if _, dup := m[r.ID]; dup {
			t.Errorf("id repetido na lista: %s", r.ID)
		}
		m[r.ID] = r
	}
	return j, m, d
}

func n4Codes(t *testing.T, s *Session) map[string]totpView {
	t.Helper()
	j, err := s.TotpCodes()
	if err != nil {
		t.Fatal("totpCodes:", err)
	}
	var l []totpView
	if err := json.Unmarshal([]byte(j), &l); err != nil {
		t.Fatal(err)
	}
	m := map[string]totpView{}
	for _, c := range l {
		m[c.ID] = c
	}
	return m
}

func n4Code(err error) string {
	if err == nil {
		return ""
	}
	return errCode(err)
}

// n4NoSecret falha se algum segredo conhecido aparece em txt.
func n4NoSecret(t *testing.T, what, txt string, secrets []string) {
	t.Helper()
	for _, sec := range secrets {
		if sec != "" && strings.Contains(txt, sec) {
			t.Errorf("%s contém um segredo fictício conhecido (%d caracteres)", what, len(sec))
		}
	}
}

// n4Raw: GET pelo cliente de preparação (fora do registro), para ver o que o
// servidor manda de fato. Devolve status (0 = sucesso), corpo e erro.
func n4Raw(ctx context.Context, c *api.Client, path string, opts any) (int, []byte, error) {
	res, err := c.DoCustomRequestV5(ctx, "GET", path, nil, opts)
	var apiErr *api.APIError
	if errors.As(err, &apiErr) {
		return apiErr.StatusCode, []byte(apiErr.Body), err
	}
	if err != nil {
		return -1, nil, err
	}
	return 0, res.Body, nil
}

// n4Unreadable é um item com metadado que o núcleo não deve ler.
type n4Unreadable struct{ id, label string }

// n4CreateUnreadable cria itens v5-default com metadado que o núcleo não deve
// ler, uma variante por item: (1) chave pessoal (user_key) declarada, mas
// cifrado para uma chave que ninguém tem (o servidor não tem a chave pessoal
// para conferir; liga allow_usage_of_personal_keys só durante a criação);
// (2) chave compartilhada com conteúdo que não é JSON; (3) object_type
// trocado; (4) resource_type_id de outro tipo (metadado trocado). Devolve os
// criados e as recusas do servidor.
func n4CreateUnreadable(ctx context.Context, c *api.Client, typeID, otherTypeID, folder string) ([]n4Unreadable, []string, error) {
	sec, err := c.EncryptMessage(`{"object_type":"PASSBOLT_SECRET_DATA","password":"` + n4UnreadablePw + `"}`)
	if err != nil {
		return nil, nil, err
	}
	create := func(keyID string, keyType api.MetadataKeyType, enc string) (string, error) {
		r, err := c.CreateResource(ctx, api.Resource{ResourceTypeID: typeID, FolderParentID: folder,
			MetadataKeyID: keyID, MetadataKeyType: keyType, Metadata: enc, Secrets: []api.Secret{{Data: sec}}})
		if err != nil {
			return "", seedDetail(err)
		}
		return r.ID, nil
	}
	metaJSON := func(objectType, tid string) string {
		b, _ := json.Marshal(map[string]any{"object_type": objectType, "resource_type_id": tid,
			"name": "Ilegível fictício", "username": "ninguem", "uris": []string{"https://ilegivel.example.com"}})
		return string(b)
	}
	var out []n4Unreadable
	var refused []string

	keySettings := func(personal bool) error {
		_, err := c.DoCustomRequestV5(ctx, "POST", "/metadata/keys/settings.json", map[string]any{
			"allow_usage_of_personal_keys": personal, "zero_knowledge_key_share": false}, nil)
		return err
	}
	if err := keySettings(true); err != nil {
		refused = append(refused, "ligar chaves pessoais: "+seedDetail(err).Error())
	} else {
		me, err := c.GetMe(ctx)
		other, err2 := crypto.PGP().KeyGeneration().AddUserId("Chave perdida", "perdida@example.com").New().GenerateKey()
		switch {
		case err != nil || err2 != nil || me.GPGKey == nil:
			refused = append(refused, "user_key: preparação falhou")
		default:
			enc, err := c.EncryptMessageWithKey(other, metaJSON(api.PassboltObjectTypeResourceMetadata, typeID))
			if err == nil {
				var id string
				if id, err = create(me.GPGKey.ID, api.MetadataKeyTypeUserKey, enc); err == nil {
					out = append(out, n4Unreadable{id, "user_key cifrado para chave desconhecida"})
				}
			}
			if err != nil {
				refused = append(refused, "user_key cifrado para chave desconhecida: "+err.Error())
			}
		}
		if err := keySettings(false); err != nil {
			return out, refused, fmt.Errorf("não voltou allow_usage_of_personal_keys=false: %w", err)
		}
	}

	keyID, keyType, pub, err := c.GetMetadataKey(ctx, false)
	if err != nil {
		return out, refused, err
	}
	for _, v := range []struct{ label, plain string }{
		{"shared_key com conteúdo que não é JSON", "isto não é JSON"},
		{"object_type trocado", metaJSON("PASSBOLT_FOLDER_METADATA", typeID)},
		{"resource_type_id de outro tipo", metaJSON(api.PassboltObjectTypeResourceMetadata, otherTypeID)},
	} {
		enc, err := c.EncryptMetadataWithKeyType(pub, keyType, v.plain)
		if err != nil {
			return out, refused, err
		}
		if id, err := create(keyID, keyType, enc); err == nil {
			out = append(out, n4Unreadable{id, v.label})
		} else {
			refused = append(refused, v.label+": "+err.Error())
		}
	}
	return out, refused, nil
}

func n4TypeID(ctx context.Context, c *api.Client, slug string) (string, error) {
	list, err := c.GetResourceTypesCached(ctx)
	if err != nil {
		return "", err
	}
	for _, rt := range list {
		if rt.Slug == slug {
			return rt.ID, nil
		}
	}
	return "", fmt.Errorf("tipo %s não está em /resource-types.json", slug)
}

func TestE2EFase4Nucleo(t *testing.T) {
	base, invite, tokens := os.Getenv("PB_URL"), os.Getenv("PB_INVITE_SEED"), os.Getenv("PB_TOKENDB")
	if base == "" || invite == "" || tokens == "" {
		t.Skip("defina PB_URL, PB_INVITE_SEED e PB_TOKENDB (scripts/e2e.ps1)")
	}
	seed := fase4Seed
	if seed == nil {
		t.Skip("sem dados da Fase 4: rode junto com TestE2EFase4Dados (scripts/e2e.ps1, -run E2E)")
	}
	ctx := context.Background()
	want := n4Expected()
	secrets := n4Secrets(seed)
	nameOf := map[string]string{}
	for n, id := range seed.ids {
		nameOf[id] = n
	}

	// ---------- preparação extra (cliente separado, servidor descartável)
	ac := seedClient(t, base, seed.adminKey)
	defer func() { _ = ac.Logout(ctx) }()
	v5default, err := n4TypeID(ctx, ac, "v5-default")
	must(t, err, "id do tipo v5-default")
	v5note, err := n4TypeID(ctx, ac, "v5-note")
	must(t, err, "id do tipo v5-note")
	unreadable, refusedVariants, err := n4CreateUnreadable(ctx, ac, v5default, v5note, seed.folders["raiz"])
	must(t, err, "preparar itens ilegíveis")
	for _, u := range unreadable {
		t.Log("VALIDAR servidor aceitou item ilegível:", u.label)
	}
	for _, r := range refusedVariants {
		t.Log("VALIDAR servidor recusou item ilegível:", r)
	}
	unreadableIDs := map[string]bool{}
	for _, u := range unreadable {
		unreadableIDs[u.id] = true
	}
	goneID, err := helper.CreateResourceGeneric(ctx, ac, "v5-default-with-totp", seed.folders["raiz"],
		map[string]any{"name": "Item para excluir", "username": "excluir", "uris": []string{"https://excluir.example.com"}},
		map[string]any{"password": n4GonePw, "totp": totpField(n4GoneSeed, 6, 30, "SHA1")})
	must(t, seedDetail(err), "criar item para excluir")
	must(t, helper.ShareResourceWithUsersAndGroups(ctx, ac, goneID, []string{seed.userID}, nil, 1), "compartilhar item para excluir")

	_ = n4Drain(t) // daqui em diante o registro é só das Session do teste

	// ---------- sessão do admin, modo leitura
	s, err := connect(t, base, seed.adminKey)
	must(t, err, "login do admin dos dados (seed@example.com)")
	defer s.Close()
	s.SetReadOnly(true)

	listJSON, items, firstLoad := n4Resources(t, s)
	t.Logf("MEDIDA listResources (admin, %d itens, 1ª carga): %s", len(items), firstLoad.Round(time.Millisecond))

	t.Run("lista/campos de cada item", func(t *testing.T) {
		for name, w := range want {
			id := seed.ids[name]
			r, ok := items[id]
			if !ok {
				t.Errorf("%s: ausente da lista", name)
				continue
			}
			bad := func(field string, got, exp any) { t.Errorf("%s: %s = %v, esperava %v", name, field, got, exp) }
			if r.Unreadable {
				bad("unreadable", true, false)
			}
			if r.Name != name {
				bad("name", r.Name, name)
			}
			if r.Username != w.username {
				bad("username", r.Username, w.username)
			}
			if !slices.Equal(r.URIs, w.uris) {
				bad("uris", r.URIs, w.uris)
			}
			if r.Description != w.description {
				bad("description", r.Description, w.description)
			}
			if r.FolderParentID != seed.folders[w.folder] {
				bad("folderParentId", r.FolderParentID, w.folder)
			}
			if r.Type != w.slug {
				bad("type", r.Type, w.slug)
			}
			if r.HasPassword != w.hasPassword {
				bad("hasPassword", r.HasPassword, w.hasPassword)
			}
			if r.HasTotp != w.hasTotp {
				bad("hasTotp", r.HasTotp, w.hasTotp)
			}
			if r.Favorite != w.favorite {
				bad("favorite", r.Favorite, w.favorite)
			}
			if !r.Owned {
				bad("owned", false, true)
			}
			wantGroups := []string{}
			if w.group {
				wantGroups = []string{seed.groupID}
			}
			if !slices.Equal(r.GroupIDs, wantGroups) {
				bad("groupIds", r.GroupIDs, wantGroups)
			}
			if w.expired != (r.Expired != "") {
				bad("expired", r.Expired, w.expired)
			}
			if r.Modified == "" {
				bad("modified", "vazio", "data")
			}
		}
		t.Logf("OK %d itens fixos conferidos campo a campo", len(want))
	})

	t.Run("lista/expirado", func(t *testing.T) {
		r := items[seed.ids["Wi-Fi visitantes"]]
		if r.Expired == "" {
			t.Fatal("expired vazio: o servidor não guardou a expiração ou o núcleo não leu")
		}
		at, err := time.Parse(time.RFC3339, r.Expired)
		if err != nil || !at.Before(time.Now()) {
			t.Fatalf("expired fora do formato ISO ou no futuro: %q", r.Expired)
		}
		t.Log("OK expired =", r.Expired)
	})

	t.Run("lista/ilegível não derruba", func(t *testing.T) {
		if len(unreadable) == 0 {
			t.Skip("servidor não aceitou criar item ilegível")
		}
		for _, u := range unreadable {
			r, ok := items[u.id]
			if !ok {
				t.Errorf("%s: item sumiu da lista", u.label)
				continue
			}
			if !r.Unreadable || r.Name != "" || r.Username != "" || len(r.URIs) != 0 || r.Description != "" || r.Type != "v5-default" {
				t.Errorf("%s: item ilegível veio errado: %+v", u.label, r)
			}
			j, err := s.GetSecret(u.id)
			switch {
			case n4Code(err) == codeDecrypt:
				t.Logf("OK %s: unreadable=true, nome vazio; getSecret → DECRYPT_FAILED", u.label)
			case err == nil:
				t.Errorf("%s: unreadable=true na lista, mas getSecret decifrou o segredo (%d bytes)", u.label, len(j))
			default:
				t.Errorf("%s: getSecret: esperava DECRYPT_FAILED, veio %v", u.label, err)
			}
		}
		readable := 0
		for _, it := range items {
			if !it.Unreadable {
				readable++
			}
		}
		if readable != len(items)-len(unreadable) {
			t.Errorf("%d itens legíveis de %d (só %d deviam ser ilegíveis)", readable, len(items), len(unreadable))
		}
		t.Logf("OK %d ilegíveis não derrubaram a lista (%d legíveis)", len(unreadable), readable)
	})

	t.Run("lista/massa", func(t *testing.T) {
		if seed.massN == 0 {
			t.Skip("PB_SEED_N=0")
		}
		n := 0
		for _, r := range items {
			if r.FolderParentID == seed.folders["massa"] {
				n++
				if !strings.HasPrefix(r.Name, "Item em massa ") || r.Type != "v5-default" || !r.HasPassword || r.Unreadable {
					t.Errorf("item em massa errado: %+v", r)
				}
			}
		}
		if n != seed.massN {
			t.Fatalf("%d itens em Massa, esperava %d", n, seed.massN)
		}
		t.Logf("OK %d itens em massa legíveis", n)
	})

	t.Run("lista/JSON sem segredo", func(t *testing.T) {
		n4NoSecret(t, "JSON de listResources", listJSON, secrets)
		var raw []map[string]any
		must(t, json.Unmarshal([]byte(listJSON), &raw), "JSON genérico de listResources")
		allowed := map[string]bool{"id": true, "name": true, "username": true, "uris": true, "description": true,
			"folderParentId": true, "type": true, "hasPassword": true, "hasTotp": true, "favorite": true, "owned": true,
			"groupIds": true, "modified": true, "expired": true, "unreadable": true,
			"permission": true, "favoriteId": true} // Fase 5 (contrato 10.1)
		for _, r := range raw {
			for k := range r {
				if !allowed[k] {
					t.Errorf("JSON de listResources tem a chave inesperada %q", k)
				}
			}
		}
		t.Logf("OK %d segredos fictícios procurados em %d bytes de JSON: nenhum", len(secrets), len(listJSON))
	})

	t.Run("pastas", func(t *testing.T) {
		j, err := s.ListFolders()
		must(t, err, "listFolders")
		var l []folderView
		must(t, json.Unmarshal([]byte(j), &l), "JSON de pastas")
		byID := map[string]folderView{}
		for _, f := range l {
			byID[f.ID] = f
		}
		exp := map[string][2]string{ // chave → nome, pai
			"raiz": {"Teste PassGestor", ""}, "infra": {"Infra", "raiz"}, "servidores": {"Servidores", "infra"},
		}
		if seed.massN > 0 {
			exp["massa"] = [2]string{"Massa", "raiz"}
		}
		for k, e := range exp {
			f, ok := byID[seed.folders[k]]
			if !ok {
				t.Errorf("pasta %s ausente", e[0])
				continue
			}
			if f.Name != e[0] || f.Unreadable || f.FolderParentID != seed.folders[e[1]] {
				t.Errorf("pasta %s errada: %+v", e[0], f)
			}
		}
		t.Logf("OK %d pastas aninhadas (Teste PassGestor > Infra > Servidores; > Massa)", len(exp))

		_, body, err := n4Raw(ctx, ac, "/folders.json", nil)
		must(t, err, "GET /folders.json cru")
		var raw []map[string]any
		must(t, json.Unmarshal(body, &raw), "JSON cru de pastas")
		enc := 0
		for _, f := range raw {
			if m, _ := f["metadata"].(string); m != "" {
				enc++
			}
		}
		t.Logf("VALIDAR pastas no 5.10 (criadas com default_folder_type=v4, v5 desligado): %d de %d com metadata cifrado; nome em claro: %v",
			enc, len(raw), enc == 0)
	})

	t.Run("pastas/cifrada v5", func(t *testing.T) {
		n4FolderV5(t, ctx, ac, s, seed)
	})

	t.Run("permissões", func(t *testing.T) {
		type exp struct{ kind, id, name, email, level string }
		admin := exp{"user", seed.adminID, "Admin Dados", "seed@example.com", "owner"}
		cases := map[string][]exp{
			"Roteador escritório": {admin, {"group", seed.groupID, "Equipe Teste", "", "read"}},
			"Wi-Fi visitantes":    {admin, {"user", seed.userID, "Usuario Teste", "usuario@example.com", "read"}},
			"VPN com TOTP SHA1":   {admin},
		}
		for name, es := range cases {
			_ = n4Drain(t)
			j, err := s.ResourcePermissions(seed.ids[name])
			if err != nil {
				t.Errorf("%s: %v", name, err)
				continue
			}
			var l []permissionView
			must(t, json.Unmarshal([]byte(j), &l), "JSON de permissões")
			if len(l) != len(es) {
				t.Errorf("%s: %d permissões, esperava %d: %s", name, len(l), len(es), j)
				continue
			}
			for _, e := range es {
				found := false
				for _, p := range l {
					if p.Kind == e.kind && p.ID == e.id {
						found = true
						if p.Name != e.name || p.Email != e.email || p.Level != e.level {
							t.Errorf("%s: permissão %s errada: %+v", name, e.kind, p)
						}
					}
				}
				if !found {
					t.Errorf("%s: falta permissão %s %s", name, e.kind, e.name)
				}
			}
			for _, c := range n4Drain(t) {
				if c.Path == "/users.json" || c.Path == "/groups.json" {
					t.Errorf("%s: contain[user]/[group] não bastou, núcleo buscou %s", name, c.Path)
				}
			}
		}
		t.Log("OK níveis owner/read, pessoa (nome + e-mail) e grupo; nomes vieram do contain, sem /users.json nem /groups.json")
	})

	t.Run("segredo de cada tipo", func(t *testing.T) {
		for _, it := range seedItems() {
			j, err := s.GetSecret(seed.ids[it.name])
			if err != nil {
				t.Errorf("%s: getSecret: %v", it.name, err)
				continue
			}
			var v secretView
			must(t, json.Unmarshal([]byte(j), &v), "JSON do segredo")
			pw, _ := it.secret["password"].(string)
			desc, _ := it.secret["description"].(string)
			if v.Password != pw || v.Description != desc {
				t.Errorf("%s: senha ou descrição diferente do esperado", it.name)
			}
			var wantCF []customFieldView
			if it.slug == "v5-custom-fields" {
				wantCF = []customFieldView{{"Servidor", "srv01.example.com"}, {"PIN", "0000-ficticio"}}
			}
			if len(v.CustomFields) != len(wantCF) {
				t.Errorf("%s: %d campos extras, esperava %d", it.name, len(v.CustomFields), len(wantCF))
			} else {
				for i := range wantCF {
					if v.CustomFields[i] != wantCF[i] {
						t.Errorf("%s: campo extra %d diferente (nome %q)", it.name, i, v.CustomFields[i].Name)
					}
				}
			}
			for _, k := range []string{seedSHA1, seedSHA256, seedSHA512, "0189-INVALIDO!", "secret_key", `"totp"`} {
				if strings.Contains(j, k) {
					t.Errorf("%s: getSecret trouxe o segredo TOTP", it.name)
				}
			}
		}
		t.Logf("OK getSecret de %d itens (v4 e v5): senha, descrição cifrada e campos extras; sem TOTP", len(seedItems()))
	})

	t.Run("erros de id", func(t *testing.T) {
		_ = n4Drain(t)
		for _, op := range []struct {
			name string
			f    func(string) (string, error)
		}{{"getSecret", s.GetSecret}, {"totpCode", s.TotpCode}, {"resourcePermissions", s.ResourcePermissions}} {
			_, err := op.f("nao-e-uuid")
			if n4Code(err) != codeInput {
				t.Errorf("%s id inválido: esperava INVALID_INPUT, veio %v", op.name, err)
			}
			_, err = op.f("00000000-0000-4000-8000-000000000000")
			if n4Code(err) != codeGone {
				t.Errorf("%s inexistente: esperava RESOURCE_GONE, veio %v", op.name, err)
			}
		}
		for _, c := range n4Drain(t) {
			if strings.Contains(c.Path, "nao-e-uuid") {
				t.Error("id inválido foi à rede")
			}
		}
		st, body, _ := n4Raw(ctx, ac, "/resources/00000000-0000-4000-8000-000000000000.json", nil)
		st2, body2, _ := n4Raw(ctx, ac, "/secrets/resource/00000000-0000-4000-8000-000000000000.json", nil)
		st3, body3, _ := n4Raw(ctx, ac, "/permissions/resource/00000000-0000-4000-8000-000000000000.json", nil)
		t.Logf("VALIDAR inexistente: /resources → %d (corpo JSON: %v), /secrets/resource → %d (%v), /permissions/resource → %d (%v)",
			st, json.Valid(body), st2, json.Valid(body2), st3, json.Valid(body3))
		t.Log("OK id inválido → INVALID_INPUT sem rede; inexistente → RESOURCE_GONE nas três")
	})

	// ---------- TOTP com relógio injetado
	now := time.Now().Truncate(time.Second)
	s.vault.clock = func() time.Time { return now }

	t.Run("totp/totpCodes antes de excluir", func(t *testing.T) {
		_ = n4Drain(t)
		start := time.Now()
		codes := n4Codes(t, s)
		t.Logf("MEDIDA totpCodes 1ª chamada (%d itens com TOTP): %s", len(codes), time.Since(start).Round(time.Millisecond))
		for name, p := range n4TotpItems {
			c, ok := codes[seed.ids[name]]
			if !ok {
				t.Errorf("%s ausente de totpCodes", name)
				continue
			}
			code, rem := n4RFC6238(t, p.key, p.algo, p.digits, p.period, now)
			if c.Error != "" || c.Code != code || c.Digits != p.digits || c.Period != p.period || c.Remaining != rem {
				t.Errorf("%s: totpCodes = {code ok:%v digits:%d period:%d remaining:%d error:%q}, esperava digits %d period %d remaining %d",
					name, c.Code == code, c.Digits, c.Period, c.Remaining, c.Error, p.digits, p.period, rem)
			}
		}
		if c := codes[seed.ids["TOTP inválido"]]; c.Error != codeTotpInvalid || c.Code != "" || c.Digits != 0 {
			t.Errorf("TOTP inválido em totpCodes: error=%q code vazio=%v (esperava TOTP_INVALID só na linha)", c.Error, c.Code == "")
		}
		if c := codes[goneID]; c.Error != "" || c.Code == "" {
			t.Errorf("item para excluir antes da exclusão: %+v", c.Error)
		}
		for id := range unreadableIDs {
			if _, ok := codes[id]; ok {
				t.Error("item ilegível (sem hasTotp) apareceu em totpCodes")
			}
		}
		for id := range codes {
			if items[id].HasTotp == false {
				t.Errorf("totpCodes trouxe item sem hasTotp: %s", nameOf[id])
			}
		}
		var gets []string
		for _, c := range n4Drain(t) {
			gets = append(gets, c.Method+" "+c.Path)
		}
		t.Logf("chamadas da 1ª totpCodes: %v", gets)
		// helper.GenerateOTPCode (SHA1/6/30) confere o mesmo instante.
		ref, err := helper.GenerateOTPCode(seedSHA1, now)
		if err != nil || codes[seed.ids["VPN com TOTP SHA1"]].Code != ref {
			t.Error("SHA1/6/30 diferente do helper.GenerateOTPCode")
		}
		t.Log("OK totpCodes = RFC 6238 independente (SHA1/6/30, SHA256/8/60, SHA512/7/30) e TOTP inválido só na linha")
	})

	t.Run("totp/totpCode e relógio", func(t *testing.T) {
		for name, p := range n4TotpItems {
			for _, at := range []time.Time{now, time.Unix(59, 0), time.Unix(1111111109, 0), time.Unix(2000000000, 0), now.Add(time.Duration(p.period) * time.Second)} {
				s.vault.clock = func() time.Time { return at }
				j, err := s.TotpCode(seed.ids[name])
				if err != nil {
					t.Errorf("%s: totpCode: %v", name, err)
					continue
				}
				var c totpView
				must(t, json.Unmarshal([]byte(j), &c), "JSON de totpCode")
				code, rem := n4RFC6238(t, p.key, p.algo, p.digits, p.period, at)
				if c.Code != code || c.Remaining != rem || c.Digits != p.digits || c.Period != p.period || c.ID != seed.ids[name] {
					t.Errorf("%s em %d: código ou campos diferentes do cálculo independente", name, at.Unix())
				}
				n4NoSecret(t, "JSON de totpCode", j, secrets)
			}
		}
		// Vetor do RFC 6238 (T=59, SHA1, 8 dígitos = 94287082) nos 6 dígitos do item.
		s.vault.clock = func() time.Time { return time.Unix(59, 0) }
		j, _ := s.TotpCode(seed.ids["VPN com TOTP SHA1"])
		if !strings.Contains(j, `"code":"287082"`) {
			t.Error("T=59 SHA1/6 não deu 287082 (RFC 6238 Apêndice B)")
		}
		s.vault.clock = func() time.Time { return now }
		_, err := s.TotpCode(seed.ids["TOTP inválido"])
		if n4Code(err) != codeTotpInvalid {
			t.Errorf("totpCode do TOTP inválido: esperava TOTP_INVALID, veio %v", err)
		}
		_, err = s.TotpCode(seed.ids["Roteador escritório"])
		if n4Code(err) != codeTotpInvalid {
			t.Errorf("totpCode de item sem TOTP: esperava TOTP_INVALID, veio %v", err)
		}
		if err != nil {
			n4NoSecret(t, "erro de totpCode", err.Error(), secrets)
		}
		t.Log("OK totpCode = RFC 6238 independente em 5 instantes por item (relógio injetado), T=59 → 287082; inválido e sem TOTP → TOTP_INVALID")
	})

	t.Run("totp/totpCodes de novo não vai à rede", func(t *testing.T) {
		_ = n4Drain(t)
		later := now.Add(90 * time.Second)
		s.vault.clock = func() time.Time { return later }
		codes := n4Codes(t, s)
		if calls := n4Drain(t); len(calls) != 0 {
			t.Errorf("2ª totpCodes foi à rede: %d chamadas", len(calls))
		}
		for name, p := range n4TotpItems {
			code, _ := n4RFC6238(t, p.key, p.algo, p.digits, p.period, later)
			if codes[seed.ids[name]].Code != code {
				t.Errorf("%s +90 s: código diferente", name)
			}
		}
		s.vault.clock = func() time.Time { return now }
		t.Log("OK 2ª totpCodes (+90 s) só da memória, códigos certos")
	})

	// ---------- item excluído e acesso
	t.Run("excluído → RESOURCE_GONE", func(t *testing.T) {
		must(t, ac.DeleteResource(ctx, goneID), "excluir item (cliente de preparação)")
		for _, op := range []struct {
			name string
			f    func(string) (string, error)
		}{{"getSecret", s.GetSecret}, {"resourcePermissions", s.ResourcePermissions}} {
			if _, err := op.f(goneID); n4Code(err) != codeGone {
				t.Errorf("%s do excluído: esperava RESOURCE_GONE, veio %v", op.name, err)
			}
		}
		// totpCode do excluído: o segredo já está na memória (até a próxima carga).
		if _, err := s.TotpCode(goneID); err != nil {
			t.Logf("totpCode do excluído (memória): %v", err)
		} else {
			t.Log("NOTA totpCode do excluído ainda responde da memória até a próxima listResources (comportamento do contrato 8.5)")
		}
		st, body, _ := n4Raw(ctx, ac, "/resources/"+goneID+".json", nil)
		st2, body2, _ := n4Raw(ctx, ac, "/secrets/resource/"+goneID+".json", nil)
		t.Logf("VALIDAR excluído: /resources/{id} → %d (JSON %v), /secrets/resource/{id} → %d (JSON %v)", st, json.Valid(body), st2, json.Valid(body2))

		_, items2, _ := n4Resources(t, s)
		if _, ok := items2[goneID]; ok {
			t.Error("excluído continua na lista")
		}
		if _, err := s.TotpCode(goneID); n4Code(err) != codeGone {
			t.Errorf("totpCode do excluído depois da nova carga: esperava RESOURCE_GONE, veio %v", err)
		}
		if _, ok := n4Codes(t, s)[goneID]; ok {
			t.Error("excluído continua em totpCodes depois da nova carga")
		}
		t.Log("OK excluído: getSecret/resourcePermissions → RESOURCE_GONE; some da lista e de totpCodes na carga nova")
	})

	t.Run("serverInfo", func(t *testing.T) {
		j, err := s.ServerInfo()
		must(t, err, "serverInfo")
		var v serverInfoView
		must(t, json.Unmarshal([]byte(j), &v), "JSON serverInfo")
		if !strings.HasPrefix(v.Version, "5.10") || !strings.EqualFold(v.Edition, "ce") {
			t.Errorf("serverInfo = %s", j)
		}
		if strings.Contains(j, "127.0.0.1") || strings.Contains(j, "http") {
			t.Error("serverInfo trouxe a URL")
		}
		_, body, err := n4Raw(ctx, ac, "/settings.json", nil)
		must(t, err, "GET /settings.json cru")
		var raw map[string]any
		_ = json.Unmarshal(body, &raw)
		plugins := []string{}
		if pb, ok := raw["passbolt"].(map[string]any); ok {
			if pl, ok := pb["plugins"].(map[string]any); ok {
				for _, k := range []string{"passwordExpiry", "passwordExpiryPolicies", "metadata", "totpResourceTypes"} {
					if p, ok := pl[k].(map[string]any); ok {
						plugins = append(plugins, fmt.Sprintf("%s=%v", k, p["enabled"]))
					} else {
						plugins = append(plugins, k+"=ausente")
					}
				}
			}
		}
		t.Logf("OK serverInfo = %s; plugins: %v", j, plugins)
	})

	t.Run("validar/contain e peso", func(t *testing.T) {
		type q struct {
			Fav   string `url:"contain[favorite],omitempty"`
			Perm  string `url:"contain[permission],omitempty"`
			Perms string `url:"contain[permissions],omitempty"`
		}
		for _, v := range []string{"true", "1"} {
			start := time.Now()
			st, body, err := n4Raw(ctx, ac, "/resources.json", q{v, v, v})
			if err != nil {
				t.Errorf("contain=%s: %d %v", v, st, err)
				continue
			}
			var l []pbResource
			_ = json.Unmarshal(body, &l)
			fav, perms := 0, 0
			for _, r := range l {
				if r.Favorite != nil {
					fav++
				}
				if len(r.Permissions) > 0 {
					perms++
				}
			}
			t.Logf("VALIDAR contain=%s em /resources.json: 200, %d itens, %d KiB, favoritos %d, com permissions %d, %s",
				v, len(l), len(body)/1024, fav, perms, time.Since(start).Round(time.Millisecond))
		}
		st, body, err := n4Raw(ctx, ac, "/resources.json", struct {
			P string `url:"contain[permissions.group]"`
		}{"true"})
		t.Logf("VALIDAR contain[permissions.group]: status %d, %d KiB, err=%v", st, len(body)/1024, err != nil)
		st, body, err = n4Raw(ctx, ac, "/resources.json", nil)
		t.Logf("referência /resources.json sem contain: status %d, %d KiB", st, len(body)/1024)
	})

	t.Run("validar/contain[secret] e limite de ids", func(t *testing.T) {
		var ids []string
		for id := range items {
			if id != goneID {
				ids = append(ids, id)
			}
		}
		type q struct {
			S   string   `url:"contain[secret]"`
			IDs []string `url:"filter[has-id][]"`
		}
		st, body, err := n4Raw(ctx, ac, "/resources.json", q{"true", []string{seed.ids["Roteador escritório"], seed.ids["Só TOTP SHA256"]}})
		must(t, err, "contain[secret] com 2 ids")
		var l []pbResource
		_ = json.Unmarshal(body, &l)
		for _, r := range l {
			if len(r.Secrets) != 1 || r.Secrets[0].UserID != seed.adminID {
				t.Errorf("contain[secret]: %d segredos no item (esperava 1, da conta)", len(r.Secrets))
			}
		}
		t.Logf("VALIDAR contain[secret]=true + filter[has-id][]: status %d, %d itens, 1 segredo cada, só da conta", st, len(l))
		for _, n := range []int{40, 100, 120, 150, 200, 500} {
			if n > len(ids) {
				break
			}
			st, body, err := n4Raw(ctx, ac, "/resources.json", q{"true", ids[:n]})
			var got []pbResource
			_ = json.Unmarshal(body, &got)
			t.Logf("VALIDAR filter[has-id][] com %d ids (+contain[secret]): status %d, %d itens, erro=%v", n, st, len(got), err != nil)
		}
	})

	t.Run("validar/permissões cruas e tipos", func(t *testing.T) {
		type q struct {
			U  string `url:"contain[user]"`
			UP string `url:"contain[user.profile]"`
			G  string `url:"contain[group]"`
		}
		_, body, err := n4Raw(ctx, ac, "/permissions/resource/"+seed.ids["Roteador escritório"]+".json", q{"true", "true", "true"})
		must(t, err, "GET /permissions/resource cru")
		var l []pbPermission
		_ = json.Unmarshal(body, &l)
		withUser, withGroup := 0, 0
		for _, p := range l {
			if p.User != nil && p.User.Profile != nil && p.User.Profile.FirstName != "" {
				withUser++
			}
			if p.Group != nil && p.Group.Name != "" {
				withGroup++
			}
		}
		t.Logf("VALIDAR /permissions/resource com contain[user]/[user.profile]/[group]: %d permissões, %d com user.profile, %d com group", len(l), withUser, withGroup)

		_, body, err = n4Raw(ctx, ac, "/resource-types.json", nil)
		must(t, err, "GET /resource-types.json cru")
		var types []map[string]any
		_ = json.Unmarshal(body, &types)
		var slugs []string
		for _, rt := range types {
			slugs = append(slugs, fmt.Sprintf("%v(deleted=%v)", rt["slug"], rt["deleted"]))
		}
		t.Logf("VALIDAR /resource-types.json: %v", slugs)
		_, body, _ = n4Raw(ctx, ac, "/resource-types.json", struct {
			D string `url:"filter[is-deleted]"`
		}{"1"})
		var deleted []map[string]any
		_ = json.Unmarshal(body, &deleted)
		t.Logf("VALIDAR /resource-types.json?filter[is-deleted]=1: %d tipos", len(deleted))
	})

	// ---------- usuário comum
	t.Run("usuário comum", func(t *testing.T) {
		if us, err := connect(t, base, seed.userKey); n4Code(err) != codeNotAdmin {
			t.Errorf("Login do usuário comum: esperava NOT_ADMIN, veio %v", err)
			us.Close()
		} else {
			us.Close()
		}
		u := n4UserSession(t, base, seed.userKey)
		defer u.Close()
		u.SetReadOnly(true)
		uj, uitems, d := n4Resources(t, u)
		t.Logf("listResources do usuário: %d itens em %s", len(uitems), d.Round(time.Millisecond))
		visible := map[string]bool{"Roteador escritório": true, "Wi-Fi visitantes": true, "Só TOTP SHA256": true}
		if len(uitems) != len(visible) {
			names := []string{}
			for _, r := range uitems {
				names = append(names, r.Name)
			}
			t.Errorf("usuário vê %d itens, esperava %d: %v", len(uitems), len(visible), names)
		}
		for name := range visible {
			r, ok := uitems[seed.ids[name]]
			if !ok {
				t.Errorf("usuário não vê %s", name)
				continue
			}
			w := want[name]
			if r.Name != name || r.Owned || r.Favorite || r.Type != w.slug || r.HasTotp != w.hasTotp || r.Unreadable {
				t.Errorf("%s visto pelo usuário: %+v", name, r)
			}
			if w.group && !slices.Equal(r.GroupIDs, []string{seed.groupID}) {
				t.Errorf("%s: groupIds do usuário = %v", name, r.GroupIDs)
			}
			if w.expired != (r.Expired != "") {
				t.Errorf("%s: expired do usuário = %q", name, r.Expired)
			}
		}
		n4NoSecret(t, "listResources do usuário", uj, secrets)
		fj, err := u.ListFolders()
		must(t, err, "listFolders do usuário")
		var uf []folderView
		_ = json.Unmarshal([]byte(fj), &uf)
		known := map[string]bool{"": true}
		for _, f := range uf {
			known[f.ID] = true
		}
		for _, r := range uitems {
			if !known[r.FolderParentID] {
				t.Errorf("%s: pasta %s não está nas pastas do usuário", r.Name, r.FolderParentID)
			}
		}
		t.Logf("pastas do usuário: %d; pasta dos itens: %v", len(uf), func() []string {
			o := []string{}
			for _, r := range uitems {
				o = append(o, r.Name+"→"+map[bool]string{true: "raiz do usuário", false: "pasta"}[r.FolderParentID == ""])
			}
			return o
		}())

		for name := range visible {
			it := slices.IndexFunc(seedItems(), func(i seedItem) bool { return i.name == name })
			exp := seedItems()[it]
			j, err := u.GetSecret(seed.ids[name])
			if err != nil {
				t.Errorf("usuário getSecret %s: %v", name, err)
				continue
			}
			var v secretView
			_ = json.Unmarshal([]byte(j), &v)
			pw, _ := exp.secret["password"].(string)
			if v.Password != pw {
				t.Errorf("usuário: senha de %s diferente", name)
			}
		}
		for _, name := range []string{"VPN com TOTP SHA1", "TOTP inválido", "V4 senha e descrição"} {
			if _, err := u.GetSecret(seed.ids[name]); n4Code(err) != codeGone {
				t.Errorf("usuário getSecret de %s (sem acesso): esperava RESOURCE_GONE, veio %v", name, err)
			}
			if _, err := u.ResourcePermissions(seed.ids[name]); n4Code(err) != codeGone {
				t.Errorf("usuário resourcePermissions de %s (sem acesso): esperava RESOURCE_GONE, veio %v", name, err)
			}
			if _, err := u.TotpCode(seed.ids[name]); n4Code(err) != codeGone {
				t.Errorf("usuário totpCode de %s (sem acesso): esperava RESOURCE_GONE, veio %v", name, err)
			}
		}
		st, body, _ := func() (int, []byte, error) {
			uc := seedClient(t, base, seed.userKey)
			defer func() { _ = uc.Logout(ctx) }()
			return n4Raw(ctx, uc, "/resources/"+seed.ids["VPN com TOTP SHA1"]+".json", nil)
		}()
		t.Logf("VALIDAR sem acesso: /resources/{id} pelo usuário → %d (JSON %v)", st, json.Valid(body))

		u.vault.clock = func() time.Time { return now }
		codes := n4Codes(t, u)
		if len(codes) != 1 {
			t.Errorf("totpCodes do usuário: %d itens, esperava 1", len(codes))
		}
		p := n4TotpItems["Só TOTP SHA256"]
		code, _ := n4RFC6238(t, p.key, p.algo, p.digits, p.period, now)
		if c := codes[seed.ids["Só TOTP SHA256"]]; c.Code != code || c.Error != "" {
			t.Error("usuário: código SHA256/8/60 diferente do cálculo independente")
		}
		jp, err := u.ResourcePermissions(seed.ids["Roteador escritório"])
		must(t, err, "usuário lê permissões de item do grupo")
		t.Logf("permissões de Roteador vistas pelo usuário: %d entradas", strings.Count(jp, `"kind"`))
		t.Log("OK usuário comum: vê só os 3 compartilhados, decifra os 3, RESOURCE_GONE nos outros")
	})

	// ---------- carga com 500 itens (medida) e registro
	t.Run("medida 500 itens", func(t *testing.T) {
		if seed.massN == 0 {
			t.Skip("PB_SEED_N=0")
		}
		var ds []time.Duration
		n := 0
		for i := 0; i < 3; i++ {
			_, m, d := n4Resources(t, s)
			n = len(m)
			ds = append(ds, d)
		}
		slices.Sort(ds)
		t.Logf("MEDIDA listResources (admin, %d itens, %d em massa): 1ª carga %s; mais 3 cargas: mín %s, mediana %s, máx %s",
			n, seed.massN, firstLoad.Round(time.Millisecond), ds[0].Round(time.Millisecond), ds[1].Round(time.Millisecond), ds[2].Round(time.Millisecond))
	})

	t.Run("registro de chamadas e só leitura", func(t *testing.T) {
		// Uma rodada completa com tudo registrado.
		_ = n4Drain(t)
		_, _, _ = n4Resources(t, s)
		_, _ = s.ListFolders()
		_, _ = s.ResourcePermissions(seed.ids["Wi-Fi visitantes"])
		_, _ = s.GetSecret(seed.ids["Campos extras"])
		_, _ = s.TotpCode(seed.ids["Só TOTP SHA256"])
		_, _ = s.TotpCode(goneID)
		_, _ = s.GetSecret("nao-e-uuid")
		_, _ = s.TotpCodes()
		_, _ = s.ServerInfo()
		s2, err := connect(t, base, seed.adminKey) // login entra no registro
		must(t, err, "segundo login")
		s2.vault.clock = func() time.Time { return now }
		_, _ = s2.TotpCodes() // carga + lotes de contain[secret]
		_ = s2.Logout()
		s2.Close()
		calls := n4Drain(t)
		if len(calls) == 0 {
			t.Fatal("registro vazio")
		}
		blob, _ := json.Marshal(calls)
		n4NoSecret(t, "registro de chamadas", string(blob), secrets)
		forbidden := []string{"example.com", "seed", "usuario", "Usuario", "Equipe", "Teste", "Roteador", "Wi-Fi", "TOTP", "Massa", "?", "#", "filter", "contain"}
		for _, id := range seed.ids {
			forbidden = append(forbidden, id)
		}
		forbidden = append(forbidden, seed.adminID, seed.userID, seed.groupID, goneID)
		paths := map[string]int{}
		for _, c := range calls {
			paths[c.Method+" "+c.Path]++
			for _, f := range forbidden {
				if f != "" && strings.Contains(c.Path, f) {
					t.Errorf("caminho no registro tem dado proibido: %s", c.Path)
				}
			}
			if uuidRe.MatchString(c.Path) {
				t.Errorf("caminho no registro tem UUID: %s", c.Path)
			}
			write := c.Method != "GET" && c.Method != "HEAD"
			if write && !strings.HasPrefix(c.Path, "/auth/") {
				t.Errorf("rota de escrita em modo leitura: %s %s", c.Method, c.Path)
			}
			if c.At == "" || c.Outcome == "" {
				t.Errorf("entrada incompleta: %+v", c)
			}
		}
		var b strings.Builder
		for _, k := range slices.Sorted(maps.Keys(paths)) {
			fmt.Fprintf(&b, "%s ×%d; ", k, paths[k])
		}
		t.Logf("OK registro: %d chamadas, só método/caminho mascarado/status; escrita só POST /auth/* do login. Rotas: %s", len(calls), b.String())
		if n := s.client.GetPendingSessionKeysCount(); n != 0 {
			t.Errorf("%d chaves de sessão pendentes (seriam escritas)", n)
		}
		keys := map[string]bool{}
		for _, c := range calls {
			raw, _ := json.Marshal(c)
			var m map[string]any
			_ = json.Unmarshal(raw, &m)
			for k := range m {
				keys[k] = true
			}
		}
		if len(keys) != 6 {
			t.Errorf("CallEntry com campos inesperados: %v", keys)
		}
	})

	must(t, s.Logout(), "logoff")
	if _, err := s.ListResources(); n4Code(err) != codeNoSession {
		t.Errorf("depois do logoff: esperava NO_SESSION, veio %v", err)
	}
	if _, err := s.TotpCodes(); n4Code(err) != codeNoSession {
		t.Errorf("totpCodes depois do logoff: esperava NO_SESSION, veio %v", err)
	}
	if s.vault.totp != nil {
		t.Error("memória TOTP não foi apagada no logoff")
	}
}

// n4FolderV5 tenta uma pasta com metadados cifrados (v5): liga a criação de
// pastas v5 no servidor descartável, cria, confere listFolders e volta a
// configuração como estava.
func n4FolderV5(t *testing.T, ctx context.Context, ac *api.Client, s *Session, seed *fase4SeedState) {
	settings := map[string]any{
		"default_resource_types": "v5", "default_folder_type": "v4", "default_tag_type": "v4", "default_comment_type": "v4",
		"allow_creation_of_v5_resources": true, "allow_creation_of_v5_folders": true, "allow_creation_of_v5_tags": false, "allow_creation_of_v5_comments": false,
		"allow_creation_of_v4_resources": true, "allow_creation_of_v4_folders": true, "allow_creation_of_v4_tags": true, "allow_creation_of_v4_comments": true,
		"allow_v4_v5_upgrade": false, "allow_v5_v4_downgrade": false}
	if _, err := ac.DoCustomRequestV5(ctx, "POST", "/metadata/types/settings.json", settings, nil); err != nil {
		t.Skipf("VALIDAR servidor recusou ligar pastas v5: %v", seedDetail(err))
	}
	defer func() {
		settings["allow_creation_of_v5_folders"] = false
		if _, err := ac.DoCustomRequestV5(ctx, "POST", "/metadata/types/settings.json", settings, nil); err != nil {
			t.Errorf("não voltou allow_creation_of_v5_folders=false: %v", err)
		}
	}()
	keyID, keyType, pub, err := ac.GetMetadataKey(ctx, false)
	must(t, err, "chave de metadados")
	meta, _ := json.Marshal(map[string]any{"object_type": "PASSBOLT_FOLDER_METADATA", "name": "Pasta cifrada"})
	enc, err := ac.EncryptMetadataWithKeyType(pub, keyType, string(meta))
	must(t, err, "cifrar metadado da pasta")
	body := map[string]any{"metadata": enc, "metadata_key_id": keyID, "metadata_key_type": keyType, "folder_parent_id": seed.folders["raiz"]}
	res, err := ac.DoCustomRequestV5(ctx, "POST", "/folders.json", body, nil)
	if err != nil {
		t.Logf("VALIDAR 5.10 recusou pasta só com metadata (allow_creation_of_v5_folders=true): %v", seedDetail(err))
		body["name"] = "Pasta com nome e metadata"
		res, err = ac.DoCustomRequestV5(ctx, "POST", "/folders.json", body, nil)
		if err != nil {
			t.Skipf("VALIDAR 5.10 recusou também com name + metadata: %v", seedDetail(err))
		}
	}
	var created struct {
		ID       string `json:"id"`
		Name     string `json:"name"`
		Metadata string `json:"metadata"`
	}
	_ = json.Unmarshal(res.Body, &created)
	t.Logf("VALIDAR 5.10 aceitou pasta v5: name em claro vazio=%v, metadata cifrado=%v", created.Name == "", created.Metadata != "")
	j, err := s.ListFolders()
	must(t, err, "listFolders com pasta cifrada")
	var l []folderView
	_ = json.Unmarshal([]byte(j), &l)
	for _, f := range l {
		if f.ID == created.ID {
			if f.Name != "Pasta cifrada" || f.Unreadable || f.FolderParentID != seed.folders["raiz"] {
				t.Errorf("pasta cifrada errada: %+v", f)
			}
			t.Log("OK pasta com metadado cifrado decifrada pelo núcleo")
			return
		}
	}
	t.Error("pasta cifrada não apareceu em listFolders")
}
