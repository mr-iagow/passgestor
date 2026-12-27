package core

// Complemento da Fase 5 (contrato 10.9): criar e renomear pastas. Mesmas
// regras das escritas de phase5.go: begin(true) (somente leitura → READ_ONLY),
// marcador de envio (withWriteTrack/recoverWrite), dropPendingKeys e textos de
// erro fixos. O nome digitado nunca entra num texto de erro nem no registro de
// chamadas (que só guarda método, caminho mascarado e status).
//
// Só pastas v4 (nome em claro): o Passbolt 5.10 recusa criar pasta v5 pela API
// (contrato 8.6), e renomear pasta com metadados cifrados fica para depois.

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/passbolt/go-passbolt/api"
)

// folderNameMax: limite do Passbolt para o nome da pasta (caracteres).
const folderNameMax = 256

// checkFolderName apara os espaços e valida o nome (texto fixo, nunca o nome).
func checkFolderName(name string) (string, error) {
	name = strings.TrimSpace(name)
	switch {
	case name == "":
		return "", fail(codeInput, "informe o nome da pasta")
	case !utf8.ValidString(name):
		return "", fail(codeInput, "nome da pasta: texto inválido")
	case utf8.RuneCountInString(name) > folderNameMax:
		return "", fail(codeInput, "nome da pasta: muito longo (máx. 256 caracteres)")
	}
	for _, r := range name {
		if unicode.IsControl(r) {
			return "", fail(codeInput, "nome da pasta: caractere de controle não permitido")
		}
	}
	return name, nil
}

var errFolderGone = fail(codeGone, "esta pasta não está mais disponível para você")

// folder busca a pasta com o nível da conta. 400/403/404 → RESOURCE_GONE.
func (s *Session) folder(ctx context.Context, id string) (*pbFolder, error) {
	var f pbFolder
	status, err := s.get(ctx, "/folders/"+id+".json", folderQuery{ContainPermission: true}, &f)
	if err != nil {
		if status == http.StatusNotFound || status == http.StatusForbidden || status == http.StatusBadRequest {
			return nil, errFolderGone
		}
		return nil, s.mapErr(status, err, false)
	}
	if !strings.EqualFold(f.ID, id) {
		return nil, errFolderGone
	}
	return &f, nil
}

func folderPerm(f *pbFolder) int {
	if f == nil || f.Permission == nil {
		return 0
	}
	return f.Permission.Type
}

// viewFolder: JSON Folder de uma pasta v4. Pasta com metadados cifrados vem
// sem nome e ilegível (só acontece na releitura, se o servidor mudar algo).
func viewFolder(f *pbFolder) folderView {
	v := folderView{ID: f.ID, Name: f.Name, FolderParentID: f.FolderParentID}
	if f.Permission != nil {
		v.Permission = level(f.Permission.Type)
	}
	if f.Metadata != "" {
		v.Name, v.Unreadable = "", true
	}
	return v
}

// folderErr traduz a falha de uma escrita de pasta (contrato 10.9): 401 →
// NO_SESSION; 403 → PERMISSION_DENIED; 404 → RESOURCE_GONE; 400/409/422 com
// has_folder_access/has_access → PERMISSION_DENIED; outro 400 → INVALID_INPUT
// só com nomes de campos e regras (sem o nome digitado, mesmo que o servidor o
// use como chave). Sem resposta volta como veio (UNREACHABLE no app).
func (s *Session) folderErr(err error, typed string) error {
	var apiErr *api.APIError
	if err == nil || !errors.As(err, &apiErr) {
		return err
	}
	switch apiErr.StatusCode {
	case http.StatusUnauthorized:
		return s.mapErr(apiErr.StatusCode, err, false)
	case http.StatusForbidden:
		return fail(codePermission, "você não tem permissão para esta ação nesta pasta")
	case http.StatusNotFound:
		return errFolderGone
	case http.StatusBadRequest, http.StatusUnprocessableEntity, http.StatusConflict:
		var names []string
		for _, n := range errorNames(apiErr.Body) {
			switch n {
			case "has_folder_access", "has_access":
				return fail(codePermission, "você não tem permissão nesta pasta")
			}
			if !strings.EqualFold(n, typed) {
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

// CreateFolder cria uma pasta e devolve JSON Folder (contrato 10.9).
// folderParentID "" = raiz (o núcleo manda null); senão a conta precisa de
// "pode editar" ou "dono" na pasta-mãe. Pasta v4 (nome em claro). A pasta nova
// fica só da conta: o servidor não copia as permissões da mãe.
func (s *Session) CreateFolder(name, folderParentID string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	name, err = checkFolderName(name)
	if err != nil {
		return "", err
	}
	parent := strings.TrimSpace(folderParentID)
	if parent != "" && !validID(parent) {
		return "", fail(codeInput, "id de pasta inválido")
	}
	// Configuração lida no login pela biblioteca (/metadata/types/settings.json;
	// sem o plugin de metadados, os padrões v4, que permitem).
	if !s.client.MetadataTypeSettings().AllowCreationOfV4Folders {
		return "", fail(codeInput, "o servidor só aceita pastas cifradas (v5), que o aplicativo ainda não cria")
	}
	var dest any // nil → null (raiz)
	if parent != "" {
		lvl, err := s.folderLevel(ctx, parent)
		if err != nil {
			return "", err
		}
		if lvl == 0 {
			return "", errFolderGone
		}
		if lvl < permUpdate {
			return "", fail(codePermission, "você não pode criar pastas nesta pasta")
		}
		dest = parent
	}
	var created pbFolder
	if err := s.send(ctx, http.MethodPost, "/folders.json", map[string]any{"name": name, "folder_parent_id": dest}, &created); err != nil {
		return "", s.folderErr(err, name)
	}
	if !validID(created.ID) {
		return "", errMaybeDone // enviado e aceito, mas sem id legível
	}
	v := folderView{ID: created.ID, Name: name, FolderParentID: parent, Permission: level(permOwner)}
	if created.Name != "" {
		v.Name = created.Name
	}
	if created.Permission != nil {
		v.Permission = level(created.Permission.Type)
	}
	return toJSON(v)
}

// RenameFolder renomeia uma pasta v4 e devolve JSON Folder relido (contrato
// 10.9). Exige "pode editar" ou "dono". Mesmo nome = sucesso sem escrita.
func (s *Session) RenameFolder(id, name string) (out string, err error) {
	ctx, cancel, err := s.begin(true)
	if err != nil {
		return "", err
	}
	defer cancel()
	ctx, wt := withWriteTrack(ctx)
	defer recoverWrite(&err, wt)
	defer s.dropPendingKeys()

	if !validID(id) {
		return "", fail(codeInput, "id de pasta inválido")
	}
	name, err = checkFolderName(name)
	if err != nil {
		return "", err
	}
	f, err := s.folder(ctx, id)
	if err != nil {
		return "", err
	}
	if folderPerm(f) < permUpdate {
		return "", fail(codePermission, "você não pode renomear esta pasta")
	}
	if f.Metadata != "" {
		return "", fail(codeInput, "renomear pasta cifrada (v5) ainda não é possível pelo aplicativo")
	}
	if f.Name == name {
		return toJSON(viewFolder(f)) // nada a gravar
	}
	if err := s.send(ctx, http.MethodPut, "/folders/"+id+".json", map[string]any{"name": name}, nil); err != nil {
		return "", s.folderErr(err, name)
	}
	g, err := s.folder(ctx, id)
	if err != nil {
		// A escrita aconteceu: não dizer "falhou" porque a releitura falhou.
		g = f
		g.Name = name
	}
	return toJSON(viewFolder(g))
}
