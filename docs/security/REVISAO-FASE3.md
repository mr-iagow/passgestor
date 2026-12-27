# Revisão de segurança · Fase 3 (F3-11)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho sem commit sobre `5070f5b` (branch `fase-2`), lida entre 05:40 e 06:10. Durante a revisão outro agente mexia em `ui/users/**`. Por isso os arquivos do menu "⋮" (F3-13) foram relidos no estado das 06:03.

## Resultado

**Nenhum achado grave. A Fase 3, incluindo F3-13, não está bloqueada pela segurança.**
Há 1 achado de gravidade média, a corrigir antes do aceite no aparelho, e 9 de gravidade baixa. Das pendências da Fase 2, B6 (UUIDs no registro de chamadas) foi resolvida com `maskPath`; B5, B8 e B9 seguem como estavam.

| # | Gravidade | Resumo |
|---|---|---|
| M1 | média | "Sair e apagar chave" durante uma escrita em andamento: a atividade é apagada e logo recriada com a entrada "Sem resposta" (nomes e e-mails) |
| B1 | baixa | Enquanto `me()` não carrega, a própria conta não é reconhecida: Detalhe e menu "⋮" mostram as ações nela |
| B2 | baixa | Os ViewModels de escrita e os diálogos de confirmação não conferem o modo de alterações (só o núcleo barra, com `READ_ONLY`) |
| B3 | baixa | Todo cancelamento grava "Sem resposta", mesmo quando a chamada não chegou ao núcleo ou já tinha resultado conhecido |
| B4 | baixa | Tolerância do seletor do CSV: o `tick` de 121 s usa `delay` (tempo acordado) e atrasa com o aparelho em sono |
| B5 | baixa | O `ActivityStore` mantém na memória as entradas (nomes, e-mails) e a chave de dados depois do bloqueio |
| B6 | baixa | O saneamento não remove caracteres de formatação (bidi, largura zero), o que permite disfarçar nomes na lista e no CSV |
| B7 | baixa | `openOutputStream(uri)` em modo `"w"` não garante truncar o arquivo |
| B8 | baixa | Núcleo: sem teste unitário de `LAST_ADMIN`, e o `id` de `Reactivate` vai cru para o caminho |
| B9 | baixa | F3-13: lista e Detalhe têm ViewModels separados, então duas escritas podem ficar em fila ao mesmo tempo (C12 "uma ação por vez" não vale entre telas) |

## Escopo revisado

- **Núcleo Go:**
  - `core/phase3.go`, `core/phase3_test.go` e os diffs de `core/core.go` e `core/calllog.go` (`maskPath`).
  - `core/users.go`: `guard`, `target`, `UpdateUser`, `Suspend`, `Reactivate`.
  - Na `go-passbolt` v0.8.5: `APIError.Error()` (`api/errors.go:42-44`), que expõe só `Message`, nunca `Body`.
- **`security/`:** diff de `Vault.kt` (`confirmWrites`, `prepareConfirm`, `save`, `wipeLocked`) e de `KeystoreKeys.kt`; `BiometricAuth.kt`, `AutoLock.kt`, `ActivityLog.kt`, `ActivityStore.kt` e `ActivityRules.kt` (com `ActivityCsv`).
- **`data/`:** diffs de `GoPassboltGateway.kt`, `PassboltGateway.kt` e `CoreError.kt`; `ui/UiError.kt`.
- **`ui/main/`:** `WritesViewModel.kt`, `ActivityViewModel.kt`, `ActivityRules.kt`, `ActivityScreen.kt` e diff de `MainShell.kt`.
- **`ui/users/`:** `UserWrites.kt`, `UserActionsViewModels.kt` (com `userMenuItems` e `confirm(deps)`), `UserActions.kt`, `UserActionDialogs.kt` (novo), `UserDetailScreen.kt`, `UsersScreen.kt` (`rememberUserMenu`, `UserRowMenu`) e `UsersState.kt`.
- **Outros:** `ui/unlock/AccessViewModel.kt` (logoff), `ui/PassGestorContent.kt`, `MainActivity.kt`, `PassGestorApp.kt` e as strings novas de `strings_main.xml`, `strings_security.xml` e `strings_users.xml`.
- **Comandos de leitura:**
  - `go vet ./...`: sem avisos.
  - `go test -count=1 ./...`: ok.
  - `go mod verify`: "all modules verified".
  - `go list -m all`: 79 módulos, os mesmos da Fase 2.
  - `git diff 5070f5b` e buscas com grep.
  - `unzip -p`: o `libgojni.so` de `app/libs/core.aar` já traz os textos novos do núcleo (`NOT_PENDING`, `ACTION_UNAVAILABLE`, `{id}` e as mensagens de `phase3.go`).
  - O Gradle não foi executado, como pedido.

