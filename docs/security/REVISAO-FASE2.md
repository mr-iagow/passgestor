# Revisão de segurança · Fase 2 (F2-20)

Data: 27/12/2026 · Revisor: agente `seguranca` · Base: árvore de trabalho sem commit sobre `a0a514e` (branch `fase-1`).

## Resultado

**Nenhum achado grave. A Fase 2 não está bloqueada pela segurança.**
Há 1 achado de gravidade média (corrigir antes da Fase 3) e 9 de gravidade baixa. Das pendências da Fase 1, M1, M2, M3, B1, B4, B5, B6 e B7 foram corrigidas. B2 e B3 foram corrigidas em parte (o que resta é limitação documentada) e B8 continua pendente.

> **Rechecagem (27/12/2026):** B1, B2, B3, B4 e B7 foram resolvidos. M1 foi resolvido em parte na rechecagem e fechado em seguida com o complemento descrito em "M1 · complemento", no fim.

| # | Gravidade | Resumo |
|---|---|---|
| M1 | média | Com o app em segundo plano, o bloqueio encerra a sessão, mas usuários, grupos, `me()` e saúde ficam na memória (e na composição) até o app voltar para a frente |
| B1 | baixa | Na MFA, os segredos só são descartados quando o app volta para a frente, não quando acabam os 2 min |
| B2 | baixa | `expectExternal` não tem efeito hoje e seria perigoso com sessão aberta (o ticker só roda com o app à frente) |
| B3 | baixa | Um `save` interrompido deixa `key.bin` órfão até o próximo `save` |
| B4 | baixa | O cofre é apagado em falhas que podem ser transitórias (`UnrecoverableKeyException`, arquivo ilegível) |
| B5 | baixa | TLS: CAs desativadas pelo usuário continuam confiadas pelo Go (resto do B3 da Fase 1). A cadeia do servidor real precisa ser conferida no aparelho |
| B6 | baixa | Registro de chamadas: UUIDs no caminho (Fase 3) e registro que sobrevive à invalidação do cofre |
| B7 | baixa | Comentário desatualizado em `network_security_config.xml` |
| B8 | baixa | Build de depuração aceita `http://` em loopback e é `debuggable`: o aceite deve ser feito com o release |
| B9 | baixa | Integridade do build Gradle (B8 da Fase 1, pendente). `androidx.fragment` é usado sem estar declarado |

## Escopo revisado

- Núcleo Go: `core/core.go` (diff contra `a0a514e`), `core/phase2.go`, `core/calllog.go`, `core/roots.go`, testes `calllog_test.go`, `phase2_test.go`, `roots_test.go` e `m1_test.go`. Na `go-passbolt` v0.8.5: `GetPublicKey`, `EncryptMessageWithKey`, `VerifyServer`, `Logout`, `ClearCache`, `NewClient` (`CheckRedirect`) e as rotas usadas.
- `security/`: `Vault.kt`, `VaultFormat.kt`, `KeystoreKeys.kt` (inclui `AtomicFiles`), `BiometricAuth.kt`, `AutoLock.kt`, `CallLog.kt`, `CallLogRules.kt`, `SecureWindow.kt` e `res/values/strings_security.xml`.
- `data/`: `GoPassboltGateway.kt`, `PassboltGateway.kt`, `Health.kt`, `JsonExt.kt`, `CoreError.kt` e `ui/UiError.kt`.
- `ui/unlock/**` (`KeyVault`, `AwayTimer`, `UnlockViewModel`, `AccessViewModel`, `UnlockScreens`, `UnlockState`), `ui/login/**`, `ui/main/MainShell.kt`, `MainRepository.kt`, `SettingsScreens.kt`, `CallLogScreen.kt`, `ui/PassGestorContent.kt`, `MainActivity.kt` e `PassGestorApp.kt`.
- `AndroidManifest.xml`, `data_extraction_rules.xml`, `network_security_config.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `app/proguard-rules.pro` e `.gitignore`.
- Comandos de leitura: `go vet ./...` (sem avisos), `go mod verify` ("all modules verified"), `go mod tidy -diff` (sem diferença), `go list -m all` (79 módulos), `GOOS=android go list -deps`, `go test -short ./...` (ok), `git diff a0a514e`, `git grep` no histórico inteiro e buscas com grep. Também conferi que `core.aar` foi gerado depois da última alteração no Go (04:28 contra 04:27). O Gradle não foi executado, como pedido.

## Situação das pendências da Fase 1

| Item | Situação | Onde |
|---|---|---|
| M1 impressão digital × chave do desafio | **Corrigido**: a chave é buscada uma vez e o desafio é cifrado com ela. Há teste em que a chave muda entre as duas buscas | `core/core.go:101-116`, `core/m1_test.go:96` |
| M2 `http://` em loopback | **Corrigido no app**: só `https://` com host; loopback só com `BuildConfig.DEBUG`, no primeiro acesso e no desbloqueio. O núcleo ainda aceita loopback, o que é aceitável | `LoginViewModel.kt:300-311,453-467`, `UnlockViewModel.kt:226` |
| M3 dado da empresa | **Corrigido**: nenhuma ocorrência na árvore nem no histórico (`git grep` em todos os commits) | (nenhum arquivo) |
| B1 corridas no gateway | **Corrigido**: a geração é lida na entrada, e "conferir + gravar" e `clear()` ficam sob o mesmo `lock` | `GoPassboltGateway.kt:61-121,181-189` |
| B2 chave aberta no Go | **Parcial**: `Session.Close()` limpa os caches e solta a chave. Toda sessão descartada recebe `close()` sob o mutex. Zerar a chave sem o `Logout` HTTP continua impossível (limitação documentada) | `core/core.go:176-188`, `GoPassboltGateway.kt:66-73,101,193` |
| B3 loja de CAs | **Parcial**: o APEX do Conscrypt é lido primeiro e o `/system` fica como alternativa. Ver B5 | `core/roots.go:22-41` |
| B4 autofill | **Corrigido no código**: `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` na raiz. Falta conferir no aparelho (F2-05 item 13) | `MainActivity.kt:34` |
| B5 logout só com `isFinishing` | **Corrigido**: `!isChangingConfigurations` com `lockNow()` | `MainActivity.kt:79-84` |
| B6 `.gitignore` | **Corrigido** (faltam só `*.pgp` e `*.apk`/`*.aab` fora de `build/`, opcionais) | `.gitignore:16-27` |
| B7 `go mod tidy` | **Corrigido** | `core/go.mod` |
| B8 integridade do Gradle | **Pendente** (ver B9) | `gradle/wrapper/`, `app/proguard-rules.pro:6-10` |

