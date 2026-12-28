# Revisão de segurança · Fase 6 (exclusão, grupos, membros, desligar colaborador, excluir pasta vazia)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho sem commit sobre `359ff27` (branch `fase-5`), lida até 21:50. O `app/libs/core.aar` (21:41) é mais novo que `core/phase6.go` (21:30) e `core/users.go` (20:52). Nenhum acesso a servidor real nem ao Docker nesta revisão.

## Resultado

**Nenhum achado grave. Nenhum de gravidade média. A Fase 6 não está bloqueada pela segurança.**
Há 7 achados de gravidade baixa e 3 observações informativas. Nenhum deles impede o aceite.

| # | Gravidade | Resumo |
|---|---|---|
| B1 | baixa | No "Desligar colaborador", o detalhe da atividade `GROUP_MEMBERS` usa `user.fullName`, que volta ao **e-mail** quando o usuário não tem nome. A atividade de grupo pode então levar um e-mail |
| B2 | baixa | Excluir usuário e desligar colaborador não pegam a trava global de escrita (`PasswordWriteLock.Global`). O `Mutex` do gateway serializa as chamadas, mas a regra "uma escrita por vez no app" vale só em parte |
| B3 | baixa | O aviso de confirmação de "Excluir grupo" diz que o grupo "não tem acesso a nenhuma senha ou pasta". Para pastas, o núcleo só confere as que a conta vê (limite descrito no contrato) |
| B4 | baixa | Corrida entre a simulação refeita e o `DELETE` do grupo: um compartilhamento com o grupo feito nesse intervalo seria apagado junto pelo servidor |
| B5 | baixa | `DeleteFolder` decide se a pasta está vazia pelo `folder_parent_id` de cada filho. Se o servidor não mandar o campo, a conferência deixa passar (falha aberta). O conteúdo vai para a raiz, nada se perde |
| B6 | baixa | A confirmação de excluir pasta não avisa que itens de outras pessoas, que a conta não vê, saem da pasta e vão para a raiz (comportamento do servidor sem `cascade`) |
| B7 | baixa | A confirmação de excluir usuário não diz que o servidor apaga junto o que só ele acessa, inclusive grupos em que ele é o único membro |
| I1 | info | `LAST_ADMIN` na exclusão só é conferido no núcleo. A interface não esconde "Excluir usuário" para admin. Com a conta logada sendo admin ativa, a condição não ocorre na prática |
| I2 | info | Em `groupSecrets`, o texto claro das senhas do grupo fica em `string` do Go até o coletor de lixo (o mapa é esvaziado, mas a memória não é zerada). Mesmo modelo da Fase 5 |
| I3 | info | `fase6_e2e_test.go:452` registra o JSON do `checkDelete` (nomes de grupos fictícios do Docker). Não há segredo nele |

## Escopo revisado

- **Núcleo Go:**
  - `core/phase6.go`, inteiro (764 linhas).
  - Diff de `core/users.go`: `userErr`, `checkDelete`, `CheckDelete` e `DeleteUser`.
  - `core/phase6_test.go` (`TestPhase6*`, inclusive `TestPhase6RegistroDeChamadas`) e `core/fase6_e2e_test.go`: trava de loopback e logs.
  - Auxiliares lidos: `begin` (`core.go:226`), `get`/`mapErr`/`dropPendingKeys` (`phase4.go:237-291`), `withWriteTrack`/`send`/`errorNames`/`recoverWrite` (`phase5.go:547-675`), `target`/`guard` (`users.go:126-160`), `maskPath` (`calllog.go:42`).
