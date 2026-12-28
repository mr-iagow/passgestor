# Contrato núcleo Go ↔ app Android

Mantido pelo orquestrador. Mudou aqui, os agentes afetados são avisados.

## 1. Empacotamento
- `core/` → `app/libs/core.aar` por `scripts/build-core.ps1` (`gomobile bind -target=android/arm64,android/amd64 -androidapi 26 -javapkg app.passgestor`).
- Classes Java geradas: `app.passgestor.core.Core` (`newSession`) e `app.passgestor.core.Session`.
- `gomobile` e `gobind` estão fixados como `tool` no `core/go.mod`.

## 2. API Go exposta (seção 20)
| Chamada | Retorno | Observação |
|---|---|---|
| `Core.newSession(url, chave, passphrase)` | `Session` | Só abre a chave, sem rede. Começa em somente leitura. |
| `serverFingerprint()` | `String` | Impressão digital da chave do servidor (40 hex). |
| `login(fingerprint, totp)` | — | `totp` vazio na primeira tentativa. |
| `listUsers()` | JSON `[User]` | |
| `listGroups()` | JSON `[Group]` | Fase 2 |
| `listRoles()` | JSON `[String]` | Fase 3 |
| `setReadOnly(bool)` | — | Fica `true` até a Fase 3. |
| `logout()` | — | A `Session` não é reutilizável depois. |
| `close()` | — | Descarta o cliente sem rede (limpa caches da biblioteca e solta a chave). Chamar sempre depois de `logout()`, mesmo se ele falhar, e nas sessões de sonda e tentativas de MFA abandonadas. Depois dele tudo dá `NO_SESSION`. |
| `inviteUser`, `updateUser`, `suspend`, `reactivate`, `checkDelete`, `deleteUser` | | Fases 3 e 4 |

**Regras de uso**
- Toda chamada fora da thread principal e serializada (uma por vez por `Session`).
- Nova tentativa de login (MFA ou erro) usa uma `Session` **nova** (`newSession` de novo).

### User (JSON)
```json
{"id":"uuid","email":"a@b.com","firstName":"Ana","lastName":"Souza",
 "role":"admin|user|<personalizado>","status":"active|pending|suspended",
 "lastLogin":"2026-12-26T17:40:00+00:00 ou vazio"}
```

### Group (JSON)
```json
{"id":"uuid","name":"NOC","members":[{"userId":"uuid","manager":true}]}
```

## 3. Erros
A mensagem da exceção começa com o código: `CODIGO: texto`.

| Código | Quando | Tela |
|---|---|---|
| `INSECURE_URL` | URL inválida ou sem https | Login, campo servidor |
| `BAD_KEY` | chave inválida ou passphrase errada | Login |
| `SERVER_MISMATCH` | impressão digital diferente da confirmada | Login (alerta de segurança) |
| `AUTH_REFUSED` | conta suspensa, removida ou chave recusada | Login |
| `NOT_ADMIN` | conta não é administradora | Login |
| `MFA_REQUIRED` | servidor pediu código | abre MFA |
| `MFA_INVALID` | código recusado | MFA |
| `NO_SESSION` | sem login ou depois do logoff | volta ao Login |
| `HEALTH_UNAVAILABLE` | `healthCheck()` com 403/404 ou formato que não dá para avaliar | Painel/Saúde: "indisponível" (não é erro de sessão) |
| `READ_ONLY`, `SELF_ACTION`, `LAST_ADMIN`, `CONFIRMATION_MISMATCH`, `UNKNOWN_ROLE`, `INVALID_INPUT` | ações de escrita | Fase 3+ |
| `NOT_PENDING` | `resendInvite` em usuário ativo ou suspenso | Fase 3 (ver 6.1) |

**Sem código** (erro de rede ou HTTP vindo da biblioteca): o app classifica pelo texto em `app/.../data/CoreError.kt`:
- timeout, DNS, conexão recusada/sem rota → **servidor inacessível** (aviso de VPN, "Tentar novamente");
- `x509`/`certificate`/`tls` → **certificado inválido** (nunca oferecer ignorar);
- `401`/`403` → **sessão expirada** (volta ao Login);
- resto → mensagem genérica com o texto do servidor.

## 4. Lado Android (Fase 1)
Pacote base `app.passgestor`. Fase 1 não grava nada no aparelho: chave e passphrase só em memória, descartadas após o login ou ao sair.

### Arquivos e donos
| Arquivo / pasta | Dono |
|---|---|
| `data/PassboltGateway.kt`, `data/User.kt`, `data/CoreError.kt` | orquestrador (contrato) |
| `data/GoPassboltGateway.kt`, `ui/**`, `MainActivity.kt`, `PassGestorApp.kt`, `res/values*/strings.xml` | dev-android |
| `security/**` | dev-seguranca-app |
| `AndroidManifest.xml`, `res/xml/**`, `build.gradle.kts`, `gradle/**` | orquestrador (peça mudanças) |
| `app/src/test/**`, `app/src/androidTest/**` | testes |

### `data/PassboltGateway.kt` (já existe)
`prepare(url, chave, passphrase): String` (impressão digital) → `login(fingerprint, totp)` → `listUsers(): List<User>` → `logout()`; `clear()` descarta tudo sem rede. Erros: `CoreException(kind: ErrorKind, detail)` via `classify(t)`.

### `security/` (API que as telas usam)
```kotlin
package app.passgestor.security

object SecureWindow {
    /** FLAG_SECURE e sem miniatura nos recentes. Chamar em onCreate antes de setContent. */
    fun apply(activity: android.app.Activity)
}

sealed interface KeyFileResult {
    /** toString nunca mostra a chave. */
    class Ok(val armoredKey: String, val fileName: String?) : KeyFileResult
    data object TooLarge : KeyFileResult        // > 64 KiB
    data object NotPrivateKey : KeyFileResult   // sem bloco "BEGIN PGP PRIVATE KEY BLOCK"
    data object Unreadable : KeyFileResult
}

object KeyFileReader {
    /** Lê o arquivo escolhido no seletor de documentos (SAF), sem permissão de armazenamento. */
    fun read(resolver: android.content.ContentResolver, uri: android.net.Uri): KeyFileResult
    /** Validação pura, testável na JVM. */
    fun validate(bytes: ByteArray, fileName: String?): KeyFileResult
}
```
- O seletor usa `ActivityResultContracts.OpenDocument()` com tipos `application/pgp-keys`, `application/octet-stream`, `text/plain`, `*/*`.

## 5. Fase 2 (leitura com chave guardada)

### 5.1 Núcleo Go: acréscimos (dev-core)
| Chamada | Retorno | Observação |
|---|---|---|
| `me()` | JSON `User` | Usuário logado (avatar, "Olá, Ana", esconder ações na própria conta). `NO_SESSION` sem login. Usa `GetUsers` para trazer `lastLogin`. |
| `Core.drainCalls()` | JSON `[CallEntry]` | Função de pacote; ver 5.5. |
| `healthCheck()` | JSON `Health` | `GET /healthcheck.json` (admin) via `api` da go-passbolt. **[validar]** no servidor real; se der 403/404, a tela mostra "indisponível". |

```json
// Health: cada item "ok" | "warn" | "fail" | "unknown"; detail é texto curto opcional em inglês vindo do servidor
{"application":"ok","database":"ok","gpg":"ok","ssl":"warn","smtp":"unknown","checkedAt":"2026-12-27T10:00:00Z","details":{"ssl":"warn: notSelfSigned"}}
// details: só nomes das verificações que falharam (nunca texto livre do servidor); {} quando vazio
```

### 5.2 Gateway (orquestrador muda `PassboltGateway.kt` no início da rodada B)
Acrescenta `me(): User`, `listGroups(): List<Group>`, `healthCheck(): Health`. Modelos novos em `data/`: `Group(id, name, members: List<GroupMember(userId, manager)>)` e `Health`.

### 5.3 `security/` (dev-seguranca-app)
```kotlin
package app.passgestor.security

/** Dados não secretos da conta guardada (SharedPreferences, sem backup). */
data class StoredAccount(
    val serverUrl: String,
    val fingerprint: String,      // impressão digital fixada do servidor (TOFU)
    val keyFileName: String?,
    val displayName: String?,     // preenchido após o login (me())
    val email: String?,
)

/** Segredos liberados. toString nunca mostra nada. close() zera a passphrase.
 *  fingerprint vem autenticada de dentro do blob cifrado: a UI usa SEMPRE esta, nunca a das preferências. */
class Secrets(val armoredKey: String, val passphrase: CharArray, val fingerprint: String) : AutoCloseable

/** Chave sem passphrase (caminho "usar passphrase"). toString mascarado. */
class KeyBundle(val armoredKey: String, val fingerprint: String)

enum class BiometricStatus { AVAILABLE, NONE_ENROLLED, UNAVAILABLE }

sealed interface VaultResult<out T> {
    data class Ok<T>(val value: T) : VaultResult<T>
    data object Cancelled : VaultResult<Nothing>          // usuário cancelou ou tocou em "Usar passphrase"
    data object TooManyFailures : VaultResult<Nothing>    // 3 falhas de biometria: pedir passphrase
    data object LockedOut : VaultResult<Nothing>          // bloqueio do sistema: pedir passphrase
    data object Invalidated : VaultResult<Nothing>        // biometria mudou: cofre apagado, refazer primeiro acesso
    data object NoAccount : VaultResult<Nothing>
    data object Error : VaultResult<Nothing>              // sem detalhes (nunca com conteúdo)
}

class Vault(context: android.content.Context) {
    fun biometricStatus(): BiometricStatus
    fun account(): StoredAccount?
    /** Cifra chave (sem auth) e passphrase (auth biométrica forte por uso). Mostra BiometricPrompt. */
    suspend fun save(activity: androidx.fragment.app.FragmentActivity, account: StoredAccount, armoredKey: String, passphrase: CharArray): VaultResult<Unit>
    /** BiometricPrompt e devolve chave + passphrase. */
    suspend fun unlock(activity: androidx.fragment.app.FragmentActivity): VaultResult<Secrets>
    /** Só a chave, sem biometria (para o caminho "usar passphrase"). */
    fun loadKey(): VaultResult<KeyBundle>   // fingerprint das preferências ≠ autenticada → wipe() e Invalidated
    fun updateProfile(displayName: String?, email: String?)
    /** Apaga arquivos, preferências e as entradas do Keystore. */
    fun wipe()
}

/** Bloqueio automático: ao ir para segundo plano e após inatividade. */
class AutoLock(timeoutMillis: Long = 120_000, clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    val locked: kotlinx.coroutines.flow.StateFlow<Boolean>
    fun start(processLifecycle: androidx.lifecycle.Lifecycle)   // ON_STOP → lock
    fun onUserInteraction()                                    // chamado por MainActivity.onUserInteraction
    fun lockNow()
    fun unlocked()                                             // após desbloqueio bem-sucedido
    fun tick()                                                 // verifica inatividade (chamado por timer da UI ou interno)
    /** Antes de abrir o seletor de documentos ou ir ao autenticador para o MFA: o próximo ON_STOP só trava
     *  se o app não voltar em graceMillis (ou se a inatividade estourar). Vale para uma saída. */
    fun expectExternal(graceMillis: Long = 120_000)
}
```
- O `BiometricPrompt` exige `FragmentActivity`: a `MainActivity` passa a estender `FragmentActivity` (dev-android, rodada B).
- Ao bloquear, a UI chama `gateway.logout()` e vai para Desbloqueio. Logoff (Ajustes) chama `gateway.logout()` + `vault.wipe()`.

### 5.4 Fluxo (dev-android, rodada B)
- **Sem conta guardada:** Configurar aparelho (Fase 1) → confirmar impressão digital → login/MFA → **Ativar biometria** (`vault.save`) → Painel. Sem biometria cadastrada: avisar e seguir sem guardar.
- **Com conta guardada:** tela de Desbloqueio (Main/Unlock do mockup) → `vault.unlock` → `prepare` → se a impressão digital diferir da guardada: alerta de segurança, sem opção de aceitar (só "Sair e apagar chave") → `login` com a guardada → MFA se pedido → Painel. "Usar passphrase" ou `TooManyFailures`: `loadKey()` + passphrase digitada.

### 5.5 Registro de chamadas à API (pedido do usuário, 27/12/2026)
Tela em **Ajustes**, na mesma seção de Aparência: "Registro de chamadas à API". Retenção de **90 dias**.

**Núcleo Go (dev-core):** um `http.RoundTripper` em volta do transporte padrão registra cada chamada num buffer circular do pacote (máx. 1000 entradas), compartilhado por todas as `Session`.
- Função de pacote: `core.DrainCalls() (string, error)` devolve JSON `[CallEntry]` e esvazia o buffer.
- **Nunca** registrar corpo, cabeçalhos, cookies, query string nem fragmento. Caminho só com `path`; desde a Fase 3, todo UUID no caminho vira `{id}` (ex.: `/users/{id}.json`, `/mfa/setup/{id}.json`; ver 6.3).
```json
// CallEntry
{"at":"2026-12-27T10:00:00.123Z","method":"GET","path":"/users.json","status":200,"durationMs":182,"outcome":"ok|http_error|network_error|timeout|tls_error"}
```
`status` é 0 quando não houve resposta.

**App:** o gateway chama `Core.drainCalls()` depois de cada operação (inclusive em erro) e grava no `CallLog`.

**`security/` (dev-seguranca-app):**
```kotlin
data class CallEntry(val at: java.time.Instant, val method: String, val path: String, val status: Int, val durationMs: Long, val outcome: String)

class CallLog(context: android.content.Context, clock: () -> java.time.Instant = { java.time.Instant.now() }) {
    suspend fun append(json: String)                   // JSON de drainCalls(); ignora entradas inválidas
    suspend fun list(): List<CallEntry>                // mais recentes primeiro, já sem as vencidas
    suspend fun purgeExpired()                         // remove > 90 dias; chamado ao abrir o app e a cada append
    suspend fun clear()
    companion object { const val RETENTION_DAYS = 90L }
}
```
- Cifrado com chave do Keystore **sem** autenticação (como `pg.key`), em `noBackupFilesDir`, gravação atômica.
- Logoff (Sair e apagar chave): avisar que o registro também será apagado e apagar junto (seção 14).

### 5.6 Rodada B: divisão entre dois dev-android (paralelo)
| Arquivos | Dono |
|---|---|
| `MainActivity.kt`, `PassGestorApp.kt`, `data/GoPassboltGateway.kt`, `ui/PassGestorContent.kt`, `ui/UiError.kt`, `ui/login/**`, `ui/unlock/**` (novo), `res/values/strings.xml` | **dev-android A** (acesso) |
| `ui/main/**` (novo), `ui/users/**`, `ui/theme/**`, `ui/components/**`, `res/values/strings_main.xml` (novo) | **dev-android B** (conteúdo) |
| `data/PassboltGateway.kt`, `data/User.kt`, `data/Group.kt`, `data/Health.kt`, `data/CoreError.kt` | orquestrador |
| `security/**`, `res/values/strings_security.xml` | dev-seguranca-app (pronto; só usar) |