## Respostas às 10 perguntas

### 1. Cofre
- **Chaves do Keystore** (`KeystoreKeys.kt:66-91`): AES-256/GCM, sem padding, com `setRandomizedEncryptionRequired(true)` (o IV vem do Keystore) e não exportáveis.
  - `pg.passphrase`: `setUserAuthenticationRequired(true)`, `setInvalidatedByBiometricEnrollment(true)` e, no API 30+, `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` (biometria forte a cada uso, sem PIN). No API 26-29 usa `ValidityDuration(-1)` (por uso).
  - StrongBox é tentado primeiro (`setIsStrongBoxBacked`). Se der `StrongBoxUnavailableException` ou `ProviderException`, a chave é apagada e gerada no TEE.
  - `setUnlockedDeviceRequired(true)` vale para as três chaves no API 28+.
  - `pg.key` e `pg.calllog` não exigem autenticação; `pg.calllog` também não usa StrongBox.
  - **OK.**
- **AAD** (`VaultFormat.kt:60-63`): `passgestor/vault/v1 ␀ finalidade ␀ URL ␀ impressão digital`. A passphrase usa URL e impressão digital; a chave usa só a URL e leva a impressão digital **dentro** do texto cifrado (`KeyPayload`, `VaultFormat.kt:71-108`). Trocar a URL ou a impressão digital nas preferências gera falha de tag GCM, o cofre é apagado e o resultado é `Invalidated` (`Vault.kt:235-238,353-357,363-365`). A finalidade no AAD impede usar um arquivo no lugar do outro. **OK.**
- **Impressão digital autenticada:** `Secrets.fingerprint` e `KeyBundle.fingerprint` vêm do blob (`Vault.kt:246,359`), e `decryptKey` exige que seja igual à das preferências. **OK.**
- **Gravação atômica** (`KeystoreKeys.kt:105-122`): temporário, `fsync`, `ATOMIC_MOVE` e o temporário apagado no `finally`. O diretório não recebe `fsync` (aceitável).
- **Ordem do `save`** (`Vault.kt:117-206`): `wipe` → chave `pg.key` → `key.bin` → chave `pg.passphrase` → prompt → `passphrase.bin` → preferências com `commit()` por **último**. `account()` só devolve a conta com preferências na versão certa **e** os dois arquivos presentes (`Vault.kt:98-110`). Em cancelamento, erro ou `CancellationException`, `wipeLocked()` roda. Não há cofre utilizável pela metade. O único resto possível é um arquivo órfão se o processo morrer no meio (B3).
- **`wipe`** (`Vault.kt:281-292`): apaga os dois arquivos e os temporários, faz `prefs.clear().commit()` e apaga as entradas `pg.passphrase` e `pg.key`. Não lança e é idempotente. Não mexe no `CallLog` (de propósito, ver 8). **OK.**
- **`KeyPermanentlyInvalidatedException`**: é tratada no `init` da cifra (`Vault.kt:313-315`), no `doFinal` e em `decryptKey`, sempre com `wipe` e `Invalidated`. Entrada ausente no Keystore também dá `Invalidated` (`Vault.kt:307-310`). **OK** (ressalva em B4).
- **Passphrase decifrada sem biometria? Não.** O único `doFinal` de `passphrase.bin` usa a cifra devolvida em `onAuthenticationSucceeded` via `CryptoObject` (`BiometricAuth.kt:193-195`, `Vault.kt:219-229`), e o Keystore exige autenticação por uso. O caminho "Usar passphrase" não decifra a passphrase guardada: o usuário digita a dele e só `key.bin` é lido (`UnlockViewModel.kt:127-150`).
- **`pg.key` sem autenticação: aceitável.** O `.asc` do Passbolt já é cifrado pelo OpenPGP com a passphrase, então `key.bin` tem duas camadas: OpenPGP e Keystore, ligado ao aparelho e ao app. Um atacante precisaria executar código como o app (ou ter root) **e** quebrar a passphrase offline, o mesmo risco do `.asc` que o usuário já teve em Downloads. Ganho em troca: o caminho da passphrase funciona com a biometria indisponível ou bloqueada.

