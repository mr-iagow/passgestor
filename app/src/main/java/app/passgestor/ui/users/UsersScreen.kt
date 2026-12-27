package app.passgestor.ui.users

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InitialsAvatar
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.theme.PassGestorTheme

/**
 * Aba Usuários (F2-10), somente leitura: busca, filtros com contagem, puxar para atualizar,
 * marca "Você" e toque abre o Detalhe. Sem "Selecionar vários" nem "+ Convidar".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersContent(
    users: Loadable<List<User>>,
    state: UsersUiState,
    meId: String?,
    onQueryChange: (String) -> Unit,
    onFilterChange: (UserFilter) -> Unit,
    onRefresh: () -> Unit,
    onOpenUser: (User) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val all = users.data
    val error = users.error
    Column(modifier.fillMaxSize()) {
        when {
            all == null && error != null -> LoadErrorContent(error, onRetry = onRefresh, loading = users.loading)
            all == null -> CenteredProgress()
            else -> {
                SearchAndFilters(state, countUsers(all), onQueryChange, onFilterChange)
                PullToRefreshBox(
                    isRefreshing = users.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val visible = filterUsers(all, state.query, state.filter)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        if (error != null) {
                            item(key = "error") {
                                InlineError(
                                    prefix = stringResource(R.string.main_users_refresh_failed),
                                    error = error,
                                    onRetry = onRefresh,
                                    enabled = !users.loading,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                        if (visible.isEmpty()) {
                            item(key = "empty") {
                                EmptyText(
                                    stringResource(if (all.isEmpty()) R.string.users_empty else R.string.users_empty_filtered),
                                )
                            }
                        } else {
                            items(visible, key = { it.id.ifEmpty { it.email } }) { user ->
                                UserRow(user, self = isSelf(user, meId), onClick = { onOpenUser(user) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchAndFilters(
    state: UsersUiState,
    counts: UserCounts,
    onQueryChange: (String) -> Unit,
    onFilterChange: (UserFilter) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = { Text(stringResource(R.string.users_search_label)) },
            placeholder = { Text(stringResource(R.string.users_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.users_search_clear))
                    }
                }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UserFilter.entries.forEach { filter ->
                val label = stringResource(
                    when (filter) {
                        UserFilter.ALL -> R.string.filter_all
                        UserFilter.ACTIVE -> R.string.main_filter_active
                        UserFilter.PENDING -> R.string.filter_pending
                        UserFilter.SUSPENDED -> R.string.filter_suspended
                        UserFilter.ADMINS -> R.string.filter_admins
                    },
                    counts.of(filter),
                )
                FilterChoice(label, selected = state.filter == filter, onClick = { onFilterChange(filter) })
            }
        }
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}

/** Chip de filtro da identidade (selecionado: azul-marinho no claro, claro no escuro). */
@Composable
fun FilterChoice(label: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surface,
            labelColor = MaterialTheme.colorScheme.onSurface,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = PassGestorTheme.colors.line,
            selectedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
private fun UserRow(user: User, self: Boolean, onClick: () -> Unit) {
    val lastLogin = formatLastLogin(user.lastLogin)
    val meta = if (lastLogin != null) stringResource(R.string.user_meta, user.role, lastLogin)
    else stringResource(R.string.user_never_logged, user.role)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InitialsAvatar(initialsOf(user))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = user.fullName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (self) {
                        Spacer(Modifier.width(6.dp))
                        Pill(stringResource(R.string.main_users_you), PillTone.NEUTRAL)
                    }
                }
                Text(
                    text = user.email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(user.status)
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

/** Selo de status: cor e texto (não depende só da cor). */
@Composable
fun StatusBadge(status: UserStatus, modifier: Modifier = Modifier) {
    val (tone, label) = when (status) {
        UserStatus.ACTIVE -> PillTone.POSITIVE to R.string.status_active
        UserStatus.PENDING -> PillTone.WARNING to R.string.status_pending
        UserStatus.SUSPENDED -> PillTone.NEGATIVE to R.string.status_suspended
    }
    Pill(stringResource(label), tone, modifier)
}

// ---- Previews (dados fictícios) ----

internal val previewUsers = listOf(
    User("1", "ana.souza@example.com", "Ana", "Souza", "admin", UserStatus.ACTIVE, "2026-12-26T17:40:00+00:00"),
    User("2", "bruno.lima@example.com", "Bruno", "Lima", "user", UserStatus.ACTIVE, "2026-12-20T09:05:00+00:00"),
    User("3", "carla.mendes@example.com", "Carla", "Mendes", "user", UserStatus.ACTIVE, "2026-11-02T13:00:00+00:00"),
    User("4", "diego.rocha@example.com", "Diego", "Rocha", "user", UserStatus.PENDING, ""),
    User("5", "elisa.prado@example.com", "Elisa", "Prado", "user", UserStatus.SUSPENDED, "2026-08-14T18:03:00+00:00"),
    User("6", "fabio.nunes@example.com", "Fábio", "Nunes", "admin", UserStatus.ACTIVE, "2026-12-27T08:00:00+00:00"),
)

@Composable
private fun UsersPreviewFrame(users: Loadable<List<User>>, state: UsersUiState = UsersUiState()) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UsersContent(
                users = users,
                state = state,
                meId = "1",
                onQueryChange = {}, onFilterChange = {}, onRefresh = {}, onOpenUser = {},
            )
        }
    }
}

@ThemePreviews
@Composable
private fun UsersPreview() = UsersPreviewFrame(Loadable(previewUsers))

@ThemePreviews
@Composable
private fun UsersEmptyPreview() = UsersPreviewFrame(Loadable(previewUsers), UsersUiState(query = "zzz"))

@ThemePreviews
@Composable
private fun UsersUnreachablePreview() = UsersPreviewFrame(Loadable(error = UiError(ErrorKind.UNREACHABLE)))