- B **não edita** `strings.xml`; pode referenciar strings que já existem lá (lista de usuários da Fase 1). A **não apaga** strings existentes. Strings novas de B vão em `strings_main.xml`.
- A só **usa** `ui/components` e `ui/theme`; componente novo de A fica em `ui/login/` ou `ui/unlock/`.

**Interface entre A e B (B cria, A chama):**
```kotlin
// ui/theme/AppearanceStore.kt (B)
enum class AppearanceMode { SYSTEM, LIGHT, DARK }
class AppearanceStore(context: android.content.Context) {     // SharedPreferences "pg.prefs" (não é segredo; mantida no logoff)
    val mode: kotlinx.coroutines.flow.StateFlow<AppearanceMode>
    fun set(mode: AppearanceMode)
}
// PassGestorTheme(darkTheme: Boolean, content) continua existindo; A decide darkTheme a partir de mode + isSystemInDarkTheme().

// ui/main/MainShell.kt (B)
class MainDeps(
    val gateway: app.passgestor.data.PassboltGateway,
    val callLog: app.passgestor.security.CallLog,
    val account: app.passgestor.security.StoredAccount?,   // host, fingerprint (exibir), nome
    val appearance: AppearanceStore,
    val autoLockMinutes: Int = 2,
    val sessionId: Long,                                   // muda a cada login: recarregar dados
)
@androidx.compose.runtime.Composable
fun MainShell(
    deps: MainDeps,
    onLockNow: () -> Unit,          // "Bloquear agora"
    onSessionExpired: () -> Unit,   // SESSION_EXPIRED em qualquer aba → A vai ao Desbloqueio
    onSignOut: () -> Unit,          // depois da confirmação (com aviso do registro) em Ajustes → A faz logout, vault.wipe(), callLog.clear(), volta a Configurar
)
```
- Registro de chamadas: **A** faz o `GoPassboltGateway` drenar (`Core.drainCalls()`) após cada operação, inclusive em erro, e gravar no `CallLog` injetado no construtor. B só lê (`callLog.list()`, `clear()`).
- Dados em memória (usuários, grupos, me, saúde) vivem em ViewModels de B com escopo do `MainShell` e somem quando ele sai de composição (bloqueio/logoff).

## 6. Fase 3 (escrita: convite e MFA)

### 6.1 Núcleo Go: acréscimos (dev-core)
| Chamada | Retorno | Observação |
|---|---|---|
| `resendInvite(id)` | — | `POST /users/recover.json` com `{"username": email}`. Só para `status = pending`. |
| `resetMFA(id)` | — | `DELETE /mfa/setup/{id}.json`, sem corpo. Vale para `active`, `suspended` e `pending`. |

Gomobile: `public native void resendInvite(String id) throws Exception;` e `public native void resetMFA(String id) throws Exception;` em `app.passgestor.core.Session`.

**Ordem das verificações (as duas):** `NO_SESSION` → `READ_ONLY` → `SELF_ACTION` (própria conta) → `INVALID_INPUT` (id fora da listagem) → `LAST_ADMIN` (guard) → só `resendInvite`: `NOT_PENDING` → chamada ao servidor. Nenhuma recusa local vai à rede além de `GET /users.json`.

**Erros vindos do servidor:**
| Status | `resendInvite` | `resetMFA` |
|---|---|---|
| 400 | `INVALID_INPUT` | `INVALID_INPUT` |
| 404 | `INVALID_INPUT` | sem código (rota inexistente: plugin MFA desligado) |
| 401/403, 5xx, rede | sem código (`CoreError.kt`, como hoje) | idem |

O texto do servidor não é repassado nos erros com código.

**Código novo:** `NOT_PENDING` (`core.go`). Mapear em `CoreError.kt`: "Só dá para reenviar o convite a quem ainda não ativou a conta."

### 6.2 Validação no `passbolt_api` (commit `c77ea0a8f6b8`, `master` em 10/12/2026)
**Reenviar convite: `POST /users/recover.json`, corpo `{"username": email}`**
- Rota: `config/routes.php:275-279` (`UsersRecover::recoverPost`). Não há `case` para convite: `case` só aceita `default` e `lost-passphrase` (`src/Service/Users/UserRecoverServiceInterface.php:29-33`), e omitido vale `default` (`src/Service/Users/UserRecoverService.php:137-152`).
- Admin logado pode chamar (`src/Controller/Users/UsersRecoverController.php:85`: só guest ou admin; outro papel recebe 403).
- O e-mail depende do estado (`UserRecoverService.php:86-121`):
  - **Pendente** (`active=false`) com admin logado: novo token de cadastro e evento `AFTER_REGISTER_SUCCESS` (linhas 100-103, 108-113) → mesmo e-mail do convite, "Welcome to passbolt, {nome}!" (`src/Notification/Email/Redactor/User/UserRegisterEmailRedactor.php:36, 78`). Obedece à configuração de e-mail `send.user.create` (linha 118): se o admin desligou esse e-mail, nada sai e o servidor responde 200.
  - **Ativo:** token de recuperação e e-mail "Your account recovery, {nome}!" (`UserRecoverService.php:92-94`; `src/Notification/Email/Redactor/Recovery/AccountRecoveryEmailRedactor.php:35, 89`). Não é convite: por isso o núcleo recusa com `NOT_PENDING`.
  - **Suspenso:** `NotFoundException` (`UserRecoverService.php:213-217`), que o controller engole e responde 200 sem enviar nada (`UsersRecoverController.php:89-94, 106-129`). Por isso o núcleo recusa com `NOT_PENDING` (o app não mostraria "enviado" à toa).
  - **Excluído/inexistente:** mesmo caminho do suspenso (`UserRecoverService.php:198-210`; `findByUsername` ignora excluídos, `src/Model/Traits/Users/UsersFindersTrait.php:416`). Só vira 404 se o autocadastro estiver aberto e o domínio permitido.
- A resposta não revela nada: sucesso é sempre "Recovery process started, check your email." (`UsersRecoverController.php:94`), inclusive quando nada foi enviado. O app não deve prometer mais que "pedido enviado ao servidor".

**Redefinir MFA: `DELETE /mfa/setup/{userId}.json`**
- Rota: `plugins/PassboltCe/MultiFactorAuthentication/config/routes.php:191-195`.
- Permissão: admin ou o próprio usuário (`plugins/PassboltCe/MultiFactorAuthentication/src/Controller/UserSettings/MfaUserSettingsDeleteController.php:55-57, 96-99`); outro papel recebe 403. O núcleo bloqueia a própria conta (`SELF_ACTION`).
- Id inválido ou usuário inexistente/excluído: 400 "The user id is not valid." (mesmo arquivo, linhas 68-77).
- Sem MFA configurado: **200** com "No multi-factor authentication settings defined for the user." (linhas 79-89; teste do servidor `.../tests/TestCase/Controllers/UserSettings/MfaUserSettingsDeleteControllerTest.php:80-88`). Para o núcleo, é sucesso.
- Suspenso: funciona. A busca de admin não filtra `disabled` nem `active` (`UsersFindersTrait.php:267-288`). O e-mail de aviso ("mfa_user_settings_reset_admin") não sai para suspenso (`.../src/Notification/Email/MfaUserSettingsResetEmailRedactor.php:40, 151`); para os outros, sai.

### 6.3 Registro de chamadas (observação B6)
- `callRecorder` grava `maskPath(req.URL.Path)`: todo UUID (maiúsculo ou minúsculo) vira `{id}`. Exemplos: `/users/{id}.json`, `/mfa/setup/{id}.json`, `/setup/start/{id}/{id}`. `/users/me.json` e `/users.json` ficam iguais.
- O e-mail de `resendInvite` vai no corpo, que nunca é registrado.
- Testes: `core/phase3_test.go` (`TestMaskPath`, `TestPhase3CallLogMascaraUUID`).

### 6.4 [validar] no Passbolt local descartável
- Pendente recebe o e-mail de convite de novo. Pelo código, o token novo não desativa o anterior (`src/Model/Table/AuthenticationTokensTable.php:215-236` só cria): os dois links valem até expirar.
- Resposta real de `DELETE /mfa/setup/{id}.json` com o plugin MFA desligado (404 em JSON ou HTML).

## 7. Fase 3: lado Android (orquestrador, 27/12/2026)
Histórias: `docs/BACKLOG.md`, Fase 3 (F3-01 a F3-12, critérios C11 a C16). Decisões aprovadas pelo usuário em 27/12/2026 (as 8 do po).

### 7.1 Gateway (`data/PassboltGateway.kt`, já alterado)
| Kotlin | Núcleo (`Session`) | Observação |
|---|---|---|
| `suspend fun setReadOnly(readOnly: Boolean)` | `setReadOnly` | Sem sessão: `SESSION_EXPIRED`. Toda sessão nova começa em `true`. |
| `suspend fun listRoles(): List<String>` | `listRoles` (JSON `[String]`) | |
| `suspend fun inviteUser(email, firstName, lastName, role): String` | `inviteUser` | Devolve o id criado. |
| `suspend fun updateUser(id, firstName, lastName, role)` | `updateUser` | O e-mail nunca muda. |
| `suspend fun suspendUser(id)` | `suspend` | Nome Kotlin evita a palavra `suspend`. |
| `suspend fun reactivateUser(id)` | `reactivate` | |
| `suspend fun resendInvite(id)` | `resendInvite` | Só pendente (`NOT_PENDING`). |
| `suspend fun resetMfa(id)` | `resetMFA` | 404 → `ACTION_UNAVAILABLE`. |

- Implementação (dev-android A, `GoPassboltGateway`): mesmas regras de `call` (mutex, fora da main, `drainCalls` + `CallLog` depois de cada operação, inclusive em erro). **Nenhuma repetição automática** de escrita.
- O `GoPassboltGateway` hoje tem `TODO()` nesses métodos; o `FakePassboltGateway` já os implementa (esboço; o testes amplia).

### 7.2 Erros (`data/CoreError.kt`, já alterado)
- Novos `ErrorKind`: `NOT_PENDING` e `ACTION_UNAVAILABLE` (vindos do núcleo com código; ver 6.1). `ACTION_UNAVAILABLE` não é sessão expirada.
- Textos (dev-android A, `ui/UiError.kt` ou `strings_users.xml`):
  - `NOT_PENDING`: "Só dá para reenviar o convite a quem ainda não ativou a conta."
  - `ACTION_UNAVAILABLE`: "O servidor não permite esta ação." (no MFA: "O servidor não permite redefinir o MFA.")
  - `SELF_ACTION`, `LAST_ADMIN`, `UNKNOWN_ROLE`, `INVALID_INPUT`, `READ_ONLY`: BACKLOG F3-09 item 5 e C11.
- **Sem resposta na escrita** (`UNREACHABLE`, inclusive timeout): "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista." (C12). Na atividade: `NO_RESPONSE`.

### 7.3 `security/` (dev-seguranca-app; stubs já criados)
```kotlin
// security/Vault.kt
/** Prompt biométrico preso a uma chave própria do Keystore ("pg.confirm": BIOMETRIC_STRONG por uso,
 *  invalidada por biometria nova). Não decifra nem mantém a passphrase.
 *  Sem conta: NoAccount. Biometria trocada: apaga o cofre e devolve Invalidated.
 *  Cancelled / TooManyFailures / LockedOut / Error como em unlock(). */
suspend fun confirmWrites(activity: FragmentActivity): VaultResult<Unit>

// security/ActivityLog.kt
enum class ActivityAction { INVITE, UPDATE, SUSPEND, REACTIVATE, RESEND_INVITE, RESET_MFA }
enum class ActivityOutcome { SUCCESS, FAILED, BLOCKED, NO_RESPONSE }
data class ActivityEntry(at: Instant, actorName, actorEmail, action, targetId, targetName, targetEmail,
                         detail: String /* só INVITE/UPDATE, pt-BR, da UI */, outcome, errorCode: String /* ErrorKind.name ou "" */)
class ActivityLog(context, clock) {           // cifrado como o CallLog; noBackupFilesDir; gravação atômica
    suspend fun append(entry: ActivityEntry)   // nunca lança; purga > 90 dias e corta acima de 2000
    suspend fun list(): List<ActivityEntry>    // mais recentes primeiro
    suspend fun purgeExpired()
    suspend fun clear()
    companion object { RETENTION_DAYS = 90L; MAX_ENTRIES = 2000 }
}
object ActivityCsv {                           // BACKLOG F3-05 itens 16-17
    fun encode(entries, zone: ZoneId, actionText: (ActivityEntry) -> String, outcomeText: (ActivityOutcome) -> String): ByteArray
}
```
- Coluna `administrador` do CSV: `Nome <email>`.
- `pg.confirm` é criada no `save()` e, para cofres da Fase 2 que não a têm, na primeira `confirmWrites` (com conta guardada). `wipe()`/`sweepIncomplete()` também a apagam.
- **Nunca** entra na atividade nem no CSV: chave, passphrase, código MFA, segredo TOTP, cookie, token, corpo, texto livre do servidor, impressão digital, URL do servidor.

### 7.4 Interface entre dev-android A e B (stubs já criados)
**`MainDeps` (B; já alterado):** ganhou `activityLog: ActivityLog`, `canConfirmWrites: Boolean` e `confirmWrites: suspend (FragmentActivity) -> VaultResult<Unit>`. A monta em `ui/PassGestorContent.kt` (`app.activityLog`, `vault::confirmWrites`, `canConfirmWrites = r.saved && biometria AVAILABLE`).

**A expõe (`ui/users/**`), B chama:**
```kotlin
// ui/users/UserActions.kt
class UserActionsDeps(gateway, activityLog, actor: User?, reloadUsers: () -> Unit,
                      onSessionExpired: () -> Unit, onMessage: (String) -> Unit)
@Composable fun InviteUserContent(deps, users: List<User>?, onDone: () -> Unit, onOpenUser: (String) -> Unit, modifier)
@Composable fun EditUserContent(deps, user: User?, onDone: () -> Unit, modifier)
```
- **`UserDetailContent`** (A) ganha: `writesEnabled: Boolean`, `actions: UserActionsDeps`, `onEdit: () -> Unit`, `onDoneToUsers: () -> Unit` (sucesso de suspender/reativar volta a Usuários). As confirmações (suspender, MFA, papel admin) são diálogos dentro das telas de A. Reenviar e redefinir MFA ficam no Detalhe com `onMessage`.
- **`UsersContent`** (A) ganha: `writesEnabled: Boolean`, `onInvite: () -> Unit`, `groups: Loadable<List<Group>>`, `onNeedGroups: () -> Unit` (B chama `repo.ensureGroups()`), `onRetryGroups: () -> Unit`. O estado do filtro avançado (F3-12) vive no `UsersViewModel` (A), que continua no store do `MainShell`.
- A acrescenta parâmetros **com valor padrão** onde der, para B compilar durante a rodada.