- **App:**
  - `data/Phase6.kt`, e os diffs de `PassboltGateway.kt`, `GoPassboltGateway.kt` e `CoreError.kt`.
  - `security/GroupActivity.kt`, e os diffs de `ActivityLog.kt` e `ActivityRules.kt`.
  - `ui/users/`: `DeleteUserViewModel.kt`, `DeleteUserScreen.kt` (trechos), `OffboardUserViewModel.kt`, `OffboardUserScreen.kt` (trechos) e `UserPhase6Api.kt`, e os diffs de `UserWrites.kt`, `UserActions.kt` e `UserDetailScreen.kt`.
  - `ui/main/`: `GroupWrites.kt`, `GroupActionsViewModel.kt` e `GroupMembersViewModel.kt`, mais trechos de `GroupWriteScreens.kt`, e os diffs de `GroupsScreens.kt`, `MainShell.kt` e `MainNavigator.kt`.
  - `ui/passwords/`: diffs de `FolderActionsViewModel.kt`, `FolderWriteUi.kt`, `PasswordWriteRules.kt` e `PasswordsScreen.kt`.
  - `ui/UiError.kt` e os textos novos em `strings*.xml`.
- **Verificações rodadas:**
  - **Núcleo:** `go vet ./...` limpo. `go test -count=1 ./...` ok (os ponta a ponta pulam sem `PB_URL`).
  - **App:** `:app:testDebugUnitTest` com 992 testes, 0 falhas. `:app:lintDebug` com 0 erros e 53 avisos, nenhum de segurança: recursos sem uso, plurais, KTX, tipografia.
- **Dependências:** `core/go.mod`, `core/go.sum` e os arquivos Gradle não mudaram. **Nenhuma dependência nova.**

## Conferência por ponto crítico

### (a) Excluir grupo nunca apaga senhas ou pastas junto
- **Núcleo:** `groupDeleteDryRun` (`phase6.go:355-385`) usa o dry-run do servidor. Um 400 com `sole_owner` vira `reason:"sole_owner"`. Um 200 traz a lista de itens do grupo, e um corpo ilegível dá `errFormat`, nunca libera às cegas (`:370-373`). As pastas com permissão do grupo são contadas em `groupFolders` (`:260-281`). Com algum item ou pasta → `has_access`, não excluível (`:379-382`).
- `DeleteGroup` (`:410-434`) refaz a simulação antes. Se bloqueada, devolve `DELETE_BLOCKED` sem enviar nada. O `DELETE` só sai com `Deletable` verdadeiro. O dry-run não usa `send`, então não marca envio.
- **App:**
  - Um bloqueio sem motivo é tratado como `HAS_ACCESS` (`Phase6.kt:88`, `GroupActionsViewModel.kt:224`).
  - A confirmação exige a fase `CONFIRM` e o nome digitado igual (`GroupActionsViewModel.kt:263`).
  - `DELETE_BLOCKED` no envio leva a uma nova simulação (`:280-288`).
- **Limite (do contrato):** uma pasta que só o grupo acessa e que a conta não vê não entra na contagem. O servidor apaga só a pasta. Os itens dela têm permissões próprias: entram na contagem se o grupo tiver acesso e vão para a raiz. Senha não se perde, mas a estrutura sim. Ver B3 e B4.

### (b) Excluir usuário
- **Núcleo:** `DeleteUser` (`users.go`, diff) segue a ordem do contrato:
  1. `begin(true)` → `READ_ONLY`;
  2. própria conta (`EqualFold` com `s.me`) → `SELF_ACTION`;
  3. id inválido → `INVALID_INPUT`;
  4. último admin ativo → `LAST_ADMIN`;
  5. e-mail diferente (`TrimSpace` + `EqualFold`) → `CONFIRMATION_MISMATCH`;
  6. dry-run refeito: bloqueado → `DELETE_BLOCKED`, sem `DELETE`;
  7. `DELETE` por `send`, com marcador e `UNREACHABLE`.
- `CheckDelete` recusa a própria conta. A resposta traz só contagens e nomes de grupo, nunca nomes de itens (`parseSoleBlocks`, `phase6.go:294-351`).
- **App:**
  - `phase6Actions` não oferece nada na própria conta (`DeleteUserViewModel.kt:36-40`). A tela tem um ramo `self` próprio (`DeleteUserScreen.kt:107`).
  - O botão só se habilita com a simulação liberada, o e-mail igual e nada em andamento (`DeleteUserViewModel.kt:106-107`).
  - O e-mail digitado não aparece em `toString` (`:99-102`) e some ao sair (`discard`).
  - Voltar fica bloqueado durante o envio (`DeleteUserScreen.kt:100`).
  - `UNREACHABLE` fecha a tela sem repetir. `DELETE_BLOCKED` relê a simulação.
