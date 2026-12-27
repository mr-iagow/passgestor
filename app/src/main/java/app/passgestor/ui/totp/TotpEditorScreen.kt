package app.passgestor.ui.totp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.passgestor.R
import app.passgestor.data.PassboltGateway
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.security.OtpAuthLink
import app.passgestor.security.SecretCheck
import app.passgestor.security.SecretTextField
import app.passgestor.security.TotpAlgorithm
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.OutlinedCard
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.passwords.formatTotpCode
import app.passgestor.ui.passwords.totpRemaining
import kotlinx.coroutines.delay

/** Implementação de [TotpEditor] (F5-08). */
@Composable
internal fun TotpEditorSection(
    state: TotpEditorState,
    gateway: PassboltGateway,
    clock: () -> Long,
    onSuggestName: (String) -> Unit,
    onSuggestUsername: (String) -> Unit,
    modifier: Modifier = Modifier,
    onExpectExternal: () -> Unit = {},
) {
    val suggestName by rememberUpdatedState(onSuggestName)
    val suggestUsername by rememberUpdatedState(onSuggestUsername)
    val applySuggestions: (TotpLinkResult?) -> Unit = { r ->
        if (r is TotpLinkResult.Applied) {
            r.suggestedName?.takeIf { it.isNotBlank() }?.let(suggestName)
            r.suggestedUsername?.takeIf { it.isNotBlank() }?.let(suggestUsername)
        }
    }

    // Link colado no campo Segredo (F5-08 item 2) e prévia nova a cada mudança.
    LaunchedEffect(state) {
        snapshotFlow { state.secret.text }
            .collect { applySuggestions(state.onSecretEdited()) }
    }
    LaunchedEffect(state, state.inputVersion, state.editing) {
        delay(PREVIEW_DEBOUNCE_MS)
        state.refreshPreview(gateway, clock())
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state.mode) {
            TotpEditorMode.CURRENT -> CurrentTotp(state)
            TotpEditorMode.REMOVED -> MessageCard(
                text = stringResource(R.string.totp_removed),
                tone = MessageTone.INFO,
            ) {
                TextButton(onClick = state::undoRemove) { Text(stringResource(R.string.totp_undo)) }
            }
            TotpEditorMode.NEW, TotpEditorMode.REPLACING -> EditingTotp(
                state = state,
                gateway = gateway,
                clock = clock,
                applySuggestions = applySuggestions,
                onExpectExternal = onExpectExternal,
            )
        }
    }
}

private const val PREVIEW_DEBOUNCE_MS = 300L

/**
 * Antes de sair do app para as configurações (permissão de câmera negada de vez): o MainShell
 * fornece a tolerância curta do AutoLock com sessão aberta (o formulário de A não a conhece).
 */