### 2. Segredos em memória
- `Secrets` é fechado logo depois de copiar os campos (`UnlockViewModel.kt:101-103`, `use {}`). A passphrase digitada no Desbloqueio vai como `CharArray` e é zerada no `finally` (`UnlockViewModel.kt:146-148`). O campo é limpo com `clearText()` (`UnlockScreens.kt:468-473`). Em `save`, os buffers intermediários são zerados (`Vault.kt:144-147,194-196`, `SecretText`).
- **Conversões para `String` (inevitáveis, registradas):**
  - `String(passphrase)` antes do gateway (`UnlockViewModel.kt:102,138`).
  - O gateway guarda a `String` (`GoPassboltGateway.kt:58,76-78`) até o login dar certo (`:108-109`) ou até `clear()`.
  - O Go recebe `string` (`core/core.go:53`).
  - No primeiro acesso, a passphrase passa por `TextFieldState` e pelo `LoginUiState.passphrase` (`String`, como na Fase 1) e vira `CharArray` só para o `save` (`LoginViewModel.kt:360`, zerada em `dropSecrets`).
  - A chave armada é sempre `String`.
- **Nada em `rememberSaveable`/`SavedStateHandle`:** o único `rememberSaveable` é um booleano de diálogo (`SettingsScreens.kt:90`). Os campos de passphrase usam `remember` (`LoginScreens.kt:101`, `UnlockScreens.kt:462`).
- **Nada em log:** sem `Log.*`, `println` ou `printStackTrace`. No Go não há `fmt.Print` nem `Debug`.
- **`toString` mascarado:** `Secrets`, `KeyBundle`, `VaultResult.Ok`, `KeyPayload.Unpacked`, `LoginUiState` e `UnlockUiState`.
- **Exceção exibida:** `VaultResult.Error` não tem detalhe, e o `errString` do BiometricPrompt é descartado (`BiometricAuth.kt:206-209`). `UiError.detail` mostra o texto do núcleo/servidor, que não contém segredo (as mensagens de `NewSession` são fixas).

### 3. Desbloqueio
- **A impressão digital usada é sempre a do cofre:** `prepareAndLogin` recebe a de `Secrets`/`KeyBundle`, compara (`UnlockViewModel.kt:238`) e passa ao `login`. O núcleo compara de novo e cifra o desafio com a mesma chave (M1). `UnlockStep.Mfa` guarda a do cofre. `StoredAccount.fingerprint` é só para exibir.
- **Divergência:** `gateway.clear()`, depois `ServerChanged(stored, received)` e o `login` não é chamado (`UnlockViewModel.kt:238-245`). A tela só oferece "Sair e apagar chave" e "Voltar". **OK.**
- **3 falhas:** `FailureCounter(3)` fecha o prompt com `TooManyFailures` (`BiometricAuth.kt:198-204`). `ERROR_LOCKOUT`/`LOCKOUT_PERMANENT` dá `LockedOut`. Os dois casos levam ao campo de passphrase (`UnlockViewModel.kt:107-109`).
- **`Invalidated`:** o cofre já foi apagado, vem `VaultGone(true)` e a tela vai para "Configurar este aparelho" com o aviso de biometria alterada (`AccessViewModel.kt:168-171`). **OK.**
- **"Tentar novamente"** depois de servidor inacessível pede a biometria de novo, e `gateway.clear()` roda em toda falha (`UnlockViewModel.kt:292-309`). **OK.**

### 4. AutoLock e AwayTimer
- **ON_STOP do processo trava** (`AutoLock.kt:48-54,78-88`). `AccessViewModel` reage em `viewModelScope` (roda mesmo em segundo plano): `endSession()` → `gateway.logout()` (descarta a sessão na hora, e a rede vem depois) → `close` → rota `Busy` → Desbloqueio ou Setup (`AccessViewModel.kt:191-217`). Fechar a atividade sem troca de configuração também trava e faz logout (`MainActivity.kt:79-84`).
- **Inatividade de 2 min:** ticker de 5 s com `elapsedRealtime`, ativo enquanto o processo está `STARTED` (`PassGestorApp.kt:50-54`, `AutoLock.kt:122-130`). Bloqueia entre 120 e 125 s. **OK.**
- **"Bloquear agora"** chama `autoLock.lockNow()` (`AccessViewModel.kt:91-93`, `SettingsScreens.kt:123`, `ActionsScreen.kt:97`). **OK.**
- **Dados da área logada:** o `MainShell` usa um `ViewModelStore` próprio, que é limpo no `onDispose` (`MainShell.kt:94-106`). `MainRepository.onCleared()` zera tudo (`MainRepository.kt:105-117`). Não há pilha de navegação, então "Voltar" não mostra dados. **Porém**, com o app em segundo plano a rota é coletada com `collectAsStateWithLifecycle` (`PassGestorContent.kt:34`) e o `MainShell` só sai de composição quando o app volta para a frente. Ver **M1**.
- **`expectExternal` e os 2 min na MFA, confirmação pedida pelo dev-android A.** **Aceito o comportamento, com as condições abaixo.**
  - Antes do login o `AutoLock` está sempre travado (`AccessViewModel.kt:79`, e só `openSession`/"Ativar biometria" destravam). Por isso `expectExternal()` (`LoginScreens.kt:114,134`, `UnlockScreens.kt:121`) **não tem efeito**: `onProcessStop` só concede tolerância com `!_locked.value` (`AutoLock.kt:82`). Quem garante os 2 min é o `AwayTimer` dos ViewModels (`LoginViewModel.kt:241-248`, `UnlockViewModel.kt:184-191`): na volta depois de mais de 120 s, `onBackToSetup`/`onBack` chama `gateway.clear()`.
  - Nesse intervalo **não existe sessão autenticada nem dado do servidor**. Ficam na memória a chave e a passphrase (no gateway e, no primeiro acesso, no ViewModel), e a tela mostra só o campo do código. `FLAG_SECURE` mantém a miniatura dos recentes em branco. Tolerância de 2 min: aceitável.
  - Condições: (a) descartar os segredos também quando o prazo vencer sem o app voltar (B1); (b) nunca usar `expectExternal` com sessão aberta sem antes corrigir B2. O que já está certo: `unlocked()` desarma a tolerância, então ela não vaza do MFA para a sessão (`AutoLock.kt:114-119`).