## Situação das pendências da Fase 2

| Item | Situação | Onde |
|---|---|---|
| B6 UUIDs no registro de chamadas | **Corrigido**. Os UUIDs do caminho viram `{id}`, com teste que cobre maiúsculas e dois UUIDs. A query não é gravada, e o e-mail de `recover.json` vai no corpo, que não é registrado. A parte "o registro sobrevive a `Invalidated`" segue como estava (documentada) | `core/calllog.go:38-42,83`, `core/phase3_test.go:197-238` |
| B5 TLS | Pendente (conferir no aparelho) | `core/roots.go` |
| B8 build de depuração | Pendente: o aceite deve ser feito com o release | — |
| B9 integridade do Gradle | Pendente. Nenhuma dependência mudou nesta fase | `gradle/libs.versions.toml`, `app/build.gradle.kts` |
| Pendência 2 (confirmações e travas ao sair do somente leitura) | **Atendida** (itens 2, 5 e 11) | — |

## Respostas aos itens

### 1. Seção 8 e C11 a C16
**Seção 8:**
- **8.1 Keystore com biometria:** sem mudança. `pg.confirm` segue a mesma política (item 3).
- **8.2 Bloqueio:** o modo de alterações não sobrevive a ele (item 5). A única exceção é o CSV (item 6).
- **8.3 Backup e captura:**
  - O manifesto não mudou desde `5070f5b`: `allowBackup="false"`, `dataExtractionRules`, `usesCleartextTraffic="false"`.
  - A atividade fica em `noBackupFilesDir/activity`.
  - `FLAG_SECURE` continua na janela. Diálogos, `DropdownMenu` e bottom sheet novos são do Compose/Material 3, com `securePolicy = Inherit` por padrão.
- **8.4 e 8.5 Rede:** nenhum `TrustManager`/`HostnameVerifier`, nenhum `http://` novo e nenhuma biblioteca nova. Os únicos endpoints são rotas do Passbolt configurado: `/users/recover.json`, `/mfa/setup/{id}.json` e as da Fase 1.
- **8.6 Logs:** nenhum `Log.*`, `println`, `printStackTrace`, `fmt.Print` ou `log.` no código novo.
- **8.7 Confirmações:** suspender, redefinir MFA e mudança de papel envolvendo admin pedem confirmação, no Detalhe e no menu "⋮". Cancelar não chama o gateway. Excluir continua fora da fase.
- **8.8 e 8.9:** itens 2, 5 e 11.

**Critérios:**
- **C11:** atendido na interface. As ações ficam ocultas, as telas de escrita só são compostas com o modo ligado, há `dropWriteScreens`, e o menu "⋮" só aparece com o modo ligado. Ressalva em B2.
- **C12:** atendido dentro de cada tela: uma chamada por toque, botões desabilitados, `BackHandler` ativo e nenhuma repetição automática. Entre telas, ressalva em B9.
- **C13:** atendido. `runWrite` chama `onSessionExpired` e grava a entrada `FAILED`/`SESSION_EXPIRED`.
- **C14:** atendido no núcleo. Na interface, ressalva em B1.
- **C15:** atendido no caminho normal (uma gravação por `runWrite`). Ressalvas em M1 e B3.
- **C16:** atendido. Nenhuma tela nova pede segredo, e nem a atividade nem o CSV têm campo para isso.