val LocalTotpExpectExternal = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
private fun CurrentTotp(state: TotpEditorState) {
    val info = state.current ?: return
    var askRemove by remember { mutableStateOf(false) }
    Text(
        stringResource(R.string.totp_configured, info.algorithm, info.digits, info.period),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = state::startReplace) { Text(stringResource(R.string.totp_replace)) }
        if (state.canRemove) {
            TextButton(onClick = { askRemove = true }) {
                Text(stringResource(R.string.totp_remove), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (askRemove) {
        AlertDialog(
            onDismissRequest = { askRemove = false },
            title = {
                Text(
                    if (state.itemName.isBlank()) stringResource(R.string.totp_remove_title)
                    else stringResource(R.string.totp_remove_title_named, state.itemName),
                )
            },
            text = { Text(stringResource(R.string.totp_remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askRemove = false
                    state.remove()
                }) { Text(stringResource(R.string.totp_remove_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { askRemove = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun EditingTotp(
    state: TotpEditorState,
    gateway: PassboltGateway,
    clock: () -> Long,
    applySuggestions: (TotpLinkResult?) -> Unit,
    onExpectExternal: () -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val shellExpectExternal = LocalTotpExpectExternal.current
    val hasCamera = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val permanently = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        state.onPermissionResult(granted, permanently)
    }

    if (state.mode == TotpEditorMode.REPLACING) {
        Text(
            stringResource(R.string.totp_new_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            stringResource(R.string.totp_new_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasCamera) {
            OutlinedButton(onClick = {
                // F5-08 item 5: a permissão de câmera só é pedida aqui, no toque.
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (state.onScanTapped(granted) == TotpScanStep.REQUEST_PERMISSION) {
                    permission.launch(Manifest.permission.CAMERA)
                }
            }) { Text(stringResource(R.string.totp_scan)) }
        }
        OutlinedButton(onClick = { applySuggestions(pasteLink(state, SystemLinkClipboard(context))) }) {
            Text(stringResource(R.string.totp_paste))
        }
        if (state.mode == TotpEditorMode.REPLACING) {
            TextButton(onClick = state::cancelReplace) { Text(stringResource(R.string.totp_cancel_replace)) }
        }
    }

    val check = state.secretCheck
    SecretTextField(
        state = state.secret,
        label = stringResource(R.string.totp_secret_label),
        isError = check == SecretCheck.INVALID,
        supportingText = when (check) {
            SecretCheck.INVALID -> stringResource(R.string.security_totp_secret_invalid)
            SecretCheck.SHORT -> stringResource(R.string.security_totp_secret_short)
            else -> stringResource(R.string.totp_secret_hint)
        },
        modifier = Modifier.fillMaxWidth(),
    )

    state.message?.let { msg ->
        MessageCard(text = messageText(msg)) {
            if (msg == TotpMessage.CAMERA_DENIED && state.cameraBlocked) {
                TextButton(onClick = {
                    onExpectExternal()
                    shellExpectExternal()
                    openAppSettings(context)
                }) { Text(stringResource(R.string.totp_open_settings)) }
            }
        }
    }

    AdvancedOptions(state)
    TotpPreview(state, gateway, clock)

    if (state.cameraOpen && activity != null) {
        QrScannerDialog(
            message = state.message?.takeIf {
                it == TotpMessage.QR_NOT_TOTP || it == TotpMessage.HOTP || it == TotpMessage.LINK_INVALID
            }?.let { messageText(it) },
            onDecoded = { text -> applySuggestions(state.onQrDecoded(text)) },
            onError = state::onCameraError,
            onClose = state::closeCamera,
        )
    }
}

@Composable
private fun messageText(m: TotpMessage): String = stringResource(
    when (m) {
        TotpMessage.HOTP -> R.string.security_otpauth_hotp
        TotpMessage.LINK_INVALID -> R.string.security_otpauth_invalid
        TotpMessage.QR_NOT_TOTP -> R.string.totp_qr_not_totp
        TotpMessage.CAMERA_DENIED -> R.string.totp_camera_denied
        TotpMessage.CAMERA_ERROR -> R.string.totp_camera_error
        TotpMessage.CLIPBOARD_EMPTY -> R.string.totp_clipboard_empty
    },
)

@Composable
private fun AdvancedOptions(state: TotpEditorState) {
    val toggleLabel = stringResource(if (state.advancedOpen) R.string.totp_advanced_hide else R.string.totp_advanced_show)
    TextButton(
        onClick = { state.advancedOpen = !state.advancedOpen },
        modifier = Modifier.semantics { contentDescription = toggleLabel },
    ) {
        Text(stringResource(R.string.totp_advanced))
        Spacer(Modifier.width(4.dp))
        Icon(
            if (state.advancedOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
        )
    }
    if (!state.advancedOpen) return
    Text(stringResource(R.string.totp_algorithm), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TotpAlgorithm.entries.forEach { a ->
            FilterChip(
                selected = state.algorithm == a,
                onClick = { state.chooseAlgorithm(a) },
                label = { Text(a.wire) },
            )
        }
    }
    Text(stringResource(R.string.totp_digits), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (OtpAuthLink.MIN_DIGITS..OtpAuthLink.MAX_DIGITS).forEach { d ->
            FilterChip(
                selected = state.digits == d,
                onClick = { state.chooseDigits(d) },
                label = { Text(d.toString()) },
            )
        }
    }
    val periodInvalid = state.period == null
    NoPersonalizedLearning {
        OutlinedTextField(
            value = state.periodText,
            onValueChange = state::changePeriod,
            label = { Text(stringResource(R.string.totp_period)) },
            singleLine = true,
            isError = periodInvalid,
            supportingText = if (periodInvalid) {
                { Text(stringResource(R.string.totp_period_invalid)) }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Prévia (F5-08 item 4): código e contagem; não copiável; refeita quando a janela vira. */
@Composable
private fun TotpPreview(state: TotpEditorState, gateway: PassboltGateway, clock: () -> Long) {
    val code = state.preview
    val error = state.previewError
    if (code == null && error == null) return
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(code) {
        while (code != null) {
            now = clock()
            if (state.previewExpired(now)) state.refreshPreview(gateway, now)
            delay(1_000L - Math.floorMod(now, 1_000L))
        }
    }
    OutlinedCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.totp_preview_title), style = MaterialTheme.typography.labelLarge)
            if (code != null && code.code.isNotEmpty()) {
                val shown = formatTotpCode(code.code)
                val remaining = totpRemaining(code.period, now)
                val remainingText = stringResource(R.string.totp_preview_remaining, remaining)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                ) {
                    Text(
                        shown,
                        style = MaterialTheme.typography.headlineSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        remainingText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.totp_preview_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.totp_preview_error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}
