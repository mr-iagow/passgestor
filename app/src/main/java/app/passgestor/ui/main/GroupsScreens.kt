package app.passgestor.ui.main

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.User
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InitialsAvatar
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.initialsOf
import app.passgestor.ui.users.previewUsers

/** "N membros · M gerentes". */
@Composable
fun groupSummary(group: Group): String {
    val members = pluralStringResource(R.plurals.main_group_members, group.members.size, group.members.size)
    val managers = pluralStringResource(R.plurals.main_group_managers, group.managerCount, group.managerCount)
    return stringResource(R.string.main_group_summary, members, managers)
}

/** Aba Grupos (F2-12), somente leitura: sem "Novo grupo". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupsContent(
    groups: Loadable<List<Group>>,
    onRefresh: () -> Unit,
    onOpenGroup: (Group) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val data = groups.data
    val error = groups.error
    when {
        data == null && error != null -> LoadErrorContent(error, onRetry = onRefresh, loading = groups.loading, modifier = modifier)
        data == null -> CenteredProgress(modifier)
        else -> PullToRefreshBox(
            isRefreshing = groups.refreshing,
            onRefresh = onRefresh,
            modifier = modifier.fillMaxSize(),
        ) {
            val sorted = sortedGroups(data)
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (error != null) {
                    item(key = "error") {
                        InlineError(
                            prefix = stringResource(R.string.main_groups_refresh_failed),
                            error = error,
                            onRetry = onRefresh,
                            enabled = !groups.loading,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                if (sorted.isEmpty()) {
                    item(key = "empty") { EmptyText(stringResource(R.string.main_groups_empty)) }
                } else {
                    items(sorted, key = { it.id.ifEmpty { it.name } }) { g ->
                        ListRow(title = g.name, subtitle = groupSummary(g), onClick = { onOpenGroup(g) })
                    }
                }
            }
        }
    }
}

/**
 * Membros do grupo (F2-12 itens 2 a 5): gerentes primeiro, depois por nome. Sem "Alterar",
 * "Adicionar membro", "Renomear grupo" nem "Excluir grupo".
 *
 * @param group null: não está (mais) na lista.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupDetailContent(
    group: Group?,
    groups: Loadable<List<Group>>,
    users: List<User>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenUser: (User) -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = groups.error
    when {
        group == null && groups.data == null && error != null ->
            LoadErrorContent(error, onRetry = onRefresh, loading = groups.loading, modifier = modifier)
        group == null && groups.data == null -> CenteredProgress(modifier)
        else -> PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = modifier.fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (error != null) {
                    item(key = "error") {
                        InlineError(
                            prefix = stringResource(R.string.main_groups_refresh_failed),
                            error = error,
                            onRetry = onRefresh,
                            enabled = !groups.loading,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                if (group == null) {
                    item(key = "missing") {
                        MessageCard(
                            text = stringResource(R.string.main_group_not_found),
                            tone = MessageTone.INFO,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    return@LazyColumn
                }
                val members = groupMembers(group, users)
                if (members.isEmpty()) {
                    item(key = "empty") { EmptyText(stringResource(R.string.main_group_empty)) }
                } else {
                    items(members, key = { it.userId }) { m ->
                        val u = m.user
                        val role = stringResource(if (m.manager) R.string.main_role_manager else R.string.main_role_member)
                        ListRow(
                            title = u?.fullName ?: stringResource(R.string.main_group_unknown_user),
                            subtitle = if (u != null) u.email
                            else stringResource(R.string.main_group_unknown_id, m.shortId),
                            leading = { InitialsAvatar(if (u != null) initialsOf(u) else stringResource(R.string.main_unknown_initials)) },
                            trailing = { Pill(role, if (m.manager) PillTone.POSITIVE else PillTone.NEUTRAL) },
                            onClick = u?.let { { onOpenUser(it) } },
                        )
                    }
                }
            }
        }
    }
}

// ---- Previews (dados fictícios) ----

internal val previewGroups = listOf(
    Group("g1", "NOC", listOf(GroupMember("2", true), GroupMember("3", false), GroupMember("5", false))),
    Group("g2", "Suporte N2", listOf(GroupMember("2", false), GroupMember("6", true), GroupMember("ffffffff-0000", false))),
    Group("g3", "Financeiro", emptyList()),
)

@ThemePreviews
@Composable
private fun GroupsPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            GroupsContent(Loadable(previewGroups), {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun GroupDetailPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            GroupDetailContent(previewGroups[1], Loadable(previewGroups), previewUsers, false, {}, {})
        }
    }
}
