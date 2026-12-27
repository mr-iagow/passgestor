package app.passgestor.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.passgestor.BuildConfig
import app.passgestor.R
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.security.CallLog
import app.passgestor.security.StoredAccount
import app.passgestor.ui.components.AppLogo
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.StatusBarIcons
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.AppearanceMode
import app.passgestor.ui.theme.PassGestorTheme

@Composable
fun appearanceLabel(mode: AppearanceMode): String = stringResource(
    when (mode) {
        AppearanceMode.SYSTEM -> R.string.main_appearance_system
        AppearanceMode.LIGHT -> R.string.main_appearance_light
        AppearanceMode.DARK -> R.string.main_appearance_dark
    },
)

/**
 * Ajustes (F2-15): conta, servidor, segurança, aplicativo (Aparência, Registro de chamadas à
 * API, Sobre) e "Sair e apagar chave". O tempo de bloqueio é só informativo nesta fase.
 * Segurança ganha "Permitir alterações" (F3-08 itens 1, 4 e 5): desabilitado sem
 * [canConfirmWrites]; ligar abre a biometria ([onWritesChange] true), desligar é na hora.
 */
@Composable
fun SettingsContent(
    me: User?,
    account: StoredAccount?,
    autoLockMinutes: Int,
    appearance: AppearanceMode,
    onAppearanceChange: (AppearanceMode) -> Unit,
    onLockNow: () -> Unit,
    onOpenCallLog: () -> Unit,
    onOpenAbout: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    writesEnabled: Boolean = false,
    canConfirmWrites: Boolean = false,
    writesBusy: Boolean = false,
    onWritesChange: (Boolean) -> Unit = {},
    /** Fase 5 (F5-17 item 7): impressão confiada em blocos ou "Ainda não confirmada"; null = sem a linha. */
    metadataKeySubtitle: String? = null,
    onOpenMetadataKey: () -> Unit = {},
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val unknown = stringResource(R.string.main_settings_unknown)
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SectionHeader(stringResource(R.string.main_settings_account))
        val name = me?.fullName ?: account?.displayName?.takeIf { it.isNotBlank() } ?: account?.email ?: unknown
        val email = me?.email ?: account?.email
        ListRow(
            title = name,
            subtitle = when {
                me != null -> stringResource(R.string.main_settings_account_meta, me.email, me.role)
                email != null -> email
                else -> null
            },
        )

        SectionHeader(stringResource(R.string.main_settings_server))
        ListRow(title = hostOf(account?.serverUrl) ?: unknown)
        ListRow(
            title = stringResource(R.string.main_settings_fingerprint),
            subtitle = account?.fingerprint?.takeIf { it.isNotBlank() }?.let(::groupFingerprint) ?: unknown,
        )

        SectionHeader(stringResource(R.string.main_settings_security))
        SwitchRow(
            title = stringResource(R.string.main_settings_writes),
            subtitle = stringResource(
                when {
                    !canConfirmWrites && !writesEnabled -> R.string.main_settings_writes_unavailable
                    writesEnabled -> R.string.main_settings_writes_on
                    else -> R.string.main_settings_writes_off
                },
            ),
            checked = writesEnabled,
            // Desligar nunca fica bloqueado; ligar exige conta guardada e biometria.
            enabled = !writesBusy && (writesEnabled || canConfirmWrites),
            onCheckedChange = onWritesChange,
        )
        if (metadataKeySubtitle != null) {
            ListRow(
                title = stringResource(R.string.main_settings_metadata_key),
                subtitle = metadataKeySubtitle,
                onClick = onOpenMetadataKey,
            )
        }
        ListRow(
            title = stringResource(R.string.main_settings_autolock),
            subtitle = pluralStringResource(R.plurals.main_settings_autolock_value, autoLockMinutes, autoLockMinutes),
        )
        ListRow(
            title = stringResource(R.string.main_settings_lock_now),
            onClick = onLockNow,
            showChevron = false,
        )

        SectionHeader(stringResource(R.string.main_settings_app))
        ListRow(
            title = stringResource(R.string.main_settings_appearance),
            subtitle = appearanceLabel(appearance),
            onClick = { choosing = true },
        )
        ListRow(
            title = stringResource(R.string.main_settings_call_log),
            subtitle = stringResource(R.string.main_settings_call_log_sub, CallLog.RETENTION_DAYS.toInt()),
            onClick = onOpenCallLog,
        )
        ListRow(
            title = stringResource(R.string.main_settings_about),
            onClick = onOpenAbout,
        )

        Spacer(Modifier.height(20.dp))
        ListRow(
            title = stringResource(R.string.main_settings_sign_out),
            titleColor = MaterialTheme.colorScheme.error,
            onClick = onSignOut,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (choosing) {
        AppearanceDialog(
            current = appearance,
            onChoose = {
                choosing = false
                onAppearanceChange(it)
            },
            onDismiss = { choosing = false },
        )
    }
}

/** Linha com interruptor; a linha inteira alterna (semântica de Switch para leitores de tela). */
@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun AppearanceDialog(current: AppearanceMode, onChoose: (AppearanceMode) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_settings_appearance)) },
        text = {
            Column(Modifier.selectableGroup()) {
                AppearanceMode.entries.forEach { mode ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = mode == current, role = Role.RadioButton, onClick = { onChoose(mode) }),
                    ) {
                        RadioButton(selected = mode == current, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(appearanceLabel(mode), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Sobre (F2-15 item 4): logo próprio, sem o logo do Passbolt. */
@Composable
fun AboutContent(
    modifier: Modifier = Modifier,
    serverInfo: Loadable<app.passgestor.data.ServerInfo> = Loadable(),
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppLogo()
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.main_about_tagline),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.main_about_version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Fase 4 (contrato 9.5): versão do servidor de `serverInfo()`; erro nunca é sessão expirada.
        val info = serverInfo.data
        val serverText = when {
            info != null && info.version.isNotBlank() && info.edition.isNotBlank() ->
                stringResource(R.string.main_about_server, info.edition.uppercase(), info.version)
            info != null && info.version.isNotBlank() ->
                stringResource(R.string.main_about_server_no_edition, info.version)
            serverInfo.loading -> stringResource(R.string.main_about_server_loading)
            else -> stringResource(R.string.main_about_server_unavailable)
        }
        Text(
            stringResource(R.string.main_about_server_label) + ": " + serverText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.main_about_dev),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.main_about_independent),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.main_about_font),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * "Sair deste aparelho?" (F2-16, F3-05 item 12), sem barras. Avisa que o registro de chamadas e a
 * atividade deste aparelho também são apagados.
 * Depois de "Sair e apagar" os botões ficam desabilitados até o app sair desta área.
 */
@Composable
fun SignOutContent(onConfirm: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    var signingOut by remember { mutableStateOf(false) }
    StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.main_signout_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.main_signout_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                signingOut = true
                onConfirm()
            },
            enabled = !signingOut,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp),
        ) {
            if (signingOut) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(stringResource(R.string.main_signout_confirm), style = MaterialTheme.typography.titleSmall)
        }
        SecondaryButton(stringResource(R.string.action_cancel), onCancel, enabled = !signingOut)
    }
}

// ---- Previews (dados fictícios) ----

private val previewAccount = StoredAccount(
    serverUrl = "https://pass.example.com",
    fingerprint = "0123456789ABCDEF0123456789ABCDEF01234567",
    keyFileName = "chave.asc",
    displayName = "Ana Souza",
    email = "ana.souza@example.com",
)

@ThemePreviews
@Composable
private fun SettingsPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            SettingsContent(
                me = User("1", "ana.souza@example.com", "Ana", "Souza", "admin", UserStatus.ACTIVE, ""),
                account = previewAccount,
                autoLockMinutes = 2,
                appearance = AppearanceMode.SYSTEM,
                onAppearanceChange = {}, onLockNow = {}, onOpenCallLog = {}, onOpenAbout = {}, onSignOut = {},
                canConfirmWrites = true,
                metadataKeySubtitle = "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567",
            )
        }
    }
}

@ThemePreviews
@Composable
private fun AboutPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) { AboutContent() }
    }
}

@ThemePreviews
@Composable
private fun SignOutPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) { SignOutContent({}, {}) }
    }
}