### 2. Núcleo
- **Somente leitura por padrão:**
  - `NewSession` cria a sessão com `readOnly: true` (`core/core.go:70`), e o gateway chama `setReadOnly(true)` antes de todo `login`.
  - Toda escrita passa por `begin(true)` (`core/core.go:203-212`), que recusa com `READ_ONLY` antes de qualquer acesso à rede. `TestPhase3SemLoginESomenteLeitura` confirma que nada chega à rede.
  - **OK.**
- **`SELF_ACTION`:**
  - `guard` compara com `s.me` antes de ir ao servidor (`core/users.go:147-150`). Vale para `Suspend`, `ResendInvite`, `ResetMFA`, `DeleteUser` e troca de papel em `UpdateUser`.
  - Trocar só o nome da própria conta não é barrado, como prevê F3-09 item 2 (ver B1).
  - Um `id` com outra caixa não contorna a trava: `target` exige igualdade exata com a listagem e devolve `INVALID_INPUT`.
  - **OK.**
- **`LAST_ADMIN`:**
  - `others` conta os admins ativos, exceto o alvo (`core/users.go:126-159`).
  - A conferência e a escrita acontecem dentro da **mesma** chamada ao núcleo, sob o mutex do gateway. Por isso duas escritas do app não passam ao mesmo tempo pela trava (ver B9).
  - Na prática a trava é inalcançável, porque o operador é sempre admin ativo e não pode ser o alvo (F3-09 item 6).
  - **OK**, mas sem teste unitário (B8).
- **`NOT_PENDING`:** conferido depois de `guard`, com o status atual do servidor (`core/phase3.go:42-44`). Ativo e suspenso são recusados sem chamar `recover`. **OK.**
- **Erros:**
  - `serverRefusal` troca 400/404 por texto fixo e não repassa o texto do servidor (`core/phase3.go:14-25`).
  - O 404 de `ResetMFA` vira `ACTION_UNAVAILABLE`.
  - Nos demais casos aparece `APIError.Message` (C2).
- **Observação (não é achado):**
  - Um 403 em `recover`/`mfa/setup` é classificado como sessão expirada (`CoreError.kt:74`), diferente do que pede F3-09 item 4.
  - O contrato aceitou esse comportamento (seção 6, linha "401/403, 5xx, rede").
  - A falha é fechada: o usuário vai ao Desbloqueio.
- **Registro de chamadas:** só método, caminho mascarado, status, duração e resultado. Nada pessoal. **OK.**

### 3. `Vault.confirmWrites`
- **Chave `pg.confirm`:**
  - Gerada com `biometric = true, strongBox = true`.
  - Parâmetros: `setUserAuthenticationRequired(true)`, `setInvalidatedByBiometricEnrollment(true)`, `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` (autenticação por uso; no API < 30, `ValidityDuration(-1)`) e `setUnlockedDeviceRequired(true)` (`KeystoreKeys.kt:69-94`).
  - O prompt usa `BIOMETRIC_STRONG` com `CryptoObject` (`BiometricAuth.kt:31-37,52-56`).
  - **OK.**
- **Prova criptográfica:**
  - `Ok` só depois do `doFinal` da cifra autorizada sobre um nonce aleatório, com AAD própria.
  - Um callback forjado sem a digital falha no Keystore.
  - Nonce e saída são zerados.
  - **OK.**
- **A passphrase não é decifrada:**
  - `confirmWrites` não lê `passphrase.bin`.
  - No cofre da Fase 2, só inicia `encryptCipher(pg.passphrase)`, para o Keystore acusar invalidação, e abandona a operação sem `doFinal`.
  - Sem `pg.passphrase`: o cofre é apagado e o resultado é `Invalidated`.
  - **OK.**
- **Invalidação:**
  - `KeyPermanentlyInvalidatedException` no `init` ou no `doFinal` cai em `permanentFailure` → `wipeLocked()` → `Invalidated`.
  - O diálogo do `MainShell` não pode ser ignorado e leva a "Sair e apagar chave".
  - `wipeLocked` também apaga `pg.confirm`.
  - **OK.**