- Último admin: ver I1.

### (c) Adicionar membro
- **Admin que não é gerente:** recusado antes de qualquer envio, com `PERMISSION_DENIED` e texto fixo (`phase6.go:650-653`). Depois de gravar, o núcleo relê o grupo e confere se os novos membros entraram (`:701-712`).
- **Recifragem só para quem entra** (`groupSecrets`, `:514-573`):
  - pedido para um usuário que não está entrando → `INVALID_INPUT`, sem cifrar;
  - a cópia da conta é aceita só sem `user_id` ou com o da própria conta;
  - a cifragem para o membro novo confere a impressão digital anunciada (`encryptFor`).
- Novo membro precisa estar ativo, não excluído e com chave (`usable`, `:486-491`).
- **Erros com texto fixo:** `groupErr` (`:122-165`) devolve só nomes de campos e regras, e tira o nome digitado. Não há segredo, corpo do servidor nem nome em erro.
- **App:**
  - "Adicionar membro" lista só usuários ativos (`GroupWrites.kt:199-206`).
  - `PERMISSION_DENIED` numa gravação com adições mostra o texto fixo (`GroupWriteScreens.kt:103-109`).
  - O `toString` dos estados não inclui consulta, nome nem texto digitado.

### (d) Excluir pasta
- **Núcleo:** `DeleteFolder` (`phase6.go:730-764`) exige "pode editar" antes de enviar. Recusa a pasta com subpastas ou itens visíveis (`NOT_EMPTY`) e manda `DELETE /folders/{id}.json` **sem** `cascade`. Ver B5 e B6.
- **App:** a árvore carregada é conferida ao abrir e de novo ao confirmar (`FolderActionsViewModel.kt` diff, `openDelete`/`confirmDelete`). `NOT_EMPTY` mostra o aviso e recarrega. A escrita segue a trava global, C28 e `UNREACHABLE`.

### (e) Desligar colaborador
- `OffboardUserViewModel.kt:171-195` roda as etapas em ordem, uma vez cada, depois de uma única confirmação (`:148-169`; o texto cita a perda de acesso quando há suspensão, `strings_users.xml:173-174`).
- `SESSION_EXPIRED`, `READ_ONLY` e `UNREACHABLE` param tudo (`:98-99`), e as etapas e grupos seguintes ficam `NotRun`. `NO_MANAGER` falha só o grupo em que ocorreu.
- Não há nova execução sem sair da tela (`canRun` exige `!started`). "Excluir agora" abre a tela de exclusão, que refaz a simulação e pede o e-mail.

### (f) C28, uma escrita por vez e `UNREACHABLE`
- C28 é conferido imediatamente antes do gateway em `runLoggedWrite` (usuários: `UserWrites.kt:91-98`), `runGroupWrite` (`GroupWrites.kt:106`) e `runLoggedWrite` (pastas). Com o modo desligado, nada é chamado nem registrado.
- Grupos e pastas usam `PasswordWriteLock.Global`. Usuários não: ver B2.
- `UNREACHABLE` fecha o diálogo ou a tela com "pode ou não ter sido feita", recarrega e não repete. Um pânico depois do envio vira `UNREACHABLE` (`recoverWrite`).

### (g) Atividade
- `GroupActivity.entry` grava `targetEmail = ""` (`GroupActivity.kt:30`). O código de erro é só o nome do `ErrorKind` (`GroupWrites.kt:84`).
- O detalhe de membros usa `memberName` (nome ou começo do id, nunca e-mail; `GroupWrites.kt:225-226`). A exceção está no "Desligar colaborador": ver B1.
- A pasta usa `FolderActivity` ("em <pasta-mãe>"). Nenhuma entrada leva texto do servidor.