### 5. Registro de chamadas
- **Núcleo** (`core/calllog.go:70-89`): registra só `at`, `method`, `req.URL.Path`, `status`, `durationMs` e `outcome`. Não registra host, query, fragmento, cabeçalho, cookie ou corpo. Cada salto de redirecionamento conta (a `go-passbolt` recusa outro host). O buffer é circular com 1000 entradas, sob mutex. Há teste com query, cookie e corpo (`calllog_test.go:84`).
- **App** (`CallLogRules.kt:31-85`): revalida tudo. Método só em `A-Z`, `outcome` só em `a-z_`; caminho começa com `/`, é cortado em `?`/`#`, sem controle nem espaço e com até 512 caracteres; status entre 0 e 999; duração até 24 h. Entrada inválida é ignorada sem derrubar o lote. **OK.**
- **Cifragem em envelope** (`CallLog.kt:102-170`): `pg.calllog` (Keystore, sem autenticação) cifra uma DEK aleatória de 256 bits (`dek.bin`), e a DEK cifra o registro com AES-GCM, IV aleatório de 96 bits a cada gravação e AAD fixo por finalidade. Arquivos em `noBackupFilesDir/calllog`, gravação atômica. **OK.**
- **Retenção:** `purgeExpired()` ao abrir o app (`PassGestorApp.kt:56`), `prune` em todo `append` e `list`; teto de 20 000 entradas. **OK.**
- **`clear()`:** apaga `log.bin`, `dek.bin` e a entrada do Keystore e zera a DEK na memória. No logoff vem depois do aviso e espera as gravações pendentes (`PassGestorApp.kt:59-62`, `AccessViewModel.kt:117-137`). **OK.**
- **Arquivo corrompido:** formato inválido, tag GCM inválida ou DEK ausente/inválida apagam o registro em silêncio (é só histórico). Falha transitória do Keystore descarta só o lote novo, sem apagar o arquivo (`CallLog.kt:87-100`). **OK.**
- **UUIDs no caminho:** as rotas da Fase 2 (`/users.json`, `/groups.json`, `/users/me.json`, `/auth/*`, `/mfa/verify/totp.json`, `/healthcheck.json`) **não têm UUID**. Eles aparecem na Fase 3 (`/users/{id}.json`, `/mfa/setup/{id}.json`, `/groups/{id}.json`). Um UUID do Passbolt é **dado pessoal pseudonimizado** pela LGPD, porque o servidor o liga a uma pessoa. Fica no aparelho do próprio admin, cifrado, por 90 dias e é apagado no logoff, então o risco é baixo. Recomendação em B6.

### 6. healthCheck
`mapHealth` (`core/phase2.go:153-225`) lê **só** as chaves booleanas da tabela `healthChecks`. `errorMessage` do SMTP é só testado se está vazio, e o texto nunca é copiado. `details` contém só nomes da tabela (por exemplo, `"warn: notSelfSigned"`). `checkedAt` usa a hora local do aparelho em UTC. A seção `info` (caminhos, URLs, configuração) e qualquer texto livre são ignorados, e o corpo cru não sai de `HealthCheck`. Em 403/404/formato inesperado o código é `HEALTH_UNAVAILABLE`, e 401 e erros de rede ficam sem código. No Kotlin, `parseHealth` só mapeia níveis. Há teste específico (`phase2_test.go:179`). **Nada sensível vaza.**

### 7. TLS (`core/roots.go`)
- Carrega o primeiro diretório com pelo menos um certificado PEM: `/apex/com.android.conscrypt/cacerts` (Android 14+, atualizado pelo Google Play) e, se não houver, `/system/etc/security/cacerts`.
- O transporte é um clone do `DefaultTransport` com `TLSClientConfig{RootCAs: pool}`, então valem a verificação de cadeia e nome, TLS ≥ 1.2 e HTTP/2.
- **Nenhum `InsecureSkipVerify`** (o teste confere, `roots_test.go:120`).
- Se nenhum diretório carregar, o Go cai nas próprias raízes do sistema, que no Android leem o mesmo `/system`. Sem raiz nenhuma, todo TLS falha (falha fechada, e `x509roots/fallback` não está no binário).
- **Sem confiar em CAs do usuário:** é o mesmo padrão do Android 7+ para apps. Um proxy corporativo com CA própria instalada pelo usuário passaria a dar "Certificado inválido", sem opção de ignorar. Com Let's Encrypt não há efeito, mas ver B5 sobre a cadeia YE1.