- **Compatibilidade com a Fase 2:**
  - `pg.confirm` só é criada se `pg.passphrase` ainda vale. Assim, uma digital cadastrada depois do `save` não é aceita por uma chave nova.
  - Se o aparelho recusar gerar `pg.confirm` no `save`, o cofre continua válido e a chave é criada na primeira confirmação.
  - **OK.**
- `setReadOnly(false)` só com `VaultResult.Ok` (`WritesViewModel.kt:89-104`). **OK.**

### 4. `ActivityLog`, `ActivityStore`, `ActivityRules`
- **Cifra:**
  - Envelope em duas camadas: `pg.activity` (Keystore, sem autenticação) cifra uma chave de dados de 256 bits, que cifra o JSON com AES-256/GCM.
  - AAD distintas, gravação atômica e `noBackupFilesDir/activity`.
  - Arquivo adulterado leva a `reset()`. Falha transitória não grava por cima.
  - Chave separada da do `CallLog`.
  - **OK.**
- **Retenção:**
  - `prune` mantém exatamente 90 dias, ordena da mais recente e corta em 2000.
  - Roda ao abrir o app, a cada `append` e a cada `list`.
  - **OK.**
- **Saneamento:**
  - Corte por campo, caracteres de controle trocados por espaço e código de erro restrito a `[A-Z0-9_]` (`ActivityRules.kt:29-54`).
  - A entrada nunca leva texto do servidor: só `ErrorKind.name` (`UserWrites.kt:37-55`).
  - O detalhe só aparece em `INVITE`/`UPDATE` e é montado com textos fixos e papéis.
  - Ressalva em B6.
- **CSV** (`ActivityRules.kt:149-216`):
  - BOM, `;`, CRLF e o cabeçalho de F3-05 item 16. Data local com deslocamento numérico.
  - Aspas quando há `;`, `"`, CR ou LF.
  - `'` na frente de `= + - @`, tab, CR e das variantes de largura total. O escape vem antes das aspas, em todas as células, inclusive "Nome <e-mail>" do administrador.
  - **Não entram:** id do alvo, código de erro, URL, impressão digital nem qualquer segredo.
  - **OK.**

### 5. Fluxo de escrita
- **Volta ao somente leitura:**
  - O `WritesViewModel` vive no store do `MainShell`, que é limpo em todo fim de sessão, mesmo em segundo plano (`onSessionClosed`).
  - A sessão nova nasce em somente leitura.
  - Desligar chama `setReadOnly(true)` na hora e esconde as ações antes da resposta.
  - Nada é gravado em preferência.
  - **OK.**
- **Confirmação × bloqueio:** se o bloqueio acontecer com o prompt aberto, o `viewModelScope` é cancelado. Os `withContext` de `confirmWrites` e do `call` conferem o cancelamento na volta, então `setReadOnly(false)` não chega a uma sessão nova. **OK** (reforço em B2).
- **Sem repetição automática:**
  - O gateway não repete, e `runWrite` executa `block()` uma vez.
  - "Sem resposta" recarrega só a **lista**, e uma única vez.
  - Nenhum "Tentar novamente" de escrita.
  - **OK.**
- **Durante a chamada:** campos e botões desabilitados, `BackHandler` ativo, uma ação por tela. A barra inferior continua ativa (M1, B9).

### 6. `MainActivity.expectCsvPicker()` (exceção ao B2 da Fase 2)
- **Como funciona:**
  - Tolerância de 60 s, só com sessão aberta (`if (locked) return`).
  - `tick` agendado no `appScope` para 121 s.
  - Caminho exclusivo da aba Atividade (`MainShell.kt:540`).
- **Pior caso:**
  - O usuário toca "Continuar" em t0 e sai do app até t0+60 (instante t1).
  - A volta é aceita até t1+60, ou seja, no máximo t0+120.
  - Em t0+121 o `tick` trava pela inatividade (última interação ≈ t0, prazo de 120 s).
  - A janela máxima fora do app fica em ≈ 121 s, igual ao bloqueio por inatividade já aceito.
  - Voltar e sair de novo trava na hora, porque a tolerância vale para uma saída só.
