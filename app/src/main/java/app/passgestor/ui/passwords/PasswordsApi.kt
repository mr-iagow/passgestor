package app.passgestor.ui.passwords

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.passgestor.data.PassboltGateway
import app.passgestor.data.TotpCode
import app.passgestor.security.SecureClipboard
import app.passgestor.ui.main.MainRepository
import java.text.Normalizer
import java.util.Locale

// Contrato 9.4: interface pública de ui/passwords (dev-android A), usada pelo MainShell e pela
// aba Códigos (dev-android B). Nomes e parâmetros fixos; os corpos ficam nos outros arquivos
// do pacote (PasswordsScreen.kt, PasswordDetailScreen.kt, TotpCodeView.kt).

/** O que as telas de senha precisam. Criado uma vez pelo MainShell (B). */
class PasswordsDeps(
    val gateway: PassboltGateway,
    val clipboard: SecureClipboard,
    /** passwords, groups, users, ensurePasswords/refreshPasswords, onResourceGone, reportSessionExpired. */
    val repo: MainRepository,
    /** Relógio da contagem TOTP; testes passam um falso. */
    val clock: () -> Long = System::currentTimeMillis,
)

/**
 * Raiz da aba Senhas (F4-06, F4-07, F4-12): lista, busca, pastas com trilha, filtros.
 * Chama `repo.ensurePasswords()` ao entrar. Estado de busca, filtro e pasta num ViewModel do
 * store do MainShell (mantido ao trocar de aba, some no bloqueio).
 * "Voltar" dentro de uma pasta sobe um nível: `BackHandler(enabled = dentro de pasta)` próprio,
 * composto depois do BackHandler do MainShell (como UserActions.kt), por isso tem prioridade.
 */
@Composable
fun PasswordsContent(
    deps: PasswordsDeps,
    onOpenItem: (resourceId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PasswordsRoot(deps, onOpenItem, modifier)
}

/**
 * Detalhe do item (F4-08 a F4-10, F4-12, F4-13). ViewModel por item com um
 * `RevealedSecretHolder`, limpo ao sair (onCleared) e em `RevealedSecrets.clearAll()`.
 * RESOURCE_GONE: mensagem C21 e `repo.onResourceGone()`; SESSION_EXPIRED: `repo.reportSessionExpired()`.
 */
@Composable
fun PasswordDetailContent(
    deps: PasswordsDeps,
    resourceId: String,
    onOpenUser: (userId: String) -> Unit,
    onOpenGroup: (groupId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    PasswordDetailRoot(deps, resourceId, onOpenUser, onOpenGroup, modifier)
}

/**
 * Componente do código TOTP (F4-10), reaproveitado na aba Códigos (B): código agrupado,
 * contagem regressiva com indicador circular, toque copia. A contagem é calculada por
 * [totpRemaining] com [clock]; ao zerar chama [onRollover] (quem chama busca o código novo).
 * Só anima com a tela visível. [compact] = linha da aba Códigos.
 *
 * Com [TotpCode.error] (ou código vazio), mostra a mensagem do erro no lugar do código
 * (F4-10 item 5, F4-11 item 6) e não conta nem copia.
 */
@Composable
fun TotpCodeView(
    code: TotpCode,
    clock: () -> Long,
    onCopy: () -> Unit,
    onRollover: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    TotpCodeViewImpl(code, clock, onCopy, onRollover, modifier, compact)
}

/** "123456" → "123 456"; 7 → "123 4567"; 8 → "1234 5678" (F4-10 item 1). */
fun formatTotpCode(code: String): String {
    val c = code.trim()
    if (c.length < 5) return c
    val half = c.length / 2
    return c.substring(0, half) + " " + c.substring(half)
}

/** Segundos até trocar (1..period) no instante [nowMillis]; period <= 0 → 0. */
fun totpRemaining(period: Int, nowMillis: Long): Int {
    if (period <= 0) return 0
    val seconds = Math.floorDiv(nowMillis, 1000L)
    return (period - Math.floorMod(seconds, period.toLong())).toInt()
}

private val combiningMarks = Regex("\\p{Mn}+")

/** Busca sem acento e sem maiúsculas (F4-06 item 3, F4-11 item 5). Reaproveitada por B. */
fun normalizeForSearch(text: String): String =
    combiningMarks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)
