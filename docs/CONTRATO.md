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
