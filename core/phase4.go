package core

// Fase 4: senhas e TOTP, só leitura (contrato, seção 8). Nenhuma função daqui
// chama rota de escrita; todas funcionam com setReadOnly(true).
//
// Metadados cifrados do Passbolt 5: decifrados com a própria go-passbolt
// (helper.GetResourceFieldMaps → api.DecryptMetadataWithResourceID). A chave de
// metadados compartilhada (shared_key) vem de GET /metadata/keys.json com
// contain[metadata_private_keys], decifrada com a chave do usuário e guardada
// no cache do cliente (já pré-carregada pelo Login da biblioteca quando o
// servidor permite recursos v5); a pessoal (user_key) é a própria chave do
// usuário. Ver contrato 8.5.

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
	"github.com/passbolt/go-passbolt/api"
	"github.com/passbolt/go-passbolt/helper"
)

const (
	codeGone        = "RESOURCE_GONE"
	codeDecrypt     = "DECRYPT_FAILED"
	codeTotpInvalid = "TOTP_INVALID"
)

// Níveis de permissão do Passbolt.
const (
	permRead   = 1
	permUpdate = 7
	permOwner  = 15
)

// totpBatch: quantos ids por GET /resources.json?filter[has-id][]=… (limite
// de tamanho de URL; cada id ocupa ~60 caracteres codificado).
const totpBatch = 40