- **Avaliação:** risco **baixo**, exceção aceitável. Resolve o problema do B2 (sessão viva sem ticker) para este caminho. Ressalva em B4.

### 7. Exportação do CSV
- `CreateDocument("text/csv")` (`ACTION_CREATE_DOCUMENT`), sem permissão de armazenamento.
- O aviso de F3-05 item 13 aparece antes, e o seletor só abre com "Continuar". Cancelar o seletor não grava nada.
- Sem `ACTION_SEND`, `createChooser` ou cópia guardada.
- Montagem e gravação em `withContext(io)`, com os bytes zerados depois.
- **OK** (ressalva em B7).

### 8. Mensagens e logs
- Textos fixos para `READ_ONLY`, `SELF_ACTION`, `LAST_ADMIN` (com o nome do alvo), `UNKNOWN_ROLE`, `NOT_PENDING` e `ACTION_UNAVAILABLE`.
- `INVALID_INPUT` mostra o texto do núcleo, que é fixo. `UNKNOWN` mostra `APIError.Message` (C2).
- Os snackbars e o `WriteErrorDialog` do menu trazem nome ou e-mail do alvo, conforme o backlog.
- Nenhum `Log` novo. Nenhum `rememberSaveable`/`SavedStateHandle` com dado de usuário.
- **OK.**

### 9. Dependências
- Nenhuma nova: `go.mod`, `go.sum`, `libs.versions.toml` e os `*.gradle.kts` não mudaram desde `5070f5b`.
- `org.json` vem do sistema.
- `go mod verify` passou.

### 10. Dado da empresa
- Nenhuma ocorrência do domínio ou do nome da empresa no código, nos testes ou nos documentos alterados.
- E-mails de teste usam `@example.com`, e a URL de exemplo é `https://pass.example.com`.
- `local.properties` e `app/libs/core.aar` estão no `.gitignore`.
- Nenhuma chave, keystore ou `.asc` versionado.
- **OK.**

### 11. F3-13 · menu "⋮" na lista
- **Oculto com o modo desligado:**
  - `visible = writesEnabled && deps != null` (`UsersScreen.kt:373`). Sem `visible`, `menuItems` fica vazio.
  - "Editar" abre `MainScreen.EditUser`, que só é composta com o modo ligado.
  - **OK.** Os diálogos, porém, não dependem do modo (B2).
- **Oculto na própria conta:**
  - `userMenuItems(status, self)` devolve vazio quando `self` (`UserActionsViewModels.kt:325-330`).
  - Depende de `isSelf`, que falha aberto sem `me()` (B1). O núcleo continua barrando com `SELF_ACTION`.
- **Mesmas confirmações e travas do Detalhe:**
  - O menu usa o mesmo `UserDetailActionsViewModel`, o mesmo `detailActions`/`needsConfirm` e o mesmo `DetailConfirmDialog`.
  - Suspender e redefinir MFA sempre passam pela confirmação. `confirm(deps)` usa o `target` guardado em `onAction`, e `dismiss`/`discard` o limpam.
  - O erro vai num diálogo sem "Tentar novamente".
  - Uma entrada de atividade por ação, via `runWrite`.
  - As travas são as do núcleo, conferidas de novo com dados atuais do servidor.
  - **OK.**
- **Durante uma ação da lista:**
  - Todos os "⋮" ficam desabilitados, o menu aberto fecha (`LaunchedEffect(enabled)`), a linha não abre o Detalhe e "Voltar" é ignorado.
  - **OK.**
- **ViewModels separados (lista × Detalhe) e escritas em paralelo:** **aceitável** com ressalva (B9). O mutex do gateway põe as chamadas em fila, e cada uma faz `guard` e escrita dentro da mesma chamada. Por isso não há corrida entre a trava de uma e a escrita da outra: a segunda relê a lista do servidor já com o efeito da primeira. Cada ação foi tocada e confirmada pelo usuário e gera sua própria entrada. O que se perde é só a garantia de C12 "uma ação por vez" entre telas.

