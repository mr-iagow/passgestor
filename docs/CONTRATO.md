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
- **Nunca** registrar corpo, cabeçalhos, cookies, query string nem fragmento. Caminho só com `path` (IDs de usuário/grupo no caminho são permitidos).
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
