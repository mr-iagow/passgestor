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