### 8. Logoff
- Sequência (`AccessViewModel.kt:108-137`): rota `Busy` + `lockNow` → `gateway.logout()` (descarta a sessão na hora e espera a rede por até 5 s) → `unlock.reset()` → `vault.wipe()` → `callLog.clear()` (depois das gravações pendentes; se o logout terminar mais tarde, apaga de novo) → Setup. Tudo em `NonCancellable`. **OK.**
- **O que sobra no aparelho:**
  - `shared_prefs/pg.prefs` com o tema (não é segredo, mantido de propósito).
  - `shared_prefs/pg.account.xml` vazio.
  - Diretórios vazios `no_backup/vault` e `no_backup/calllog`.
  - Fora do app, o `.asc` em Downloads, se o usuário não apagou.
  - Nenhuma entrada no Keystore (`pg.passphrase`, `pg.key` e `pg.calllog` apagadas).
  - Na memória, `String`s e a chave aberta no Go até o GC ou o fim do processo.
  - Na URL do Setup fica o último servidor (só na memória).

### 9. Manifesto e backup
- `allowBackup="false"` e `fullBackupContent="false"`. `dataExtractionRules` exclui `root`, `file`, `database`, `sharedpref` e `external` tanto em `cloud-backup` quanto em `device-transfer`, o que é necessário porque no Android 12+ a transferência entre aparelhos ignora `allowBackup`. `pg.account` e `pg.prefs` estão no domínio `sharedpref` (excluído). `noBackupFilesDir` já fica fora de backup e de transferência. Mesmo que algum arquivo fosse copiado, as chaves do Keystore não migram. **OK.**
- `FLAG_SECURE` antes de `setContent` e `setRecentsScreenshotEnabled(false)` (`MainActivity.kt:28`, `SecureWindow.kt`). Os diálogos do Compose (`AlertDialog` em `CallLogScreen`, `SettingsScreens`, `UnlockScreens`) não usam `DialogProperties` próprio e herdam o `FLAG_SECURE`.
- **BiometricPrompt:** no API 29+ a janela é da SystemUI, e `FLAG_SECURE` não se aplica nem é necessário (mostra só título e subtítulo fixos). No API 26-28 (`minSdk 26`) o `androidx.biometric` usa um `DialogFragment` do próprio app sem `FLAG_SECURE`, com o mesmo conteúdo não sensível. Não é achado.
- Permissões: `INTERNET` no manifesto. A biometria acrescenta `USE_BIOMETRIC`/`USE_FINGERPRINT` no manifesto final. `lifecycle-process` acrescenta o `androidx.startup.InitializationProvider` (`exported=false`). Nenhum componente exportado novo.

### 10. Dependências novas
**Gradle** (versões fixas em `libs.versions.toml`):

| Dependência | Versão | Licença | Rede |
|---|---|---|---|
| `androidx.biometric:biometric` | 1.4.0 (POM no cache: Apache-2.0) | Apache-2.0 | não |
| `androidx.lifecycle:lifecycle-process` | 2.11.1 (`lifecycle`) | Apache-2.0 | não |
| Transitivas do biometric | `androidx.fragment` 1.6.2+ (resolvido 1.8.9 no cache), `appcompat` 1.2.0+, `core`, `annotation`, `lifecycle-*` e `jspecify` 1.0.0 | Apache-2.0 | não |

Nenhuma dependência fala com a internet e nenhuma traz telemetria. A pilha de rede continua sendo só o Go (seção 8.5).

**Go:** `go.mod`/`go.sum` sem mudança desde `a0a514e`; `google/uuid` v1.6.0 virou direta (usada na correção de M1). Os módulos ligados ao binário Android são os mesmos da Fase 1: `go-passbolt` v0.8.5, `gopenpgp/v3` v3.5.2, `go-crypto` v1.5.2, `circl` v1.6.5, `go-querystring` v1.2.0, `uuid` v1.6.0, `x/crypto` v0.62.0 e `x/sys` v0.51.0. `santhosh-tekuri/jsonschema/v6` e `x/text` aparecem no `go.mod` como indiretas, mas não entram no binário. `go mod verify` passou e `tidy -diff` está limpo.

## Achados

### M1 · média · Dados da área logada continuam na memória depois do bloqueio em segundo plano
`PassGestorContent.kt:34` coleta `access.route` com `collectAsStateWithLifecycle()`, que para de coletar abaixo de `STARTED`. Quando o bloqueio vem do ON_STOP (Home, tela apagada, troca de app), o `AccessViewModel` muda a rota para `Busy`/Desbloqueio e o gateway encerra a sessão, mas a composição só percebe ao voltar para a frente. Até lá, o `MainShell` continua composto, o `onDispose` (`MainShell.kt:102-106`) não roda e o `MainRepository` mantém usuários, e-mails, grupos e saúde no heap por tempo indeterminado. Isso contraria F2-06 item 2 ("apaga usuários, grupos, saúde e `me()` da memória"). Há ainda um risco, não confirmado, de um quadro com dados antigos aparecer na volta, antes da recomposição. Para explorar é preciso acessar a memória do processo (root ou build `debuggable`) ou ver esse quadro.
**Recomendação (dev-android):** apagar os dados quando a sessão acabar, sem depender da composição. Uma opção é coletar a rota com `collectAsState()` (sem lifecycle). Outra, mais robusta, é o `AccessViewModel` expor um evento de "sessão encerrada" que o `ShellStoreHolder` observe para chamar `clear()` na hora. Teste na JVM: `lockNow()` com o lifecycle em `CREATED` limpa o repositório. No aparelho: Home e voltar não podem mostrar o Painel em nenhum quadro.