**B (`ui/main/**`):**
- Rotas novas em `MainNavigator`: `MainScreen.InviteUser` e `MainScreen.EditUser(userId)`; chama as telas de A.
- Estado "alterações permitidas" (`StateFlow<Boolean>`) num ViewModel do store do `MainShell` (some no bloqueio, então volta a somente leitura). Ligar: `deps.confirmWrites(activity)` → `Ok` → `gateway.setReadOnly(false)` → `true`. Desligar: `setReadOnly(true)` → `false`. Ajustes (interruptor) e rodapé da Central (F3-08).
- Monta `UserActionsDeps` com `deps.gateway`, `deps.activityLog`, `meUser`, `repo::refreshUsers`, `onSessionExpired`, snackbar.
- Aba Atividade, "Atividade recente" no Painel e Exportar CSV (`ActivityCsv.encode` + `ACTION_CREATE_DOCUMENT` com `AutoLock.expectExternal`; ver nota abaixo).
- `MainShell` recebe de A um `onExpectExternal: () -> Unit` para o seletor do CSV (A liga em `MainActivity`: **com sessão aberta** só vale para o seletor do CSV; a guarda atual `locked` impediria. A ajusta para permitir uma tolerância curta, por exemplo 60 s, e só quando chamada pelo seletor).

**A também:** `AccessViewModel.onSignOut` apaga a atividade junto com o registro de chamadas (`activityLog.clear()`), e o texto de "Sair e apagar chave" (B, Ajustes) cita os dois.

### 7.5 Arquivos e donos (Fase 3)
| Arquivos | Dono |
|---|---|
| `core/**` | dev-core (pronto) |
| `security/**`, `res/values/strings_security.xml` | dev-seguranca-app |
| `data/GoPassboltGateway.kt`, `ui/users/**`, `ui/UiError.kt`, `ui/PassGestorContent.kt`, `ui/unlock/**`, `MainActivity.kt`, `PassGestorApp.kt`, `res/values/strings_users.xml` (novo), `res/values/strings.xml` | dev-android A |
| `ui/main/**`, `res/values/strings_main.xml` | dev-android B |
| `app/src/test/**` | testes |
| `data/PassboltGateway.kt`, `data/CoreError.kt`, `data/User.kt`, `data/Group.kt`, `docs/CONTRATO.md` | orquestrador |

## 8. Fase 4: núcleo Go (senhas e TOTP, só leitura) — adiantado em 27/12/2026
Autorizado pelo usuário a adiantar ("o que der para adiantar, vamos fazer"), sem tocar no servidor real. Histórias: BACKLOG F4-01 a F4-03, F4-12, C17 a C22. **Servidor-alvo: Passbolt CE 5.10.0** (metadados cifrados ligados; P4). Só leitura: nenhuma função desta seção chama rota de escrita, e todas funcionam com `setReadOnly(true)`.

### 8.1 Chamadas novas na `Session` (dev-core, arquivo próprio, por exemplo `core/phase4.go`)
| Chamada | Retorno | Observação |
|---|---|---|
| `listResources()` | JSON `[Resource]` | Uma carga só (sem uma chamada por item). Metadados decifrados no núcleo. **Nunca** traz senha, segredo TOTP, notas cifradas, chaves de metadados ou de sessão. |
| `listFolders()` | JSON `[Folder]` | |
| `resourcePermissions(id)` | JSON `[Permission]` | 403/404 → `RESOURCE_GONE`. |
| `getSecret(id)` | JSON `Secret` | Busca e decifra a cada chamada, sem cache. **Não** traz o segredo TOTP. |
| `totpCode(id)` | JSON `TotpCode` | O segredo TOTP nunca sai do núcleo. |
| `totpCodes()` | JSON `[TotpCode]` | Todos os itens com TOTP, para a aba Códigos. |
| `serverInfo()` | JSON `ServerInfo` | `GET /settings.json`: só `version` e `edition` (pedido do usuário: mostrar a versão em Ajustes > Sobre). Nunca devolve a URL. |

```json
// Resource
{"id":"uuid","name":"Wi-Fi escritório","username":"admin","uris":["https://exemplo.test"],
 "description":"texto dos metadados ou vazio","folderParentId":"uuid ou vazio",
 "type":"slug do tipo (password-and-description, v5-default, v5-totp-standalone, ...)",
 "hasPassword":true,"hasTotp":false,"favorite":false,"owned":true,
 "groupIds":["uuid"],"modified":"2026-12-27T10:00:00+00:00","expired":"data ISO ou vazio",
 "unreadable":false}
// Folder
{"id":"uuid","name":"Infra","folderParentId":"uuid ou vazio"}
// Permission
{"kind":"user|group","id":"uuid","name":"Ana Souza | NOC","email":"só para user","level":"owner|update|read"}
// Secret
{"password":"...","description":"notas cifradas ou vazio","customFields":[{"name":"...","value":"..."}]}
// TotpCode
{"id":"uuid","code":"123456","digits":6,"period":30,"remaining":17}
// ServerInfo
{"version":"5.10.0","edition":"ce"}
```
- `unreadable:true`: metadado que não decifra; vem com `name` vazio e não derruba a lista (F4-01 item 4). Tipo desconhecido: `type` cru, `hasPassword` e `hasTotp` falsos.
- `groupIds`, `favorite`, `owned` e `expired` vêm da mesma carga (`contain[...]` de `GET /resources.json`) **[validar no Docker 5.10: nomes de `contain`/`filter`, peso da resposta e campo de expiração]**.
- `remaining`: segundos até o código trocar (1 a `period`), calculado com o relógio injetável.

### 8.2 TOTP
- RFC 6238/4226 próprio: SHA1, SHA256 e SHA512; 6 a 8 dígitos; período do item (padrão 30); base32 com ou sem `=`, minúsculas e espaços. Vetores do Apêndice B do RFC 6238 nos testes.
- **Proposta (o seguranca decide na revisão):** os parâmetros TOTP decifrados ficam só na memória da `Session` (mapa por id), preenchidos na primeira `totpCode`/`totpCodes` e apagados em `close()`, `logout()` e falha de sessão. Sem isso, a aba Códigos teria de buscar e decifrar todos os segredos a cada período. O dev-core avalia se `contain[secret]` filtrado aos tipos com TOTP carrega tudo numa chamada; se carregar também senhas, as senhas são descartadas na hora e nunca guardadas.

### 8.3 Erros novos
| Código | Quando | Tela |
|---|---|---|
| `RESOURCE_GONE` | 403/404 em `getSecret`, `resourcePermissions`, `totpCode` | "Este item não está mais disponível para você." + recarregar a lista (C21). Não é sessão expirada. |
| `DECRYPT_FAILED` | segredo ou metadado não decifra | Mensagem sem nenhum trecho do segredo |
| `TOTP_INVALID` | algoritmo, dígitos, período ou base32 inválidos | "Código TOTP com configuração inválida." |

### 8.4 Regras
- Mesmas regras de sessão, mutex e registro de chamadas; 401 → `NO_SESSION`. `maskPath` já troca UUID por `{id}` (inclui `/secrets/resource/{id}.json`).
- **Nenhum** segredo em mensagem de erro, log, `String()`/`fmt` de struct ou registro de chamadas. Os tipos que carregam segredo têm `String()` mascarado.
- Testes Go com `httptest`: tipos do Passbolt 5 (e do 4, se a biblioteca permitir sem custo), metadado ilegível, tipo desconhecido, pastas aninhadas, zero itens, 401/403/404/timeout, JSON sem nenhum segredo, TOTP com os vetores RFC. Ponta a ponta no Docker 5.10 (F4-14).
- O lado Android (gateway, telas) vem depois do aceite da Fase 3; o `.aar` pode ser regerado, porque os métodos novos não mudam os existentes.

### 8.5 Núcleo da Fase 4: o que foi validado (dev-core, 27/12/2026)
Arquivos: `core/phase4.go`, `core/totp.go`, testes em `core/phase4_test.go` e `core/totp_test.go`. Em `core/core.go`: campo `vault` na `Session`, limpo em `Close()` e `logout()`, e `timeout` passou a ser `var` (só os testes mudam o valor). Gomobile: `listResources()`, `listFolders()`, `resourcePermissions(id)`, `getSecret(id)`, `totpCode(id)`, `totpCodes()` e `serverInfo()`, todos `String ... throws Exception`. Os métodos que já existiam não mudaram.

**Acréscimos ao formato da 8.1 (o orquestrador decide se ficam):**
- `Folder` ganhou `"unreadable":bool`, para pasta com metadado cifrado que não decifra (vem com `name` vazio).
- `TotpCode` ganhou `"error":"TOTP_INVALID|DECRYPT_FAILED|RESOURCE_GONE"` (omitido quando vazio), só em `totpCodes()`, para o erro aparecer só na linha do item (F4-11 item 6). Nessa linha, `code`, `digits`, `period` e `remaining` vêm zerados.
- `Permission.level` pode vir `"unknown"` se o servidor mandar um tipo diferente de 1, 7 ou 15.
- `Resource.type` vem vazio quando o `resource_type_id` não está em `/resource-types.json`.
- Id que não é UUID em `getSecret`, `totpCode` ou `resourcePermissions` → `INVALID_INPUT`, sem ir à rede. Item sem TOTP em `totpCode` → `TOTP_INVALID`.

**O que foi validado no código da go-passbolt v0.8.5**
- **Login da biblioteca** (`api/auth.go:32-148`): busca `/settings.json`. Se o plugin `metadata` estiver ligado, busca também `/metadata/types/settings.json` e `/metadata/keys/settings.json`. Com `allow_creation_of_v5_resources`, roda `PreFetchCaches` (`api/client.go:625`): `GET /metadata/session-keys.json`, que decifra o pacote de chaves de sessão por item, e `GET /metadata/keys.json?contain[metadata_private_keys]=1`, que decifra a chave de metadados compartilhada com a chave do usuário. As duas ficam no cache do cliente, que é por sessão e limpo por `ClearCache()` em `Close()`. Falha nessas buscas não derruba o login. Por isso nada mais precisa ser carregado por sessão, e o núcleo não chama nada a mais.
- **Decifração dos metadados** (`helper/metadata.go:39-80`, `api/metadata.go:58-104`): `user_key` usa a própria chave do usuário; `shared_key` usa `GetDecryptedMetadataKeyCached(metadata_key_id)`, que procura em `metadata_private_keys` o registro com `user_id` igual ao da conta. A ordem de tentativa é: chave de sessão do item, chave de sessão por id de chave, decifração completa. O núcleo usa `helper.GetResourceFieldMaps(..., decryptSecret=false)`, que valida contra o esquema embutido em modo tolerante. Se o tipo não tem esquema embutido ou o metadado não bate com o esquema, o núcleo decifra pelo mesmo caminho, só que sem validar (`rawMetadata`), para não esconder o nome. Metadado com `object_type` diferente de `PASSBOLT_RESOURCE_METADATA`, ou com `resource_type_id` diferente do id do item, vira `unreadable` (proteção contra metadado trocado).
- **A biblioteca não confere assinatura** ao decifrar metadado nem segredo (`api/encryption.go:201-224` não pede chave de verificação). O núcleo herda isso. A confiança na chave compartilhada (`GetMetadataKey`, com assinatura e callback) só vale na escrita, que é a Fase 5.
- **Escrita escondida:** `DecryptMetadataWithResourceID` junta cada chave de sessão nova numa fila para `SavePendingSessionKeys`, que faria `POST/PUT /metadata/session-keys.json` (`api/metadata_sessionkey.go:300-410`). O núcleo nunca chama essa função e esvazia a fila depois de cada operação, em `Close()` e em `logout()` (`dropPendingKeys`). Teste: `GetPendingSessionKeysCount() == 0`, e nenhuma rota além de GET (e de `POST /auth/*` no login).
- **Tipos** (`api/resource_types.go`, esquemas em `api/schemas/`): esquemas embutidos para `password-string`, `password-and-description`, `password-description-totp`, `totp`, `v5-default`, `v5-default-with-totp`, `v5-password-string`, `v5-totp-standalone`, `v5-custom-fields`, `v5-note` e `v5-pin-code`. `hasPassword` vem de `IsSecretString() || HasSecretField("password")` e `hasTotp` de `HasSecretField("totp")`. Tipo sem esquema embutido devolve `false` nos dois. A lista vem de `GetResourceTypesCached` (`GET /resource-types.json`, uma vez por sessão).
- **Campos extras:** a v0.8.5 junta os dois lados com `helper.ParseCustomFields(meta, secret)`. O nome vem de `metadata_key` ou de `secret_key`; o valor, de `secret_value` ou de `metadata_value`. `getSecret` devolve todos.
- **Erros de validação** da `jsonschema` podem citar o valor (por exemplo em `pattern`). Por isso toda falha de decifração ou de esquema vira `DECRYPT_FAILED` com texto fixo, e o erro da biblioteca nunca é repassado.
- **Expiração:** `api.Resource.Expired` (`expired`, data ou `null`) vem na própria listagem. A biblioteca só lê `/password-expiry/settings.json` se `passwordExpiry` **e** `passwordExpiryPolicies` estiverem ligados. O núcleo não depende disso: repassa `expired` como vier.
- **Segredo:** `getSecret` e `totpCode` seguem `helper.GetResource`: `GET /resources/{id}.json` e depois `GET /secrets/resource/{id}.json`. Sem cache.
- **TOTP em lote** (`totpCodes`): `GET /resources.json?filter[has-id][]=…&contain[secret]=true`, em lotes de 40 ids, só para os itens com `hasTotp` da última carga. Nos tipos senha + TOTP, o segredo decifrado inclui a senha: o núcleo tira só o objeto `totp`, limpa o mapa na hora e não guarda a senha. O segredo TOTP fica decodificado em `[]byte` no mapa `vault` (por id, com o `modified` do item). Esse mapa é zerado e apagado em `Close()`, em `logout()` e em qualquer 401. Na carga nova (`listResources`), saem os ids que sumiram ou que tiveram `modified` alterado. Erro de um item fica guardado para `totpCodes` não refazer a busca a cada período; `totpCode(id)` tenta de novo. Limite: as strings intermediárias do JSON decifrado não podem ser zeradas no Go.
- **Nomes reais de `contain`/`filter` que o núcleo manda** (a go-querystring codifica bool como `true`, igual à biblioteca):
  - `GET /resources.json?contain[favorite]=true&contain[permission]=true&contain[permissions]=true`. Se o servidor responder 400, o núcleo repete sem `contain[permissions]`, e `groupIds` vem vazio.
  - `GET /resources.json?contain[secret]=true&filter[has-id][]=<id>…` (`totpCodes`).
  - `GET /permissions/resource/{id}.json?contain[user]=true&contain[user.profile]=true&contain[group]=true`. Se faltar `user`/`group` na resposta, os nomes saem de `GET /users.json` e `GET /groups.json`.
  - `GET /folders.json` sem `contain`; `GET /settings.json` (lê só `body.app.version.number` e `body.passbolt.edition`).
