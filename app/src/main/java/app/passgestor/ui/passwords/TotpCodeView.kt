package app.passgestor.ui.passwords

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.TotpCode
import app.passgestor.ui.UiError
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Janela TOTP (número do período) no instante [nowMillis]; period <= 0 → 0. */
internal fun totpWindow(period: Int, nowMillis: Long): Long =
    if (period <= 0) 0 else Math.floorDiv(Math.floorDiv(nowMillis, 1000L), period.toLong())

/**
 * O código foi calculado numa janela anterior: agora falta mais tempo do que faltava no
 * cálculo (vale enquanto passou menos de um período, o caso de quem acabou de receber o código).
 */
internal fun totpIsStale(code: TotpCode, nowMillis: Long): Boolean =
    code.period > 0 && totpRemaining(code.period, nowMillis) > code.remaining

/** Código pronto para mostrar: sem erro, com dígitos e período válido. */
internal val TotpCode.showable: Boolean get() = error == null && code.isNotBlank() && period > 0

@Composable
internal fun TotpCodeViewImpl(
    code: TotpCode,
    clock: () -> Long,
    onCopy: () -> Unit,
    onRollover: () -> Unit,
    modifier: Modifier,
    compact: Boolean,
) {
    if (!code.showable) {
        Text(
            text = passwordErrorMessage(UiError(code.error ?: ErrorKind.TOTP_INVALID)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = modifier,
        )
        return
    }
    val currentClock by rememberUpdatedState(clock)
    val currentRollover by rememberUpdatedState(onRollover)
    var now by remember(code) { mutableLongStateOf(clock()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(code, lifecycle) {
        val period = code.period
        val start = currentClock()
        val window = totpWindow(period, start)
        // Uma chamada por janela, mesmo que o código novo demore ou falhe.
        var askedWindow = Long.MIN_VALUE
        if (totpIsStale(code, start)) {
            askedWindow = window
            currentRollover()
        }
        // F4-10 item 2: a contagem só roda com a tela visível (RESUMED).
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val t = currentClock()
                now = t
                val w = totpWindow(period, t)
                if (w != window && w != askedWindow) {
                    askedWindow = w
                    currentRollover()
                }
                delay(1000L - Math.floorMod(t, 1000L) + 10L)
            }
        }
    }
    val remaining = totpRemaining(code.period, now).coerceIn(0, code.period)
    val copyLabel = stringResource(R.string.passwords_totp_copy_description)
    val formatted = formatTotpCode(code.code)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = formatted,
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .clickable(role = Role.Button, onClickLabel = copyLabel, onClick = onCopy)
                .padding(vertical = 4.dp),
        )
        Spacer(Modifier.width(if (compact) 10.dp else 14.dp))
        Countdown(remaining, code.period, size = if (compact) 30 else 40)
        if (!compact) {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onCopy) { Text(stringResource(R.string.passwords_action_copy)) }
        }
    }
}

@Composable
private fun Countdown(remaining: Int, period: Int, size: Int) {
    val description = stringResource(R.string.passwords_totp_remaining_description, remaining)
    val low = remaining <= 5
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        CircularProgressIndicator(
            progress = { if (period > 0) remaining.toFloat() / period else 0f },
            modifier = Modifier.size(size.dp),
            color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            strokeWidth = 3.dp,
        )
        Text(
            text = remaining.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { },
        )
    }
}

// ---- Previews (dados fictícios) ----

@ThemePreviews
@Composable
private fun TotpCodePreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.surface) {
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                TotpCodeView(TotpCode("1", "123456", 6, 30, 17, null), { 13_000L }, {}, {})
                Spacer(Modifier.size(16.dp))
                TotpCodeView(TotpCode("2", "12345678", 8, 60, 4, null), { 56_000L }, {}, {}, compact = true)
                Spacer(Modifier.size(16.dp))
                TotpCodeView(TotpCode("3", "", 0, 0, 0, ErrorKind.TOTP_INVALID), { 0L }, {}, {})
            }
        }
    }
}