### (h) Registro de chamadas
- O formato não mudou: método, caminho com UUID trocado por `{id}` (`calllog.go:42`), sem query nem corpo.
- `TestPhase6RegistroDeChamadas` (`phase6_test.go:1157-1206`) confere todas as rotas novas, a ausência de UUID e de query (`contain`, `has-parent`, `?`) e erros sem segredo.

### (i) Dado da empresa
- Os arquivos novos e alterados só usam `example.com`, `*.example.test`, `exemplo.test` e o marcador `empresa.com` da especificação.
- O ponta a ponta exige `PB_URL` em loopback (`fase6_e2e_test.go:212-218`).
- Nenhum `local.properties`, keystore, `.env`, chave ou `.asc` está versionado.
- **A busca pelo nome da empresa não foi feita por mim:** o nome não está em nenhum arquivo que eu possa ler, e não vou adivinhá-lo. **O orquestrador deve rodar a busca pelo nome da empresa (tracked e untracked) antes do commit.**

### Seção 8 da especificação
- **Itens 1 a 5:** não mudaram nesta fase. `usesCleartextTraffic="false"` continua, e não há `TrustManager`/`HostnameVerifier` nem `InsecureSkipVerify`.
- **Item 6:** nenhum segredo em log, erro, `toString` ou atividade. Os logs do ponta a ponta mostram só a forma das respostas.
- **Item 7:** suspender pede confirmação, inclusive no desligamento. Excluir usuário exige digitar o e-mail. Excluir grupo exige digitar o nome. A pasta vazia tem confirmação simples, como pede o contrato.
- **Item 8:** própria conta bloqueada no núcleo e na interface. Último admin bloqueado no núcleo (I1).
- **Item 9 (modo):** escritas com `begin(true)`. As simulações (`CheckDelete`, `SimulateGroupDelete`) são leitura no servidor e só aparecem com o modo ligado.

## Achados

### B1 (baixa): e-mail no detalhe da atividade de grupo no desligamento
- **Onde:** `app/src/main/java/app/passgestor/ui/users/OffboardUserViewModel.kt:206` monta `GroupActivity.MemberChange.Removed(user.fullName)`. `User.fullName` (`data/User.kt:17`) volta ao `email` quando nome e sobrenome estão vazios.
- **Efeito:** fere o contrato 12.3 ("nomes e papel, nunca e-mail") numa entrada com alvo grupo. O Passbolt exige nome e sobrenome, então o caso é raro.
- **Recomendação:** usar `memberName(user.id, mapOf(user.id to user))` (de `GroupWrites.kt:225`) ou montar `"${firstName} ${lastName}".trim()` com o começo do id como reserva. Acrescentar um teste com usuário sem nome.

### B2 (baixa): exclusão de usuário e desligamento fora da trava global de escrita
- **Onde:** `DeleteUserViewModel.kt:164-191`, `OffboardUserViewModel.kt:148-195` e `UserWrites.kt:91-120` não chamam `PasswordWriteLock.Global.tryAcquire()`. As escritas de grupo, pasta e senha chamam.
- **Efeito:** durante uma exclusão ou um desligamento, os botões de grupo, pasta e senha continuam habilitados. Outra escrita pode entrar entre as etapas do desligamento. As chamadas não correm juntas na rede, porque o `Mutex` do gateway (`GoPassboltGateway.kt:359-372`) serializa. O risco é uma escrita intercalada, por exemplo devolver a pessoa a um grupo no meio do desligamento.
- **Recomendação:** pegar `PasswordWriteLock.Global` em `DeleteUserViewModel.submit` e durante toda a execução de `OffboardUserViewModel.execute`, soltando no `finally`. Desabilitar as ações de usuário com `writeLockBusy`.

### B3 (baixa): aviso de excluir grupo afirma mais do que o núcleo confere
- **Onde:** `app/src/main/res/values/strings_main.xml:367`: "O grupo não tem acesso a nenhuma senha ou pasta". O núcleo só conta as pastas que a conta vê (`core/phase6.go:257-281`).
- **Efeito:** uma pasta que só o grupo acessa, invisível para a conta, é apagada pelo servidor (os itens vão para a raiz). O texto promete o contrário.
- **Recomendação:** dizer "não tem acesso a nenhuma senha, nem a pastas que sua conta vê", ou acrescentar uma linha sobre pastas que só o grupo vê.