- **Campos lidos:** `favorite` (objeto ou `null`) → `favorite`; `permission.type == 15` → `owned`; `permissions[].aro == "Group"` → `groupIds` (`aro_foreign_key`, sem repetição e em ordem).
- **Registro de chamadas:** `maskPath` cobre `/resources/{id}.json`, `/secrets/resource/{id}.json` e `/permissions/resource/{id}.json`. A query (`filter[has-id][]` com ids) nunca é gravada. Teste: `TestPhase4CallLog`.
- **Testes** (`go test ./...` passa; `.aar` regerado): login GPGAuth completo contra `httptest`; metadados v5 cifrados de verdade com chave compartilhada e pessoal geradas na hora; tipos v4 (`password-and-description`, `password-string`, `totp`) e v5 (`v5-default`, `v5-default-with-totp`, `v5-totp-standalone`, com campos extras); metadado de outra chave e metadado trocado; tipo desconhecido; pastas aninhadas e pasta cifrada; zero itens; 401, 403, 404 e timeout; busca pelos segredos fictícios nos JSON de lista, nos erros, no `fmt` e no registro; todos os vetores do Apêndice B do RFC 6238; SHA1/6/30 conferido com `helper.GenerateOTPCode`; SHA256/8/60; SHA512/7/30; limites 29/30 s; base32 com espaços, minúsculas e sem `=`; casos inválidos.

**[validar no Docker 5.10]**
- Se `contain[permissions]` é aceito em `GET /resources.json` (ou se dá 400, e aí cai no plano B sem grupos), e o peso da resposta com 500 itens. Alternativa sem custo por item: `contain[permissions.group]`.
- Se o servidor aceita `true` (e não só `1`) nos `contain`/`filter`. A biblioteca manda `true` em tudo, e o login já depende disso.
- Se `contain[secret]` junto com `filter[has-id][]` devolve `secrets: [...]` só da conta, e qual é o limite de ids por URL.
- Se `contain[user]`/`contain[user.profile]`/`contain[group]` funcionam em `/permissions/resource/{id}.json`.
- Nome e formato do campo de expiração (`expired`) com o plugin `passwordExpiry` ligado e sem política.
- Se o 5.10 cifra nomes de pastas (`metadata` em `/folders.json`). O núcleo já trata os dois casos.
- Se 403/404 chegam como JSON do Passbolt para item excluído ou com acesso removido.
- Formato de `/settings.json` com login de admin (`app.version.number`, `passbolt.edition`).
- Se tipos de recurso apagados somem de `/resource-types.json` (aí itens antigos viriam com `type` vazio).
- Se `algorithm` vem sempre em maiúsculas (o núcleo aceita qualquer caixa e com hífen).
- Ponta a ponta (F4-14): o código TOTP do item fictício é igual ao calculado de forma independente.

### 8.6 Validado no Docker (Passbolt CE 5.10.0, 27/12/2026, `TestE2EFase4Nucleo`)
Resolve os [validar no Docker 5.10] da 8.5:
- `contain[permissions]` e `contain[permissions.group]` aceitos (200), sem plano B; `true` e `1` dão o mesmo resultado. 515 itens: resposta de 1111 KiB, `listResources` em 349 ms na primeira carga e ~91 ms nas seguintes.
- `contain[secret]` com `filter[has-id][]` devolve exatamente os ids pedidos. Até 120 ids por URL passam; com 150 o nginx dá 414 em HTML. O lote de 40 tem folga.
- `/permissions/resource/{id}.json` com `contain[user]`, `contain[user.profile]` e `contain[group]` traz os nomes.
- Expiração: campo `expired` (ISO), plugin `passwordExpiry` ligado.
- Nomes de pasta vêm **em claro** no 5.10; o servidor recusa criar pasta v5 pela API. O código de pasta cifrada só tem teste unitário.
- Item inexistente, excluído ou sem acesso: **404** com JSON em `/resources/{id}`, `/secrets/resource/{id}` e `/permissions/resource/{id}` (→ `RESOURCE_GONE`). 403 não apareceu.
- `/settings.json`: `app.version.number` = `5.10.0`, `passbolt.edition` = `ce`.
- O 5.10 recusa criar `v5-password-string` (só existe em itens antigos).
- TOTP igual a um cálculo RFC 6238 independente nos três algoritmos; a segunda `totpCodes` sai da memória, sem chamada.
- **Correção (orquestrador):** `getSecret` e `totpCode` agora recusam com `DECRYPT_FAILED` o item cujo metadado v5 tem `object_type` ou `resource_type_id` trocados (`metaConsistent` em `decryptItem`), igual à lista, que já o marca como ilegível. Antes o segredo era entregue.
- `totpCode(id)` de item excluído continua respondendo da memória até a próxima `listResources` (coerente com a 8.5).

## 9. Fase 4: lado Android (orquestrador, 27/12/2026)

Somente leitura de senhas. Nada aqui chama rota de escrita; tudo funciona com `setReadOnly(true)` (C22). Histórias F4-04 a F4-13 do BACKLOG.

### 9.1 Camada de dados (pronta, orquestrador)
- `data/Resource.kt`: `Resource`, `Folder`, `Permission` (`PermissionKind` USER/GROUP, `PermissionLevel` OWNER/UPDATE/READ/UNKNOWN), `SecretData` (senha, descrição cifrada, `customFields`; `toString` = `SecretData(***)`), `CustomField` (`toString` sem o valor), `TotpCode` (`error: ErrorKind?`, `toString` sem o código), `ServerInfo`. Parsers `parseResources`, `parseFolders`, `parsePermissions`, `parseSecret`, `parseTotpCode`, `parseTotpCodes`, `parseServerInfo`.
- `PassboltGateway`: `listResources()`, `listFolders()`, `resourcePermissions(id)`, `getSecret(id)`, `totpCode(id)`, `totpCodes()`, `serverInfo()`. Mesmas regras de mutex, IO e `drainCalls` das fases anteriores.
- `ErrorKind`: `RESOURCE_GONE` (C21, **não** é sessão expirada), `DECRYPT_FAILED`, `TOTP_INVALID`. Textos em `strings.xml` (`error_resource_gone`, `error_decrypt_failed`, `error_totp_invalid`); as telas podem usar textos próprios mais específicos (F4-09, F4-10).
- `MainRepository`: `passwords: StateFlow<Loadable<PasswordData>>` (itens + pastas da mesma carga, C17), `ensurePasswords()`, `refreshPasswords()`, `onResourceGone()` (recarrega), `reportSessionExpired()` (para telas com ViewModel próprio, C20), `serverInfo` + `ensureServerInfo()` (erro aqui nunca é sessão expirada). `wipe()` apaga tudo.
- `FakePassboltGateway` (testes): `resources`, `folders`, `permissions`, `secrets`, `totp`, `server`, `readErrors[op]`, `secretReads`.

### 9.2 Divisão de arquivos
| Arquivos | Dono |
|---|---|
| `security/SecureClipboard*.kt`, `security/RevealedSecret*.kt`, `res/values/strings_security.xml`, ligação de `clearIfOurs` e `RevealedSecrets.clearAll()` no logoff (`ui/unlock/AccessViewModel.kt`, `MainActivity.kt`, `PassGestorApp.kt`) | dev-seguranca-app |
| `ui/passwords/**`, `res/values/strings_passwords.xml` (novo) | dev-android A |
| `ui/main/**`, `ui/codes/**`, `res/values/strings_main.xml` | dev-android B |
| `data/**`, `docs/CONTRATO.md` | orquestrador |
| `app/src/test/**` | testes |

### 9.3 Segurança (dev-seguranca-app)
- `SecureClipboard` (interface, `security/SecureClipboard.kt`): `copySensitive(label, text)`, `copyPlain(label, text)`, `clearIfOurs()`, `systemShowsCopyConfirmation`, `CLEAR_AFTER_MILLIS = 30_000`. Implementação `AndroidSecureClipboard(context)` em `security/SecureClipboardImpl.kt` (hoje stub). Regras: F4-04 itens 1 a 5. A limpeza tem de acontecer com o app em segundo plano, bloqueado ou com o processo encerrado antes dos 30 s (mecanismo à escolha; por exemplo, `AlarmManager`/`WorkManager` com um marcador que não seja o texto, como o hash do clip guardado só em memória e, se o processo morrer, comparação pelo rótulo + carimbo de tempo). Nunca grava o texto copiado em disco.
- `RevealedSecretHolder` + `RevealedSecrets.newHolder()` / `RevealedSecrets.clearAll()`: guardador do segredo revelado de um item (F4-04 item 6). `clearAll()` esvazia todos os vivos; chamado no bloqueio (`AutoLock` travou), na sessão expirada e no logoff.
- "Sair e apagar chave" chama `clipboard.clearIfOurs()` e `RevealedSecrets.clearAll()`.
- **Decisão (revisão da Fase 4, B1, aceita pelo seguranca):** no Android 10 ou mais novo, com o app sem foco, o sistema não deixa ler a área de transferência; aos 30 s ela é limpa **sem conferir** (`clearPrimaryClip`). Se o usuário copiou outra coisa em outro app nesses 30 s, ela é apagada. Com o app em foco, só limpa se o token do clip for o do app. Implementação: `ClipboardGuard` (Handler + alarme inexato `setAndAllowWhileIdle` para `ClipboardClearReceiver`, não exportado); a limpeza pode atrasar até ~50 s; force-stop cancela o alarme.

### 9.4 Telas de senha (dev-android A), interface pública em `ui/passwords/PasswordsApi.kt`
- `PasswordsDeps(gateway, clipboard, repo, clock)`.
- `PasswordsContent(deps, onOpenItem)`: raiz da aba Senhas (F4-06, F4-07, F4-12). `BackHandler` próprio dentro de pasta.
- `PasswordDetailContent(deps, resourceId, onOpenUser, onOpenGroup)`: Detalhe (F4-08 a F4-10). ViewModel por item no store do MainShell, com `RevealedSecretHolder` limpo em `onCleared` e ao sair do Detalhe (o MainShell remove a tela da pilha: o ViewModel dela é descartado). "Mostrar" e "Copiar" fazem uma chamada só enquanto o Detalhe está aberto. `RESOURCE_GONE` → mensagem C21 e `repo.onResourceGone()`; `SESSION_EXPIRED` → `repo.reportSessionExpired()`.
- `TotpCodeView(code, clock, onCopy, onRollover, compact)`, `formatTotpCode`, `totpRemaining`, `normalizeForSearch`: reaproveitados por B.
- Abrir URL: só `http`/`https`, `Intent.ACTION_VIEW` no navegador do sistema; o app bloqueia ao sair, como sempre (não chamar `expectExternal`).
- Nada de `rememberSaveable`/`SavedStateHandle` com segredo, código, busca ou filtro com nome de item (C19). Busca e filtro ficam no ViewModel (memória).

### 9.5 Navegação e Códigos (dev-android B)
- `MainTab`: `DASHBOARD, USERS, PASSWORDS, CODES, ACTIONS` (decisão 1). Grupos e Atividade viram telas internas (`MainScreen.Groups`, `MainScreen.Activity`) abertas pela Central de ações e pelo Painel, com seta de voltar e barra inferior (F4-05).
- `MainScreen.PasswordDetail(resourceId)`: título = nome do item (ou "Item sem nome legível"), aberto pela aba Senhas e pela aba Códigos (tocar no nome).
- Aba Códigos (`ui/codes/**`, F4-11): ViewModel próprio que chama `gateway.totpCodes()` ao abrir e de novo no menor rollover visível (o núcleo guarda os segredos na memória: chamar a cada período não vai à rede). Erro por linha em `TotpCode.error`; erro geral com C2/C3/C4; `SESSION_EXPIRED` → `repo.reportSessionExpired()`. Lista só os itens com `hasTotp` de `repo.passwords` (chama `ensurePasswords()`), em ordem alfabética, com busca (`normalizeForSearch`). Rodapé fixo e vazio de F4-11.
- Painel: ação rápida "Senhas" (decisão 6). Ajustes > Sobre: "Servidor: Passbolt CE 5.10.0" de `repo.serverInfo` (`ensureServerInfo()` ao abrir Sobre; erro mostra "Versão indisponível").
- `MainShell` cria `PasswordsDeps(deps.gateway, deps.clipboard, repo)` uma vez e passa a A.
- Bloqueio e logoff: o store do MainShell some (repositório, ViewModels de Detalhe e Códigos); B chama também `RevealedSecrets.clearAll()` no `onDispose` do MainShell.

## 10. Fase 5: núcleo Go (escrita de senhas) — orquestrador, 27/12/2026
Base: `docs/LEVANTAMENTO-FASE5.md` e BACKLOG Fase 5 (F5-11, F5-13, F5-14, F5-17; decisões 1 a 11 aprovadas). Arquivo próprio `core/phase5.go` (+ testes). Todas as escritas usam `begin(true)` (somente leitura → `READ_ONLY`), `defer dropPendingKeys()`, `recover` para os pânicos da biblioteca (→ `METADATA_KEY_UNAVAILABLE` ou `INVALID_INPUT`), texto de erro fixo (nunca valor de campo nem texto do `jsonschema`) e tiram a entrada do `vault` TOTP do item ao terminar (sucesso ou falha depois de enviar).

**Ordem das verificações:** `NO_SESSION` → `READ_ONLY` → validação local (`INVALID_INPUT`, `TOTP_INVALID`) → `GET` do item (404 → `RESOURCE_GONE`) → nível de permissão (`PERMISSION_DENIED`) → `CONFLICT` → chave de metadados (`METADATA_KEY_UNTRUSTED`/`_UNAVAILABLE`) → escrita.

### 10.1 Leitura (acréscimos, sem quebrar a Fase 4)
- `Resource` ganha `"permission":"owner|update|read"` (nível da conta no item) e `"favoriteId":"uuid"` (vazio se não é favorito).
- `Folder` ganha `"permission":"owner|update|read"` (`contain[permission]` em `GET /folders.json`: validado no Docker, 10.8).
- `totpInfo(id)` → `{"algorithm":"SHA1","digits":6,"period":30}`: parâmetros não secretos do TOTP do item (para "TOTP configurado · SHA1 · 6 dígitos · 30 s"). Nunca o segredo.
- `totpPreview(json)` → JSON `TotpCode` (sem `id`): calcula o código de um TOTP digitado, sem rede e sem guardar. Entrada `{"secretKey":"...","algorithm":"SHA1","digits":6,"period":30}`. Inválido → `TOTP_INVALID`.