### B1 · baixa · Segredos da MFA só são descartados na volta
`LoginViewModel.kt:241-248` e `UnlockViewModel.kt:184-191`: o `AwayTimer` só é conferido no ON_START. Se o usuário sai na tela de MFA e não volta, a chave, a passphrase (`String` no gateway) e, no primeiro acesso, `armoredKey` e `LoginUiState.passphrase` ficam na memória até o processo morrer.
**Recomendação:** no ON_STOP da MFA, agendar no `viewModelScope` um `delay(grace)` que chame `onBack()`/`onBackToSetup()`, cancelado no ON_START. O comportamento visível continua igual.

### B2 · baixa · `expectExternal` sem efeito e perigoso com sessão aberta
`AutoLock.kt:82` concede tolerância só destravado, mas todas as chamadas (`LoginScreens.kt:114,134`, `UnlockScreens.kt:121`) acontecem com o app travado, então não fazem nada. Se algum dia for chamado com sessão aberta, `onProcessStop` não trava. O ticker só roda com o processo `STARTED` (`PassGestorApp.kt:50-54`), então nada trava no prazo e a sessão ficaria viva em segundo plano até o app voltar.
**Recomendação:** remover as chamadas (o `AwayTimer` já cobre a MFA) ou, se forem mantidas, agendar `lockNow()` para `awayDeadline` num escopo que rode em segundo plano. Documentar em `AutoLock` que a tolerância não pode valer com sessão aberta sem esse agendamento.

### B3 · baixa · Arquivo órfão quando o `save` é interrompido
`Vault.kt:131-150`: `key.bin` é gravado antes do prompt. Se o processo morrer durante o prompt, ele fica em disco (cifrado pelo Keystore e pela passphrase do OpenPGP) com `pg.key` no Keystore e sem preferências. `account()` devolve `null` e o app vai ao Setup, onde não existe "Sair e apagar". O órfão só some no próximo `save`.
**Recomendação:** ao abrir o app, se `account() == null`, chamar `vault.wipe()`. Isso é barato e idempotente.

### B4 · baixa · Cofre apagado em falha que pode ser transitória
`Vault.kt:316-318,369-371` (`UnrecoverableKeyException`) e `Vault.kt:301-304,335-338` (arquivo ausente ou maior que o limite) apagam o cofre e devolvem `Invalidated`. Em alguns aparelhos o Keystore lança `UnrecoverableKeyException` por falha momentânea, e o usuário teria de importar o `.asc` de novo, que já deveria ter apagado. É um problema de disponibilidade, não de confidencialidade.
**Recomendação:** apagar só em `KeyPermanentlyInvalidatedException`, falha de tag GCM e entrada ausente no Keystore. Nos outros casos, devolver `Error`, que já oferece "Usar passphrase" e "Sair e apagar chave".

