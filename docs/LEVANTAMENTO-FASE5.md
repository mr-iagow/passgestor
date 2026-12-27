# Levantamento da Fase 5 (escrita de senhas), dev-core, 27/12/2026

Fonte: go-passbolt v0.8.5 e código PHP do Passbolt CE 5.10.0 do container local (só leitura). Base para a seção 10 do CONTRATO.

## Biblioteca: o que usar
- **Criar:** `helper.CreateResourceGeneric(ctx, c, slug, folderID, metaMap, secretMap)`: valida no modo estrito, cifra os metadados com `GetMetadataKey` (pessoal só se o servidor permitir; senão a compartilhada), cifra o segredo para o próprio usuário e faz `POST /resources.json`.
- **Editar:** `helper.UpdateResourceGeneric`, não `UpdateResource`, que ignora string vazia. Decifra e recifra o segredo para todos com acesso (`filter[has-access]`, grupos incluídos). Mantém o `resource_type_id`, então acrescentar ou retirar TOTP exige PUT próprio com o tipo novo **[validar no Docker]**. Não detecta conflito: o servidor força `modified = now`, sem `If-Match`.
- **Excluir:** `api.DeleteResource`. O servidor exige "pode editar".
- **Mover:** `PUT /move/resource/{id}.json` com `{"folder_parent_id": uuid|null}`.
  - O `MoveResource` da biblioteca manda `{}` para a raiz (`omitempty`), e o servidor responde 400. O núcleo faz PUT próprio.
  - Regras: "pode editar" no item e na pasta de destino (e na de origem, se compartilhada).
  - Mover não muda permissões.
- **Favoritar:** `POST /favorites/resource/{id}.json`. **Desfavoritar:** `DELETE /favorites/{favoriteId}.json`, que precisa do id do favorito.
- **Compartilhar:** `helper.ShareResource`, nesta ordem:
  1. lê as permissões;
  2. decifra o segredo;
  3. troca `user_key` por `shared_key` se precisar, num PUT separado;
  4. `POST /share/simulate`, que devolve os membros de grupo expandidos;
  5. recifra o segredo para cada usuário que ganha acesso;
  6. `PUT /share/resource/{id}.json`, atômico no servidor.

  O servidor exige dono e recusa a mudança que deixa o item sem dono (400 `at_least_one_owner`).
- **TOTP no segredo:** `{"algorithm":"SHA1|SHA256|SHA512","secret_key":"BASE32","digits":6..8,"period":30}`. Validar com `core/totp.go` e normalizar antes de gravar. Depois de editar ou excluir, tirar o id do `vault`.

## Falhas da biblioteca que o núcleo trata
- Pânicos:
  - lista de chaves de metadados vazia (`keys[len-1]`);
  - `UserID` nulo;
  - usuário sem `gpgkey` em `added` do simulate.

  Tratamento: `recover` e código próprio.
- `GetMetadataKey`:
  - usa sempre a última chave;
  - não filtra chave expirada nem excluída;
  - `SetTrustedMetadatakeyFingerprint` ignora o `signTime`;
  - a impressão digital é comparada em minúsculas, e o servidor a manda em maiúsculas;
  - a chave privada devolvida nunca é zerada.
- Erros do `jsonschema` podem citar valores, então o núcleo usa texto fixo.
- Toda escrita roda com `defer dropPendingKeys()`.

## Risco: confiança na chave de metadados (B3 da revisão da Fase 4)
- **Comportamento da biblioteca:** sem callback e sem impressão fixada, ela aceita só a cópia da chave assinada pela própria chave do usuário.
- **Quando falha:** em servidores com `zero_knowledge_key_share=false`, a cópia de um admin que a recebeu do servidor vem assinada pelo servidor. Aí a biblioteca recusa, a menos que a extensão tenha reassinado a cópia (`data_signed_by_current_user`). **[validar no Docker com um segundo admin]**
- **Proposta:** no primeiro uso de escrita, mostrar a impressão digital e pedir confirmação. Guardar no cofre, chamar `SetTrustedMetadatakeyFingerprint` antes de cada escrita e recusar com `METADATA_KEY_UNTRUSTED` se ela mudar.

## Proposta de API (o orquestrador decide no CONTRATO 10)
| Chamada | Retorno |
|---|---|
| `createResource(json)` | JSON `Resource` |
| `updateResource(id, expectedModified, json)` | JSON `Resource` |
| `deleteResource(id)` | — |
| `moveResource(id, folderParentId)` | — |
| `setFavorite(id, on)` | — |
| `simulateShare(id, changesJson)` | JSON com `added` e `removed` |
| `shareResource(id, changesJson)` | JSON `[Permission]` |
| `metadataKeyInfo()` | JSON `{fingerprint, signedByMe}` |
| `trustMetadataKey(fingerprint)` | — |

- **Ordem das verificações:** `NO_SESSION` → `READ_ONLY` → validação local → `GET` (404 vira `RESOURCE_GONE`) → nível de permissão → `CONFLICT` → chave de metadados → escrita.
- **Códigos novos:** `CONFLICT`, `PERMISSION_DENIED`, `NO_OWNER`, `METADATA_KEY_UNTRUSTED`, `METADATA_KEY_UNAVAILABLE`.
- **Mudança no `Resource`:** ganha `permission` (`owner`, `update` ou `read`).

## Testável no Docker (`http://127.0.0.1:9480`, só ele)
- criar os 4 tipos (`v5-default`, `v5-default-with-totp`, `v5-totp-standalone`, `v5-note`);
- `user_key` virando `shared_key` ao compartilhar;
- segundo admin com a cópia da chave vinda do servidor;
- membro de grupo lendo a senha nova depois de editar;
- `CONFLICT`;
- mover para a raiz e para uma pasta sem permissão;
- favoritar e desfavoritar;
- remover o último dono (400);
- 403 com nível de leitura;
- trocar de tipo num PUT;
- `GetPendingSessionKeysCount()==0`;
- `maskPath` nas rotas novas.
