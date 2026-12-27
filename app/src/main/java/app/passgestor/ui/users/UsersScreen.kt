package app.passgestor.ui.users

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.ui.UiError
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.NavyTopBar
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.UnreachableContent
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme

/** Lista de usuários, somente leitura. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersScreen(
    host: String,
    state: UsersUiState,
    onQueryChange: (String) -> Unit,
    onFilterChange: (UserFilter) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmLogout by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            NavyTopBar(
                title = stringResource(R.string.users_title),
                subtitle = stringResource(R.string.users_subtitle, host),
            ) {
                if (state.loggingOut) {
                    CircularProgressIndicator(
                        color = PassGestorTheme.colors.onNavy,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .padding(12.dp)
                            .size(24.dp),
                    )
                } else {
                    IconButton(onClick = { confirmLogout = true }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = stringResource(R.string.users_logout),
                            tint = PassGestorTheme.colors.onNavy,
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            val error = state.error
            when {
                state.loading && state.users.isEmpty() -> CenteredProgress()
                error != null && state.users.isEmpty() -> {
                    if (error.kind == ErrorKind.UNREACHABLE) {
                        UnreachableContent(onRetry = onRetry, loading = false, modifier = Modifier.fillMaxSize())
                    } else {
                        ErrorPanel(error, onRetry)
                    }
                }
                else -> UsersList(
                    state = state,
                    bottomPadding = padding.calculateBottomPadding(),
                    onQueryChange = onQueryChange,
                    onFilterChange = onFilterChange,
                    onRefresh = onRefresh,
                    onRetry = onRetry,
                )
            }
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text(stringResource(R.string.logout_title)) },
            text = { Text(stringResource(R.string.logout_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text(stringResource(R.string.logout_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsersList(
    state: UsersUiState,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onQueryChange: (String) -> Unit,
    onFilterChange: (UserFilter) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
) {
    SearchAndFilters(state, onQueryChange, onFilterChange)
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        val visible = state.visibleUsers
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding + 16.dp),
        ) {
            state.error?.let { error ->
                item(key = "error") {
                    MessageCard(
                        text = stringResource(R.string.users_refresh_failed) + " " + error.message(),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }
            }
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(
                            if (state.users.isEmpty()) R.string.users_empty else R.string.users_empty_filtered,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillParentMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                    )
                }
            } else {
                items(visible, key = { it.id.ifEmpty { it.email } }) { user ->
                    UserRow(user)
                    HorizontalDivider(color = PassGestorTheme.colors.line)
                }
            }
        }
    }
}

@Composable
private fun SearchAndFilters(
    state: UsersUiState,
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
            val counts = state.counts
            UserFilter.entries.forEach { filter ->
                val label = stringResource(
                    when (filter) {
                        UserFilter.ALL -> R.string.filter_all
                        UserFilter.PENDING -> R.string.filter_pending
                        UserFilter.SUSPENDED -> R.string.filter_suspended
                        UserFilter.ADMINS -> R.string.filter_admins
                    },
                    counts.of(filter),
                )
                val selected = state.filter == filter
                FilterChip(
                    selected = selected,
                    onClick = { onFilterChange(filter) },
                    label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = PassGestorTheme.colors.line,
                        selectedBorderColor = Color.Transparent,
                    ),
                )
            }
        }
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}

@Composable
private fun UserRow(user: User) {
    val lastLogin = formatLastLogin(user.lastLogin)
    val meta = if (lastLogin != null) stringResource(R.string.user_meta, user.role, lastLogin)
    else stringResource(R.string.user_never_logged, user.role)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(initialsOf(user))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = user.fullName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
}

@Composable
private fun Avatar(initials: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .background(PassGestorTheme.colors.avatarContainer, CircleShape)
            .clearAndSetSemantics { },
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelLarge,
            color = PassGestorTheme.colors.onAvatarContainer,
        )
    }
}

/** Selo de status: cor e texto (não depende só da cor). */
@Composable
fun StatusBadge(status: UserStatus, modifier: Modifier = Modifier) {
    val colors = PassGestorTheme.colors
    val (container, content, label) = when (status) {
        UserStatus.ACTIVE -> Triple(colors.activeContainer, colors.onActiveContainer, R.string.status_active)
        UserStatus.PENDING -> Triple(colors.pendingContainer, colors.onPendingContainer, R.string.status_pending)
        UserStatus.SUSPENDED -> Triple(colors.suspendedContainer, colors.onSuspendedContainer, R.string.status_suspended)
    }
    Surface(
        color = container,
        contentColor = content,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = modifier,
    ) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun CenteredProgress() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ErrorPanel(error: UiError, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        MessageCard(text = error.message())
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(R.string.action_retry), onRetry)
    }
}

// ---- Previews (dados falsos) ----

private val previewUsers = listOf(
    User("1", "ana.souza@example.com", "Ana", "Souza", "admin", UserStatus.ACTIVE, "2026-12-26T17:40:00+00:00"),
    User("2", "bruno.lima@example.com", "Bruno", "Lima", "user", UserStatus.ACTIVE, "2026-12-20T09:05:00+00:00"),
    User("3", "carla.mendes@example.com", "Carla", "Mendes", "user", UserStatus.ACTIVE, "2026-11-02T13:00:00+00:00"),
    User("4", "diego.rocha@example.com", "Diego", "Rocha", "user", UserStatus.PENDING, ""),
    User("5", "elisa.prado@example.com", "Elisa", "Prado", "user", UserStatus.SUSPENDED, "2026-08-14T18:03:00+00:00"),
    User("6", "fabio.nunes@example.com", "Fábio", "Nunes", "admin", UserStatus.ACTIVE, "data estranha"),
)

@Composable
private fun UsersPreviewFrame(state: UsersUiState) {
    PassGestorTheme {
        UsersScreen(
            host = "pass.example.com",
            state = state,
            onQueryChange = {}, onFilterChange = {}, onRefresh = {}, onRetry = {}, onLogout = {},
        )
    }
}

@ThemePreviews
@Composable
private fun UsersPreview() = UsersPreviewFrame(UsersUiState(sessionId = 1, users = previewUsers, loaded = true))

@ThemePreviews
@Composable
private fun UsersEmptyPreview() = UsersPreviewFrame(
    UsersUiState(sessionId = 1, users = previewUsers, query = "zzz", loaded = true),
)

@ThemePreviews
@Composable
private fun UsersUnreachablePreview() = UsersPreviewFrame(
    UsersUiState(sessionId = 1, error = UiError(ErrorKind.UNREACHABLE)),
)