### 10.2 Entrada de criar e editar (`ResourceInput`)
```json
{"kind":"password|password_totp|totp","folderParentId":"","name":"","username":"","uris":[],
 "password":"","note":"","totp":{"secretKey":"BASE32","algorithm":"SHA1","digits":6,"period":30}}
```
- `kind` escolhe o tipo do servidor: com criação v5 permitida, `v5-default`, `v5-default-with-totp`, `v5-totp-standalone`; senão `password-and-description`, `password-description-totp`, `totp`. Nunca `v5-password-string`. Outros tipos: só leitura (decisão 9).
- `note` vai **dentro do segredo** (decisão 5). Descrição antiga dos metadados é preservada.
- `totp`: normalizado (maiúsculas, sem espaços e sem `=`) e validado com `core/totp.go` antes de cifrar.
- `String()` mascarado em todos os tipos que carregam segredo.

### 10.3 Chamadas novas
| Chamada | Retorno | Regras |
|---|---|---|
| `createResource(json)` | JSON `Resource` | Pasta de destino exige "pode editar" nela (exceto raiz e pasta pessoal). |
| `updateResource(id, expectedModified, json)` | JSON `Resource` | Campos ausentes no JSON = mantêm; `""` = limpa (`name` obrigatório). `totp` ausente = mantém; `"totp":null` = remove (muda o tipo); `totp` presente = substitui (pode mudar o tipo; validado no Docker, 10.8). Segredo só é enviado se `password`, `note` ou `totp` vierem (o 5.10 aceita PUT sem `secrets`, 10.8); quando enviado, é recifrado para **todos** com acesso (inclusive por grupo). Trocar `password` limpa `expired` (decisão 10). Campos desconhecidos de metadados e segredo voltam como vieram. `expectedModified` ≠ `modified` atual → `CONFLICT`, sem gravar. |
| `deleteResource(id)` | — | Dono ou "pode editar" (decisão 1). |
| `moveResource(id, folderParentId)` | — | `""` = raiz (o núcleo manda `null`; não usar `api.MoveResource`). Não mexe em permissões (decisão 8). 400 `has_folder_access`/`has_access` → `PERMISSION_DENIED`. |
| `setFavorite(id, on)` | JSON `Resource` | Qualquer acesso. Idempotente (já favorito + `on` = ok). |
| `simulateShare(id, changesJson)` | JSON `ShareSimulation` | Só dono. Não grava. |
| `shareResource(id, changesJson)` | JSON `[Permission]` | Só dono. Simula de novo, recifra para cada usuário que ganha acesso, `PUT /share` atômico. |
| `metadataKeyInfo()` | JSON `{"fingerprint":"40 HEX MAIÚSCULAS","trusted":bool}` | `trusted` = igual à impressão entregue por `trustMetadataKey`. Sem chave → `METADATA_KEY_UNAVAILABLE`. Só leitura. |
| `trustMetadataKey(fingerprint)` | — | O app chama logo depois do login com a impressão guardada no cofre (F5-17), ou depois de o usuário confiar. Não vai à rede. `""` = nenhuma confiada (escrita que cifra metadados → `METADATA_KEY_UNTRUSTED` com a impressão atual no texto). |

`changesJson` = `[{"kind":"user|group","id":"uuid","level":"owner|update|read|none"}]` (`none` = remover). Resultado sem dono → `NO_OWNER`. Mudança na própria permissão da conta (direta) → `SELF_ACTION` (decisão 7; a interface também esconde).

`ShareSimulation` = `{"added":[{"id","name","email","missingMetadataKey":bool}],"removed":[{"id","name","email"}]}` (usuários, membros de grupo já expandidos pelo servidor).

### 10.4 Chave de metadados (F5-17, decisão 11)
- Sem callback na biblioteca. Antes de toda escrita que cifra metadados, o núcleo compara a impressão da chave compartilhada atual (a que a biblioteca usaria) com a confiada; chama `SetTrustedMetadatakeyFingerprint` em minúsculas.
- Diferente ou nenhuma confiada → `METADATA_KEY_UNTRUSTED` (texto com a impressão atual em blocos de 4, para o app mostrar). Nada gravado, nenhuma chamada de escrita.
- Lista vazia, sem cópia para a conta, `UserID` nulo, chave expirada/excluída → `METADATA_KEY_UNAVAILABLE`.
- A cópia assinada pelo servidor (`zero_knowledge_key_share=false`) é aceita **se** a impressão for a confiada pelo usuário (essa é a conferência humana que substitui a assinatura). Validado no Docker com um segundo admin (10.8).
- A chave privada de metadados decifrada é usada e descartada por operação; nada de cache além do que a biblioteca exige.

### 10.5 Erros novos
| Código | Quando |
|---|---|
| `CONFLICT` | `modified` mudou desde que o formulário abriu |
| `PERMISSION_DENIED` | nível insuficiente, 403, ou 400 de acesso à pasta |
| `NO_OWNER` | o resultado deixaria o item sem dono (inclusive 400 `at_least_one_owner`) |
| `METADATA_KEY_UNTRUSTED` | chave de metadados diferente da confiada ou nenhuma confiada |
| `METADATA_KEY_UNAVAILABLE` | a conta não tem a chave de metadados ou ela não serve |

Outros 400 do servidor → `INVALID_INPUT` com texto fixo por campo (nome do campo, nunca valor). 401 → `NO_SESSION`. Sem resposta depois de enviar → `UNREACHABLE` (a tela diz "pode ou não ter sido feita").

### 10.6 Registro de chamadas
`maskPath` cobre `PUT/DELETE /resources/{id}.json`, `/share/resource/{id}.json`, `/share/simulate/resource/{id}.json`, `/move/resource/{id}.json`, `/favorites/resource/{id}.json`, `/favorites/{id}.json`, `/metadata/keys*` e `/metadata/session-keys*`. Nunca corpo nem query.

### 10.7 Testes
`httptest`: cada chamada com sucesso e cada erro da 10.5; `READ_ONLY`; 403; 404; timeout; v5 e v4; nunca `v5-password-string`; campos desconhecidos preservados; recifragem para membro de grupo; fila de chaves de sessão vazia; nenhum segredo fictício em JSON de saída, erro, `String()` ou registro. Ponta a ponta no Docker (F5-16), arquivo novo `core/fase5_e2e_test.go`, incluindo os [validar] desta seção.

### 10.8 O que o dev-core validou/mudou (27/12/2026)
Arquivos: `core/phase5.go` (novo), `core/phase5_test.go` (novo, `httptest`), `core/fase5_e2e_test.go` (novo, Docker). Em `core/phase4.go`: `permission`/`favoriteId` no `Resource`, `permission` no `Folder` (`GET /folders.json?contain[permission]=true`) e `permissionsView` (corpo de `resourcePermissions`, reaproveitado por `shareResource`). Em `core/core.go`: os 5 códigos da 10.5 e o campo `trustedMetaFP`, limpo em `close()` e `logout()`. `core/go.mod`: `santhosh-tekuri/jsonschema/v6` passou de indireta a direta (mesma versão). `core/phase4_test.go` e `core/fase4_nucleo_e2e_test.go`: só a expectativa do `Resource` e a lista de chaves permitidas, com os campos novos. `core/calllog.go` não mudou: `maskPath` já troca qualquer UUID por `{id}`, e o teste cobre as rotas novas.

**Gomobile** (todas `throws Exception`): `createResource(String): String`, `updateResource(String, String, String): String`, `deleteResource(String)`, `moveResource(String, String)`, `setFavorite(String, boolean): String`, `simulateShare(String, String): String`, `shareResource(String, String): String`, `metadataKeyInfo(): String`, `trustMetadataKey(String)`, `totpInfo(String): String`, `totpPreview(String): String`. Os métodos que já existiam não mudaram.

**Mudanças e detalhes em relação à 10.1 a 10.7 (o orquestrador decide se ficam):**
- **Sem os helpers de escrita da biblioteca.** Os corpos de `POST`/`PUT` são montados no núcleo. Motivos: `helper.CreateResourceGeneric`/`UpdateResourceGeneric` validam no modo estrito (recusariam os campos desconhecidos que a 10.3 manda preservar), não trocam o tipo, ignoram `""` na v4 (`omitempty`) e escolhem a chave de metadados sem filtrar expirada/excluída nem respeitar a impressão confiada. O documento final é validado contra o esquema embutido do tipo no modo tolerante. Falha → `INVALID_INPUT` com texto fixo. `recover` → `INVALID_INPUT` (o núcleo não chama `GetMetadataKey`, então o pânico da lista vazia não acontece).
- **`updateResource` ignora `kind` e `folderParentId`.** O tipo resulta de `totp`: Senha + objeto → Senha + TOTP; Senha + TOTP + `null` → Senha; Só TOTP + `null` → `INVALID_INPUT`; Senha + `null` → nada a remover. Mover é só por `moveResource`. `expectedModified` vazio → `INVALID_INPUT`.
- **Só TOTP** (`v5-totp-standalone`/`totp`): o segredo desses tipos não tem campo de notas, e decisão 5 proíbe notas nos metadados. Por isso `note` não vazio → `INVALID_INPUT`, e o mesmo para `username` e `password` não vazios. A descrição que já estiver nos metadados é preservada. **Pedido à interface:** esconder Usuário e Notas no tipo Só TOTP.
- **Validação local** (mensagem só com o nome do campo):
  - senha vazia é recusada ao criar e ao editar ("informe a senha"; o esquema aceitaria `""`);
  - limites: nome e usuário 255, URL 1024, até 32 URLs (v4: só 1), senha 4096, notas 50000 (v5) ou 10000 (v4), segredo TOTP 1024;
  - texto do erro: "nome: muito longo (máx. 255 caracteres)";
  - `note:""` tira `description` do segredo;
  - TOTP: `digits` 0 vale 6 e `period` 0 vale 30. Algoritmo, dígitos e período passam pelo `core/totp.go`. Gravado como `{"algorithm":"SHA1|SHA256|SHA512","secret_key":"BASE32 sem = e sem espaços","digits":n,"period":n}`.
- **Toda edição v5 recifra os metadados** com a chave ativa confiada, mesmo quando só a senha muda. Assim o item sai sempre na chave vigente, e o servidor recusa chave expirada (`isMetadataKeyNotExpired`). Consequência: **toda edição v5 exige a chave confiada**. Exceção: item pessoal (`user_key`) com `allow_usage_of_personal_keys` ligado, que é recifrado com a chave da própria conta, sem conferência.
- **Criar usa sempre a chave compartilhada**, nunca a pessoal. Repete a regra de expiração da biblioteca: data por política só com o plugin `passwordExpiryPolicies`, que o CE não tem.
- **Escolha da chave de metadados** (o núcleo não usa `GetMetadataKey`):
  - candidatas: as chaves com `expired` e `deleted` nulos; se houver mais de uma, vale a de `created` mais recente;
  - a cópia usada é a da conta (`user_id` = conta), decifrada com a chave da conta;
  - a cópia tem de ter `object_type` = `PASSBOLT_METADATA_PRIVATE_KEY`;
  - a chave pública anunciada tem de ser a mesma da privada decifrada;
  - a chave não pode estar expirada nem revogada.
  
  Qualquer falha → `METADATA_KEY_UNAVAILABLE`. A impressão é a da chave que de fato cifra.
- **Formato da impressão:** aceita 40 ou 64 hex (chaves OpenPGP v6). `trustMetadataKey` aceita espaços e minúsculas; outro formato → `INVALID_INPUT`. Não vai à rede e funciona antes do login. Com a sessão fechada → `NO_SESSION`.
- **Texto do `METADATA_KEY_UNTRUSTED`:**
  - sem impressão confiada: "nenhuma chave de metadados confirmada; impressão atual: XXXX XXXX …";
  - com outra impressão: "a chave de metadados do servidor mudou desde que você a confirmou; impressão atual: XXXX XXXX …".
- **Expiração:** trocar a senha manda `expired: null`. Se a política tiver `automatic_update`, manda a data nova. Mandar a mesma senha não conta como troca.
- **Conflito:** compara `modified`, que tem resolução de segundos. Duas edições no mesmo segundo não são detectadas (cabe na janela aceita em F5-13 item 5).
- **Tipos fora da decisão 9** em `updateResource` → `INVALID_INPUT` "edite este tipo de item no Passbolt pelo computador".
- **Pastas, ao mover e ao criar:**
  - destino inexistente, sem acesso ou só leitura → `PERMISSION_DENIED`;
  - origem só leitura → `PERMISSION_DENIED`;
  - item já na pasta pedida → sucesso sem chamada.
  
  Obs.: o servidor é mais permissivo que P7 (deixa tirar item da raiz ou de pasta pessoal sem "pode editar" no item). O núcleo segue P7.
- **`setFavorite`:** favoritar duas vezes dá 400 sem nomes de campo no 5.10. O núcleo relê o item e devolve sucesso se ele já for favorito. Do mesmo jeito, 404 ao desfavoritar → relê.
- **`simulateShare` exige o modo ligado** (`READ_ONLY` com ele desligado): é `POST` e só existe no fluxo de compartilhar.
- **`changesJson`:**
  - lista vazia, id inválido, nível desconhecido ou a mesma pessoa/grupo duas vezes → `INVALID_INPUT`;
  - mudanças que não mudam nada são ignoradas;
  - se nada muda, `shareResource` devolve as permissões sem gravar, e `simulateShare` devolve listas vazias.
- **`missingMetadataKey`:** `true` quando o usuário tem algum id em `missing_metadata_key_ids`. Esse `contain` só é permitido para admin; sem ele, vem `false`.
- **Item pessoal (`user_key`) compartilhado com alguém novo:** antes do `PUT /share`, um `PUT` passa os metadados para a chave compartilhada confiada (regra do servidor `isMetadataKeyTypeSharedOnSharedItem`).
- **Resultado das escritas:** depois de gravar, o núcleo relê o item (`favorite`, `permission`, `permissions`). Se a releitura falhar, devolve o que o servidor respondeu à escrita, para não dizer "falhou" a uma escrita que aconteceu.
- **Erros:**
  - 403 → `PERMISSION_DENIED`; 404 → `RESOURCE_GONE`; 401 → `NO_SESSION`;
  - 400/409/422: `at_least_one_owner` → `NO_OWNER`; `has_folder_access`/`has_access` → `PERMISSION_DENIED`; o resto → `INVALID_INPUT` "o servidor recusou o pedido (campo, regra, …)", só com nomes;
  - sem resposta: erro sem código ("context deadline exceeded", "dial tcp"), que o `CoreError.kt` já classifica como `UNREACHABLE`.
- **`totpInfo`** é leitura: funciona com somente leitura e usa e preenche a memória TOTP. **`totpPreview`** não exige sessão e devolve `{"code","digits","period","remaining"}` sem `id`. **Pedido ao orquestrador:** `parseTotpCode` recusa `id` vazio, então a prévia precisa de parser próprio no app.
- **Rotas que o núcleo chama:**
  - `GET /resources/{id}.json?contain[favorite]&contain[permission]&contain[permissions]`, com `[&contain[secret]]` quando o segredo muda;
  - `GET /folders/{id}.json?contain[permission]`;
  - `GET /users.json?filter[has-access][]={id}` (destinatários) e `?contain[missing_metadata_key_ids]` (simulação);
  - `GET /metadata/keys.json?contain[metadata_private_keys]`;
  - `POST /resources.json`, `PUT`/`DELETE /resources/{id}.json`, `PUT /move/resource/{id}.json`, `POST /favorites/resource/{id}.json`, `DELETE /favorites/{id}.json`;
  - `POST /share/simulate/resource/{id}.json` (resposta `changes.added[].User.id`) e `PUT /share/resource/{id}.json`.

