package app.passgestor.ui.users

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.User
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InitialsAvatar
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.main.userGroups
import app.passgestor.ui.theme.PassGestorTheme

/**
 * Detalhe do usuário (F2-11), somente leitura: dados do usuário já carregado na lista e os
 * grupos dele (de `listGroups()`). Nenhuma ação aparece nesta fase.
 *
 * @param user null: não está (mais) na lista; [usersLoading] mostra o indicador em vez do aviso.
 */
@Composable
fun UserDetailContent(
    user: User?,
    usersLoading: Boolean,
    self: Boolean,
    groups: Loadable<List<Group>>,
    onRetryGroups: () -> Unit,
    onOpenGroup: (Group) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (user == null) {
        if (usersLoading) {
            CenteredProgress(modifier)
        } else {
            Column(modifier.fillMaxSize().padding(16.dp)) {
                MessageCard(text = stringResource(R.string.main_detail_not_found), tone = MessageTone.INFO)
            }
        }
        return
    }
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Header(user)
        if (self) {
            MessageCard(
                text = stringResource(R.string.main_detail_own),
                tone = MessageTone.INFO,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
        }
        SectionHeader(stringResource(R.string.main_detail_groups))
        GroupsSection(user, groups, onRetryGroups, onOpenGroup)
        Spacer(Modifier.padding(bottom = 16.dp))
    }
}

@Composable
private fun Header(user: User) {
    val lastLogin = formatLastLogin(user.lastLogin, pattern = LAST_LOGIN_SHORT)
    val meta = if (lastLogin != null) stringResource(R.string.main_detail_meta, user.role, lastLogin)
    else stringResource(R.string.main_detail_never, user.role)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InitialsAvatar(initialsOf(user), size = 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    user.fullName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    user.email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(user.status)
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun GroupsSection(
    user: User,
    groups: Loadable<List<Group>>,
    onRetry: () -> Unit,
    onOpenGroup: (Group) -> Unit,
) {
    val data = groups.data
    val error = groups.error
    when {
        data == null && error != null -> InlineError(
            prefix = stringResource(R.string.main_detail_groups_error),
            error = error,
            onRetry = onRetry,
            enabled = !groups.loading,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        data == null -> Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        else -> {
            if (error != null) {
                InlineError(
                    prefix = stringResource(R.string.main_detail_groups_error),
                    error = error,
                    onRetry = onRetry,
                    enabled = !groups.loading,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            val rows = userGroups(user.id, data)
            if (rows.isEmpty()) {
                EmptyText(stringResource(R.string.main_detail_no_groups))
            } else {
                rows.forEach { row ->
                    ListRow(
                        title = row.group.name,
                        onClick = { onOpenGroup(row.group) },
                        trailing = {
                            Pill(
                                stringResource(if (row.manager) R.string.main_role_manager else R.string.main_role_member),
                                if (row.manager) PillTone.POSITIVE else PillTone.NEUTRAL,
                            )
                        },
                    )
                }
            }
        }
    }
}

// ---- Previews (dados fictícios) ----

private val previewGroups = listOf(
    Group("g1", "NOC", listOf(GroupMember("2", true), GroupMember("3", false))),
    Group("g2", "Suporte N2", listOf(GroupMember("2", false))),
    Group("g3", "Financeiro", listOf(GroupMember("4", true))),
)

@ThemePreviews
@Composable
private fun UserDetailPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UserDetailContent(previewUsers[1], false, false, Loadable(previewGroups), {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun UserDetailSelfPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UserDetailContent(
                previewUsers[0], false, true,
                Loadable(error = UiError(ErrorKind.UNREACHABLE)), {}, {},
            )
        }
    }
}
