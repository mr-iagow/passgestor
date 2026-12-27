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
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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

/** Central de ações (F2-09): só atalhos de leitura e a nota de somente leitura. */
@Composable
fun ActionsContent(
    onOpenUsers: (UserFilter) -> Unit,
    onOpenGroups: () -> Unit,
    onOpenHealth: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenCallLog: () -> Unit,
    onLockNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        SectionHeader(stringResource(R.string.main_actions_users))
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

        SectionHeader(stringResource(R.string.main_actions_groups))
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

        MessageCard(
            text = stringResource(R.string.main_actions_footer),
            tone = MessageTone.INFO,
            modifier = Modifier.padding(16.dp),
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** Atividade (F2-14): estado vazio até a Fase 3. Sem lista e sem "Exportar CSV". */
@Composable
fun ActivityContent(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        SectionHeader(stringResource(R.string.main_activity_section))
        MessageCard(
            title = stringResource(R.string.main_activity_empty_title),
            text = stringResource(R.string.main_activity_empty_text),
            tone = MessageTone.INFO,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@ThemePreviews
@Composable
private fun ActionsPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActionsContent({}, {}, {}, {}, {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun ActivityPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActivityContent()
        }
    }
}