**Correções da revisão de segurança da Fase 5 (`docs/security/REVISAO-FASE5.md`, B1, B2, B7, B8; sem mudança de assinatura gomobile, sem código novo):**
- **B1, `shareResource` confere a simulação confirmada.** Escolha: sem mudar a assinatura. A sessão guarda na memória o resultado do último `simulateShare` que deu certo: id do item, mudanças em forma canônica (a ordem do JSON e as maiúsculas do id não contam) e os conjuntos de ids de quem ganha e de quem perde acesso. Só ids, nada secreto. `shareResource` simula de novo e só grava se a simulação final for do mesmo item, com as mesmas mudanças e **exatamente** os mesmos dois conjuntos. Senão, ou sem simulação antes → `INVALID_INPUT` "o compartilhamento mudou; revise de novo", sem gravar nada (nem a troca para a chave compartilhada). Um `simulateShare` que falha apaga o anterior. `close()` e `logout()` esquecem. A simulação não é apagada depois do compartilhar: repetir com as mesmas mudanças compara de novo com o que o usuário confirmou. Quando nada muda (`permissions` vazio), não há comparação nem gravação. **Pedido ao app:** com esse erro, voltar ao resumo e chamar `simulateShare` de novo (o fluxo atual, Revisar → Confirmar, já manda as mesmas mudanças). O resto do risco (o servidor distribui as chaves públicas; o app não fixa as chaves dos outros usuários) continua, como na extensão oficial.
- **B2, segredo amarrado ao item e à conta.** Na edição (`contain[secret]`) e no compartilhar (`GET /secrets/resource/{id}.json`), o segredo só é usado se `resource_id` e `user_id` vierem preenchidos e iguais ao item e à conta. Senão → `DECRYPT_FAILED`, sem gravar. O 5.10 manda os dois campos (ponta a ponta passou).
- **B7, a conta não perde o próprio acesso.** `simulateShare` e `shareResource` → `SELF_ACTION` "esta mudança tira o seu próprio acesso ao item (inclusive pelo grupo)" se a conta estiver em `removed` da simulação (por exemplo, acesso só pelo grupo removido). Rebaixar o nível pelo grupo sem perder o acesso continua permitido (não aparece em `removed`).
- **B8, pânicos.** Cada escrita marca quando enviou um pedido que grava (a simulação não conta; a marca vale antes da resposta). Pânico depois disso → erro **sem código**, "sem resposta confirmada do servidor (unexpected EOF depois do envio): a operação pode ou não ter sido feita", que o `CoreError.kt` já classifica como `UNREACHABLE` pelo "unexpected eof" (C12). Antes do envio continua `INVALID_INPUT` "operação interrompida". `totpInfo`, `metadataKeyInfo`, `totpPreview` e `trustMetadataKey` também recuperam pânico (→ `INVALID_INPUT`). Sugestão: se o orquestrador preferir, um código próprio (ex.: `MAYBE_DONE:`) no lugar da dica de texto; exige mudar o `CoreError.kt`.

**Validado no Docker (Passbolt CE 5.10.0, `TestE2EFase5`, logo depois de `TestE2EFase4Dados`/`TestE2EFase4Nucleo`)**
- **`contain[permission]` em `GET /folders.json`:** aceito. Vem `owner` para o dono e `read` para o membro do grupo com quem a pasta foi compartilhada.
- **`PUT /resources/{id}.json` sem `secrets` no v5:** aceito. O segredo fica intacto, o `modified` muda e não há busca de destinatários. O servidor exige sempre `resource_type_id`: sem ele, aplica o tipo padrão (`presetOrAssertResourceType`), por isso o núcleo sempre o manda.
- **Troca de tipo num `PUT`:** `v5-default` → `v5-default-with-totp` → `v5-default` aceitos. Depois de acrescentar o TOTP, o membro do grupo gera o código certo (RFC 6238 SHA512/7/30). Depois de tirar, `totpCode` falha (memória invalidada).
- **Recifragem para membro de grupo:** `filter[has-access]` traz os membros. Depois de trocar a senha, o usuário comum, que só tem acesso pelo grupo, lê a senha nova. O `modified` muda quando só o segredo é trocado.
- **`expired: null`:** limpa a expiração (item expirado da semente). Editar sem trocar a senha mantém a expiração.
- **Mover para a raiz:** `{"folder_parent_id": null}` funciona. O `api.MoveResource` (que manda `{}`) recebe 400 `folder_parent_id`. Mover não muda as permissões. Pasta só de leitura: o núcleo recusa antes; o servidor também recusaria, com 400 `folder_parent_id.has_folder_access`, que vira `PERMISSION_DENIED`.
- **Último dono:** o servidor responde 400 `permissions.at_least_one_owner`, que vira `NO_OWNER`.
- **Leitura só:** `PUT` e `DELETE` crus dão **403** (`PERMISSION_DENIED`); o núcleo recusa antes. Favoritar com leitura funciona.
- **Segundo admin com a cópia vinda do servidor** (`zero_knowledge_key_share=false`, admin convidado e ativado depois da chave existir):
  - `GetMetadataKey` da biblioteca recusa a cópia, assinada pelo servidor. O mesmo vale para o usuário comum. Isso confirma o risco B3;
  - pelo núcleo, `metadataKeyInfo` mostra a mesma impressão do servidor; sem confiar, a criação dá `METADATA_KEY_UNTRUSTED`;
  - depois de `trustMetadataKey`, a criação funciona e a releitura independente confere.
- **`CONFLICT`:** `modified` antigo → `CONFLICT`, sem gravar.
- **`GetPendingSessionKeysCount() == 0`** depois de cada etapa, nos dois admins.
- **Criação:**
  - `v5-default`: metadados na `shared_key`, sem `description`; notas só no segredo. Releitura pela biblioteca igual;
  - `v5-totp-standalone` e `v5-default-with-totp`: TOTP igual ao RFC 6238, e `totpInfo` correto;
  - o usuário comum lê o item compartilhado com o grupo.
- **Compartilhamento:**
  - `simulateShare` com o grupo traz o membro (`usuario@example.com`, `missingMetadataKey: false`, de modo que `contain[missing_metadata_key_ids]` é aceito);
  - `shareResource` grava, e a lista mostra o grupo;
  - rebaixar a si mesmo → `SELF_ACTION`.
- **Exclusão:** depois de excluir, `getSecret`, excluir de novo e editar → `RESOURCE_GONE`.
- **Registro de chamadas:** sem segredo, UUID ou query.

- **B8, ajuste do orquestrador:** a escrita enviada sem resposta confirmada (pânico depois do envio) devolve o código explícito `UNREACHABLE:` (mapeado no `CoreError.kt`), em vez de depender das palavras do texto.

### 10.9 Complemento: criar e renomear pastas (pedido do usuário no aceite, 27/12/2026)
Arquivo próprio `core/phase5_folders.go` (stub do orquestrador já existe com as assinaturas) + testes. Mesmas regras gerais da seção 10: `begin(true)`, `withWriteTrack`/`recoverWrite`, `dropPendingKeys`, textos de erro fixos (nunca o nome digitado no texto do erro).

| Chamada | Retorno | Regras |
|---|---|---|
| `createFolder(name, folderParentId)` | JSON `Folder` (`id`, `name`, `folderParentId`, `unreadable:false`, `permission:"owner"`) | `name` com `TrimSpace`; vazio, mais de 256 caracteres (runas) ou com caractere de controle → `INVALID_INPUT`. `folderParentId` `""` = raiz (manda `null`); senão UUID válido (`INVALID_INPUT`) e a conta precisa de "pode editar" ou "dono" na pasta-mãe (`folderLevel`; menos → `PERMISSION_DENIED`; pasta-mãe inexistente → `RESOURCE_GONE`). `POST /folders.json` com `{"name","folder_parent_id"}` em claro (pasta v4: o 5.10 recusa criar pasta v5 pela API, 8.6). Se as configurações de tipos de metadados do servidor proibirem pasta v4, recusar antes de enviar com `INVALID_INPUT` e texto fixo (verificar a rota de configurações que a biblioteca já usa; se não houver como saber, deixar o servidor responder e mapear o 400). A pasta nova fica só da conta (o servidor não herda permissões da mãe para quem cria; confirmar no Docker). |
| `renameFolder(id, name)` | JSON `Folder` relido (`GET /folders/{id}.json?contain[permission]=1`) | Mesma validação de `name`. `id` inválido → `INVALID_INPUT`. Pasta inexistente ou sem acesso → `RESOURCE_GONE`. Nível menor que "pode editar" → `PERMISSION_DENIED`. Pasta com `metadata` cifrado → `INVALID_INPUT` com texto fixo (renomear pasta v5 fica para depois). Mesmo nome atual → sucesso sem escrita. `PUT /folders/{id}.json` com `{"name"}`. |

Erros do servidor: 400 → `INVALID_INPUT` (nome do campo, nunca valor); 403 → `PERMISSION_DENIED`; 404 → `RESOURCE_GONE`; sem resposta depois de enviar → `UNREACHABLE`. `maskPath` já troca UUID por `{id}`; conferir `/folders/{id}.json` no teste do registro.

Testes: `httptest` (sucesso na raiz e em subpasta, cada erro acima, `READ_ONLY`, nome com controle, 256/257 caracteres, corpo com `null` na raiz, mesmo nome sem escrita, pasta v5 recusada) e ponta a ponta no Docker em `core/fase5_e2e_test.go` (criar na raiz, criar subpasta, renomear, segundo usuário com "pode ler" numa pasta compartilhada recebe `PERMISSION_DENIED` ao criar dentro e ao renomear; a pasta nova não aparece para o outro usuário; limpeza no fim).

**O que o dev-core validou (27/12/2026, Passbolt CE 5.10.0, subteste `TestE2EFase5/pastas`; `core/phase5_folders.go`, testes em `core/phase5_folders_test.go`; `phase4.go`/`phase5.go` sem mudança; assinaturas gomobile iguais ao stub):**
- **Corpo aceito:** `POST /folders.json` com `{"name","folder_parent_id":null}` cria na raiz; com o UUID da mãe, cria a subpasta. A pasta sai v4 (nome em claro, sem `metadata`). `PUT /folders/{id}.json` só com `{"name"}` renomeia; a mãe e as permissões ficam iguais.
- **Permissões da pasta nova:** só a conta, como dono, inclusive dentro de pasta compartilhada com um grupo. O servidor não herda as permissões da mãe, e o membro do grupo não vê a pasta nova.
- **Nome:** 256 caracteres multibyte aceitos e gravados iguais; 257 → 400 `name.maxLength` (o núcleo recusa antes, `INVALID_INPUT`).
- **Pasta só de leitura:** criar dentro → 400 `folder_parent_id.has_folder_access`; renomear → **403**. As duas viram `PERMISSION_DENIED`, e o núcleo recusa antes de enviar. Pasta inexistente ou que a conta não vê → `RESOURCE_GONE` (o GET dá 404).
- **Configuração v4/v5:** a biblioteca lê `/metadata/types/settings.json` no login. Com `allow_creation_of_v4_folders=false`, o núcleo recusa com `INVALID_INPUT`, sem POST. O servidor também recusa a pasta v4 (400 sem nomes de campo → `INVALID_INPUT` "o servidor recusou o pedido"). Renomear pasta v4 que já existe continua funcionando nessa configuração. Mesmo com `allow_creation_of_v5_folders=true`, o 5.10 recusa pasta só com `metadata` (400 `name._required`), então não houve pasta v5 para testar ao vivo. A recusa de renomear pasta v5 só tem teste `httptest`.
- **Erros do núcleo:** os textos são fixos. Num 400, a lista de campos tira qualquer chave igual ao nome digitado. Sem resposta, volta sem código ("deadline exceeded", `UNREACHABLE`). Pânico depois do envio → `UNREACHABLE:` (pelo `recoverWrite` comum; o teste cobre só o pânico antes do envio). Se a releitura falha depois do `PUT`, o núcleo devolve o nome gravado, sem erro.
- **Registro de chamadas:** `POST /folders.json`, `GET`/`PUT /folders/{id}.json`, sem UUID, sem query e sem o nome da pasta.
- **Detalhes:** nome igual ao atual (comparação exata, depois do `trim`) → sucesso sem `PUT`; só mudar maiúsculas grava. O `id` da pasta-mãe aceita espaços em volta. "Caractere de controle" = categoria Cc do Unicode (inclui tab, quebra de linha, DEL e U+0080–U+009F); texto UTF-8 inválido → `INVALID_INPUT`.

## 11. Fase 5: lado Android (orquestrador, 27/12/2026)
Histórias F5-01 a F5-17, decisões 1 a 11 aprovadas, critérios C11 a C28.

### 11.1 Camada de dados (pronta, orquestrador)
- `data/ResourceWrite.kt`: `ResourceKind` (PASSWORD, PASSWORD_TOTP, TOTP), `TotpInput` (toString mascarado), `TotpChange` (Keep, Remove, Replace), `ResourceInput` (null = manter; `toJson()` no formato 10.2), `ShareChange` (level null = remover), `ShareSimulation`/`SharePerson`, `MetadataKeyInfo`, `TotpInfo` e parsers.
- `Resource` ganhou `permission: PermissionLevel` e `favoriteId`; `Folder` ganhou `permission`.
- `PassboltGateway`: `createResource`, `updateResource(id, expectedModified, input)`, `deleteResource`, `moveResource`, `setFavorite`, `simulateShare`, `shareResource`, `metadataKeyInfo`, `trustMetadataKey`, `totpInfo`, `totpPreview`. `GoPassboltGateway` com STUB até o `.aar` da Fase 5.
- `ErrorKind`: `CONFLICT`, `PERMISSION_DENIED`, `NO_OWNER`, `METADATA_KEY_UNTRUSTED`, `METADATA_KEY_UNAVAILABLE` (textos em `strings.xml`).
- `FakePassboltGateway`: as escritas passam por `write()` (READ_ONLY, writeResults, writes); `resourceInputs`, `shareChanges`, `writtenResource`, `shareSimulation`, `metadataKey`, `trustedFingerprints`, `totpInfos`, `preview`.