## Achados

### M1 · média · Atividade recriada depois de "Sair e apagar chave"
A barra inferior continua ativa durante uma escrita (`MainShell.kt:327`). Dá para ir a Ajustes > "Sair e apagar chave" com uma chamada em andamento, e a sequência é esta:
1. `onSignOut` encerra a sessão e limpa o store, o que cancela o ViewModel da ação.
2. O `logout` do gateway espera o mutex, que a escrita ainda segura (`GoPassboltGateway.kt:154-175,265`).
3. Depois de no máximo 5 s, `AccessViewModel` apaga cofre, chamadas e atividade (`AccessViewModel.kt:142-149`).
4. A chamada Go termina até 30 s depois. O `withContext(io)` cancelado retorna, e `runWrite` grava "Sem resposta" em `NonCancellable` (`UserWrites.kt:79-83`).
5. O `ActivityStore` não acha a chave de dados e recria `pg.activity` e a chave (`ActivityStore.kt:113,153`).

O caminho tardio (`AccessViewModel.kt:150-160`) só volta a apagar o registro de chamadas. Resultado: depois de um apagamento explícito, o nome e o e-mail do admin e do alvo ficam no aparelho (cifrados) e aparecem na aba Atividade de quem entrar em seguida. Isso contraria F3-05 item 12. Nenhum segredo é exposto.

**Recomendação (dev-seguranca-app + dev-android A):**
- Dar ao `ActivityLog` uma "época" que `clear()` incrementa. `append` recebe a época capturada no início da ação e descarta a entrada se ela mudou. Alternativa: `runWrite` não grava quando o cancelamento veio do logoff.
- Como reforço, chamar também `clearActivityQuietly()` no caminho tardio.
- Teste na JVM: `clear()` durante uma escrita suspensa termina com a atividade vazia.

### B1 · baixa · Própria conta não reconhecida enquanto `me()` não carrega
`self = top.userId == meUser?.id` (`MainShell.kt:369`) e `isSelf` (`UsersState.kt:83`) dão `false` com `me()` nulo, ou seja, durante a carga ou depois de uma falha. Nesse estado o Detalhe e o menu "⋮" mostram ações na própria conta. O núcleo barra suspender, reenviar, redefinir MFA e trocar o papel (`SELF_ACTION`), mas aceita trocar o próprio nome (`core/users.go:189`). A atividade fica sem administrador (`MainShell.kt:283`). Isso contraria C14 e F3-13 item 2, com impacto pequeno.

**Recomendação:** falhar fechado. Esconder todas as ações (Detalhe, "⋮", "+ Convidar") enquanto `me()` não estiver carregado.

### B2 · baixa · O modo de alterações só é conferido na composição
- `InviteUserViewModel`, `EditUserViewModel` e `UserDetailActionsViewModel` chamam o gateway sem conferir o modo.
- `DetailConfirmDialog` e `WriteErrorDialog` aparecem com `deps != null`, sem depender de `writesEnabled` (`UserDetailScreen.kt`, chamada a `DetailConfirmDialog`; `UsersScreen.kt:374-389`).
- Se o modo for desligado com uma confirmação aberta (caso de borda, porque sair da tela já chama `discard`), a confirmação chega ao núcleo e volta como `READ_ONLY`. Isso gera uma entrada "Falha".
- `setReadOnly(false)` não está preso à sessão em que a digital foi confirmada. Hoje só o cancelamento do `viewModelScope` protege esse ponto (`WritesViewModel.kt:91`).

O núcleo é a trava final.

**Recomendação:**
- Pôr em `UserActionsDeps` um `writesEnabled: () -> Boolean` e recusar localmente, sem gravar atividade, quando ele for falso.
- Mostrar os diálogos só com o modo ligado.
- No gateway, aceitar `setReadOnly(false)` só se a `generation` não mudou desde o início da confirmação.

