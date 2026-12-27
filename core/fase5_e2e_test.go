package core

// Ponta a ponta do núcleo da Fase 5 (F5-16) no Passbolt CE 5.10 DESCARTÁVEL do
// Docker local (scripts/e2e.ps1). Nunca use o da empresa. Roda logo depois de
// TestE2EFase4Dados (e de TestE2EFase4Nucleo), no mesmo processo: usa as chaves
// e os ids de fase4Seed (só na memória). Sozinho, pula. Requer PB_URL (só
// loopback) e PB_TOKENDB (link de ativação do segundo admin).
//
// A fachada Session escreve; a leitura independente usa um cliente go-passbolt
// separado (seedClient), fora do registro de chamadas. As poucas escritas
// "cruas" (rota direta) servem só para ver a resposta do servidor nos casos
// que o núcleo barra antes (último dono, 403, pasta sem acesso, raiz com {}).
// Todos os segredos são fictícios e só existem neste arquivo.

import (
	"context"
	"encoding/json"
	"errors"
	"net/url"
	"os"
	"os/exec"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

const (
	f5Pw1    = "Fase5-Senha-Ficticia-01"
	f5Pw2    = "Fase5-Senha-Ficticia-02"
	f5Pw3    = "Fase5-Senha-Ficticia-03"
	f5Note   = "Fase5 nota cifrada ficticia"
	f5PwUser = "Fase5-Senha-Usuario-04"
	f5PwAdm2 = "Fase5-Senha-Admin2-05"
)

func f5Secrets() []string {
	return []string{f5Pw1, f5Pw2, f5Pw3, f5Note, f5PwUser, f5PwAdm2, seedSHA1, seedSHA256, seedSHA512, "BEGIN PGP"}
}

func f5JSON(t *testing.T, v any) string {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func f5View(t *testing.T, j string, err error, what string) resourceView {
	t.Helper()
	if err != nil {
		t.Fatalf("%s: %v", what, err)
	}
	n4NoSecret(t, what, j, f5Secrets())
	var v resourceView
	if err := json.Unmarshal([]byte(j), &v); err != nil {
		t.Fatal(err)
	}
	t.Log("OK", what)
	return v
}

func f5Pending(t *testing.T, s *Session, what string) {
	t.Helper()
	if n := s.client.GetPendingSessionKeysCount(); n != 0 {
		t.Fatalf("%s: %d chaves de sessão pendentes (o núcleo nunca grava chaves de sessão)", what, n)
	}
}

func f5HasCall(calls []callEntry, method, path string) bool {
	return slices.ContainsFunc(calls, func(c callEntry) bool { return c.Method == method && c.Path == path })
}

func f5Secret(t *testing.T, s *Session, id string) secretView {
	t.Helper()
	j, err := s.GetSecret(id)
	if err != nil {
		t.Fatalf("getSecret: %v", err)
	}
	var v secretView
	if err := json.Unmarshal([]byte(j), &v); err != nil {
		t.Fatal(err)
	}
	return v
}

// f5RawSend: escrita direta pelo cliente de preparação. Devolve o erro da biblioteca.
func f5RawSend(ctx context.Context, c *api.Client, method, path string, body any) error {
	_, err := c.DoCustomRequestV5(ctx, method, path, body, nil)
	return err
}

func f5Status(err error) (int, []string) {
	var apiErr *api.APIError
	if errors.As(err, &apiErr) {
		return apiErr.StatusCode, errorNames(apiErr.Body)
	}
	return 0, nil
}

func f5Code(t *testing.T, s *Session, _ time.Time, id string) string {
	t.Helper()
	j, err := s.TotpCode(id)
	if err != nil {
		t.Fatalf("totpCode: %v", err)
	}
	var v totpView
	if err := json.Unmarshal([]byte(j), &v); err != nil {
		t.Fatal(err)
	}
	return v.Code
}

func TestE2EFase5(t *testing.T) {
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
	_, _ = DrainCalls()

	// ------------------------------------------------ chave de metadados (10.4)
	_, raw, err := n4Raw(ctx, ac, "/metadata/keys.json", nil)
	must(t, err, "listar chaves de metadados (cliente de preparação)")
	var keys []struct {
		Fingerprint string          `json:"fingerprint"`
		Deleted     json.RawMessage `json:"deleted"`
		Expired     json.RawMessage `json:"expired"`
	}
	must(t, json.Unmarshal(raw, &keys), "ler chaves de metadados")
	serverFP := ""
	for _, k := range keys {
		if isNullJSON(k.Deleted) && isNullJSON(k.Expired) {
			serverFP = strings.ToUpper(k.Fingerprint)
		}
	}
	j, err := s.MetadataKeyInfo()
	must(t, err, "metadataKeyInfo com modo leitura")
	var info metadataKeyView
	must(t, json.Unmarshal([]byte(j), &info), "ler metadataKeyInfo")
	if info.Fingerprint == "" || info.Fingerprint != serverFP || info.Trusted {
		t.Fatalf("metadataKeyInfo: impressão %q (servidor %q), trusted=%v", info.Fingerprint, serverFP, info.Trusted)
	}
	fp := info.Fingerprint
	s.SetReadOnly(false)
	_, _ = DrainCalls()
	_, err = s.CreateResource(f5JSON(t, map[string]any{"kind": "password", "name": "PG5 não grava", "password": f5Pw1}))
	refused(t, err, codeMetaUntrusted, "criar sem impressão confiada")
	if !strings.Contains(err.Error(), groupFP(fp)) {
		t.Fatal("UNTRUSTED sem a impressão atual em blocos de 4")
	}
	must(t, s.TrustMetadataKey(strings.Repeat("0", 40)), "confiar numa impressão errada")
	_, err = s.CreateResource(f5JSON(t, map[string]any{"kind": "password", "name": "PG5 não grava", "password": f5Pw1}))
	refused(t, err, codeMetaUntrusted, "criar com impressão diferente")
	if f5HasCall(n4Drain(t), "POST", "/resources.json") {
		t.Fatal("UNTRUSTED fez chamada de escrita")
	}
	must(t, s.TrustMetadataKey(groupFP(fp)), "confiar na impressão do servidor")
	j, _ = s.MetadataKeyInfo()
	if !strings.Contains(j, `"trusted":true`) {
		t.Fatal("metadataKeyInfo deveria dizer trusted depois de trustMetadataKey")
	}

	// ------------------------------------------------ pastas: contain[permission]
	must(t, helper.ShareFolderWithUsersAndGroups(ctx, ac, seed.folders["infra"], nil, []string{seed.groupID}, 1),
		"compartilhar a pasta Infra com o grupo (leitura)")
	j, err = s.ListFolders()
	must(t, err, "listFolders (admin)")
	var fl []folderView
	must(t, json.Unmarshal([]byte(j), &fl), "ler pastas")
	for _, f := range fl {
		if f.Permission != "owner" {
			t.Fatalf("pasta %q: nível %q (esperava owner; contain[permission] em /folders.json)", f.Name, f.Permission)
		}
	}
	u := n4UserSession(t, base, seed.userKey)
	defer u.Close()
	j, err = u.ListFolders()
	must(t, err, "listFolders (usuário comum)")
	if !strings.Contains(j, `"name":"Infra"`) || !strings.Contains(j, `"permission":"read"`) {
		t.Fatalf("usuário deveria ver Infra com nível read: %s", j)
	}
	t.Log("OK contain[permission] em GET /folders.json: owner para o dono, read para o grupo")

	// ------------------------------------------------ criar
	created := []string{}
	defer func() {
		for _, id := range created {
			_ = s.DeleteResource(id)
		}
	}()
	v := f5View(t, firstOf(s.CreateResource(f5JSON(t, map[string]any{"kind": "password", "folderParentId": seed.folders["infra"],
		"name": "PG5 Senha", "username": "pg5.user", "uris": []string{"https://pg5.example.com", "https://pg5b.example.com"},
		"password": f5Pw1, "note": f5Note})))(t), nil, "criar v5-default com notas e duas URLs")
	created = append(created, v.ID)
	if v.Type != "v5-default" || v.Permission != "owner" || v.FolderParentID != seed.folders["infra"] || v.Name != "PG5 Senha" ||
		len(v.URIs) != 2 || v.Modified == "" {
		t.Fatalf("Resource criado: %+v", v)
	}
	f5Pending(t, s, "criar")
	_, name, user, uri, pw, desc, err := helper.GetResource(ctx, ac, v.ID)
	must(t, err, "reler o item criado pela biblioteca")
	if name != "PG5 Senha" || user != "pg5.user" || uri != "https://pg5.example.com" || pw != f5Pw1 || desc != f5Note {
		t.Fatal("item criado diferente na releitura independente")
	}
	rr, err := ac.GetResource(ctx, v.ID)
	must(t, err, "item cru")
	rtD, err := ac.GetResourceType(ctx, rr.ResourceTypeID)
	must(t, err, "tipo do item")
	meta, err := helper.GetResourceMetadata(ctx, ac, rr, rtD)
	must(t, err, "metadados crus")
	if strings.Contains(meta, "description") || strings.Contains(meta, f5Note) || rr.MetadataKeyType != api.MetadataKeyTypeSharedKey {
		t.Fatal("notas nos metadados ou chave não compartilhada (decisão 5, C25)")
	}
	t.Log("OK criado com metadados na chave compartilhada e notas só no segredo")
	idPw := v.ID

	vt := f5View(t, firstOf(s.CreateResource(f5JSON(t, map[string]any{"kind": "totp", "name": "PG5 Só TOTP",
		"uris": []string{"https://pg5totp.example.com"}, "totp": map[string]any{"secretKey": strings.ToLower(seedSHA256), "algorithm": "sha256", "digits": 8, "period": 60}})))(t), nil, "criar v5-totp-standalone")
	created = append(created, vt.ID)
	vpt := f5View(t, firstOf(s.CreateResource(f5JSON(t, map[string]any{"kind": "password_totp", "name": "PG5 Senha + TOTP",
		"username": "pg5.totp", "password": f5Pw2, "totp": map[string]any{"secretKey": seedSHA1, "algorithm": "SHA1", "digits": 6, "period": 30}})))(t), nil, "criar v5-default-with-totp")
	created = append(created, vpt.ID)
	if vt.Type != "v5-totp-standalone" || !vt.HasTotp || vpt.Type != "v5-default-with-totp" || !vpt.HasTotp || !vpt.HasPassword {
		t.Fatalf("tipos criados: %s, %s", vt.Type, vpt.Type)
	}
	for _, c := range []struct {
		id, key, algo  string
		digits, period int
	}{{vt.ID, seedSHA256, "SHA256", 8, 60}, {vpt.ID, seedSHA1, "SHA1", 6, 30}} {
		before := time.Now()
		got := f5Code(t, s, before, c.id)
		w1, _ := n4RFC6238(t, c.key, c.algo, c.digits, c.period, before)
		w2, _ := n4RFC6238(t, c.key, c.algo, c.digits, c.period, time.Now())
		if got != w1 && got != w2 {
			t.Fatalf("código TOTP do item criado não bate com o RFC 6238 (%s)", c.algo)
		}
		j, err := s.TotpInfo(c.id)
		must(t, err, "totpInfo "+c.algo)
		if !strings.Contains(j, `"algorithm":"`+c.algo+`"`) {
			t.Fatalf("totpInfo: %s", j)
		}
		n4NoSecret(t, "totpInfo", j, f5Secrets())
	}
	t.Log("OK TOTP dos itens criados igual ao RFC 6238")
	_, err = s.CreateResource(f5JSON(t, map[string]any{"kind": "totp", "name": "x", "note": f5Note, "totp": map[string]any{"secretKey": seedSHA1}}))
	refused(t, err, codeInput, "Só TOTP com notas")

	// ------------------------------------------------ editar só metadados: PUT sem secrets
	time.Sleep(1100 * time.Millisecond) // modified tem resolução de segundos
	_, _ = DrainCalls()
	v2 := f5View(t, firstOf(s.UpdateResource(idPw, v.Modified, f5JSON(t, map[string]any{"kind": "password", "name": "PG5 Senha renomeada", "uris": []string{"https://pg5.example.com"}})))(t), nil,
		"editar só metadados")
	calls := n4Drain(t)
	if !f5HasCall(calls, "PUT", "/resources/{id}.json") || f5HasCall(calls, "GET", "/users.json") {
		t.Fatal("editar só metadados deveria fazer PUT sem buscar destinatários do segredo")
	}
	if v2.Name != "PG5 Senha renomeada" || len(v2.URIs) != 1 || v2.Modified == v.Modified {
		t.Fatalf("edição de metadados: %+v", v2)
	}
	if sec := f5Secret(t, s, idPw); sec.Password != f5Pw1 || sec.Description != f5Note {
		t.Fatal("PUT sem secrets mexeu no segredo")
	}
	t.Log("OK [validar] PUT /resources/{id}.json sem secrets aceito no v5; segredo intacto; modified mudou")
	f5Pending(t, s, "editar metadados")

	// ------------------------------------------------ conflito
	_, err = s.UpdateResource(idPw, v.Modified, f5JSON(t, map[string]any{"name": "PG5 por cima"}))
	refused(t, err, codeConflict, "editar com modified antigo")
	_, name, _, _, _, _, _ = helper.GetResource(ctx, ac, idPw)
	if name != "PG5 Senha renomeada" {
		t.Fatal("CONFLICT gravou")
	}

	// ------------------------------------------------ compartilhar com o grupo e recifrar
	ch := f5JSON(t, []map[string]any{{"kind": "group", "id": seed.groupID, "level": "read"}})
	j, err = s.SimulateShare(idPw, ch)
	must(t, err, "simular compartilhamento com o grupo")
	var sim shareSimulationView
	must(t, json.Unmarshal([]byte(j), &sim), "ler simulação")
	if len(sim.Added) != 1 || sim.Added[0].ID != seed.userID || sim.Added[0].Email != "usuario@example.com" || len(sim.Removed) != 0 {
		t.Fatalf("simulação deveria trazer o membro do grupo: %s", j)
	}
	if sim.Added[0].MissingMetadataKey {
		t.Fatal("o usuário de teste tem a chave de metadados (contain[missing_metadata_key_ids])")
	}
	j, err = s.ShareResource(idPw, ch)
	must(t, err, "compartilhar com o grupo (leitura)")
	if !strings.Contains(j, `"kind":"group"`) || !strings.Contains(j, `"name":"Equipe Teste"`) {
		t.Fatalf("permissões depois de compartilhar: %s", j)
	}
	if sec := f5Secret(t, u, idPw); sec.Password != f5Pw1 {
		t.Fatal("membro do grupo não leu a senha depois do compartilhamento")
	}
	_, err = s.ShareResource(idPw, f5JSON(t, []map[string]any{{"kind": "user", "id": seed.adminID, "level": "read"}}))
	refused(t, err, codeSelf, "rebaixar o próprio acesso")
	_, rv, _ := n4Resources(t, s)
	v2 = rv[idPw]
	time.Sleep(1100 * time.Millisecond)
	_, _ = DrainCalls()
	v3 := f5View(t, firstOf(s.UpdateResource(idPw, v2.Modified, f5JSON(t, map[string]any{"password": f5Pw2})))(t), nil, "trocar a senha do item compartilhado")
	calls = n4Drain(t)
	if !f5HasCall(calls, "GET", "/users.json") {
		t.Fatal("troca de senha deveria buscar quem tem acesso")
	}
	if v3.Modified == v2.Modified {
		t.Fatal("[validar] modified não mudou com a troca só do segredo")
	}
	if sec := f5Secret(t, u, idPw); sec.Password != f5Pw2 || sec.Description != f5Note {
		t.Fatal("membro do grupo não lê a senha nova (recifragem)")
	}
	t.Log("OK [validar] recifragem para membro de grupo: o usuário comum lê a senha nova; modified muda com a troca só do segredo")

	// ------------------------------------------------ trocar de tipo (pôr e tirar TOTP)
	v4 := f5View(t, firstOf(s.UpdateResource(idPw, v3.Modified, f5JSON(t, map[string]any{"totp": map[string]any{"secretKey": seedSHA512, "algorithm": "SHA512", "digits": 7, "period": 30}})))(t), nil,
		"acrescentar TOTP")
	if v4.Type != "v5-default-with-totp" || !v4.HasTotp {
		t.Fatalf("[validar] tipo depois de pôr TOTP: %s", v4.Type)
	}
	at := time.Now()
	got := f5Code(t, u, at, idPw)
	w1, _ := n4RFC6238(t, seedSHA512, "SHA512", 7, 30, at)
	w2, _ := n4RFC6238(t, seedSHA512, "SHA512", 7, 30, time.Now())
	if got != w1 && got != w2 {
		t.Fatal("membro do grupo com TOTP errado depois de acrescentar")
	}
	if sec := f5Secret(t, s, idPw); sec.Password != f5Pw2 || sec.Description != f5Note {
		t.Fatal("acrescentar TOTP mexeu na senha ou nas notas")
	}
	v5 := f5View(t, firstOf(s.UpdateResource(idPw, v4.Modified, f5JSON(t, map[string]any{"totp": nil})))(t), nil, "retirar TOTP")
	if v5.Type != "v5-default" || v5.HasTotp {
		t.Fatalf("[validar] tipo depois de tirar TOTP: %s", v5.Type)
	}
	if _, err := s.TotpCode(idPw); err == nil {
		t.Fatal("totpCode deveria falhar depois de tirar o TOTP (memória invalidada)")
	}
	t.Log("OK [validar] PUT troca v5-default ↔ v5-default-with-totp")
	f5Pending(t, s, "trocar tipo")

	// ------------------------------------------------ expiração (decisão 10)
	idExp := seed.ids["Wi-Fi visitantes"]
	_, rv, _ = n4Resources(t, s)
	ve := rv[idExp]
	if ve.Expired == "" {
		t.Log("AVISO: item expirado da semente sem data; teste de expiração reduzido")
	}
	ve2 := f5View(t, firstOf(s.UpdateResource(idExp, ve.Modified, f5JSON(t, map[string]any{"username": "visitante2"})))(t), nil, "editar item expirado sem trocar a senha")
	if ve.Expired != "" && ve2.Expired == "" {
		t.Fatal("editar sem trocar a senha limpou a expiração")
	}
	ve3 := f5View(t, firstOf(s.UpdateResource(idExp, ve2.Modified, f5JSON(t, map[string]any{"password": f5Pw3})))(t), nil, "trocar a senha do item expirado")
	if ve3.Expired != "" {
		t.Fatalf("[validar] trocar a senha deveria limpar a expiração, veio %q", ve3.Expired)
	}
	if sec := f5Secret(t, u, idExp); sec.Password != f5Pw3 {
		t.Fatal("usuário com acesso direto não lê a senha nova")
	}
	t.Log("OK expired=null no PUT limpa a expiração")

	// ------------------------------------------------ mover
	err = ac.MoveResource(ctx, idPw, "")
	st, names := f5Status(err)
	t.Logf("api.MoveResource para a raiz (manda {}): status %d %v", st, names)
	must(t, s.MoveResource(idPw, ""), "mover para a raiz (null)")
	_, rv, _ = n4Resources(t, s)
	if rv[idPw].FolderParentID != "" {
		t.Fatal("[validar] item não foi para a raiz")
	}
	must(t, s.MoveResource(idPw, seed.folders["servidores"]), "mover para Servidores")
	_, rv, _ = n4Resources(t, s)
	if rv[idPw].FolderParentID != seed.folders["servidores"] {
		t.Fatal("item não foi para Servidores")
	}
	j, err = s.ResourcePermissions(idPw)
	must(t, err, "permissões depois de mover")
	if !strings.Contains(j, `"name":"Equipe Teste"`) {
		t.Fatal("mover mudou as permissões")
	}
	// Pasta do usuário comum compartilhada com o admin só para leitura.
	uc := seedClient(t, base, seed.userKey)
	defer func() { _ = uc.Logout(ctx) }()
	userFolder, err := helper.CreateFolder(ctx, uc, "", "PG5 pasta do usuário")
	must(t, err, "usuário cria pasta")
	must(t, helper.ShareFolderWithUsersAndGroups(ctx, uc, userFolder, []string{seed.adminID}, nil, 1), "usuário compartilha a pasta com o admin (leitura)")
	refused(t, s.MoveResource(idPw, userFolder), codePermission, "mover para pasta só de leitura")
	err = f5RawSend(ctx, ac, "PUT", "/move/resource/"+idPw+".json", map[string]any{"folder_parent_id": userFolder})
	st, names = f5Status(err)
	t.Logf("servidor, mover para pasta só de leitura: status %d %v", st, names)
	refused(t, s.writeErr(err), codePermission, "mapeamento da recusa do servidor ao mover")
	_, err = s.CreateResource(f5JSON(t, map[string]any{"kind": "password", "name": "x", "password": f5Pw1, "folderParentId": userFolder}))
	refused(t, err, codePermission, "criar em pasta só de leitura")

	// ------------------------------------------------ favoritar
	vf := f5View(t, firstOf(s.SetFavorite(idPw, true))(t), nil, "favoritar")
	if !vf.Favorite || vf.FavoriteID == "" {
		t.Fatalf("favoritar: %+v", vf)
	}
	// Resposta do servidor a favoritar duas vezes (F5-07 item 4), noutro item.
	_, err = ac.CreateFavorite(ctx, vpt.ID)
	must(t, err, "favoritar pelo cliente de preparação")
	err = f5RawSend(ctx, ac, "POST", "/favorites/resource/"+vpt.ID+".json", nil)
	st, names = f5Status(err)
	t.Logf("servidor, favoritar de novo o mesmo item: status %d %v (erro=%v)", st, names, err != nil)
	_, _ = DrainCalls()
	vf2 := f5View(t, firstOf(s.SetFavorite(idPw, true))(t), nil, "favoritar já favorito (idempotente)")
	if f5HasCall(n4Drain(t), "POST", "/favorites/resource/{id}.json") || !vf2.Favorite {
		t.Fatal("favoritar já favorito não deveria escrever")
	}
	vf3 := f5View(t, firstOf(s.SetFavorite(idPw, false))(t), nil, "desfavoritar")
	if vf3.Favorite || vf3.FavoriteID != "" {
		t.Fatalf("desfavoritar: %+v", vf3)
	}

	// ------------------------------------------------ último dono (servidor)
	var perms []pbPermFull
	_, raw, err = n4Raw(ctx, ac, "/permissions/resource/"+vt.ID+".json", nil)
	must(t, err, "permissões cruas")
	must(t, json.Unmarshal(raw, &perms), "ler permissões cruas")
	if len(perms) != 1 {
		t.Fatalf("Só TOTP criado deveria ter só o dono, veio %d", len(perms))
	}
	err = f5RawSend(ctx, ac, "PUT", "/share/resource/"+vt.ID+".json", map[string]any{"permissions": []map[string]any{{"id": perms[0].ID, "delete": true}}})
	st, names = f5Status(err)
	t.Logf("servidor, remover o último dono: status %d %v", st, names)
	refused(t, s.writeErr(err), codeNoOwner, "[validar] último dono → NO_OWNER")

	// ------------------------------------------------ item só de leitura (outro dono)
	_, _, _, err = uc.GetMetadataKey(ctx, false)
	if err == nil {
		t.Fatal("esperava a biblioteca recusar a cópia da chave assinada pelo servidor (B3)")
	}
	t.Log("OK biblioteca sem impressão fixada recusa a cópia do usuário vinda do servidor (zero_knowledge_key_share=false)")
	uc.SetTrustedMetadatakeyFingerprint(strings.ToLower(fp), time.Time{})
	idRO, err := helper.CreateResourceGeneric(ctx, uc, "v5-default", "", map[string]any{"name": "PG5 do usuário", "username": "u", "uris": []string{}},
		map[string]any{"password": f5PwUser})
	must(t, seedDetail(err), "usuário cria item")
	defer func() { _ = uc.DeleteResource(ctx, idRO) }()
	must(t, helper.ShareResourceWithUsersAndGroups(ctx, uc, idRO, []string{seed.adminID}, nil, 1), "usuário compartilha com o admin (leitura)")
	_, rv, _ = n4Resources(t, s)
	ro := rv[idRO]
	if ro.Permission != "read" || ro.Name != "PG5 do usuário" {
		t.Fatalf("item do usuário visto pelo admin: %+v", ro)
	}
	_, err = s.UpdateResource(idRO, ro.Modified, f5JSON(t, map[string]any{"name": "x"}))
	refused(t, err, codePermission, "editar com leitura")
	refused(t, s.DeleteResource(idRO), codePermission, "excluir com leitura")
	refused(t, s.MoveResource(idRO, ""), codePermission, "mover com leitura")
	_, err = s.SimulateShare(idRO, ch)
	refused(t, err, codePermission, "compartilhar sem ser dono")
	vro := f5View(t, firstOf(s.SetFavorite(idRO, true))(t), nil, "favoritar com leitura")
	if !vro.Favorite {
		t.Fatal("favoritar com leitura")
	}
	err = f5RawSend(ctx, ac, "PUT", "/resources/"+idRO+".json", map[string]any{"resource_type_id": rr.ResourceTypeID})
	st, _ = f5Status(err)
	t.Logf("servidor, PUT com leitura: status %d", st)
	refused(t, s.writeErr(err), codePermission, "PUT com leitura → PERMISSION_DENIED")
	err = f5RawSend(ctx, ac, "DELETE", "/resources/"+idRO+".json", nil)
	st, _ = f5Status(err)
	t.Logf("servidor, DELETE com leitura: status %d", st)
	refused(t, s.writeErr(err), codePermission, "DELETE com leitura → PERMISSION_DENIED")

	// ------------------------------------------------ segundo admin com a cópia vinda do servidor
	s.SetReadOnly(false)
	_, err = s.InviteUser("admin5@example.com", "Admin", "Fase5", "admin")
	must(t, err, "convidar o segundo admin")
	out, err := exec.Command(tokens, "admin5@example.com").Output()
	must(t, err, "link do segundo admin")
	adm2Key := activate(t, base, string(out))
	c2 := seedClient(t, base, adm2Key)
	_, _, _, err = c2.GetMetadataKey(ctx, false)
	if err == nil {
		t.Fatal("esperava a biblioteca recusar a cópia do segundo admin (assinada pelo servidor)")
	}
	_ = c2.Logout(ctx)
	t.Log("OK biblioteca recusa a cópia do segundo admin (assinada pelo servidor): risco B3 confirmado")
	s2, err := connect(t, base, adm2Key)
	must(t, err, "login do segundo admin")
	defer s2.Close()
	j, err = s2.MetadataKeyInfo()
	must(t, err, "metadataKeyInfo do segundo admin")
	if !strings.Contains(j, `"fingerprint":"`+fp+`"`) {
		t.Fatalf("segundo admin vê outra chave: %s", j)
	}
	s2.SetReadOnly(false)
	_, err = s2.CreateResource(f5JSON(t, map[string]any{"kind": "password", "name": "PG5 admin 2", "password": f5PwAdm2}))
	refused(t, err, codeMetaUntrusted, "segundo admin sem impressão confiada")
	must(t, s2.TrustMetadataKey(fp), "segundo admin confia na impressão")
	va := f5View(t, firstOf(s2.CreateResource(f5JSON(t, map[string]any{"kind": "password", "name": "PG5 admin 2", "password": f5PwAdm2})))(t), nil,
		"[validar] segundo admin cria com a cópia vinda do servidor")
	_, name, _, _, pw, _, err = helper.GetResource(ctx, seedClient(t, base, adm2Key), va.ID)
	must(t, err, "reler item do segundo admin")
	if name != "PG5 admin 2" || pw != f5PwAdm2 {
		t.Fatal("item do segundo admin diferente na releitura")
	}
	must(t, s2.DeleteResource(va.ID), "segundo admin exclui o item dele")
	f5Pending(t, s2, "segundo admin")

	// ------------------------------------------------ pastas: criar e renomear (10.9)
	t.Run("pastas", func(t *testing.T) { f5Folders(t, ctx, base, s, u, ac, uc, seed) })

	// ------------------------------------------------ excluir
	_, _ = DrainCalls()
	for _, id := range created {
		must(t, s.DeleteResource(id), "excluir item criado")
	}
	_, err = s.GetSecret(idPw)
	refused(t, err, codeGone, "getSecret de item excluído")
	refused(t, s.DeleteResource(idPw), codeGone, "excluir de novo")
	_, err = s.UpdateResource(idPw, v5.Modified, f5JSON(t, map[string]any{"name": "x"}))
	refused(t, err, codeGone, "editar item excluído")
	created = nil
	f5Pending(t, s, "excluir")

	// ------------------------------------------------ registro de chamadas
	calls = n4Drain(t)
	j = f5JSON(t, calls)
	n4NoSecret(t, "registro de chamadas", j, f5Secrets())
	if uuidRe.MatchString(j) || strings.Contains(j, "contain") || strings.Contains(j, "filter") {
		t.Fatal("UUID ou query no registro de chamadas")
	}
	if !f5HasCall(calls, "DELETE", "/resources/{id}.json") {
		t.Fatal("DELETE fora do registro")
	}
	t.Log("OK registro de chamadas sem segredo, UUID nem query")
	must(t, s.Logout(), "logoff")
}

// f5Folder lê o JSON Folder devolvido pelo núcleo.
func f5Folder(t *testing.T, j string, err error, what string) folderView {
	t.Helper()
	if err != nil {
		t.Fatalf("%s: %v", what, err)
	}
	var v folderView
	if err := json.Unmarshal([]byte(j), &v); err != nil || !validID(v.ID) {
		t.Fatalf("%s: Folder inválido: %s", what, j)
	}
	t.Log("OK", what)
	return v
}

// f5RawFolder: a pasta como o servidor guarda (cliente de preparação, fora do
// registro), com as permissões.
type f5RawFolderView struct {
	ID             string  `json:"id"`
	Name           string  `json:"name"`
	FolderParentID *string `json:"folder_parent_id"`
	Metadata       string  `json:"metadata"`
	Permissions    []struct {
		ARO           string `json:"aro"`
		AROForeignKey string `json:"aro_foreign_key"`
		Type          int    `json:"type"`
	} `json:"permissions"`
}

func f5RawFolder(t *testing.T, ctx context.Context, c *api.Client, id string) f5RawFolderView {
	t.Helper()
	_, raw, err := n4Raw(ctx, c, "/folders/"+id+".json", struct {
		P bool `url:"contain[permissions]"`
	}{true})
	must(t, err, "ler pasta crua")
	var f f5RawFolderView
	must(t, json.Unmarshal(raw, &f), "decodificar pasta crua")
	return f
}

// f5RawCreateFolder: POST /folders.json direto. Devolve o id (vazio se o
// servidor recusou) e o erro.
func f5RawCreateFolder(ctx context.Context, c *api.Client, body map[string]any) (string, error) {
	res, err := c.DoCustomRequestV5(ctx, "POST", "/folders.json", body, nil)
	if err != nil {
		return "", err
	}
	var f struct {
		ID string `json:"id"`
	}
	_ = json.Unmarshal(res.Body, &f)
	return f.ID, nil
}

// f5Folders: complemento 10.9 (criar e renomear pastas) no servidor descartável.
// s = admin dos dados; u = usuário comum, que lê a pasta Infra pelo grupo.
func f5Folders(t *testing.T, ctx context.Context, base string, s, u *Session, ac, uc *api.Client, seed *fase4SeedState) {
	const ghost = "00000000-0000-4000-8000-0000000000f0"
	created := []string{}
	defer func() {
		for i := len(created) - 1; i >= 0; i-- {
			if err := ac.DeleteFolder(ctx, created[i]); err != nil {
				t.Errorf("limpeza: excluir pasta: %v", err)
			}
		}
	}()
	s.SetReadOnly(false)
	u.SetReadOnly(false)
	infra := seed.folders["infra"]
	_, _ = DrainCalls()

	// Criar na raiz e em subpasta.
	vr := f5Folder(t, firstOf(s.CreateFolder("  PG5 Pasta raiz ", ""))(t), nil, "criar pasta na raiz")
	created = append(created, vr.ID)
	if vr.Name != "PG5 Pasta raiz" || vr.FolderParentID != "" || vr.Permission != "owner" || vr.Unreadable {
		t.Fatalf("Folder na raiz: %+v", vr)
	}
	rf := f5RawFolder(t, ctx, ac, vr.ID)
	if rf.Name != "PG5 Pasta raiz" || rf.FolderParentID != nil || rf.Metadata != "" {
		t.Fatalf("pasta na raiz como o servidor guardou: nome %q, mãe %v, metadata %v", rf.Name, rf.FolderParentID, rf.Metadata != "")
	}
	if len(rf.Permissions) != 1 || rf.Permissions[0].AROForeignKey != seed.adminID || rf.Permissions[0].Type != permOwner {
		t.Fatalf("pasta nova na raiz deveria ter só o dono: %+v", rf.Permissions)
	}
	t.Log("OK POST /folders.json com {name, folder_parent_id: null}: pasta v4 (nome em claro) só do dono")
	vs := f5Folder(t, firstOf(s.CreateFolder("PG5 Subpasta", vr.ID))(t), nil, "criar subpasta")
	created = append(created, vs.ID)
	if vs.FolderParentID != vr.ID || vs.Permission != "owner" {
		t.Fatalf("subpasta: %+v", vs)
	}
	if rs := f5RawFolder(t, ctx, ac, vs.ID); rs.FolderParentID == nil || *rs.FolderParentID != vr.ID {
		t.Fatal("subpasta fora da pasta-mãe no servidor")
	}

	// Subpasta numa pasta compartilhada (Infra: grupo com leitura): não herda.
	vi := f5Folder(t, firstOf(s.CreateFolder("PG5 Nova em Infra", infra))(t), nil, "criar subpasta em pasta compartilhada")
	created = append(created, vi.ID)
	ri := f5RawFolder(t, ctx, ac, vi.ID)
	aros := []string{}
	for _, p := range ri.Permissions {
		aros = append(aros, p.ARO+"/"+level(p.Type))
	}
	t.Logf("permissões da pasta nova dentro de Infra (compartilhada com o grupo): %v", aros)
	if len(ri.Permissions) != 1 || ri.Permissions[0].AROForeignKey != seed.adminID {
		t.Errorf("[validar] a pasta nova herdou permissões da mãe: %v", aros)
	}
	j, err := u.ListFolders()
	must(t, err, "listFolders do usuário comum")
	if !strings.Contains(j, infra) || strings.Contains(j, vi.ID) || strings.Contains(j, vr.ID) {
		t.Fatal("[validar] o usuário comum deveria ver Infra e não ver as pastas novas")
	}
	t.Log("OK [validar] a pasta nova fica só da conta (o servidor não herda as permissões da mãe); o outro usuário não a vê")

	// Renomear.
	time.Sleep(1100 * time.Millisecond)
	vn := f5Folder(t, firstOf(s.RenameFolder(vr.ID, " PG5 Pasta renomeada "))(t), nil, "renomear pasta")
	if vn.ID != vr.ID || vn.Name != "PG5 Pasta renomeada" || vn.Permission != "owner" || vn.FolderParentID != "" {
		t.Fatalf("Folder renomeado: %+v", vn)
	}
	if rn := f5RawFolder(t, ctx, ac, vr.ID); rn.Name != "PG5 Pasta renomeada" || rn.FolderParentID != nil || len(rn.Permissions) != 1 {
		t.Fatal("renomear mudou outra coisa ou não gravou")
	}
	t.Log("OK PUT /folders/{id}.json com {name}: aceito, mãe e permissões intactas")
	_, _ = DrainCalls()
	f5Folder(t, firstOf(s.RenameFolder(vr.ID, "PG5 Pasta renomeada"))(t), nil, "renomear com o mesmo nome")
	if f5HasCall(n4Drain(t), "PUT", "/folders/{id}.json") {
		t.Fatal("mesmo nome não deveria escrever")
	}
	vsub := f5Folder(t, firstOf(s.RenameFolder(vs.ID, "PG5 Subpasta 2"))(t), nil, "renomear subpasta")
	if vsub.FolderParentID != vr.ID {
		t.Fatal("renomear subpasta tirou da mãe")
	}

	// Limites de nome.
	long := strings.Repeat("é", 256)
	vl := f5Folder(t, firstOf(s.CreateFolder(long, ""))(t), nil, "criar com 256 caracteres (multibyte)")
	created = append(created, vl.ID)
	if f5RawFolder(t, ctx, ac, vl.ID).Name != long {
		t.Fatal("nome de 256 caracteres gravado diferente")
	}
	_, err = s.CreateFolder(long+"é", "")
	refused(t, err, codeInput, "criar com 257 caracteres")
	id257, err := f5RawCreateFolder(ctx, ac, map[string]any{"name": long + "é", "folder_parent_id": nil})
	st, names := f5Status(err)
	t.Logf("servidor, pasta com 257 caracteres: status %d %v (aceitou=%v)", st, names, id257 != "")
	if id257 != "" {
		created = append(created, id257)
	} else {
		refused(t, s.folderErr(err, ""), codeInput, "mapeamento da recusa do nome longo")
	}
	_, err = s.CreateFolder("PG5\x00nul", "")
	refused(t, err, codeInput, "nome com caractere de controle")
	_, err = s.CreateFolder("   ", "")
	refused(t, err, codeInput, "nome vazio")

	// Sem acesso e inexistente.
	_, err = s.CreateFolder("PG5 x", ghost)
	refused(t, err, codeGone, "criar em pasta inexistente")
	_, err = s.RenameFolder(ghost, "PG5 x")
	refused(t, err, codeGone, "renomear pasta inexistente")
	_, err = u.CreateFolder("PG5 x", vr.ID)
	refused(t, err, codeGone, "usuário cria em pasta que não vê")
	_, err = u.RenameFolder(vr.ID, "PG5 x")
	refused(t, err, codeGone, "usuário renomeia pasta que não vê")

	// Usuário com "pode ler" em Infra: o núcleo recusa antes; o servidor também?
	_, err = u.CreateFolder("PG5 do usuário", infra)
	refused(t, err, codePermission, "usuário com leitura cria dentro")
	_, err = u.RenameFolder(infra, "PG5 Infra do usuário")
	refused(t, err, codePermission, "usuário com leitura renomeia")
	idU, err := f5RawCreateFolder(ctx, uc, map[string]any{"name": "PG5 cru do usuário", "folder_parent_id": infra})
	st, names = f5Status(err)
	t.Logf("servidor, criar dentro de pasta só de leitura: status %d %v (aceitou=%v)", st, names, idU != "")
	if idU != "" {
		_ = uc.DeleteFolder(ctx, idU)
		t.Error("[validar] o servidor aceitou criar pasta dentro de pasta só de leitura")
	} else {
		refused(t, s.folderErr(err, ""), codePermission, "mapeamento da recusa do servidor ao criar")
	}
	err = f5RawSend(ctx, uc, "PUT", "/folders/"+infra+".json", map[string]any{"name": "PG5 Infra cru"})
	st, names = f5Status(err)
	t.Logf("servidor, renomear pasta só de leitura: status %d %v (erro=%v)", st, names, err != nil)
	if err == nil {
		must(t, f5RawSend(ctx, ac, "PUT", "/folders/"+infra+".json", map[string]any{"name": "Infra"}), "voltar o nome de Infra")
		t.Error("[validar] o servidor aceitou renomear pasta só de leitura")
	} else {
		refused(t, s.folderErr(err, ""), codePermission, "mapeamento da recusa do servidor ao renomear")
	}

	// Registro de chamadas.
	calls := n4Drain(t)
	jc := f5JSON(t, calls)
	if uuidRe.MatchString(jc) || strings.Contains(jc, "contain") || strings.Contains(jc, "PG5") {
		t.Fatal("UUID, query ou nome de pasta no registro de chamadas")
	}
	for _, want := range [][2]string{{"POST", "/folders.json"}, {"PUT", "/folders/{id}.json"}, {"GET", "/folders/{id}.json"}} {
		if !f5HasCall(calls, want[0], want[1]) {
			t.Fatalf("faltou %s %s no registro", want[0], want[1])
		}
	}
	t.Log("OK registro de chamadas com /folders/{id}.json mascarado, sem nome de pasta")
	f5Pending(t, s, "pastas")

	// Configuração do servidor só com pastas v5: o núcleo recusa antes.
	settings := map[string]any{
		"default_resource_types": "v5", "default_folder_type": "v5", "default_tag_type": "v4", "default_comment_type": "v4",
		"allow_creation_of_v5_resources": true, "allow_creation_of_v5_folders": true, "allow_creation_of_v5_tags": false, "allow_creation_of_v5_comments": false,
		"allow_creation_of_v4_resources": true, "allow_creation_of_v4_folders": false, "allow_creation_of_v4_tags": true, "allow_creation_of_v4_comments": true,
		"allow_v4_v5_upgrade": false, "allow_v5_v4_downgrade": false}
	if err := f5RawSend(ctx, ac, "POST", "/metadata/types/settings.json", settings); err != nil {
		st, names = f5Status(err)
		t.Logf("VALIDAR servidor recusou configurar só pastas v5: status %d %v", st, names)
		return
	}
	defer func() {
		settings["default_folder_type"], settings["allow_creation_of_v5_folders"], settings["allow_creation_of_v4_folders"] = "v4", false, true
		if err := f5RawSend(ctx, ac, "POST", "/metadata/types/settings.json", settings); err != nil {
			t.Errorf("não voltou a configuração de pastas: %v", err)
		}
	}()
	s3, err := connect(t, base, seed.adminKey)
	must(t, err, "login com a configuração só v5")
	defer s3.Close()
	s3.SetReadOnly(false)
	if st := s3.client.MetadataTypeSettings(); st.AllowCreationOfV4Folders || !st.AllowCreationOfV5Folders {
		t.Fatalf("configuração lida no login: v4=%v v5=%v", st.AllowCreationOfV4Folders, st.AllowCreationOfV5Folders)
	}
	_, _ = DrainCalls()
	_, err = s3.CreateFolder("PG5 com só v5", "")
	refused(t, err, codeInput, "criar pasta com o servidor só v5")
	if f5HasCall(n4Drain(t), "POST", "/folders.json") {
		t.Fatal("recusa por configuração fez POST")
	}
	ac3 := seedClient(t, base, seed.adminKey)
	defer func() { _ = ac3.Logout(ctx) }()
	idV4, err := f5RawCreateFolder(ctx, ac3, map[string]any{"name": "PG5 cru v4 com só v5", "folder_parent_id": nil})
	st, names = f5Status(err)
	t.Logf("servidor só v5, POST de pasta v4 (só name): status %d %v (aceitou=%v)", st, names, idV4 != "")
	if idV4 != "" {
		created = append(created, idV4)
	}
	_, err = s3.RenameFolder(vs.ID, "PG5 Subpasta 3")
	t.Logf("servidor só v5, renomear pasta v4 pelo núcleo: erro=%v", err)

	// Pasta v5 (metadados cifrados), se o servidor aceitar: renomear é recusado.
	keyID, keyType, pub, err := ac3.GetMetadataKey(ctx, false)
	if err != nil {
		ac3.SetTrustedMetadatakeyFingerprint(strings.ToLower(s.trustedMetaFP), time.Time{})
		keyID, keyType, pub, err = ac3.GetMetadataKey(ctx, false)
	}
	if err != nil {
		t.Logf("VALIDAR sem chave de metadados no cliente de preparação: %v", err)
		return
	}
	meta, _ := json.Marshal(map[string]any{"object_type": "PASSBOLT_FOLDER_METADATA", "name": "PG5 cifrada"})
	enc, err := ac3.EncryptMetadataWithKeyType(pub, keyType, string(meta))
	must(t, err, "cifrar metadado da pasta")
	idV5, err := f5RawCreateFolder(ctx, ac3, map[string]any{"metadata": enc, "metadata_key_id": keyID, "metadata_key_type": keyType, "folder_parent_id": nil})
	st, names = f5Status(err)
	t.Logf("servidor só v5, POST de pasta v5 (só metadata): status %d %v (aceitou=%v)", st, names, idV5 != "")
	if idV5 == "" {
		return
	}
	created = append(created, idV5)
	_, _ = DrainCalls()
	_, err = s3.RenameFolder(idV5, "PG5 x")
	refused(t, err, codeInput, "renomear pasta v5")
	if f5HasCall(n4Drain(t), "PUT", "/folders/{id}.json") {
		t.Fatal("renomear pasta v5 fez PUT")
	}
	t.Log("OK pasta v5 recusada ao renomear, sem PUT")
}

// firstOf adapta (string, error) para uso em linha.
func firstOf(j string, err error) func(*testing.T) string {
	return func(t *testing.T) string {
		t.Helper()
		if err != nil {
			t.Fatalf("chamada falhou: %v", err)
		}
		return j
	}
}