### 11.2 Telas de senha (dev-android A), `ui/passwords/PasswordsApi.kt`
- `PasswordsDeps.writes: PasswordWrites?` (null = modo desligado). `PasswordWrites(enabled, activityLog, actor, metadataKey, onMessage)`.
- `PasswordFormContent(deps, mode, onDone, onCancel)`: Nova senha e Editar (F5-01, F5-02, F5-04, F5-13, F5-14, C24, C27); usa `TotpEditor` de B; antes de gravar chama `writes.metadataKey.ensureTrusted()`.
- `PasswordsContent(..., onNewPassword)`; `PasswordDetailContent(..., onEdit, onShare, onDeleted)`; Mover (folha com seletor de pasta, F5-06), Excluir (decisões 1 e 2), Favoritar (F5-07, decisão 3) e as ações por nível (F5-12) ficam dentro do Detalhe.
- Gravação de atividade e regras de escrita: mesmo padrão de `ui/users/UserWrites.kt` (`runWrite`, geração do `ActivityLog`, C28), com as ações novas do `ActivityLog` (dev-seguranca-app).
- Depois de cada escrita: C26 (`repo.refreshPasswords()`, descarta segredo revelado).

### 11.3 Navegação, chave de metadados e Atividade (dev-android B), `ui/main/**`
- Rotas novas: `MainScreen.NewPassword(folderId)`, `EditPassword(id)`, `SharePassword(id)`, todas `isWrite` (somem ao desligar o modo, C11/C13).
- MainShell cria `PasswordWrites` só com o modo ligado e passa em `PasswordsDeps.writes`.
- `MetadataKeyGate` (`ui/main/MetadataKeyGate.kt`): diálogo de F5-17 renderizado pelo MainShell; usa o cofre do dev-seguranca-app e `gateway.trustMetadataKey`. No início de cada sessão (MainShell), entrega ao núcleo a impressão guardada (`trustMetadataKey(saved ?: "")`).
- Ajustes > Segurança > "Chave de metadados" (F5-17 itens 5 e 7; consulta com o modo desligado; troca só com a digital).
- Central de ações: "Nova senha"; rodapé atualizado. Textos da Atividade para as ações de senha (F5-15).

### 11.4 TOTP no formulário (dev-android B), `ui/totp/**`
`TotpEditorState(current, canRemove, required)` + `TotpEditor(state, gateway, clock, onSuggestName, onSuggestUsername, onExpectExternal)`. Câmera: CameraX + ZXing core (T1), permissão pedida só ao tocar "Ler QR", quadros só em memória, fecha no bloqueio e em segundo plano. `AndroidManifest.xml`: `CAMERA` com `uses-feature required=false` (orquestrador). Leitura do link com o leitor `otpauth://` do dev-seguranca-app; prévia com `gateway.totpPreview`.

### 11.5 Compartilhar (dev-android B), `ui/share/**`
`SharePasswordContent(deps, resourceId, onDone)`: F5-05 e decisão 7 (a própria linha não rebaixa nem remove; sempre um dono; simular antes de confirmar).

### 11.6 Segurança (dev-seguranca-app), `security/**`
Gerador (F5-04), leitor `otpauth://`, campo secreto (C24), impressão digital confiada no cofre (F5-17), ações de senha no `ActivityLog` e CSV (F5-15, T3). API publicada no topo de cada arquivo.

### 11.7 API de segurança entregue (dev-seguranca-app, 27/12/2026)
- **Gerador** `security/PasswordGenerator.kt`: `GeneratorOptions(length=20, upper, lower, digits, symbols, avoidAmbiguous=false)` com `.normalized()`, `.withClass(c, on)` (nunca desliga a última), `.withLength(n)`; `PasswordGenerator().generate(o): CharArray` (zerar ao descartar); `PasswordGenerator.strength(o)` → `PasswordStrength(bits, level: WEAK|MEDIUM|STRONG)`; `PasswordGeneratorPrefs(context).load()/save()/clear()` (só opções).
- **Link TOTP** `security/OtpAuthLink.kt`: `OtpAuthParser.parse(text)` → `Ok(link)` | `Hotp` | `Invalid(OtpAuthError)`; `looksLikeOtpAuth(text)`; `OtpAuthLink(secret, issuer, account, algorithm.wire, digits, period, shortSecret, suggestedName, suggestedUsername)`; `Base32Secret.check(input)` → `EMPTY|INVALID|SHORT|OK`, `Base32Secret.normalize(input)`.
- **Campo secreto (C24)** `security/SecretTextField.kt`: `SecretTextField(state: TextFieldState, label, ..., multiLine, revealed, onRevealedChange, actions)`; o `TextFieldState` fica no ViewModel; `NoPersonalizedLearning { }` envolve o formulário inteiro; `ExcludeFromAutofill()`; `TextFieldState.toCharArray()`, `.setSecret(chars)`, `.wipe()`.
- **Chave de metadados (F5-17)** em `Vault`: `trustedMetadataKey(): VaultResult<String?>` (`Ok(null)` = ainda não confirmada; `Error` ≠ não confirmada), `trustMetadataKeyFirstUse(fp): MetadataTrustWrite` (SAVED, DIFFERENT_ALREADY_TRUSTED, INVALID, NO_ACCOUNT, ERROR; sem digital), `replaceTrustedMetadataKey(activity, fp)` (Ajustes, com a digital); `MetadataKeyFingerprint.normalize/blocks/same`. `wipe()` apaga.
- **Atividade (F5-15)**: `ActivityAction.RESOURCE_CREATE/UPDATE/DELETE/SHARE/MOVE/FAVORITE/UNFAVORITE` (campo `target: USER|ITEM`); `security/ResourceActivity.kt`: `entry(...)`, `createDetail`, `updateDetail(Set<ResourceField>)`, `moveDetail`, `shareDetail`. Saneamento zera e-mail de alvo item e descarta campo com `otpauth:`.
- **CSV (T3)**: `data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado`, `tipo_alvo` = `usuario`|`item`. Entradas da Fase 3 continuam legíveis.

### 11.8 Complemento: pastas no app (pedido do usuário no aceite, 27/12/2026)
**Pronto (orquestrador):** `PassboltGateway.createFolder(name, folderParentId): Folder` e `renameFolder(id, name): Folder`; `parseFolder`; `FakePassboltGateway` (`write("createFolder", name, parentId)`, `write("renameFolder", id, name)`, `writtenFolder`); `ActivityTarget.FOLDER`, `ActivityAction.FOLDER_CREATE` e `FOLDER_RENAME`; `tipo_alvo` = `pasta` no CSV; textos "Pasta criada: X" e "Pasta renomeada: X" na Atividade (`ui/main/ActivityRules.kt`).

**Segurança (pronto, orquestrador):** `security/FolderActivity.kt` no padrão de `ResourceActivity`: `FolderActivity.entry(at, actorName, actorEmail, action, folderId, folderName, detail, outcome, errorCode)` (só ações com alvo `FOLDER`), `createDetail(parentName: String?)` = "em Raiz" ou "em <pasta>", `renameDetail(old, new)` = "<antigo> → <novo>". Saneamento: alvo `FOLDER` tem `targetEmail` vazio (como item). Testes (agente testes): CSV com `pasta`, leitura de registros antigos sem mudança, `ResourceActivity.entry` recusa alvo pasta e `FolderActivity.entry` recusa os outros.

**dev-android A (`ui/passwords/**`, `res/values/strings_passwords.xml`):**
1. Lista de senhas, com `deps.writes != null` e navegando por pastas (sem busca nem filtro ativos): ação **"Nova pasta"** ao lado de "+ Nova senha". Cria na pasta aberta (raiz = raiz). Some dentro de pasta em que a conta não tem "pode editar" ou "dono".
2. Dentro de uma pasta com "pode editar" ou "dono": ação **"Renomear pasta"** (na linha da trilha ou num menu de três pontos da pasta aberta). Pasta ilegível (`unreadable`): sem renomear.
3. Diálogo com um campo "Nome da pasta" (texto comum, não secreto), "Criar"/"Salvar" e "Cancelar". Validação local igual à do núcleo (vazio, mais de 256, controle) e nome igual a uma pasta irmã (sem diferenciar maiúsculas, depois do `trim`) → "Já existe uma pasta com esse nome aqui." sem chamar o gateway. Renomear com o mesmo nome fecha sem gravar.
4. Gravação pela trava global `PasswordWriteLock.Global` e o padrão `runPasswordWrite` (C28: confere `writes.enabled()` logo antes; geração do `ActivityLog`). Atividade com `FolderActivity`. Sucesso: mensagem "Pasta criada." / "Pasta renomeada.", `repo.refreshPasswords()`, e depois de criar abre a pasta nova. Erros: mesmos textos das escritas de senha (`UNREACHABLE` = "pode ou não ter sido feita"; `RESOURCE_GONE` recarrega a lista; `SESSION_EXPIRED` → `repo.reportSessionExpired()`).
5. Formulário **Nova senha** (só modo `New`): o campo Pasta mostra **"Raiz (só você)"** quando o destino é a raiz, e o seletor de pasta aberto pelo formulário mostra a linha da raiz como "Raiz (só você)". O seletor de **Mover** continua com "Raiz" (mover não muda quem tem acesso). O aviso das pastas continua.
6. Tema claro e escuro; nada de `rememberSaveable` com o nome digitado (C19: estado no ViewModel).

## 12. Fase 6: exclusão, grupos e membros (orquestrador, 27/12/2026)
Escopo decidido pelo usuário: excluir usuário (F6-01), grupos criar/renomear/excluir (F6-02), membros e gerente (F6-03), desligar colaborador (F6-04) e **excluir pasta só vazia**. Ficam para depois: ações em lote (F6-05) e compartilhar pasta. Teste no servidor real só com um usuário de teste novo que o usuário cria e grupos/pastas "PG teste"; o resto no Docker.

Regras gerais de escrita: as da seção 10 (`begin(true)`, `withWriteTrack`/`recoverWrite`, `dropPendingKeys`, textos de erro fixos sem valor digitado, `UNREACHABLE` depois do envio, uma escrita por vez no app, conferência C28 do modo logo antes, atividade sem segredo).

### 12.1 Núcleo (dev-core): `core/phase6.go` (stub pronto) + `core/users.go`
| Chamada | Retorno | Regras |
|---|---|---|
| `checkDelete(userId)` (já existe) | `{"deletable":bool,"reasons":["group_manager","resource_owner","folder_owner"],"groups":[{"id","name"}],"resourceCount":n,"folderCount":n}` | Acrescentar `groups` (de que ele é o único gerente, nomes pela lista de grupos), `resourceCount` e `folderCount` (contagem, nunca nomes de itens) a partir do corpo do dry-run. Própria conta → `SELF_ACTION`. Só leitura (não exige o modo). |
| `deleteUser(userId, confirmEmail)` (já existe) | — | Alinhar ao padrão da seção 10 (marcador de envio, `UNREACHABLE`). Ordem: `READ_ONLY` → guarda (própria conta `SELF_ACTION`, último admin ativo `LAST_ADMIN`) → e-mail (`CONFIRMATION_MISMATCH`) → dry-run de novo (bloqueado → `DELETE_BLOCKED`, nada enviado) → `DELETE`. 404 → `RESOURCE_GONE`. |
| `createGroup(name)` | JSON `Group` | Nome: trim, 1 a 255, sem controle (`INVALID_INPUT`). A conta logada entra como único gerente. Nome repetido (400 do servidor) → `INVALID_INPUT` com texto fixo. |
| `renameGroup(id, name)` | JSON `Group` | Mesma validação. Mesmo nome = sucesso sem escrita. Membros e gerentes não mudam. 404 → `RESOURCE_GONE`; 403 → `PERMISSION_DENIED`. |
| `simulateGroupDelete(id)` | `{"deletable":bool,"reason":"sole_owner"\|"has_access"\|"","resourceCount":n,"folderCount":n}` | Só grupo **sem acesso a nenhum item ou pasta** pode ser excluído (o 5.10 apaga junto o que só o grupo acessa). Dry-run do servidor: 400 `sole_owner` → `deletable:false`, `reason:"sole_owner"`, contagens do bloqueio; 200 com a lista de itens do grupo não vazia, ou alguma pasta com permissão do grupo → `deletable:false`, `reason:"has_access"`, contagens; nada → `deletable:true`, `reason:""`. Não grava. Não exige o modo. |
| `deleteGroup(id)` | — | Refaz a simulação antes: `sole_owner` ou `has_access` → `DELETE_BLOCKED`, nada enviado. Texto de `has_access`: "o grupo ainda tem acesso a senhas ou pastas; tire o compartilhamento na web antes (senão elas seriam apagadas junto)". |
| `updateGroupMembers(id, changesJson)` | JSON `Group` relido | `changesJson` = `[{"userId","manager":true|false|null}]` (`null` = sair). Aplica tudo de uma vez. Resultado sem gerente → `NO_MANAGER` sem enviar. Novo membro precisa ser usuário ativo (`INVALID_INPUT`). Segredos compartilhados com o grupo são cifrados para os novos membros (dry-run do servidor + `helper.UpdateGroup` ou equivalente próprio, como nas escritas da Fase 5); se a conta não consegue cifrar (não tem acesso aos segredos do grupo) → `PERMISSION_DENIED` com texto fixo "só um gerente do grupo com acesso às senhas dele pode adicionar membros". **[validar no Docker]** o que um admin que não é membro pode fazer: renomear, mudar gerente, remover e adicionar. |
| `deleteFolder(id)` | — | Só pasta vazia: sem subpastas e sem itens visíveis para a conta (pela lista de pastas e itens) → senão `NOT_EMPTY` sem enviar. `DELETE /folders/{id}.json` **sem** `cascade`. Nível exigido conforme o servidor (403 → `PERMISSION_DENIED`) **[validar]**; se o servidor avisar que há conteúdo que a conta não vê, `NOT_EMPTY`. 404 → `RESOURCE_GONE`. |

Erros novos: `DELETE_BLOCKED`, `NO_MANAGER`, `NOT_EMPTY` (constantes em `phase6.go`; já mapeados no app). Registro de chamadas: rotas `/groups*`, `/users/{id}*` e `/folders/{id}*` com `{id}`.
Testes: `httptest` de cada linha e erro; ponta a ponta no Docker (`core/fase6_e2e_test.go`): criar, renomear e excluir grupo; adicionar membro a grupo com senha compartilhada e o novo membro ler a senha; remover; trocar gerente; `NO_MANAGER`; o que o admin não-membro consegue; excluir usuário bloqueado (único dono) e liberado; excluir pasta vazia e recusar a cheia.

**O que o dev-core validou (27/12/2026, Passbolt CE 5.10.0; código do servidor lido no container e `TestE2EFase6`, logo depois de `TestE2EFase5`; `core/phase6.go`, `core/users.go`, testes em `core/phase6_test.go`; assinaturas gomobile iguais ao stub):**
- **Admin que não é membro do grupo** (`GroupsUpdateService`):
  - renomeia, promove, rebaixa e remove membros (200, gravado);
  - **adicionar é ignorado em silêncio**, com ou sem senhas compartilhadas no grupo: o `PUT` responde 200 e o membro não entra. O dry-run devolve `SecretsNeeded` e `Secrets` vazios. O servidor só aceita adição de quem é **gerente** do grupo, mesmo sendo admin;
  - por isso o núcleo recusa a adição antes de enviar (`PERMISSION_DENIED` "só um gerente do grupo com acesso às senhas dele pode adicionar membros") quando a conta não é gerente no estado atual, e confere na releitura que os novos membros entraram (se não entraram: o mesmo código, com "(as outras mudanças foram gravadas)");
  - um gerente que é usuário comum adiciona normalmente.
