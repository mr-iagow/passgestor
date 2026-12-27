package app.passgestor.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.security.MetadataKeyFingerprint
import app.passgestor.ui.UiError
import app.passgestor.ui.components.FieldLabel
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.OutlinedCard
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme

// Fase 5 (F5-17): diálogo "Confirmar a chave de metadados" e Ajustes > "Chave de metadados".

/** Subtítulo da linha de Ajustes: impressão confiada em blocos ou "Ainda não confirmada". */
@Composable
fun metadataKeySubtitle(saved: SavedMetadataKey): String = when (saved) {
    SavedMetadataKey.Loading -> stringResource(R.string.main_metadata_key_loading)
    SavedMetadataKey.None -> stringResource(R.string.main_metadata_key_not_confirmed)
    SavedMetadataKey.Failed -> stringResource(R.string.main_metadata_key_vault_failed)
    is SavedMetadataKey.Trusted -> MetadataKeyFingerprint.blocks(saved.fingerprint)
}

/**
 * Texto para o formulário (A) mostrar o resultado de [MetadataKeyGate.ensureTrusted] que impede
 * gravar (F5-17 itens 4 e 6): Changed com as duas impressões em blocos, Unavailable e Failed.
 * Ready e Cancelled: null (nada a mostrar; cancelar não tem aviso).
 */
@Composable
fun metadataKeyCheckMessage(check: MetadataKeyCheck): String? = when (check) {
    MetadataKeyCheck.Ready, MetadataKeyCheck.Cancelled -> null
    is MetadataKeyCheck.Changed -> stringResource(
        R.string.main_metadata_key_changed_detail,
        MetadataKeyFingerprint.blocks(check.trusted),
        MetadataKeyFingerprint.blocks(check.current),
    )
    MetadataKeyCheck.Unavailable -> stringResource(R.string.error_metadata_key_unavailable)
    is MetadataKeyCheck.Failed -> check.error.message()
}

/** Impressão digital em blocos de 4, monoespaçada; o leitor de tela lê os blocos. */
@Composable
private fun FingerprintText(fingerprint: String, modifier: Modifier = Modifier) {
    val blocks = MetadataKeyFingerprint.blocks(fingerprint)
    Text(
        blocks,
        style = MaterialTheme.typography.bodyLarge,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { contentDescription = blocks },
    )
}

/**
 * F5-17 itens 1 a 3: primeira escrita sem impressão guardada. "Confiar" guarda no cofre e a
 * gravação segue; "Cancelar" (ou tocar fora) não grava nada. Sem pedir a digital.
 */
@Composable
fun MetadataKeyTrustDialog(fingerprint: String, onTrust: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.main_metadata_key_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.main_metadata_key_dialog_text),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Column {
                    FieldLabel(stringResource(R.string.main_metadata_key_fingerprint_label))
                    FingerprintText(fingerprint)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onTrust) { Text(stringResource(R.string.main_metadata_key_trust)) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Ajustes > Segurança > "Chave de metadados" (F5-17 itens 5 e 7): a impressão confiada (ou
 * "Ainda não confirmada") e a atual do servidor. Se mudou, "Confiar na nova chave" mostra as duas
 * e pede a digital ([onReplace]). Funciona com "Permitir alterações" desligado.
 */
@Composable
fun MetadataKeyContent(
    state: MetadataKeySettingsState,
    onRetry: () -> Unit,
    onReplace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.main_metadata_key_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FieldLabel(stringResource(R.string.main_metadata_key_trusted_label))
                when (val saved = state.saved) {
                    is SavedMetadataKey.Trusted -> FingerprintText(saved.fingerprint)
                    SavedMetadataKey.None -> {
                        Text(
                            stringResource(R.string.main_metadata_key_not_confirmed),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            stringResource(R.string.main_metadata_key_not_confirmed_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> Text(
                        metadataKeySubtitle(saved),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        OutlinedCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FieldLabel(stringResource(R.string.main_metadata_key_current_label))
                val current = state.current
                when {
                    current.data != null -> FingerprintText(current.data)
                    current.error != null -> {
                        Text(
                            if (current.error.kind == ErrorKind.METADATA_KEY_UNAVAILABLE) {
                                stringResource(R.string.main_metadata_key_unavailable)
                            } else {
                                current.error.message()
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        TextButton(onClick = onRetry, enabled = !current.loading) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                    else -> Text(
                        stringResource(R.string.main_metadata_key_loading),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        val saved = state.saved
        if (state.changed) {
            MessageCard(text = stringResource(R.string.main_metadata_key_changed))
            Text(
                stringResource(R.string.main_metadata_key_replace_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrimaryButton(
                stringResource(R.string.main_metadata_key_replace),
                onReplace,
                enabled = state.canReplace,
                loading = state.replacing,
            )
        } else if (saved is SavedMetadataKey.Trusted && state.current.data != null) {
            MessageCard(text = stringResource(R.string.main_metadata_key_same), tone = MessageTone.INFO)
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ---- Previews (dados fictícios) ----

private const val PREVIEW_FP_A = "0123456789ABCDEF0123456789ABCDEF01234567"
private const val PREVIEW_FP_B = "89ABCDEF0123456789ABCDEF0123456701234567"

@ThemePreviews
@Composable
private fun MetadataKeyChangedPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            MetadataKeyContent(
                MetadataKeySettingsState(SavedMetadataKey.Trusted(PREVIEW_FP_A), Loadable(PREVIEW_FP_B)),
                {}, {},
            )
        }
    }
}

@ThemePreviews
@Composable
private fun MetadataKeyNonePreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            MetadataKeyContent(
                MetadataKeySettingsState(SavedMetadataKey.None, Loadable(error = UiError(ErrorKind.METADATA_KEY_UNAVAILABLE))),
                {}, {},
            )
        }
    }
}

@ThemePreviews
@Composable
private fun MetadataKeyDialogPreview() {
    PassGestorTheme {
        MetadataKeyTrustDialog(PREVIEW_FP_A, {}, {})
    }
}