### B5 · baixa · TLS: CAs desativadas pelo usuário e cadeia do servidor real
- `core/roots.go:19-25`: uma CA do sistema desativada em Ajustes continua confiada pelo Go. Risco residual pequeno, documentado.
- O certificado do servidor é emitido pela intermediária **YE1** (hierarquia nova do Let's Encrypt). O Go não busca intermediárias por AIA, então a confiança depende do servidor enviar a cadeia completa e da raiz correspondente (ou da raiz da assinatura cruzada) estar no diretório carregado. É justamente o APEX que traz as raízes novas no Android 14+. No `/system` de aparelhos mais antigos (`minSdk 26`) a raiz pode faltar e dar "Certificado inválido" (falha fechada, segura).
**Recomendação:** conferir no S25 contra o servidor real, como já pede F2-18 item 6, e anotar o resultado. Se um dia for preciso respeitar as CAs desativadas, passar ao Go um `VerifyPeerCertificate` que chame o `X509TrustManager` do Android.

### B6 · baixa · Registro de chamadas: UUIDs e vínculo com a conta
- `core/calllog.go:76` grava `req.URL.Path` inteiro. Na Fase 3 isso inclui UUIDs de usuários e grupos (dado pessoal pseudonimizado). **Recomendação (Fase 3):** normalizar no núcleo para o modelo da rota (`/users/{id}.json`), já que a Atividade (F3-05) registra quem foi afetado. Se os IDs forem mantidos, citá-los na política de privacidade e nunca incluí-los em exportação CSV sem aviso.
- `CallLog.kt:25`: o registro não é apagado em `Vault.wipe()`, de propósito para o logoff. Por isso ele sobrevive a `Invalidated` (biometria alterada) e a sessões sem cofre ("Agora não"). Não contém segredo e a retenção continua valendo. **Recomendação:** documentar ou apagar também no `Invalidated`.

### B7 · baixa · Comentário desatualizado na NSC
`network_security_config.xml:2-4` diz que o Go usa `/system/etc/security/cacerts`. Hoje ele lê primeiro o APEX (`core/roots.go`). **Recomendação:** corrigir o comentário.

### B8 · baixa · Build de depuração não serve para o uso diário
Com `BuildConfig.DEBUG`, `http://localhost`/`127.0.0.1`/`::1` é aceito (`LoginViewModel.kt:48`, `UnlockViewModel.kt:42`, permitindo o cenário do M2 da Fase 1), e o APK é `debuggable` (`run-as`, despejo de memória). **Recomendação:** fazer o roteiro de aceite e o uso diário com o build release (minificado, não `debuggable`), assinado com keystore fora do Git.

### B9 · baixa · Integridade do build
- Continua sem `gradle/verification-metadata.xml` e sem conferência do `gradle-wrapper.jar` (B8 da Fase 1). `proguard-rules.pro:6-10` ainda remove só `Log.v/d/i`.
- `MainActivity` usa `androidx.fragment.app.FragmentActivity`, mas `androidx.fragment` só chega como transitiva do biometric. **Recomendação:** declarar `androidx.fragment` com versão fixa e ativar a verificação de dependências antes de publicar (Fase 5/6).

## Pendências (não cobradas como achado)

1. **No aparelho (F2-19):** autofill não oferece salvar a passphrase (B4 da Fase 1), digital nova apaga o cofre, `adb shell bmgr`/Smart Switch não leva nada, conteúdo ilegível em `no_backup/`, cadeia TLS do servidor real (B5), Home e voltar sem quadro com dados (M1), tela apagada bloqueia.
2. **Fase 3:** ao desligar o somente leitura, manter as confirmações da seção 8.7 e as travas de própria conta e último admin (já no núcleo). Corrigir M1 antes disso. Decidir B6 antes das rotas com UUID.
3. Herdado da Fase 1: revisão por outra pessoa antes do primeiro release, `SECURITY.md`, conferência das imagens de `mockup/telas/` e distribuição só do release assinado.

## Rechecagem (27/12/2026)

Leitura do código depois das correções. Não rodei testes nem Gradle; os devs informaram 344 testes passando e lint limpo. Nenhum servidor foi acessado e nenhum arquivo de chave foi aberto.

**Veredito:** nenhum achado grave, então a Fase 2 continua **sem bloqueio**. B1, B2, B3, B4 e B7 estão **resolvidos**. M1 está **resolvido em parte** e continua pendente, com gravidade média: precisa ser fechado antes da Fase 3.

| # | Situação | Onde |
|---|---|---|
| M1 | **Resolvido** (complemento do orquestrador, ver "M1 · complemento") | `MainShell.kt:157-164,280`, `CallLogViewModel.kt`, `UsersViewModel.kt` |
| B1 | **Resolvido** | `LoginViewModel.kt:258-284,306-320`, `UnlockViewModel.kt:197-219` |
| B2 | **Resolvido** | `MainActivity.kt:65-68` |
| B3 | **Resolvido** | `PassGestorApp.kt:48`, `Vault.kt:296-304` |
| B4 | **Resolvido** | `Vault.kt:239-247,338-357,359-433` |
| B7 | **Resolvido** | `network_security_config.xml:2-5` |
| Extra: cancelamento no `unlock` | **OK** | `Vault.kt:224-263` |
| Extra: segundo `clearCallLog` | **OK** | `AccessViewModel.kt:99-104,147-160` |

### M1 · parcial
- **O que ficou certo:**
  - `PassGestorContent.kt:36` usa `collectAsState()`, então a rota muda mesmo em segundo plano e o primeiro quadro na volta já é Busy/Desbloqueio.
  - `endSession()` e `onSignOut()` põem a rota em `Busy` **antes** de `closed()` (`AccessViewModel.kt:241-258,126-131`), e `closed()` não deixa exceção interromper o bloqueio.
  - `onSessionClosed` roda na thread principal: o escopo é `Dispatchers.Main.immediate`, `onLocked` vem do `collect` nesse escopo e os outros caminhos são chamados pela UI. Não há `ViewModelStore.clear()` fora da main.
  - `ShellStoreHolder.clear()` (`MainShell.kt:135-139`) chama `onCleared` dos ViewModels da área logada, e `MainRepository.onCleared()` faz `wipe()`. O `onDispose` do `MainShell` limpa de novo, o que é idempotente.
  - `AccessViewModel` e `ShellStoreHolder` ficam no mesmo store da Activity, então não há vazamento entre eles.
- **O que falta:**
  - `MainShellContent` coleta os dados com `collectAsStateWithLifecycle()` (`MainShell.kt:158-163`, e `:280` para o registro). Abaixo de `STARTED` essa coleta para, e o `State` guardado na composição mantém o último valor.
  - Com a recomposição pausada em segundo plano (o recompositor da janela pausa o relógio de quadros no ON_STOP), o `MainShell` só sai de composição quando o app volta. Até lá, as listas de usuários e grupos, o `me()`, a saúde, o `UsersUiState` e as entradas do registro continuam referenciadas pela composição, mesmo depois de o repositório ter sido zerado.
  - Na prática, o risco de memória do M1 (os mesmos objetos `List`) continua. O risco de aparecer um quadro com dados está resolvido.
- **Recomendação (dev-android):** em `MainShellContent`, coletar os fluxos de dados (`users`, `groups`, `me`, `health`, `usersVm.state`, `callLogVm.state`) com `collectAsState()`. O `produceState` roda no contexto de efeitos, que continua despachando em segundo plano, e passa a gravar os valores vazios do `wipe()`. Teste: com o lifecycle em `CREATED`, `lockNow()` deve deixar vazios o repositório e os estados lidos pela composição. Conferir também no aparelho com despejo de heap do build de depuração (F2-19).

### B1 · resolvido
- No ON_STOP com a MFA na tela, `awayJob` agenda `delay(grace + 1)`. Ao vencer, o login chama `reset(null)` (que limpa o campo, a chave armada, os pendentes e o gateway), e o Desbloqueio chama `onBack()` (que limpa o gateway).
- O ON_START cancela o job e confere o prazo com `elapsedRealtime`, o que cobre o aparelho em sono profundo, quando o `delay` não anda.
- Quando o próprio job chama `reset`/`onBack`, ele se cancela, mas o resto da função não suspende e termina normalmente.
- **`TextFieldState` no ViewModel:** não guarda `Context` nem `View`, então não prende a Activity, e não vai para o `Bundle`. É limpo em `reset`, `onBackFromBiometric` e no sucesso do login (`LoginViewModel.kt:245,310,405`).
  - Observação sem gravidade: `onCleared()` não chama `field?.clearText()`. Pode ser incluído por consistência.
- **Resíduo aceito:** com o aparelho em sono profundo e o app fora, o descarte espera o aparelho acordar ou o app voltar.

### B2 · resolvido
- `expectExternal` só é chamado com `autoLock.locked == true` (`MainActivity.kt:68`).
- Mesmo que fosse armado, `onProcessStop` trava quando o app está travado, e `unlocked()` desarma a tolerância. Ela não chega a valer com sessão aberta.
- O kdoc de `AutoLock.expectExternal` ainda não cita essa restrição (só o comentário da `MainActivity` cita). Recomendo acrescentar uma linha, sem gravidade.

### B3 · resolvido
- `sweepIncomplete()` roda em `Application.onCreate`. Usa `tryLock`, então não interfere em um `save` em curso, e não lança. Só apaga quando `account() == null`.
- Observação para o futuro: `account()` devolve `null` quando a versão das preferências é diferente. Se `PREFS_VERSION` subir sem migração, o cofre será apagado ao abrir o app. Isso é seguro (falha fechada), mas obriga a importar a chave de novo, então a migração precisa vir antes da varredura.

### B4 · resolvido, sem brecha de uso de cofre adulterado
- `permanentFailure` percorre até 8 causas atrás de `KeyPermanentlyInvalidatedException` ou `AEADBadTagException`.
- O cofre é apagado quando:
  - há formato inválido, arquivo vazio ou maior que o limite;
  - a entrada não existe no Keystore;
  - a impressão digital diverge;
  - a tag GCM falha.
- `UnrecoverableKeyException` sem essa causa, erro de IO e arquivo ausente na hora da leitura devolvem `Error`.
- **Cofre adulterado nunca é usado.** O GCM não libera o texto claro sem a tag válida. O Keystore do Android converte `KM_ERROR_VERIFICATION_FAILED` em `AEADBadTagException`, e se algum aparelho entregar outra exceção, o pior caso é `Error` com o cofre mantido, ainda sem decifrar nada. A impressão digital continua sendo conferida dentro do texto autenticado.

### Extras
- **Cancelamento no `unlock`:** `produced?.close()` no `CancellationException` zera a passphrase se o `withContext` terminar e o chamador já tiver sido cancelado. No caminho normal, `UnlockViewModel` fecha com `use {}`. **OK.**
- **Logout lento:** o token de geração impede que o segundo apagamento leve as chamadas de uma tentativa nova, já que `loading` no login zera o token. Se o ViewModel for destruído antes, o segundo apagamento não acontece, e pode sobrar no registro a entrada `POST /auth/logout`, sem segredo, até a retenção. Aceitável.

### Conferências gerais
- Nenhum `Log.*`, `println` ou `printStackTrace` no código do app.
- Nenhum arquivo de chave, keystore ou `local.properties` entre os alterados. `local.properties` está no `.gitignore`.

### M1 · complemento (27/12/2026, orquestrador)
- `MainShellContent` passou a coletar todos os fluxos com `collectAsState()` (`MainShell.kt:157-164` e `:280`); o import de `collectAsStateWithLifecycle` saiu do arquivo.
- `CallLogViewModel.onCleared()` e `UsersViewModel.onCleared()` agora voltam o estado ao vazio, como o `MainRepository.wipe()`. Assim, ao limpar o `ShellStoreHolder` no bloqueio, os `State` da composição recebem os valores vazios mesmo em segundo plano.
- Observação do B1 atendida: `LoginViewModel.onCleared()` chama `field?.clearText()` e solta o campo.
- Verificado: `assembleDebug`, `testDebugUnitTest` (344 testes, 0 falhas) e lint sem erros. Falta a conferência no aparelho com despejo de heap prevista em F2-19.
