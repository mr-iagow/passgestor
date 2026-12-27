package app.passgestor.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Health
import app.passgestor.data.HealthLevel
import app.passgestor.data.User
import app.passgestor.security.ActivityEntry
import app.passgestor.ui.UiError
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.OutlinedCard
import app.passgestor.ui.components.PassIcons
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.UserFilter
import app.passgestor.ui.users.countUsers
import app.passgestor.ui.users.previewUsers
import java.time.Instant
import java.time.LocalDate

/**
 * Painel (F2-08): resumo de leitura ao abrir o app. Fase 4 (F4-05): "Grupos" e "Ver tudo" abrem
 * as telas internas de Grupos e Atividade; "Senhas" abre a aba Senhas.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardContent(
    today: LocalDate,
    name: String?,
    users: Loadable<List<User>>,
    health: Loadable<Health>,
    onRefresh: () -> Unit,
    onRetryUsers: () -> Unit,
    onOpenUsers: (UserFilter) -> Unit,
    onOpenGroups: () -> Unit,
    onOpenActions: () -> Unit,
    onOpenHealth: () -> Unit,
    modifier: Modifier = Modifier,
    recent: List<ActivityEntry> = emptyList(),
    now: Instant = Instant.now(),
    onOpenActivity: () -> Unit = {},
    onOpenPasswords: () -> Unit = {},
) {
    val counts = users.data?.let(::countUsers)
    PullToRefreshBox(
        isRefreshing = users.refreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            // Faixa azul-marinho lisa com a saudação e o cartão dos contadores.
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(PassGestorTheme.colors.navy)
                    .padding(16.dp),
            ) {
                Text(
                    formatDashboardDate(today),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PassGestorTheme.colors.onNavyMuted,
                )
                Text(
                    if (name != null) stringResource(R.string.main_dash_greeting, name)
                    else stringResource(R.string.main_dash_greeting_no_name),
                    style = MaterialTheme.typography.headlineSmall,
                    color = PassGestorTheme.colors.onNavy,
                )
                Spacer(Modifier.height(12.dp))
                Counters(users = users, onOpenUsers = onOpenUsers, modifier = Modifier)
            }
            val usersError = users.error
            if (usersError != null) {
                InlineError(
                    prefix = stringResource(R.string.main_dash_users_error),
                    error = usersError,
                    onRetry = onRetryUsers,
                    enabled = !users.loading,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                )
            }

            SectionHeader(stringResource(R.string.main_dash_section_quick))
            Row(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Fase 4 (decisão 6 do usuário): "Senhas" abre a aba Senhas.
                QuickAction(MainIcons.Key, stringResource(R.string.main_dash_quick_passwords), Modifier.weight(1f), onOpenPasswords)
                QuickAction(Icons.Outlined.Email, stringResource(R.string.main_dash_quick_pending), Modifier.weight(1f)) {
                    onOpenUsers(UserFilter.PENDING)
                }
                QuickAction(PassIcons.Pause, stringResource(R.string.main_dash_quick_suspended), Modifier.weight(1f)) {
                    onOpenUsers(UserFilter.SUSPENDED)
                }
                QuickAction(PassIcons.Group, stringResource(R.string.main_dash_quick_groups), Modifier.weight(1f), onOpenGroups)
                QuickAction(PassIcons.Grid, stringResource(R.string.main_dash_quick_all), Modifier.weight(1f), onOpenActions)
            }

            SectionHeader(stringResource(R.string.main_dash_section_server))
            OutlinedCard(Modifier.padding(horizontal = 16.dp)) {
                ServerRow(health, onOpenHealth)
            }

            SectionHeader(stringResource(R.string.main_dash_section_attention))
            OutlinedCard(Modifier.padding(horizontal = 16.dp)) {
                val items = attentionItems(counts, health.data)
                if (items.isEmpty() && counts == null && users.loading) {
                    ListRow(title = stringResource(R.string.loading), divider = false)
                } else if (items.isEmpty()) {
                    ListRow(title = stringResource(R.string.main_dash_attention_none), divider = false)
                } else {
                    items.forEachIndexed { i, item ->
                        val last = i == items.lastIndex
                        when (item) {
                            is Attention.PendingInvites -> ListRow(
                                title = pluralStringResource(R.plurals.main_dash_attention_invites, item.count, item.count),
                                subtitle = stringResource(R.string.main_dash_attention_invites_hint),
                                trailing = { Pill(stringResource(R.string.main_badge_review), PillTone.WARNING) },
                                showChevron = false,
                                onClick = { onOpenUsers(UserFilter.PENDING) },
                                divider = !last,
                            )
                            is Attention.Server -> ListRow(
                                title = stringResource(R.string.main_dash_attention_server, healthItemsText(item.summary.items)),
                                subtitle = stringResource(R.string.main_dash_attention_server_hint),
                                trailing = { Pill(stringResource(R.string.main_badge_view), item.summary.level.tone()) },
                                showChevron = false,
                                onClick = onOpenHealth,
                                divider = !last,
                            )
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.main_dash_section_recent))
            OutlinedCard(Modifier.padding(horizontal = 16.dp)) {
                // As 3 últimas do registro local, com "Ver tudo" (F3-05 item 10).
                if (recent.isEmpty()) {
                    ListRow(title = stringResource(R.string.main_dash_recent_empty), divider = false)
                } else {
                    recent.forEach { ActivityRow(it, now) }
                    ListRow(
                        title = stringResource(R.string.main_dash_recent_all),
                        titleColor = MaterialTheme.colorScheme.tertiary,
                        onClick = onOpenActivity,
                        divider = false,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Counters(users: Loadable<List<User>>, onOpenUsers: (UserFilter) -> Unit, modifier: Modifier) {
    val counts = users.data?.let(::countUsers)
    OutlinedCard(modifier) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            listOf(
                Triple(UserFilter.ALL, R.string.main_dash_count_users, counts?.all),
                Triple(UserFilter.ACTIVE, R.string.main_dash_count_active, counts?.active),
                Triple(UserFilter.PENDING, R.string.main_dash_count_pending, counts?.pending),
                Triple(UserFilter.SUSPENDED, R.string.main_dash_count_suspended, counts?.suspended),
            ).forEach { (filter, label, value) ->
                val labelText = stringResource(label)
                val valueText = value?.toString() ?: stringResource(R.string.main_no_value)
                val desc = stringResource(R.string.main_dash_count_desc, labelText, valueText)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = counts != null, role = Role.Button) { onOpenUsers(filter) }
                        .padding(vertical = 8.dp)
                        .clearAndSetSemantics {
                            contentDescription = desc
                            role = Role.Button
                        },
                ) {
                    Text(
                        valueText,
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        labelText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedCard(modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 72.dp)
                .padding(vertical = 12.dp, horizontal = 2.dp)
                .semantics(mergeDescendants = true) {},
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun ServerRow(health: Loadable<Health>, onOpenHealth: () -> Unit) {
    val data = health.data
    val title: String
    val subtitle: String?
    val pill: Pair<String, PillTone>?
    when {
        data != null -> {
            val s = serverSummary(data)
            title = when (s.level) {
                HealthLevel.OK -> stringResource(R.string.main_dash_server_ok)
                HealthLevel.WARN -> stringResource(R.string.main_dash_server_warn, healthItemsText(s.items))
                HealthLevel.FAIL -> stringResource(R.string.main_dash_server_fail, healthItemsText(s.items))
                HealthLevel.UNKNOWN -> stringResource(R.string.main_dash_server_unknown)
            }
            subtitle = formatClock(data.checkedAt)?.let { stringResource(R.string.main_dash_server_checked, it) }
            pill = stringResource(
                when (s.level) {
                    HealthLevel.OK -> R.string.main_badge_healthy
                    HealthLevel.WARN -> R.string.main_badge_attention
                    HealthLevel.FAIL -> R.string.main_badge_fail
                    HealthLevel.UNKNOWN -> R.string.main_badge_no_info
                },
            ) to s.level.tone()
        }
        health.loading -> {
            title = stringResource(R.string.main_dash_server_loading)
            subtitle = null
            pill = null
        }
        else -> {
            // HEALTH_UNAVAILABLE ou erro genérico: não derruba o Painel nem é sessão expirada (F2-08 item 5).
            title = stringResource(R.string.main_dash_server_unavailable)
            subtitle = stringResource(R.string.main_dash_server_unavailable_text)
            pill = stringResource(R.string.main_badge_unavailable) to PillTone.NEUTRAL
        }
    }
    ListRow(
        title = title,
        subtitle = subtitle,
        onClick = onOpenHealth,
        trailing = pill?.let { (text, tone) -> { Pill(text, tone) } },
        showChevron = false,
        divider = false,
    )
}

// ---- Previews (dados fictícios) ----

@Composable
private fun DashboardPreviewFrame(users: Loadable<List<User>>, health: Loadable<Health>) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            DashboardContent(
                today = LocalDate.of(2026, 12, 27),
                name = "Ana",
                users = users,
                health = health,
                onRefresh = {}, onRetryUsers = {}, onOpenUsers = {}, onOpenGroups = {},
                onOpenActions = {}, onOpenHealth = {},
                recent = previewActivity.take(3),
                now = Instant.parse("2026-12-27T15:00:00Z"),
            )
        }
    }
}

@ThemePreviews
@Composable
private fun DashboardPreview() = DashboardPreviewFrame(Loadable(previewUsers), Loadable(previewHealth))

@ThemePreviews
@Composable
private fun DashboardUnavailablePreview() = DashboardPreviewFrame(
    Loadable(previewUsers),
    Loadable(error = UiError(ErrorKind.HEALTH_UNAVAILABLE)),
)