### B4 (baixa): corrida entre a simulação e o `DELETE` do grupo
- **Onde:** `core/phase6.go:423-433`.
- **Efeito:** um item ou pasta compartilhado com o grupo por outra pessoa entre o dry-run e o `DELETE` seria apagado pelo servidor (`findAcosOnlyAroCanAccess`). A janela é de milissegundos e exige outra pessoa agindo ao mesmo tempo. Não há como fechar só do lado do cliente.
- **Recomendação:** aceitar o risco e registrá-lo no contrato 12.1. Opcionalmente, reler o dry-run logo antes do `DELETE`, sem outras chamadas entre os dois.

### B5 (baixa): pasta vazia decidida pelo `folder_parent_id` (falha aberta)
- **Onde:** `core/phase6.go:752-762` só conta um filho com `folder_parent_id` igual ao id.
- **Efeito:** se uma versão do servidor não devolver `folder_parent_id` em `/folders.json` ou `/resources.json`, toda pasta parece vazia. O `DELETE` sem `cascade` move o conteúdo para a raiz, então nada se perde, mas a regra "só vazia" falha sem aviso.
- **Recomendação:** quando um filho chega pelo filtro com `folder_parent_id` vazio, tratar a resposta como ilegível (`errFormat` ou `NOT_EMPTY`) em vez de ignorá-lo. Assim a falha fica fechada, e o caso "servidor ignora o filtro" continua coberto pela conferência atual.

### B6 (baixa): conteúdo invisível vai para a raiz sem aviso na confirmação
- **Onde:** `app/src/main/res/values/strings_passwords.xml:257`: "A pasta está vazia. Ela some para todos que têm acesso a ela."
- **Efeito:** o contrato registra que itens de outras pessoas, invisíveis para a conta, saem da pasta e vão para a raiz do dono, sem aviso do servidor. O usuário do app não sabe disso. Não há perda de segredo.
- **Recomendação:** acrescentar "Se alguém tiver itens nela que você não vê, eles vão para a raiz dessa pessoa."

### B7 (baixa): exclusão de usuário não avisa o que o servidor apaga junto
- **Onde:** `app/src/main/res/values/strings_users.xml:152`: "Simulação aprovada. A exclusão é definitiva e não pode ser desfeita."
- **Efeito:** o servidor libera e apaga junto os itens e pastas que só ele acessa, e os grupos em que ele é o único membro (`groups_to_delete`, contrato 12.1). Ninguém mais tem cópia desses segredos, então não há perda de acesso de terceiros. Mesmo assim, o administrador pode esperar que nada além da conta suma.
- **Recomendação:** acrescentar "As senhas e pastas que só ele acessa, e os grupos em que ele é o único membro, também são apagados."

## Observações informativas

- **I1:**
  - **Situação:** `LAST_ADMIN` é conferido em `DeleteUser` (núcleo) e mapeado em `UiError.kt:81-83`. A interface não esconde "Excluir usuário" de um admin.
  - **Por que não ocorre:** como só admin exclui e a conta logada conta como admin ativo em `target` (`users.go:126-145`), a condição não acontece com sessão válida. Vale como defesa em profundidade.
  - **Recomendação:** nada a fazer.
- **I2:** `phase6.go:532-571`. O mapa `plain` é esvaziado no `defer`, mas as `string` do Go não são zeradas. Mesma limitação aceita na Fase 5.
- **I3:** `fase6_e2e_test.go:452`. O `t.Log` do `checkDelete` só roda contra o Docker descartável, com nomes fictícios.

## Veredito

**Aprovada pela segurança, sem bloqueio.** Nenhum achado grave nem médio.
- **Antes do commit:** recomendo corrigir B1 (uma linha) e B2. B3, B6 e B7 são ajustes de texto. B4 e B5 podem ficar registrados no contrato.
- **Pendência do orquestrador:** rodar a busca pelo nome da empresa (arquivos rastreados e não rastreados) antes do commit.
