package app.passgestor.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PassIcons
import app.passgestor.ui.components.RowIcon
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.UserFilter

/**
 * Central de ações (F2-09, F3-08 item 7). Com [writesEnabled], aparecem "Convidar usuário",
 * "Suspender ou reativar" (Usuários, filtro Todos), "Nova senha" (Fase 5) e "Novo grupo" (Fase 6); desligado, a tela é a
 * da Fase 2 (C11).
 * O rodapé liga ou desliga "Permitir alterações" ([onEnableWrites] abre a biometria).
 */
@Composable
fun ActionsContent(
    onOpenUsers: (UserFilter) -> Unit,
    onOpenGroups: () -> Unit,
    onOpenHealth: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenCallLog: () -> Unit,
    onLockNow: () -> Unit,
    modifier: Modifier = Modifier,
    writesEnabled: Boolean = false,
    canConfirmWrites: Boolean = false,
    writesBusy: Boolean = false,
    onInvite: () -> Unit = {},
    onEnableWrites: () -> Unit = {},
    onDisableWrites: () -> Unit = {},
    /** Fase 5 (F5-01): "Nova senha" (só com o modo ligado). */
    onNewPassword: () -> Unit = {},
    /** Fase 6 (contrato 12.5 item 5): "Novo grupo" (só com o modo ligado). */
    onNewGroup: () -> Unit = {},
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SectionHeader(stringResource(R.string.main_actions_users))
        if (writesEnabled) {
            ListRow(
                stringResource(R.string.main_actions_invite),
                leading = { RowIcon(Icons.Outlined.Add) },
                onClick = onInvite,
            )
            ListRow(
                stringResource(R.string.main_actions_suspend_reactivate),
                leading = { RowIcon(PassIcons.Pause) },
                onClick = { onOpenUsers(UserFilter.ALL) },
            )
        }
        ListRow(
            stringResource(R.string.main_actions_search),
            leading = { RowIcon(Icons.Outlined.Search) },
            onClick = { onOpenUsers(UserFilter.ALL) },
        )
        ListRow(
            stringResource(R.string.main_actions_pending),
            leading = { RowIcon(Icons.Outlined.Email) },
            onClick = { onOpenUsers(UserFilter.PENDING) },
        )
        ListRow(
            stringResource(R.string.main_actions_suspended),
            leading = { RowIcon(PassIcons.Pause) },
            onClick = { onOpenUsers(UserFilter.SUSPENDED) },
        )
        ListRow(
            stringResource(R.string.main_actions_admins),
            leading = { RowIcon(Icons.Outlined.Star) },
            onClick = { onOpenUsers(UserFilter.ADMINS) },
        )

        if (writesEnabled) {
            SectionHeader(stringResource(R.string.main_actions_passwords))
            ListRow(
                stringResource(R.string.main_actions_new_password),
                leading = { RowIcon(MainIcons.Key) },
                onClick = onNewPassword,
            )
        }

        SectionHeader(stringResource(R.string.main_actions_groups))
        if (writesEnabled) {
            ListRow(
                stringResource(R.string.main_actions_new_group),
                leading = { RowIcon(Icons.Outlined.Add) },
                onClick = onNewGroup,
            )
        }
        ListRow(
            stringResource(R.string.main_actions_groups_members),
            leading = { RowIcon(PassIcons.Group) },
            onClick = onOpenGroups,
        )

        SectionHeader(stringResource(R.string.main_actions_audit))
        ListRow(
            stringResource(R.string.main_actions_health),
            leading = { RowIcon(PassIcons.Pulse) },
            onClick = onOpenHealth,
        )
        ListRow(
            stringResource(R.string.main_actions_activity),
            leading = { RowIcon(PassIcons.Clock) },
            onClick = onOpenActivity,
        )
        ListRow(
            stringResource(R.string.main_actions_call_log),
            leading = { RowIcon(Icons.AutoMirrored.Outlined.List) },
            onClick = onOpenCallLog,
        )
        ListRow(
            stringResource(R.string.main_actions_lock),
            leading = { RowIcon(Icons.Outlined.Lock) },
            onClick = onLockNow,
            showChevron = false,
        )

        WritesFooter(
            writesEnabled = writesEnabled,
            canConfirmWrites = canConfirmWrites,
            busy = writesBusy,
            onEnable = onEnableWrites,
            onDisable = onDisableWrites,
            modifier = Modifier.padding(16.dp),
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** Rodapé de F3-08 item 7: estado do modo e o botão para trocar. */
@Composable
private fun WritesFooter(
    writesEnabled: Boolean,
    canConfirmWrites: Boolean,
    busy: Boolean,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = when {
        writesEnabled -> stringResource(R.string.main_actions_footer_on)
        canConfirmWrites -> stringResource(R.string.main_actions_footer_off)
        else -> stringResource(R.string.main_actions_footer_off) + " " +
            stringResource(R.string.main_settings_writes_unavailable)
    }
    MessageCard(text = text, tone = MessageTone.INFO, modifier = modifier) {
        if (writesEnabled) {
            TextButton(onClick = onDisable, enabled = !busy, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.main_actions_back_to_read_only))
            }
        } else if (canConfirmWrites) {
            TextButton(onClick = onEnable, enabled = !busy, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.main_settings_writes))
            }
        }
    }
}

@ThemePreviews
@Composable
private fun ActionsPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActionsContent({}, {}, {}, {}, {}, {}, canConfirmWrites = true)
        }
    }
}

@ThemePreviews
@Composable
private fun ActionsWritesPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActionsContent({}, {}, {}, {}, {}, {}, writesEnabled = true, canConfirmWrites = true)
        }
    }
}