- **Cifragem para o novo membro:** o dry-run (`PUT /groups/{id}/dry-run.json`, mesmo corpo do `PUT`) responde no formato v1 `{"dry-run":{"SecretsNeeded":[{"Secret":{"resource_id","user_id"}}],"Secrets":[{"Secret":[{"resource_id","data"}]}]}}`. A cópia da conta vem **sem `user_id`**, então a amarra B2 confere só `resource_id` (a decifragem com a chave da conta é a outra garantia). O núcleo decifra a cópia, cifra para a chave pública do novo membro (conferindo a impressão anunciada, como na Fase 5) e manda `secrets` no `PUT`. No Docker, o membro novo decifrou a senha do grupo e, depois de removido, perdeu o acesso.
  - Recusas: o servidor pede cifragem para quem não está entrando → `INVALID_INPUT`, sem gravar; falta a cópia da conta → `PERMISSION_DENIED` (mesmo texto); a cópia não decifra → `DECRYPT_FAILED`.
- **Sem gerente:** o servidor também recusa, com 400 `groups_users.{n}.is_admin.at_least_one_group_manager`, que vira `NO_MANAGER`. O núcleo recusa antes. O grupo sem nenhum membro também conta como sem gerente.
- **Nome do grupo:** o limite é 255 (`maxLength`, `utf8Extended`). Nome repetido → 400 `name.group_unique` → `INVALID_INPUT` "já existe um grupo com esse nome". A recusa vale também para o mesmo nome **com outras maiúsculas** (collation do banco). O `PUT` só com `{"name"}` mantém os membros (o servidor só aplica `name` para admin).
- **Usuário que entra no grupo:** o servidor aceita usuário suspenso (só exige ativo e não excluído); o núcleo recusa pendente, suspenso, inexistente e quem não tem chave, como pede a tabela (`INVALID_INPUT` "só usuários ativos podem entrar no grupo").
- **Excluir pasta:** o servidor exige "pode editar" (direto ou pelo grupo). Com só leitura, `DELETE` cru → **403**; o núcleo recusa antes (`PERMISSION_DENIED`). "Pode editar" basta. Sem `cascade`, o servidor **move o conteúdo para a raiz, de todos os usuários, e não avisa**. Validado: um item que a conta não via (criado por outro usuário com "pode editar" na pasta) continuou e foi para a raiz do dono. Então `NOT_EMPTY` só cobre o que a conta vê (`GET /folders.json` e `/resources.json` com `filter[has-parent][]`, conferindo também o `folder_parent_id`). Nada se perde, mas o outro usuário vê o item sair da pasta.
- **Dry-run de exclusão de usuário:** liberado → 200. Bloqueado → 400 com `{"errors":{"groups":{"sole_manager":[grupos, com groups_users]},"resources":{"sole_owner":[itens]},"folders":{"sole_owner":[pastas]}}}`; cada chave só vem quando há bloqueio daquele tipo. Pelo código, pode vir também `groups_to_delete` (grupos em que ele é o único membro, que somem junto); o núcleo ignora. `sole_manager` só conta grupos com outros membros, e `sole_owner` só conteúdo compartilhado com mais alguém: o que é só dele é apagado junto, sem bloqueio (regra do servidor). `groups` usa o nome da lista de grupos; se a lista falhar, usa o do corpo. As contagens são o tamanho das listas.
- **Dry-run de exclusão de grupo:** bloqueado → 400 `{"errors":{"resources":{"sole_owner":[...]},"folders":{"sole_owner":[...]}}}`. Liberado → 200 com a **lista dos itens a que o grupo tem acesso** (só itens, nunca pastas; com nomes v4 em claro). O núcleo só usa o tamanho da lista; corpo ilegível → erro, nunca libera às cegas.
  - **Risco validado:** ao excluir, o servidor **apaga os itens e pastas que só o grupo acessa** (`findAcosOnlyAroCanAccess`), e o dry-run libera mesmo assim. No Docker, o item compartilhado só com o grupo deu 404 depois da exclusão.
  - **Decisão do orquestrador (aplicada):** o núcleo só exclui grupo sem acesso a nenhum item ou pasta (`reason:"has_access"`, linha da tabela acima).
    - Itens: contagem da lista do dry-run liberado.
    - Pastas: o servidor não as lista. O núcleo conta as pastas com permissão do grupo entre as que a conta vê (`GET /folders.json?contain[permissions]=1`). **Limite:** pasta que só o grupo acessa e a conta não vê não entra na conta. Nesse caso o servidor apaga só a pasta: os itens dela têm permissões próprias, entram na contagem de itens se o grupo tiver acesso, e vão para a raiz.
  - **Validado no Docker (`TestE2EFase6`):** grupo com 3 itens (um deles só do grupo) e 1 pasta → `has_access` 3/1, `DELETE_BLOCKED` sem enviar o `DELETE`, e os itens continuam. Depois de tirar o compartilhamento → `deletable:true`, exclusão feita, itens intactos.

**Desvios e detalhes em relação à tabela (o orquestrador decide se ficam):**
- `simulateGroupDelete` não exige o modo de alterações (é leitura, como `checkDelete`). Para as pastas, faz um `GET /folders.json?contain[permissions]=1` além do dry-run.
- **`updateGroupMembers`:**
  - lista vazia, id inválido, usuário repetido ou `manager` ausente ou que não seja `true`/`false`/`null` → `INVALID_INPUT`;
  - `null` para quem não é membro e papel igual ao atual não mudam nada; se nada muda, devolve o grupo sem gravar;
  - sem adições, não faz dry-run.
- **`deleteUser`:**
  - id inválido → `INVALID_INPUT`;
  - usuário que não está mais na lista → `RESOURCE_GONE` (antes era `INVALID_INPUT`);
  - o `DELETE` que encontra bloqueio (corrida depois do dry-run) também vira `DELETE_BLOCKED`.
- **`checkDelete`:** id inválido → `INVALID_INPUT`; 404 → `RESOURCE_GONE`; 403 → `PERMISSION_DENIED`.
- **`createGroup`:** a primeira chamada de rede já é a escrita. Pânico nela vira `UNREACHABLE`, pela regra comum do marcador.
- **Sem resposta:** volta sem código, com "deadline exceeded" ou "Client.Timeout exceeded". O `CoreError.kt` classifica os dois como `UNREACHABLE`.
- **`core/e2e_test.go` (Fase 3):** só a expectativa do `checkDelete` mudou para o formato novo. A exclusão do gerente único agora é recusada pelo núcleo (`DELETE_BLOCKED`) antes do `DELETE`.
- **Rotas que o núcleo chama:**
  - grupos: `GET /groups/{id}.json?contain[groups_users]=1`, `POST /groups.json`, `PUT /groups/{id}.json`, `PUT /groups/{id}/dry-run.json`, `DELETE /groups/{id}/dry-run.json`, `DELETE /groups/{id}.json`;
  - usuários: `GET /users.json`, `DELETE /users/{id}/dry-run.json`, `DELETE /users/{id}.json`;
  - pastas: `GET /folders/{id}.json?contain[permission]`, `GET /folders.json` e `GET /resources.json` com `filter[has-parent][]`, `GET /folders.json?contain[permissions]=1` (pastas do grupo), `DELETE /folders/{id}.json`.
  
  O registro mostra essas rotas com `{id}`, sem query, corpo nem nomes; os testes conferem.

### 12.2 App: camada de dados (pronta, orquestrador)
`data/Phase6.kt`: `DeleteCheck` (`reasons: Set<DeleteBlock>`, `groups: List<GroupRef>`, contagens), `GroupDeleteCheck`, `GroupMemberChange(userId, manager: Boolean?)`, parsers, `parseGroup`. `PassboltGateway`: `checkDelete`, `deleteUser`, `createGroup`, `renameGroup`, `simulateGroupDelete`, `deleteGroup`, `updateGroupMembers`, `deleteFolder`. `ErrorKind`: `DELETE_BLOCKED`, `NO_MANAGER`, `NOT_EMPTY` (textos em `strings.xml`). Fake: `deleteChecks`, `groupDeleteChecks`, `memberChanges`, `writtenGroup`; escritas por `write()`.

### 12.3 Atividade (pronta, orquestrador)
`ActivityTarget.GROUP` (CSV `grupo`); ações `DELETE` (usuário), `GROUP_CREATE`, `GROUP_RENAME`, `GROUP_DELETE`, `GROUP_MEMBERS`, `FOLDER_DELETE`. `security/GroupActivity.kt`: `entry(...)`, `renameDetail`, `membersDetail(List<MemberChange>)` (nomes e papel, nunca e-mail). Usuário: `ui/users/UserWrites.kt activityEntry`; pasta: `FolderActivity`. Textos e motivos na Atividade já mapeados.

### 12.4 Usuários (dev-android A): `ui/users/**`, `strings_users.xml`
API fixa em `ui/users/UserPhase6Api.kt` (`DeleteUserContent`, `OffboardUserContent`); rotas `MainScreen.DeleteUser`/`OffboardUser` já ligadas no MainShell; `UserDetailContent` já tem `onDelete`/`onOffboard`.
1. **Detalhe:** com alterações ligadas e fora da própria conta, ações "Desligar colaborador" (ativo ou suspenso) e "Excluir usuário" (qualquer status), no fim, em vermelho a de excluir.
2. **Excluir (F6-01; tela 10 e 11 da especificação):** ao abrir, `checkDelete`. Bloqueada → "Não é possível excluir <nome>" com os motivos ("É o único gerente de: Grupo A, Grupo B", "É o único dono de N senhas", "É o único dono de N pastas"), o que fazer (transferir na web ou trocar gerente pelo app) e botões "Suspender" (vai ao Detalhe) e "Voltar". Nada é excluído. Liberada → aviso de que é definitivo, campo "Digite o e-mail de <nome> para confirmar" (comparação sem maiúsculas/espaços; colar permitido), botão "Excluir" vermelho só habilitado com e-mail igual; durante o envio não sai (C12). Sucesso → "Usuário excluído." e volta a Usuários (recarrega). `DELETE_BLOCKED` no envio → volta à tela de bloqueio relendo o `checkDelete`. `UNREACHABLE` → "pode ou não ter sido feita", recarrega a lista e fecha. Atividade `DELETE` com alvo usuário.
3. **Desligar colaborador (F6-04):** lista de etapas com caixas (todas marcadas por padrão, desmarcáveis): "Suspender acesso" (só se ativo), "Remover dos grupos" (lista os grupos dele; some se não tiver), "Redefinir MFA" (só se tiver MFA), "Simular exclusão". Uma confirmação ("Desligar <nome>? Ele perde o acesso..."). Executa em ordem, uma por vez, cada uma com resultado (Feito, Falhou com motivo, Pulado). Remover de grupos = `updateGroupMembers(grupo, [userId → null])` por grupo; `NO_MANAGER` numa delas = falha só daquela, com o texto "é o único gerente". `SESSION_EXPIRED` ou `READ_ONLY` param tudo (as seguintes ficam "Não executada"). Ao fim: aviso fixo "As senhas que ele viu continuam conhecidas por ele: troque as importantes." e, se a simulação liberou, botão "Excluir agora" (`onDelete`). Cada etapa grava a própria atividade (SUSPEND, GROUP_MEMBERS com detalhe "−Nome", RESET_MFA). Nada é repetido sozinho.

### 12.5 Grupos (dev-android B): `ui/main/**` (GroupsScreens, navegação), `strings_main.xml`
1. **Lista de grupos:** com alterações ligadas, "+ Novo grupo" (diálogo com nome; validação local igual à do núcleo e nome repetido na lista sem diferenciar maiúsculas → "Já existe um grupo com esse nome."). Sucesso → "Grupo criado." e abre o grupo.
2. **Detalhe do grupo:** com alterações ligadas: "Renomear" (diálogo), "Gerenciar membros" e "Excluir grupo".
3. **Gerenciar membros:** tela com os membros atuais (papel Gerente/Membro, trocar por menu), remover (ícone), "Adicionar membro" (busca entre usuários **ativos** que ainda não são membros; entra como Membro). As mudanças ficam pendentes até "Revisar"; resumo (quem entra, sai, muda de papel) → "Salvar" grava tudo com uma chamada. Sem gerente no resultado → aviso e "Salvar" desabilitado. Sair com mudanças pendentes → "Descartar alterações?". `PERMISSION_DENIED` ao adicionar → texto do núcleo traduzido: "Só um gerente do grupo com acesso às senhas dele pode adicionar membros." Atividade `GROUP_MEMBERS` com `membersDetail`.
4. **Excluir grupo:** `simulateGroupDelete` ao tocar; bloqueado → "O grupo é o único dono de N senhas e N pastas. Transfira na web antes." sem excluir; liberado → confirmação digitando o nome do grupo; sucesso → "Grupo excluído." e volta à lista.
5. Central de ações: "Novo grupo" (com alterações ligadas). Recarregar grupos e usuários depois de cada escrita (`repo.refreshGroupsAndUsers`).

### 12.6 Pastas (dev-android C): `ui/passwords/**`, `strings_passwords.xml`
"Excluir pasta" ao lado de "Renomear" na pasta aberta (mesmas condições de nível). Pasta com subpastas ou itens na árvore carregada → diálogo informativo "A pasta não está vazia..." sem chamar o gateway. Vazia → confirmação simples ("Excluir a pasta <nome>?"); sucesso → "Pasta excluída.", sobe para a pasta-mãe e recarrega. `NOT_EMPTY` do núcleo → mesmo texto e recarrega. Atividade `FOLDER_DELETE` com `FolderActivity` (detalhe "em <pasta-mãe>"). Mesmos padrões de `FolderActionsViewModel` (trava global, C28, `UNREACHABLE` fecha e avisa).

### 12.7 Revisão de segurança da Fase 6 (orquestrador, 27/12/2026)
Parecer em `docs/security/REVISAO-FASE6.md`: nada grave nem médio. Corrigidos: **B1** (detalhe da atividade do desligamento usa o nome, nunca o e-mail: `personName`), **B2** (excluir usuário e desligar colaborador pegam `PasswordWriteLock.Global`; no desligamento, do começo ao fim), **B3/B6/B7** (textos: "pelo que sua conta vê" no excluir grupo; conteúdo invisível vai para a raiz no excluir pasta; o servidor apaga junto o que só a pessoa acessa e grupos em que ela é o único membro no excluir usuário). Aceitos e registrados: **B4** (janela curta entre a simulação e o `DELETE` do grupo: um compartilhamento feito nela seria apagado junto; o Passbolt não oferece exclusão condicional) e **B5** (pasta vazia decidida pelo `folder_parent_id` que o servidor manda; se faltar, o conteúdo vai para a raiz e nada se perde).
