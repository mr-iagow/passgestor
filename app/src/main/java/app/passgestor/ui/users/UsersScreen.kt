package app.passgestor.ui.users

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.ui.writeMessage
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import app.passgestor.data.Group
import app.passgestor.ui.components.PrimaryButton
import androidx.compose.foundation.clickable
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
 * Aba Usuários (F2-10, F3-01, F3-12): busca, atalhos com contagem, filtro avançado (sheet
 * "Filtros", chips e contador), puxar para atualizar, marca "Você" e toque abre o Detalhe.
 * "+ Convidar" e o menu "⋮" por usuário (F3-13) só com alterações permitidas (C11); o menu
 * nunca na própria conta (C14). Sem "Selecionar vários" (Fase 6).
 *
 * @param writesEnabled "Permitir alterações" ligado (B).
 * @param onInvite "+ Convidar" (B abre MainScreen.InviteUser).
 * @param groups grupos em memória (critério Grupo); [onNeedGroups] carrega se ainda não veio.
 * @param filterActions o [UsersViewModel] (estado do filtro em [state]).
 * @param actions dependências das escritas do menu "⋮"; null: sem menu (como desligado).
 * @param onEditUser "Editar" no menu "⋮" (B abre MainScreen.EditUser(id)).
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
    writesEnabled: Boolean = false,
    onInvite: () -> Unit = {},
    groups: Loadable<List<Group>> = Loadable(),
    onNeedGroups: () -> Unit = {},
    onRetryGroups: () -> Unit = {},
    filterActions: UserFilterActions = UserFilterActions.None,
    actions: UserActionsDeps? = null,
    onEditUser: (User) -> Unit = {},
    /** Fase 6: "Desligar colaborador" no menu (B abre MainScreen.OffboardUser(id)). */
    onOffboardUser: (User) -> Unit = {},
    /** Fase 6: "Excluir usuário" no menu (B abre MainScreen.DeleteUser(id)). */
    onDeleteUser: (User) -> Unit = {},
) {
    val menu = rememberUserMenu(writesEnabled, actions, onEditUser, onOffboardUser, onDeleteUser)
    val all = users.data
    val error = users.error
    val currentNeedGroups by rememberUpdatedState(onNeedGroups)
    // Grupos só quando o filtro precisa deles: sheet aberto ou critério Grupo aplicado.
    val needGroups = state.draft != null || state.filters.hasGroup
    LaunchedEffect(needGroups) { if (needGroups) currentNeedGroups() }
    Column(modifier.fillMaxSize()) {
        when {
            all == null && error != null -> LoadErrorContent(error, onRetry = onRefresh, loading = users.loading)
            all == null -> CenteredProgress()
            else -> {
                SearchAndFilters(
                    state = state,
                    counts = countUsers(all),
                    onQueryChange = onQueryChange,
                    onFilterChange = onFilterChange,
                    onOpenFilters = filterActions::openFilters,
                    writesEnabled = writesEnabled,
                    onInvite = onInvite,
                )
                val groupList = groups.data
                val visible = remember(all, state.query, state.filters, groupList) {
                    filterUsers(all, state.query, state.filters, groupList, filterActions.now())
                }
                ActiveFiltersBar(
                    filters = state.filters,
                    groups = groupList,
                    visible = visible.size,
                    total = all.size,
                    showCounter = state.query.isNotBlank(),
                    onRemove = filterActions::clearCriterion,
                    onClearAll = filterActions::clearFilters,
                )
                val draft = state.draft
                if (draft != null) {
                    val preview = remember(all, state.query, draft, groupList) {
                        filterUsers(all, state.query, draft, groupList, filterActions.now()).size
                    }
                    UsersFilterSheet(
                        draft = draft,
                        roles = rolesIn(all),
                        groups = groups,
                        previewCount = preview,
                        onDraftChange = filterActions::onDraftChange,
                        onApply = filterActions::applyFilters,
                        onDismiss = filterActions::dismissFilters,
                        onRetryGroups = onRetryGroups,
                    )
                }
                PullToRefreshBox(
                    isRefreshing = users.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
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
                                when {
                                    all.isEmpty() -> EmptyText(stringResource(R.string.users_empty))
                                    // F3-12 item 7.
                                    !state.filters.isEmpty -> Column(Modifier.fillMaxWidth()) {
                                        EmptyText(stringResource(R.string.users_filters_empty))
                                        TextButton(
                                            onClick = filterActions::clearFilters,
                                            modifier = Modifier.padding(horizontal = 8.dp),
                                        ) { Text(stringResource(R.string.users_filters_empty_clear)) }
                                    }
                                    else -> EmptyText(stringResource(R.string.users_empty_filtered))
                                }
                            }
                        } else {
                            items(visible, key = { it.id.ifEmpty { it.email } }) { user ->
                                val self = isSelf(user, meId)
                                UserRow(
                                    user = user,
                                    self = self,
                                    // C12: durante a ação a linha não leva para fora da lista.
                                    onClick = { if (!menu.busy) onOpenUser(user) },
                                    menuItems = if (menu.visible) userMenuItems(user.status, self) else emptyList(),
                                    menuEnabled = !menu.busy,
                                    menuRunning = menu.runningFor(user),
                                    onMenuItem = { item -> menu.onItem(user, item) },
                                )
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
    onOpenFilters: () -> Unit,
    writesEnabled: Boolean,
    onInvite: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val count = state.filters.activeCount
            OutlinedButton(
                onClick = onOpenFilters,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, if (count > 0) MaterialTheme.colorScheme.primary else PassGestorTheme.colors.line),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.heightIn(min = 56.dp).padding(top = 8.dp),
            ) {
                Text(
                    if (count > 0) stringResource(R.string.users_filters_count, count)
                    else stringResource(R.string.users_filters),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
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
                FilterChoice(label, selected = state.shortcut == filter, onClick = { onFilterChange(filter) })
            }
        }
        if (writesEnabled) {
            Spacer(Modifier.height(10.dp))
            PrimaryButton(stringResource(R.string.users_invite_button), onClick = onInvite)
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

/** Estado e ações do menu "⋮" da lista, ligados ao [UserDetailActionsViewModel] (F3-13 item 4). */
private class UserMenuControl(
    val visible: Boolean,
    val busy: Boolean,
    private val running: DetailActionsState,
    val onItem: (User, UserMenuItem) -> Unit,
) {
    fun runningFor(user: User): Boolean = running.busy && running.target?.id == user.id
}

/**
 * Menu "⋮": mesmo ViewModel e diálogos do Detalhe (uma instância para a lista, no store do
 * MainShell). Sucesso: fica na lista com a mensagem; o runWrite já recarrega a lista.
 */
@Composable
private fun rememberUserMenu(
    writesEnabled: Boolean,
    actions: UserActionsDeps?,
    onEditUser: (User) -> Unit,
    onOffboardUser: (User) -> Unit,
    onDeleteUser: (User) -> Unit,
): UserMenuControl {
    val vm: UserDetailActionsViewModel = viewModel(key = LIST_ACTIONS_KEY) { UserDetailActionsViewModel() }
    val st by vm.state.collectAsState()
    val resources = LocalResources.current
    val currentDeps by rememberUpdatedState(actions)
    LaunchedEffect(st.done) {
        val done = st.done ?: return@LaunchedEffect
        currentDeps?.onMessage?.invoke(detailDoneMessage(resources, done))
        vm.consumeDone()
    }
    DiscardOnLeave(vm::discard)
    // C12: "Voltar" ignorado durante a chamada.
    BackHandler(enabled = st.busy) {}

    val deps = actions
    val visible = writesEnabled && deps != null
    val target = st.target
    if (deps != null && target != null) {
        DetailConfirmDialog(
            state = st,
            targetName = target.fullName,
            onConfirm = { vm.confirm(deps) },
            onDismiss = vm::dismiss,
        )
        val error = st.error
        if (error != null && st.confirm == null) {
            WriteErrorDialog(
                message = error.writeMessage(target.fullName, writeKindOf(st.errorAction)),
                onDismiss = vm::dismiss,
            )
        }
    }
    val currentEdit by rememberUpdatedState(onEditUser)
    val currentOffboard by rememberUpdatedState(onOffboardUser)
    val currentDelete by rememberUpdatedState(onDeleteUser)
    return UserMenuControl(
        visible = visible,
        busy = st.busy,
        running = st,
        onItem = { user, item ->
            val d = currentDeps
            if (d != null && !vm.state.value.busy) {
                when (item) {
                    UserMenuItem.Edit -> currentEdit(user)
                    UserMenuItem.Offboard -> currentOffboard(user)
                    UserMenuItem.Delete -> currentDelete(user)
                    is UserMenuItem.Run -> vm.onAction(d, user, item.action)
                }
            }
        },
    )
}

/** Chave do ViewModel de ações da lista (separado dos do Detalhe, que são por usuário). */
private const val LIST_ACTIONS_KEY = "app.passgestor.ui.users.ListActions"

/** Botão "⋮" e o menu da linha; [running] troca o botão pelo indicador de carregando (C12). */
@Composable
private fun UserRowMenu(
    user: User,
    items: List<UserMenuItem>,
    enabled: Boolean,
    running: Boolean,
    onItem: (UserMenuItem) -> Unit,
) {
    if (running) {
        val busyLabel = stringResource(R.string.users_action_busy)
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics { contentDescription = busyLabel },
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        return
    }
    var expanded by remember(user.id) { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.users_menu_description, user.fullName),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            items.forEach { item ->
                val (label, danger) = when (item) {
                    UserMenuItem.Edit -> R.string.users_menu_edit to false
                    UserMenuItem.Offboard -> R.string.users_action_offboard to false
                    UserMenuItem.Delete -> R.string.users_action_delete to true
                    is UserMenuItem.Run -> when (item.action) {
                        DetailAction.SUSPEND -> R.string.users_action_suspend
                        DetailAction.REACTIVATE -> R.string.users_action_reactivate
                        DetailAction.RESEND_INVITE -> R.string.users_action_resend
                        DetailAction.RESET_MFA -> R.string.users_action_reset_mfa
                    } to item.action.danger
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        expanded = false
                        onItem(item)
                    },
                )
            }
        }
    }
}

@Composable
private fun UserRow(
    user: User,
    self: Boolean,
    onClick: () -> Unit,
    menuItems: List<UserMenuItem> = emptyList(),
    menuEnabled: Boolean = true,
    menuRunning: Boolean = false,
    onMenuItem: (UserMenuItem) -> Unit = {},
) {
    val lastLogin = formatLastLogin(user.lastLogin)
    val meta = if (lastLogin != null) stringResource(R.string.user_meta, user.role, lastLogin)
    else stringResource(R.string.user_never_logged, user.role)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                // Com o "⋮" (48 dp de toque), a margem direita fica no próprio botão.
                .padding(
                    start = 16.dp,
                    end = if (menuItems.isNotEmpty()) 4.dp else 16.dp,
                    top = 10.dp,
                    bottom = 10.dp,
                ),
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
            // F3-13: oculto (não desabilitado) com o modo desligado e na própria conta.
            if (menuItems.isNotEmpty()) {
                UserRowMenu(user, menuItems, enabled = menuEnabled, running = menuRunning, onItem = onMenuItem)
            }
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
private fun UsersPreviewFrame(
    users: Loadable<List<User>>,
    state: UsersUiState = UsersUiState(),
    writesEnabled: Boolean = false,
) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UsersContent(
                users = users,
                state = state,
                meId = "1",
                onQueryChange = {}, onFilterChange = {}, onRefresh = {}, onOpenUser = {},
                writesEnabled = writesEnabled,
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

@ThemePreviews
@Composable
private fun UsersFilteredPreview() = UsersPreviewFrame(
    Loadable(previewUsers),
    UsersUiState(
        filters = UserFilters(
            statuses = setOf(UserStatus.ACTIVE, UserStatus.PENDING),
            lastAccess = LastAccess.OVER_90,
        ),
    ),
    writesEnabled = true,
)

/** Linhas com o "⋮" (F3-13): própria conta sem menu; [busyId] em andamento (todos desabilitados). */
@Composable
private fun UsersMenuFrame(busyId: String?) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column {
                previewUsers.take(5).forEach { user ->
                    val self = user.id == "1"
                    UserRow(
                        user = user,
                        self = self,
                        onClick = {},
                        menuItems = userMenuItems(user.status, self),
                        menuEnabled = busyId == null,
                        menuRunning = user.id == busyId,
                    )
                }
            }
        }
    }
}

@ThemePreviews
@Composable
private fun UsersMenuPreview() = UsersMenuFrame(busyId = null)

@ThemePreviews
@Composable
private fun UsersMenuBusyPreview() = UsersMenuFrame(busyId = "5")

@ThemePreviews
@Composable
private fun UsersFilterEmptyPreview() = UsersPreviewFrame(
    Loadable(previewUsers),
    UsersUiState(filters = UserFilters(roles = setOf("guest"))),
)