### B3 · baixa · "Sem resposta" gravado em todo cancelamento
`UserWrites.kt:79-83` grava `NO_RESPONSE` sempre que a ação é cancelada. Isso inclui dois casos errados:
- a ação ainda esperava o mutex e não chegou ao núcleo. C15 pede que não haja entrada, e o caso fica mais provável com a fila de B9;
- a chamada já tinha voltado com resultado conhecido.

O histórico fica impreciso, sem risco de confidencialidade.

**Recomendação:** marcar quando `block()` começou de fato no núcleo e só gravar nesse caso, com o resultado real quando houver.

### B4 · baixa · `tick` do CSV depende do tempo acordado
`MainActivity.kt:95-98` usa `delay`, que conta tempo acordado (`uptimeMillis`). O `AutoLock` usa `elapsedRealtime`. Com o aparelho em sono e o seletor aberto, o `tick` atrasa, e a sessão (cookie no Go, dados no heap) fica viva até o aparelho acordar ou o app voltar. Quando o app volta, o `ON_START` trava normalmente.

**Recomendação:** aceitar e documentar no `AutoLock`. Opcionalmente, travar em `ACTION_SCREEN_OFF` quando houver tolerância armada com sessão aberta.

### B5 · baixa · Cache do `ActivityStore` na memória depois do bloqueio
`ActivityStore.kt:53-54` mantém `cache` (até 2000 entradas com nomes e e-mails) e `dek` durante toda a vida do processo. É o mesmo padrão do M1 da Fase 2, em menor grau. Explorar exige acesso à memória do processo.

**Recomendação:** criar `ActivityLog.dropCache()`, que zera `dek` e solta `cache`, e chamá-lo em `onSessionClosed`.

### B6 · baixa · Saneamento não remove caracteres de formatação
`clean` (`ActivityRules.kt:44-54`) só troca os caracteres em que `isISOControl` é verdadeiro. Passam U+202A-202E, U+2066-2069 (bidi), U+200B-200F e U+FEFF. Um nome vindo do servidor pode inverter ou esconder texto na Atividade e no CSV (o servidor de teste tem `selfRegistration` ativo). A injeção de fórmula continua bloqueada.

**Recomendação:** trocar também os caracteres da categoria `Cf` por espaço. Fazer o mesmo nos nomes da lista de usuários.

### B7 · baixa · Gravação do CSV sem truncar
`ActivityScreen.kt:69` usa `openOutputStream(uri)`, que abre em `"w"`. Em alguns provedores esse modo não trunca o arquivo, e sobram bytes antigos se ele já existia.

**Recomendação:** usar `openOutputStream(uri, "wt")`.

### B8 · baixa · Lacunas no núcleo
- Não há teste unitário de `LAST_ADMIN` para `Suspend`, `UpdateUser` (rebaixar), `ResendInvite` e `ResetMFA` (F3-09 item 8).
- `Reactivate` (`core/users.go:221-227`) concatena o `id` no caminho sem `target()` e sem validar o formato.

**Recomendação (dev-core):**
- Escrever os testes de `LAST_ADMIN` com cliente falso.
- Validar o `id` como UUID em toda função que o recebe, devolvendo `INVALID_INPUT` quando não for.

### B9 · baixa · Escritas em fila entre lista e Detalhe (F3-13)
A lista (`LIST_ACTIONS_KEY`, `UsersScreen.kt:359`) e cada Detalhe têm o próprio `UserDetailActionsViewModel`, e cada um só bloqueia a própria tela. Com a barra inferior ativa, dá para iniciar uma ação no Detalhe (aberto, por exemplo, a partir de um grupo), trocar de aba e iniciar outra pelo "⋮". Isso vale inclusive para o **mesmo** usuário, por exemplo "Suspender" no Detalhe e "Reativar" na lista.

O gateway serializa as chamadas, e cada uma confere as travas com dados atuais. Não há como contornar `SELF_ACTION`/`LAST_ADMIN` nem há repetição automática, por isso a fila é aceitável. Os efeitos colaterais são três:
- a segunda ação pode ficar "carregando" por até ≈ 60 s (30 s esperando a primeira e mais 30 s de timeout próprio);
- se houver bloqueio enquanto ela espera, sobra uma entrada "Sem resposta" (B3);
- o resultado final depende da ordem dos toques.