var uuidOnlyRe = regexp.MustCompile(`(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)

func validID(id string) bool { return uuidOnlyRe.MatchString(id) }

// ---------------------------------------------------------------- JSON do contrato (8.1)

type resourceView struct {
	ID             string   `json:"id"`
	Name           string   `json:"name"`
	Username       string   `json:"username"`
	URIs           []string `json:"uris"`
	Description    string   `json:"description"`
	FolderParentID string   `json:"folderParentId"`
	Type           string   `json:"type"`
	HasPassword    bool     `json:"hasPassword"`
	HasTotp        bool     `json:"hasTotp"`
	Favorite       bool     `json:"favorite"`
	Owned          bool     `json:"owned"`
	GroupIDs       []string `json:"groupIds"`
	Modified       string   `json:"modified"`
	Expired        string   `json:"expired"`
	Unreadable     bool     `json:"unreadable"`
	// Fase 5 (contrato 10.1): nível da conta no item (owner|update|read; vazio
	// se o servidor não mandar) e id do favorito (vazio se não é favorito).
	Permission string `json:"permission"`
	FavoriteID string `json:"favoriteId"`
}

type folderView struct {
	ID             string `json:"id"`
	Name           string `json:"name"`
	FolderParentID string `json:"folderParentId"`
	Unreadable     bool   `json:"unreadable"`
	Permission     string `json:"permission"` // Fase 5: nível da conta na pasta
}

type permissionView struct {
	Kind  string `json:"kind"` // user | group
	ID    string `json:"id"`
	Name  string `json:"name"`
	Email string `json:"email,omitempty"`
	Level string `json:"level"` // owner | update | read
}

// secretView carrega segredo: String/GoString mascarados.
type secretView struct {
	Password     string            `json:"password"`
	Description  string            `json:"description"`
	CustomFields []customFieldView `json:"customFields"`
}

func (secretView) String() string   { return "secret{***}" }
func (secretView) GoString() string { return "secret{***}" }

type customFieldView struct {
	Name  string `json:"name"`
	Value string `json:"value"`
}

func (customFieldView) String() string   { return "field{***}" }
func (customFieldView) GoString() string { return "field{***}" }

// totpView carrega o código atual (não o segredo): mascarado também.
type totpView struct {
	ID        string `json:"id"`
	Code      string `json:"code"`
	Digits    int    `json:"digits"`
	Period    int    `json:"period"`
	Remaining int    `json:"remaining"`
	// Só em totpCodes: código do erro daquele item (TOTP_INVALID,
	// DECRYPT_FAILED, RESOURCE_GONE); os outros campos vêm zerados.
	Error string `json:"error,omitempty"`
}

func (totpView) String() string   { return "totpCode{***}" }
func (totpView) GoString() string { return "totpCode{***}" }

type serverInfoView struct {
	Version string `json:"version"`
	Edition string `json:"edition"`
}

// ---------------------------------------------------------------- memória da sessão (8.2)

// vault guarda só na memória da Session os parâmetros TOTP já decifrados e os
// ids com TOTP da última carga. Apagado em Close, Logout e 401.
type vault struct {
	mu      sync.Mutex
	totp    map[string]*totpEntry
	totpIDs []string
	listed  bool
	clock   func() time.Time // injetável nos testes
}

type totpEntry struct {
	p        *totpParams // nil quando errCode != ""
	errCode  string      // erro guardado do item (totpCodes não refaz a cada período)
	modified string      // "modified" do item quando foi decifrado
}

func (v *vault) wipe() {
	v.mu.Lock()
	defer v.mu.Unlock()
	for id, e := range v.totp {
		e.p.wipe()
		delete(v.totp, id)
	}
	v.totp, v.totpIDs, v.listed = nil, nil, false
}

func (v *vault) now() time.Time {
	if v.clock != nil {
		return v.clock()
	}
	return time.Now()
}

// setListed registra a carga nova: ids com TOTP e descarte dos parâmetros de
// itens que sumiram ou mudaram (modified diferente).
func (v *vault) setListed(views []resourceView) {
	v.mu.Lock()
	defer v.mu.Unlock()
	seen := make(map[string]string, len(views))
	v.totpIDs = v.totpIDs[:0]
	for _, r := range views {
		if r.HasTotp {
			seen[r.ID] = r.Modified
			v.totpIDs = append(v.totpIDs, r.ID)
		}
	}
	for id, e := range v.totp {
		if m, ok := seen[id]; !ok || m != e.modified {
			e.p.wipe()
			delete(v.totp, id)
		}
	}
	v.listed = true
}

func (v *vault) get(id string) *totpEntry {
	v.mu.Lock()
	defer v.mu.Unlock()
	return v.totp[id]
}

func (v *vault) put(id string, e *totpEntry) {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.totp == nil {
		v.totp = map[string]*totpEntry{}
	}
	if old := v.totp[id]; old != nil && old != e {
		old.p.wipe()
	}
	v.totp[id] = e
}

func (v *vault) ids() ([]string, bool) {
	v.mu.Lock()
	defer v.mu.Unlock()
	return append([]string(nil), v.totpIDs...), v.listed
}

// ---------------------------------------------------------------- HTTP e erros

// pbResource é o item de GET /resources.json com o que a api.Resource da
// v0.8.5 não tem: permissions (contain[permissions]), para os grupos.
type pbResource struct {
	api.Resource
	Permissions []api.Permission `json:"permissions,omitempty"`
}

type resourcesQuery struct {
	ContainFavorite    bool     `url:"contain[favorite],omitempty"`
	ContainPermission  bool     `url:"contain[permission],omitempty"`
	ContainPermissions bool     `url:"contain[permissions],omitempty"`
	ContainSecret      bool     `url:"contain[secret],omitempty"`
	FilterHasID        []string `url:"filter[has-id][],omitempty"`
}

type permissionsQuery struct {
	ContainUser    bool `url:"contain[user],omitempty"`
	ContainProfile bool `url:"contain[user.profile],omitempty"`
	ContainGroup   bool `url:"contain[group],omitempty"`
}

var errFormat = errors.New("resposta do servidor em formato inesperado")

// get faz um GET e decodifica o body em out. Devolve o status HTTP da falha
// (0 sem resposta) e o erro original da biblioteca.
func (s *Session) get(ctx context.Context, path string, opts, out any) (int, error) {
	raw, res, err := s.client.DoCustomRequestAndReturnRawResponseV5(ctx, http.MethodGet, path, nil, opts)
	if err != nil {
		return statusOf(raw, res, err), err
	}
	if json.Unmarshal(res.Body, out) != nil {
		return 0, errFormat
	}
	return 0, nil
}

func statusOf(raw *http.Response, res *api.APIResponse, err error) int {
	if res != nil && strings.HasSuffix(res.Header.URL, "/mfa/verify/error.json") {
		return 0 // desafio de MFA, não é falta de acesso
	}
	var apiErr *api.APIError
	if errors.As(err, &apiErr) {
		return apiErr.StatusCode
	}
	if raw != nil && raw.StatusCode >= 400 {
		return raw.StatusCode
	}
	return 0
}

// mapErr: 401 → NO_SESSION (apaga a memória da sessão); 403/404 → RESOURCE_GONE
// quando gone. O resto volta como veio (rede, 5xx: CoreError.kt).
func (s *Session) mapErr(status int, err error, gone bool) error {
	if err == nil {
		return nil
	}
	if status == 0 {
		var apiErr *api.APIError
		if errors.As(err, &apiErr) {
			status = apiErr.StatusCode
		}
	}
	switch {
	case status == http.StatusUnauthorized:
		s.vault.wipe()
		return fail(codeNoSession, "sessão expirada")
	case gone && (status == http.StatusForbidden || status == http.StatusNotFound):
		return fail(codeGone, "este item não está mais disponível para você")
	}
	return err
}

// dropPendingKeys descarta as chaves de sessão de metadados que a biblioteca
// junta ao decifrar (para um SavePendingSessionKeys que este núcleo nunca
// chama: seria escrita no servidor).
func (s *Session) dropPendingKeys() {
	if s.client != nil {
		_ = s.client.GetPendingSessionKeys()
	}
}

func (s *Session) resourceTypes(ctx context.Context) (map[string]*api.ResourceType, error) {
	list, err := s.client.GetResourceTypesCached(ctx)
	if err != nil {
		return nil, s.mapErr(0, err, false)
	}
	out := make(map[string]*api.ResourceType, len(list))
	for i := range list {
		out[strings.ToLower(list[i].ID)] = &list[i]
	}
	return out, nil
}

func fmtTime(t *api.Time) string {
	if t == nil || t.IsZero() {
		return ""
	}
	return t.Format("2006-01-02T15:04:05-07:00")
}

func bundled(rt *api.ResourceType) bool {
	if rt == nil {
		return false
	}
	_, ok := api.ResourceSchemas[rt.Slug]
	return ok
}

// ---------------------------------------------------------------- metadados

// rawMetadata decifra metadados v5 sem validar o esquema (tipo desconhecido ou
// fora do esquema embutido). Mesmo caminho do helper (decryptResourceMetadata,
// não exportado): chave pessoal = chave do usuário; compartilhada = chave de
// metadados do cache do cliente.
func (s *Session) rawMetadata(ctx context.Context, id, keyID string, keyType api.MetadataKeyType, armored string, isResource bool) (string, error) {
	var key *crypto.Key
	var err error
	if keyType == api.MetadataKeyTypeUserKey {
		key, err = s.client.GetUserPrivateKeyCopy()
		if err == nil {
			keyID = "user-key:" + key.GetFingerprint()
		}
	} else {
		key, err = s.client.GetDecryptedMetadataKeyCached(ctx, keyID)
	}
	if err != nil {
		return "", err
	}
	defer key.ClearPrivateParams()
	if isResource {
		return s.client.DecryptMetadataWithResourceID(id, keyID, key, armored)
	}
	return s.client.DecryptMetadataWithKeyID(keyID, key, armored)
}

// resourceMetadata devolve os campos de metadados do item, ou ok=false se não
// decifra (ou foi adulterado: object_type ou resource_type_id trocados).
func (s *Session) resourceMetadata(ctx context.Context, r *api.Resource, rt *api.ResourceType) (map[string]any, bool) {
	if r.Metadata == "" { // Passbolt 4: metadados em claro
		return map[string]any{"name": r.Name, "username": r.Username, "uri": r.URI, "description": r.Description}, true
	}
	if bundled(rt) {
		_, meta, _, err := helper.GetResourceFieldMaps(s.client, *r, api.Secret{}, *rt, false)
		if err == nil {
			return meta, metaConsistent(meta, r.ResourceTypeID)
		}
		if !errors.Is(err, helper.ErrSchemaValidation) {
			return nil, false
		}
		// Decifrou mas não bate com o esquema embutido: lê sem validar.
	}
	raw, err := s.rawMetadata(ctx, r.ID, r.MetadataKeyID, r.MetadataKeyType, r.Metadata, true)
	if err != nil {
		return nil, false
	}
	var meta map[string]any
	if json.Unmarshal([]byte(raw), &meta) != nil || meta == nil {
		return nil, false
	}
	return meta, metaConsistent(meta, r.ResourceTypeID)
}

func metaConsistent(meta map[string]any, typeID string) bool {
	if ot, ok := meta["object_type"].(string); ok && ot != api.PassboltObjectTypeResourceMetadata {
		return false
	}
	if tid, ok := meta["resource_type_id"].(string); ok && tid != "" && !strings.EqualFold(tid, typeID) {
		return false
	}
	return true
}

func metaURIs(meta map[string]any) []string {
	out := []string{}
	if list, ok := meta["uris"].([]any); ok {
		for _, u := range list {
			if s, ok := u.(string); ok && s != "" {
				out = append(out, s)
			}
		}
		return out
	}
	if s := helper.GetStringField(meta, "uri"); s != "" {
		out = append(out, s)
	}
	return out
}

func (s *Session) viewResource(ctx context.Context, r *pbResource, types map[string]*api.ResourceType) resourceView {
	v := resourceView{
		ID: r.ID, URIs: []string{}, GroupIDs: []string{}, FolderParentID: r.FolderParentID,
		Favorite: r.Favorite != nil,
		Owned:    r.Permission != nil && r.Permission.Type == permOwner,
		Modified: fmtTime(r.Modified), Expired: fmtTime(r.Expired),
	}
	if r.Permission != nil {
		v.Permission = level(r.Permission.Type)
	}
	if r.Favorite != nil {
		v.FavoriteID = r.Favorite.ID
	}
	rt := types[strings.ToLower(r.ResourceTypeID)]
	if rt != nil {
		v.Type = rt.Slug
		if bundled(rt) {
			v.HasPassword = rt.IsSecretString() || rt.HasSecretField("password")
			v.HasTotp = rt.HasSecretField("totp")
		}
	}
	groups := map[string]bool{}
	for _, p := range r.Permissions {
		if strings.EqualFold(p.ARO, "Group") && p.AROForeignKey != "" && !groups[p.AROForeignKey] {
			groups[p.AROForeignKey] = true
			v.GroupIDs = append(v.GroupIDs, p.AROForeignKey)
		}
	}
	sort.Strings(v.GroupIDs)

	meta, ok := s.resourceMetadata(ctx, &r.Resource, rt)
	if !ok {
		v.Unreadable = true
		return v
	}
	v.Name = helper.GetStringField(meta, "name")
	v.Username = helper.GetStringField(meta, "username")
	v.Description = helper.GetStringField(meta, "description")
	v.URIs = metaURIs(meta)
	return v
}

// ---------------------------------------------------------------- listResources / listFolders

// loadResources: GET /resources.json numa chamada, com favorito, a permissão
// da conta e as permissões do item (grupos). Se o servidor recusar
// contain[permissions] (400), repete sem ele e groupIds vem vazio.
func (s *Session) loadResources(ctx context.Context) ([]resourceView, error) {
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return nil, err
	}
	q := resourcesQuery{ContainFavorite: true, ContainPermission: true, ContainPermissions: true}
	var list []pbResource
	status, err := s.get(ctx, "/resources.json", q, &list)
	if err != nil && status == http.StatusBadRequest {
		q.ContainPermissions = false
		status, err = s.get(ctx, "/resources.json", q, &list)
	}
	if err != nil {
		return nil, s.mapErr(status, err, false)
	}
	defer s.dropPendingKeys()
	out := make([]resourceView, 0, len(list))
	for i := range list {
		if list[i].Deleted || list[i].ID == "" {
			continue
		}
		out = append(out, s.viewResource(ctx, &list[i], types))
	}
	return out, nil
}

// ListResources devolve JSON [Resource] (contrato 8.1). Nunca traz senha,
// segredo TOTP, notas cifradas nem chaves.
func (s *Session) ListResources() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	views, err := s.loadResources(ctx)
	if err != nil {
		return "", err
	}
	s.vault.setListed(views)
	return toJSON(views)
}

type pbFolder struct {
	ID              string              `json:"id"`
	Name            string              `json:"name"`
	FolderParentID  string              `json:"folder_parent_id"`
	Metadata        string              `json:"metadata"`
	MetadataKeyID   string              `json:"metadata_key_id"`
	MetadataKeyType api.MetadataKeyType `json:"metadata_key_type"`
	Permission      *struct {
		Type int `json:"type"`
	} `json:"permission"` // contain[permission] (Fase 5)
}

type foldersQuery struct {
	ContainPermission bool `url:"contain[permission],omitempty"`
}

// ListFolders devolve JSON [Folder]. Pasta com metadados cifrados (se o
// servidor cifrar pastas) é decifrada como os itens; se não decifrar, vem
// com name vazio e unreadable true.
func (s *Session) ListFolders() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	var list []pbFolder
	if status, err := s.get(ctx, "/folders.json", foldersQuery{ContainPermission: true}, &list); err != nil {
		return "", s.mapErr(status, err, false)
	}
	defer s.dropPendingKeys()
	out := make([]folderView, 0, len(list))
	for _, f := range list {
		v := folderView{ID: f.ID, Name: f.Name, FolderParentID: f.FolderParentID}
		if f.Permission != nil {
			v.Permission = level(f.Permission.Type)
		}
		if f.Metadata != "" {
			v.Name = ""
			raw, err := s.rawMetadata(ctx, f.ID, f.MetadataKeyID, f.MetadataKeyType, f.Metadata, false)
			var meta map[string]any
			if err != nil || json.Unmarshal([]byte(raw), &meta) != nil || meta == nil {
				v.Unreadable = true
			} else if ot, ok := meta["object_type"].(string); ok && ot != "PASSBOLT_FOLDER_METADATA" {
				v.Unreadable = true
			} else {
				v.Name = helper.GetStringField(meta, "name")
			}
		}
		out = append(out, v)
	}
	return toJSON(out)
}

// ---------------------------------------------------------------- permissões

type pbPermission struct {
	ARO           string `json:"aro"`
	AROForeignKey string `json:"aro_foreign_key"`
	Type          int    `json:"type"`
	User          *struct {
		Username string `json:"username"`
		Profile  *struct {
			FirstName string `json:"first_name"`
			LastName  string `json:"last_name"`
		} `json:"profile"`
	} `json:"user"`
	Group *struct {
		Name string `json:"name"`
	} `json:"group"`
}

func level(t int) string {
	switch t {
	case permOwner:
		return "owner"
	case permUpdate:
		return "update"
	case permRead:
		return "read"
	}
	return "unknown"
}

// ResourcePermissions devolve JSON [Permission] de quem tem acesso ao item.
// 403/404 → RESOURCE_GONE. Nomes vêm do contain[user.profile]/contain[group];
// se faltarem, completa pelas listas de usuários e grupos.
func (s *Session) ResourcePermissions(id string) (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	out, err := s.permissionsView(ctx, id)
	if err != nil {
		return "", err
	}
	return toJSON(out)
}

// permissionsView: corpo de ResourcePermissions, também usado por
// shareResource (Fase 5) para devolver o resultado.
func (s *Session) permissionsView(ctx context.Context, id string) ([]permissionView, error) {
	var list []pbPermission
	q := permissionsQuery{ContainUser: true, ContainProfile: true, ContainGroup: true}
	if status, err := s.get(ctx, "/permissions/resource/"+id+".json", q, &list); err != nil {
		return nil, s.mapErr(status, err, true)
	}
	var err error
	out := make([]permissionView, 0, len(list))
	var users map[string]userView
	var groups map[string]string
	for _, p := range list {
		v := permissionView{ID: p.AROForeignKey, Level: level(p.Type)}
		if strings.EqualFold(p.ARO, "Group") {
			v.Kind = "group"
			if p.Group != nil {
				v.Name = p.Group.Name
			} else {
				if groups == nil {
					if groups, err = s.groupNames(ctx); err != nil {
						return nil, err
					}
				}
				v.Name = groups[v.ID]
			}
		} else {
			v.Kind = "user"
			if p.User != nil && p.User.Profile != nil {
				v.Email = p.User.Username
				v.Name = strings.TrimSpace(p.User.Profile.FirstName + " " + p.User.Profile.LastName)
			} else {
				if users == nil {
					if users, err = s.userIndex(ctx); err != nil {
						return nil, err
					}
				}
				u := users[v.ID]
				v.Email = u.Email
				v.Name = strings.TrimSpace(u.FirstName + " " + u.LastName)
			}
		}
		out = append(out, v)
	}
	return out, nil
}

func (s *Session) userIndex(ctx context.Context) (map[string]userView, error) {
	list, err := s.users(ctx)
	if err != nil {
		return nil, s.mapErr(0, err, false)
	}
	out := make(map[string]userView, len(list))
	for _, u := range list {
		out[u.ID] = u
	}
	return out, nil
}

func (s *Session) groupNames(ctx context.Context) (map[string]string, error) {
	list, err := s.client.GetGroups(ctx, nil)
	if err != nil {
		return nil, s.mapErr(0, err, false)
	}
	out := make(map[string]string, len(list))
	for _, g := range list {
		out[g.ID] = g.Name
	}
	return out, nil
}

// ---------------------------------------------------------------- segredo

// fetchItem busca o item e o segredo dele (as duas rotas de helper.GetResource).
func (s *Session) fetchItem(ctx context.Context, id string) (*pbResource, *api.Secret, error) {
	var r pbResource
	if status, err := s.get(ctx, "/resources/"+id+".json", nil, &r); err != nil {
		return nil, nil, s.mapErr(status, err, true)
	}
	var sec api.Secret
	if status, err := s.get(ctx, "/secrets/resource/"+id+".json", nil, &sec); err != nil {
		return nil, nil, s.mapErr(status, err, true)
	}
	if !strings.EqualFold(r.ID, id) || (sec.ResourceID != "" && !strings.EqualFold(sec.ResourceID, id)) {
		return nil, nil, errFormat
	}
	return &r, &sec, nil
}

// decryptItem decifra metadados e segredo com o helper. Qualquer falha vira
// DECRYPT_FAILED com texto fixo: o erro da biblioteca (inclusive o da
// validação de esquema) pode citar valores do segredo e nunca é repassado.
func (s *Session) decryptItem(r *pbResource, sec *api.Secret, types map[string]*api.ResourceType) (map[string]any, map[string]any, error) {
	rt := types[strings.ToLower(r.ResourceTypeID)]
	if !bundled(rt) {
		return nil, nil, fail(codeDecrypt, "tipo de item não suportado")
	}
	if sec.Data == "" {
		return nil, nil, fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
	}
	_, meta, secret, err := helper.GetResourceFieldMaps(s.client, r.Resource, *sec, *rt, true)
	if err != nil || secret == nil {
		return nil, nil, fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
	}
	// Mesma regra da lista: metadado com object_type ou resource_type_id trocados é
	// adulteração; o item aparece como ilegível e o segredo dele não é entregue.
	if r.Metadata != "" && !metaConsistent(meta, r.ResourceTypeID) {
		clear(secret)
		return nil, nil, fail(codeDecrypt, "não foi possível decifrar este item com a sua chave")
	}
	return meta, secret, nil
}

// GetSecret busca e decifra o segredo do item a cada chamada, sem cache.
// Devolve senha, notas cifradas e campos extras; nunca o segredo TOTP.
func (s *Session) GetSecret(id string) (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	r, sec, err := s.fetchItem(ctx, id)
	if err != nil {
		return "", err
	}
	defer s.dropPendingKeys()
	meta, secret, err := s.decryptItem(r, sec, types)
	if err != nil {
		return "", err
	}
	v := secretView{
		Password:     helper.GetStringField(secret, "password"),
		Description:  helper.GetStringField(secret, "description"),
		CustomFields: []customFieldView{},
	}
	for _, cf := range helper.ParseCustomFields(meta, secret) {
		v.CustomFields = append(v.CustomFields, customFieldView{Name: cf.Name, Value: cf.Value})
	}
	clear(secret)
	return toJSON(v)
}

// ---------------------------------------------------------------- TOTP

// totpFromSecret lê o objeto "totp" do segredo decifrado e o valida.
func totpFromSecret(secret map[string]any) (*totpParams, error) {
	t, ok := secret["totp"].(map[string]any)
	if !ok {
		return nil, fail(codeTotpInvalid, "item sem configuração TOTP")
	}
	key, ok := t["secret_key"].(string)
	if !ok {
		return nil, fail(codeTotpInvalid, "segredo TOTP ausente")
	}
	algo, _ := t["algorithm"].(string)
	digits, ok := jsonInt(t["digits"])
	if !ok {
		return nil, fail(codeTotpInvalid, "número de dígitos TOTP inválido")
	}
	period := 0
	if raw, present := t["period"]; present && raw != nil {
		if period, ok = jsonInt(raw); !ok || period <= 0 {
			return nil, fail(codeTotpInvalid, "período TOTP inválido")
		}
	}
	return parseTOTP(key, algo, digits, period)
}

func jsonInt(v any) (int, bool) {
	switch n := v.(type) {
	case float64:
		if n != float64(int(n)) {
			return 0, false
		}
		return int(n), true
	case json.Number:
		i, err := n.Int64()
		return int(i), err == nil
	}
	return 0, false
}

func errCode(err error) string {
	msg := err.Error()
	if i := strings.Index(msg, ": "); i > 0 {
		return msg[:i]
	}
	return codeDecrypt
}

func (s *Session) totpEntryFrom(r *pbResource, sec *api.Secret, types map[string]*api.ResourceType) *totpEntry {
	e := &totpEntry{modified: fmtTime(r.Modified)}
	_, secret, err := s.decryptItem(r, sec, types)
	if err != nil {
		e.errCode = errCode(err)
		return e
	}
	p, err := totpFromSecret(secret)
	clear(secret) // a senha (tipos senha + TOTP) é descartada na hora
	if err != nil {
		e.errCode = errCode(err)
		return e
	}
	e.p = p
	return e
}

func (s *Session) codeView(id string, p *totpParams) totpView {
	code, rem := p.code(s.vault.now())
	return totpView{ID: id, Code: code, Digits: p.digits, Period: p.period, Remaining: rem}
}

// TotpCode devolve JSON TotpCode do item. O segredo TOTP nunca sai do núcleo;
// os parâmetros ficam na memória da sessão até Close/Logout/401.
func (s *Session) TotpCode(id string) (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	if !validID(id) {
		return "", fail(codeInput, "id de item inválido")
	}
	if e := s.vault.get(id); e != nil && e.p != nil {
		return toJSON(s.codeView(id, e.p))
	}
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return "", err
	}
	r, sec, err := s.fetchItem(ctx, id)
	if err != nil {
		return "", err
	}
	defer s.dropPendingKeys()
	e := s.totpEntryFrom(r, sec, types)
	if e.errCode != "" {
		return "", fail(e.errCode, totpErrText(e.errCode))
	}
	s.vault.put(id, e)
	return toJSON(s.codeView(id, e.p))
}

func totpErrText(code string) string {
	switch code {
	case codeTotpInvalid:
		return "código TOTP com configuração inválida"
	case codeGone:
		return "este item não está mais disponível para você"
	}
	return "não foi possível decifrar este item com a sua chave"
}

// TotpCodes devolve JSON [TotpCode] de todos os itens com TOTP da última carga
// (faz a carga se listResources ainda não rodou). Os segredos que faltam vêm
// em lotes de GET /resources.json?filter[has-id][]=…&contain[secret]=1; um
// item com erro vem só com id e error, sem derrubar os outros.
func (s *Session) TotpCodes() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	ids, listed := s.vault.ids()
	if !listed {
		views, err := s.loadResources(ctx)
		if err != nil {
			return "", err
		}
		s.vault.setListed(views)
		ids, _ = s.vault.ids()
	}
	var missing []string
	for _, id := range ids {
		if s.vault.get(id) == nil {
			missing = append(missing, id)
		}
	}
	if len(missing) > 0 {
		if err := s.fillTotp(ctx, missing); err != nil {
			return "", err
		}
	}
	out := make([]totpView, 0, len(ids))
	for _, id := range ids {
		e := s.vault.get(id)
		switch {
		case e == nil:
			out = append(out, totpView{ID: id, Error: codeGone})
		case e.p == nil:
			out = append(out, totpView{ID: id, Error: e.errCode})
		default:
			out = append(out, s.codeView(id, e.p))
		}
	}
	return toJSON(out)
}

func (s *Session) fillTotp(ctx context.Context, ids []string) error {
	types, err := s.resourceTypes(ctx)
	if err != nil {
		return err
	}
	defer s.dropPendingKeys()
	for start := 0; start < len(ids); start += totpBatch {
		batch := ids[start:min(start+totpBatch, len(ids))]
		var list []pbResource
		q := resourcesQuery{ContainSecret: true, FilterHasID: batch}
		if status, err := s.get(ctx, "/resources.json", q, &list); err != nil {
			return s.mapErr(status, err, false)
		}
		want := make(map[string]bool, len(batch))
		for _, id := range batch {
			want[strings.ToLower(id)] = true
		}
		for i := range list {
			r := &list[i]
			id := strings.ToLower(r.ID)
			if !want[id] {
				continue // o servidor devolveu o que não foi pedido
			}
			var sec *api.Secret
			for j := range r.Secrets {
				if r.Secrets[j].ResourceID == "" || strings.EqualFold(r.Secrets[j].ResourceID, r.ID) {
					sec = &r.Secrets[j]
					break
				}
			}
			var e *totpEntry
			if sec == nil {
				e = &totpEntry{errCode: codeDecrypt, modified: fmtTime(r.Modified)}
			} else {
				e = s.totpEntryFrom(r, sec, types)
			}
			for _, orig := range batch {
				if strings.EqualFold(orig, r.ID) {
					s.vault.put(orig, e)
				}
			}
			r.Secrets = nil
		}
	}
	return nil
}

// ---------------------------------------------------------------- serverInfo

// ServerInfo devolve JSON ServerInfo de GET /settings.json: só versão e
// edição; nunca a URL nem o resto das configurações.
func (s *Session) ServerInfo() (string, error) {
	ctx, cancel, err := s.begin(false)
	if err != nil {
		return "", err
	}
	defer cancel()
	var body struct {
		App struct {
			Version struct {
				Number string `json:"number"`
			} `json:"version"`
		} `json:"app"`
		Passbolt struct {
			Edition string `json:"edition"`
		} `json:"passbolt"`
	}
	if status, err := s.get(ctx, "/settings.json", nil, &body); err != nil {
		return "", s.mapErr(status, err, false)
	}
	return toJSON(serverInfoView{Version: body.App.Version.Number, Edition: body.Passbolt.Edition})
}