**Recomendação (dev-android A/B):**
- Criar um único "escrita em andamento" compartilhado, por exemplo um `StateFlow<Boolean>` no `WritesViewModel` exposto em `UserActionsDeps`.
- Desabilitar com ele todos os pontos de escrita (Detalhe, "⋮", Convidar, Editar) e o interruptor do modo enquanto houver chamada.
- Teste na JVM: com uma escrita suspensa, nenhuma outra função de escrita do gateway é chamada.

## Pendências (não cobradas como achado)

1. **No aparelho (aceite da Fase 3):**
   - prompt real de "Permitir alterações";
   - digital nova leva a `Invalidated` e apaga o cofre;
   - bloqueio com o modo ligado volta ao somente leitura;
   - seletor do CSV: voltar antes de 60 s não bloqueia, ficar fora mais de 120 s bloqueia;
   - o CSV abre sem executar fórmula (testar com um nome `=1+1`);
   - `no_backup/activity` ilegível e fora do backup;
   - "⋮" ausente com o modo desligado e na própria conta.
2. **Herdado:** B5, B8 e B9 da Fase 2, e revisão por outra pessoa antes do primeiro release.
3. **`core.aar`:** regerar depois de qualquer mudança no `core/` vinda de B8. O atual já contém o código da Fase 3.

## Correções (27/12/2026, orquestrador)
| # | Situação | Onde |
|---|---|---|
| M1 | **Corrigido.** `ActivityLog.generation` muda a cada `clear()`; `runWrite` guarda a época antes da chamada e `append(entry, onlyIfGeneration)` descarta a entrada se o registro foi apagado no meio. Reforço: o caminho tardio do logoff (`AccessViewModel`) também apaga a atividade. Teste `UserWritesTest.escritaCanceladaNoLogoffNaoGravaDepoisDoClear` agora passa (sem `@Ignore`). | `security/ActivityLog.kt`, `ui/users/UserWrites.kt`, `ui/unlock/AccessViewModel.kt` |
| B1 | **Corrigido.** Sem `me()` carregado, Detalhe e lista recebem `writesEnabled = false` (nenhuma ação, nem "⋮"). | `ui/main/MainShell.kt` |
| B2 | Aberto (baixo). O núcleo continua a trava final (`READ_ONLY`). | — |
| B3 | Aberto (baixo). | — |
| B4 | Aceito (janela máxima ≈ 121 s, igual ao bloqueio por inatividade). | — |
| B5 | Aberto (baixo): cache do `ActivityStore` em memória até o processo morrer; sem segredo. | — |
| B6 | **Corrigido.** `ActivityRules.sanitize` troca por espaço os caracteres `Character.FORMAT` (bidi, largura zero) e U+2028/U+2029. | `security/ActivityRules.kt` |
| B7 | **Corrigido.** `openOutputStream(uri, "wt")`. | `ui/main/ActivityScreen.kt` |
| B8 | **Corrigido em parte.** `Reactivate` confere o id contra a listagem (`target`) antes de pô-lo no caminho. Falta teste unitário de `LAST_ADMIN` (aberto). O `.aar` é regerado na próxima build do núcleo. | `core/users.go` |
| B9 | Aceito (o mutex põe em fila; travas não contornáveis). Recomendação de "escrita em andamento" compartilhada fica para a Fase 6 (lote). | — |
| Extra (testes) | **Corrigido.** Pior caso de tamanho do registro: `ActivityStore.fitting` corta as mais antigas para caber no teto de leitura, em vez de gravar arquivo que seria apagado inteiro. Teste `ActivityStoreTest.piorCasoDe2000EntradasCabeNoTetoDeLeitura` passa. | `security/ActivityStore.kt` |

Verificado: `assembleDebug`, `testDebugUnitTest` (519 testes, 0 falhas, 0 ignorados) e lint sem erros.
