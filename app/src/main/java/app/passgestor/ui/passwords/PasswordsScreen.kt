package app.passgestor.ui.passwords

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Folder
import app.passgestor.data.Group
import app.passgestor.data.Resource
import app.passgestor.data.User
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.main.PasswordData
import app.passgestor.ui.theme.PassGestorTheme
import java.time.Instant

/** Chave do ViewModel da aba Senhas no store do MainShell. */
private const val LIST_KEY = "app.passgestor.ui.passwords.List"

/** Chave do ViewModel de criar e renomear pastas (contrato 11.8). */
private const val FOLDERS_KEY = "app.passgestor.ui.passwords.Folders"

/** Raiz da aba Senhas (ver [PasswordsContent]). */
@Composable
internal fun PasswordsRoot(
    deps: PasswordsDeps,
    onOpenItem: (String) -> Unit,
    modifier: Modifier,
    onNewPassword: (String) -> Unit = {},
) {
    val repo = deps.repo
    val vm: PasswordsViewModel = viewModel(key = LIST_KEY) { PasswordsViewModel() }
    val state by vm.state.collectAsState()
    val passwords by repo.passwords.collectAsState()
    val groups by repo.groups.collectAsState()
    val me by repo.me.collectAsState()
    // C17: carga na primeira abertura depois do login ou desbloqueio (o repositório não repete).
    LaunchedEffect(Unit) { repo.ensurePasswords() }
    // Grupos (e a conta, para saber de quais é membro) só quando o filtro por grupo precisa.
    val needGroups = state.picker == FilterPicker.GROUP || state.filter is PasswordFilter.ByGroup
    LaunchedEffect(needGroups) {
        if (needGroups) {
            repo.ensureMe()
            repo.ensureGroups()
        }
    }
    // Contratos 11.8 e 12.6: criar, renomear e excluir pastas (só com alterações ligadas).
    val folderVm: FolderActionsViewModel = viewModel(key = FOLDERS_KEY) {
        FolderActionsViewModel(clock = { Instant.ofEpochMilli(deps.clock()) })
    }
    val folderState by folderVm.state.collectAsState()
    val lockBusy by PasswordWriteLock.Global.busy.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val res = LocalResources.current
    val writesOn = deps.writes != null
    LaunchedEffect(writesOn) { if (!writesOn) folderVm.discard() }
    LaunchedEffect(folderState.done) {
        val done = folderState.done ?: return@LaunchedEffect
        currentDeps.writes?.onMessage?.invoke(res.getString(folderDoneMessageRes(done.kind)))
        when {
            // Depois de criar abre a pasta nova (aparece quando a recarga terminar).
            done.kind == FolderWrite.CREATE -> vm.openFolder(done.folderId)
            // Depois de excluir sobe para a pasta-mãe (12.6).
            folderState.leaveTo != null -> vm.openFolder(folderState.leaveTo.orEmpty())
        }
        folderVm.consumeDone()
    }
    LaunchedEffect(folderState.gone) {
        val gone = folderState.gone ?: return@LaunchedEffect
        currentDeps.writes?.onMessage?.invoke(
            res.getString(if (gone == FolderWrite.CREATE) R.string.passwords_folder_parent_gone else R.string.passwords_folder_gone),
        )
        folderState.leaveTo?.let(vm::openFolder)
        folderVm.consumeGone()
    }
    // UNREACHABLE: o diálogo já fechou e a lista recarregou; avisa "pode ou não ter sido feita".
    LaunchedEffect(folderState.uncertain) {
        if (folderState.uncertain == null) return@LaunchedEffect
        currentDeps.writes?.onMessage?.invoke(res.getString(R.string.users_error_no_response))
        folderState.leaveTo?.let(vm::openFolder)
        folderVm.consumeUncertain()
    }
    val folderUi = if (writesOn) {
        FolderListUi(
            state = folderState,
            lockBusy = lockBusy,
            onNew = folderVm::openCreate,
            onRename = folderVm::openRename,
            onNameChange = folderVm::onNameChange,
            onConfirm = { tree, parentName ->
                currentDeps.writeEnv()?.let { folderVm.confirm(it, tree, parentName) }
            },
            onDismiss = folderVm::dismiss,
            onDelete = folderVm::openDelete,
            onConfirmDelete = { tree, parentName ->
                currentDeps.writeEnv()?.let { folderVm.confirmDelete(it, tree, parentName) }
            },
        )
    } else {
        null
    }
    PasswordsScreen(
        passwords = passwords,
        state = state,
        groups = groups,
        me = me,
        now = Instant.ofEpochMilli(deps.clock()),
        folderUi = folderUi,
        onQueryChange = vm::onQueryChange,
        onFilterChange = vm::onFilterChange,
        onClearFilter = vm::clearFilter,
        onOpenPicker = vm::openPicker,
        onDismissPicker = vm::dismissPicker,
        onOpenFolder = vm::openFolder,
        onGoUp = vm::goUp,
        onRefresh = repo::refreshPasswords,
        onRetryGroups = {
            if (repo.me.value.data == null) repo.refreshMe()
            repo.refreshGroups()
        },
        onOpenItem = onOpenItem,
        modifier = modifier,
        // Fase 5 (F5-01): "+ Nova senha" só com alterações ligadas; destino = pasta aberta.
        onNewPassword = if (deps.writes != null) {
            { onNewPassword(newPasswordFolder(state)) }
        } else {
            null
        },
    )
}

/** Mensagem de sucesso de cada escrita de pasta. */
internal fun folderDoneMessageRes(kind: FolderWrite): Int = when (kind) {
    FolderWrite.CREATE -> R.string.passwords_folder_created
    FolderWrite.RENAME -> R.string.passwords_folder_renamed
    FolderWrite.DELETE -> R.string.passwords_folder_deleted
}

/** Pasta de destino padrão de "+ Nova senha": a aberta na navegação ou a do filtro "Por pasta". */
internal fun newPasswordFolder(state: PasswordsUiState): String =
    (state.filter as? PasswordFilter.ByFolder)?.folderId ?: state.folderId

/** Tela sem ViewModel (previews e o [PasswordsRoot]). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PasswordsScreen(
    passwords: Loadable<PasswordData>,
    state: PasswordsUiState,
    groups: Loadable<List<Group>>,
    me: Loadable<User>,
    now: Instant,
    onQueryChange: (String) -> Unit,
    onFilterChange: (PasswordFilter) -> Unit,
    onClearFilter: () -> Unit,
    onOpenPicker: (FilterPicker) -> Unit,
    onDismissPicker: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onGoUp: (FolderTree) -> Unit,
    onRefresh: () -> Unit,
    onRetryGroups: () -> Unit,
    onOpenItem: (String) -> Unit,
    modifier: Modifier = Modifier,
    onNewPassword: (() -> Unit)? = null,
    /** Contratos 11.8 e 12.6: null = alterações desligadas (sem "Nova pasta", "Renomear" nem "Excluir"). */
    folderUi: FolderListUi? = null,
) {
    val data = passwords.data
    val error = passwords.error
    val tree = remember(data) { data?.let { FolderTree(it.folders, it.resources) } }
    val view = remember(data, tree, state.query, state.filter, state.folderId, now.epochSecond / 60) {
        if (data == null || tree == null) null
        else buildListView(data.resources, tree, state.query, state.filter, state.folderId, now)
    }
    val folderActions = if (tree != null && view != null) {
        folderListActions(tree, view.folderId, view.browsing, writesOn = folderUi != null)
    } else {
        FolderListActions.NONE
    }
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            when {
                data == null && error != null -> LoadErrorContent(error, onRetry = onRefresh, loading = passwords.loading)
                data == null || tree == null || view == null -> CenteredProgress()
                else -> {
                    val counts = remember(data, now.epochSecond / 60) { countPasswords(data.resources, now) }
                    // "Voltar" dentro de pasta sobe um nível; composto depois do BackHandler do MainShell.
                    BackHandler(enabled = view.browsing && view.folderId.isNotEmpty()) { onGoUp(tree) }

                    SearchAndFilters(state, counts, onQueryChange, onFilterChange, onOpenPicker)
                    ActiveFilterBar(state.filter, tree, groups.data, view.count, onClearFilter)
                    when (state.picker) {
                        FilterPicker.GROUP -> GroupPickerSheet(
                            choices = remember(groups.data, me.data, data) {
                                val g = groups.data
                                val meId = me.data?.id
                                if (g == null || meId == null) null else groupChoices(g, meId, data.resources)
                            },
                            loading = groups.loading || me.loading,
                            error = groups.error ?: me.error.takeIf { me.data == null },
                            selected = (state.filter as? PasswordFilter.ByGroup)?.groupId,
                            onPick = { onFilterChange(PasswordFilter.ByGroup(it)) },
                            onRetry = onRetryGroups,
                            onDismiss = onDismissPicker,
                        )
                        FilterPicker.FOLDER -> FolderPickerSheet(
                            tree = tree,
                            selected = (state.filter as? PasswordFilter.ByFolder)?.folderId,
                            onPick = { onFilterChange(PasswordFilter.ByFolder(it)) },
                            onDismiss = onDismissPicker,
                        )
                        null -> Unit
                    }
                    PullToRefreshBox(
                        isRefreshing = passwords.refreshing,
                        onRefresh = onRefresh,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        PasswordList(
                            data = data,
                            view = view,
                            state = state,
                            error = error,
                            loading = passwords.loading,
                            now = now,
                            onRefresh = onRefresh,
                            onOpenFolder = onOpenFolder,
                            onOpenItem = onOpenItem,
                            onRenameFolder = if (folderActions.rename && folderUi != null) {
                                {
                                    tree.folder(view.folderId)?.let { f -> folderUi.onRename(f, tree.parentOf(f)) }
                                }
                            } else {
                                null
                            },
                            onDeleteFolder = if (folderActions.delete && folderUi != null) {
                                {
                                    tree.folder(view.folderId)?.let { f -> folderUi.onDelete(f, tree) }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
        val newFolderIn: String? = if (folderActions.create && folderUi != null) view?.folderId else null
        if ((onNewPassword != null || newFolderIn != null) && data != null) {
            // "Nova pasta" ao lado de "+ Nova senha"; em tela estreita (ou fonte grande) desce uma linha.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                if (newFolderIn != null && folderUi != null) {
                    ExtendedFloatingActionButton(
                        onClick = { folderUi.onNew(newFolderIn) },
                        icon = { Icon(PasswordIcons.Folder, contentDescription = null) },
                        text = { Text(stringResource(R.string.passwords_folder_new)) },
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (onNewPassword != null) {
                    ExtendedFloatingActionButton(
                        onClick = onNewPassword,
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        text = { Text(stringResource(R.string.passwords_new)) },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
    if (folderUi != null && tree != null) {
        FolderNameDialog(folderUi, tree)
        FolderDeleteDialogs(folderUi, tree)
    }
}

@Composable
private fun PasswordList(
    data: PasswordData,
    view: PasswordListView,
    state: PasswordsUiState,
    error: UiError?,
    loading: Boolean,
    now: Instant,
    onRefresh: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenItem: (String) -> Unit,
    onRenameFolder: (() -> Unit)? = null,
    onDeleteFolder: (() -> Unit)? = null,
) {
    // Cada pasta (e a lista corrida) começa do topo.
    val listState = remember(view.browsing, view.folderId) { LazyListState() }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 88.dp),
    ) {
        if (error != null) {
            item(key = "error") {
                InlineError(
                    prefix = stringResource(R.string.passwords_refresh_failed),
                    error = error,
                    onRetry = onRefresh,
                    enabled = !loading,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (view.browsing && view.folderId.isNotEmpty()) {
            item(key = "breadcrumb") { Breadcrumb(view.breadcrumb, onOpenFolder, onRenameFolder, onDeleteFolder) }
        }
        items(view.folders, key = { "f:" + it.folder.id }) { row ->
            FolderRowView(row, onClick = { onOpenFolder(row.folder.id) })
        }
        items(view.items, key = { "r:" + it.resource.id }) { row ->
            ResourceRow(row, now, onClick = { onOpenItem(row.resource.id) })
        }
        if (view.folders.isEmpty() && view.items.isEmpty()) {
            item(key = "empty") {
                val text = when {
                    data.resources.isEmpty() && data.folders.isEmpty() -> R.string.passwords_empty
                    state.query.isNotBlank() -> R.string.passwords_search_empty
                    state.filter != PasswordFilter.All -> R.string.passwords_filter_empty
                    view.folderId.isNotEmpty() -> R.string.passwords_folder_empty
                    else -> R.string.passwords_empty
                }
                EmptyText(stringResource(text))
            }
        }
    }
}

@Composable
private fun SearchAndFilters(
    state: PasswordsUiState,
    counts: PasswordCounts,
    onQueryChange: (String) -> Unit,
    onFilterChange: (PasswordFilter) -> Unit,
    onOpenPicker: (FilterPicker) -> Unit,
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
            label = { Text(stringResource(R.string.passwords_search_label)) },
            placeholder = { Text(stringResource(R.string.passwords_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.passwords_search_clear))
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
            val f = state.filter
            Choice(stringResource(R.string.passwords_filter_all, counts.all), f == PasswordFilter.All) {
                onFilterChange(PasswordFilter.All)
            }
            Choice(stringResource(R.string.passwords_filter_mine, counts.mine), f == PasswordFilter.Mine) {
                onFilterChange(PasswordFilter.Mine)
            }
            Choice(stringResource(R.string.passwords_filter_shared, counts.shared), f == PasswordFilter.Shared) {
                onFilterChange(PasswordFilter.Shared)
            }
            Choice(stringResource(R.string.passwords_filter_favorites, counts.favorites), f == PasswordFilter.Favorites) {
                onFilterChange(PasswordFilter.Favorites)
            }
            // F4-12 item 3: só quando o servidor informa expiração em algum item.
            if (counts.hasExpiry || f == PasswordFilter.Expired) {
                Choice(stringResource(R.string.passwords_filter_expired, counts.expired), f == PasswordFilter.Expired) {
                    onFilterChange(PasswordFilter.Expired)
                }
            }
            Choice(stringResource(R.string.passwords_filter_by_group), f is PasswordFilter.ByGroup) {
                onOpenPicker(FilterPicker.GROUP)
            }
            Choice(stringResource(R.string.passwords_filter_by_folder), f is PasswordFilter.ByFolder) {
                onOpenPicker(FilterPicker.FOLDER)
            }
        }
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}

/** Chip de filtro da identidade (como o da aba Usuários). */
@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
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

/** Chip do filtro ativo com "x" (volta a Todas) e o contador "N itens" da visão atual. */
@Composable
private fun ActiveFilterBar(
    filter: PasswordFilter,
    tree: FolderTree,
    groups: List<Group>?,
    count: Int,
    onClear: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (filter != PasswordFilter.All) {
            val label = filterLabel(filter, tree, groups)
            val removeLabel = stringResource(R.string.passwords_chip_remove, label)
            InputChip(
                selected = true,
                onClick = onClear,
                label = {
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                trailingIcon = { Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp)) },
                shape = MaterialTheme.shapes.small,
                colors = InputChipDefaults.inputChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                    selectedTrailingIconColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { contentDescription = removeLabel },
            )
            Spacer(Modifier.width(8.dp))
        }
        Spacer(Modifier.weight(1f))
        Text(
            pluralStringResource(R.plurals.passwords_count, count, count),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}

@Composable
private fun filterLabel(filter: PasswordFilter, tree: FolderTree, groups: List<Group>?): String = when (filter) {
    PasswordFilter.All -> ""
    PasswordFilter.Mine -> stringResource(R.string.passwords_chip_mine)
    PasswordFilter.Shared -> stringResource(R.string.passwords_chip_shared)
    PasswordFilter.Favorites -> stringResource(R.string.passwords_chip_favorites)
    PasswordFilter.Expired -> stringResource(R.string.passwords_chip_expired)
    is PasswordFilter.ByGroup -> groups?.firstOrNull { it.id == filter.groupId }?.name
        ?.let { stringResource(R.string.passwords_chip_group, it) }
        ?: stringResource(R.string.passwords_chip_group_unknown)
    is PasswordFilter.ByFolder -> stringResource(
        R.string.passwords_chip_folder,
        tree.folder(filter.folderId)?.let { folderName(it) } ?: stringResource(R.string.passwords_root),
    )
}

/** Trilha "Raiz / Pasta / Subpasta": tocar num nível sobe até ele (F4-06 item 4). */
@Composable
private fun Breadcrumb(
    path: List<Folder>,
    onOpen: (String) -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val separator = stringResource(R.string.passwords_path_separator)
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Crumb(stringResource(R.string.passwords_root), current = path.isEmpty()) { onOpen("") }
                path.forEachIndexed { i, folder ->
                    Text(separator.trim(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Crumb(folderName(folder), current = i == path.lastIndex) { onOpen(folder.id) }
                }
            }
            // Contrato 11.8 item 2: "Renomear pasta" na linha da trilha (pasta aberta).
            if (onRename != null) {
                val description = stringResource(R.string.passwords_folder_rename)
                TextButton(
                    onClick = onRename,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .semantics { contentDescription = description },
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.passwords_folder_rename_short))
                }
            }
            // Contrato 12.6: "Excluir pasta" ao lado de "Renomear" (só pasta vazia sai).
            if (onDelete != null) {
                val description = stringResource(R.string.passwords_folder_delete)
                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .semantics { contentDescription = description },
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.passwords_folder_delete_short))
                }
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun Crumb(label: String, current: Boolean, onClick: () -> Unit) {
    val description = stringResource(R.string.passwords_breadcrumb_description, label)
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
        color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        maxLines = 1,
        modifier = Modifier
            .then(
                if (current) Modifier
                else Modifier
                    .clickable(role = Role.Button, onClick = onClick)
                    .semantics { contentDescription = description },
            )
            .heightIn(min = 40.dp)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

@Composable
private fun FolderRowView(row: FolderRow, onClick: () -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolderIcon()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    folderName(row.folder),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    pluralStringResource(R.plurals.passwords_folder_count, row.count, row.count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
internal fun FolderIcon() {
    androidx.compose.foundation.layout.Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small),
    ) {
        Icon(
            PasswordIcons.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ResourceRow(row: ItemRow, now: Instant, onClick: () -> Unit) {
    val r = row.resource
    val kind = kindOf(r)
    val subtitle = subtitleOf(r)
    val separator = stringResource(R.string.passwords_path_separator)
    val root = stringResource(R.string.passwords_root)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindIcon(kind, r.unreadable)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        resourceName(r),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (r.favorite) {
                        Spacer(Modifier.width(4.dp))
                        FavoriteStar()
                    }
                }
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (row.path != null) {
                    Text(
                        pathText(row.path, root, separator),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (isExpired(r, now)) {
                Spacer(Modifier.width(8.dp))
                Pill(stringResource(R.string.passwords_expired_badge), PillTone.NEGATIVE)
            }
            if (kind == ResourceKind.UNSUPPORTED) {
                Spacer(Modifier.width(8.dp))
                Pill(stringResource(R.string.passwords_unsupported), PillTone.NEUTRAL)
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

/** Estrela de favorita, com texto para leitor de tela (não só o desenho). */
@Composable
internal fun FavoriteStar(size: Int = 16) {
    Icon(
        Icons.Filled.Star,
        contentDescription = stringResource(R.string.passwords_favorite),
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(size.dp),
    )
}

@Composable
internal fun resourceName(r: Resource): String =
    if (r.unreadable || r.name.isBlank()) stringResource(R.string.passwords_unreadable_name) else r.name

@Composable
internal fun folderName(f: Folder): String =
    if (f.unreadable || f.name.isBlank()) stringResource(R.string.passwords_unreadable_folder) else f.name

/** "Raiz / Infra / Redes" (com nomes ilegíveis já trocados). */
@Composable
internal fun pathText(path: List<Folder>, root: String, separator: String): String {
    val names = path.map { folderName(it) }
    return (listOf(root) + names).joinToString(separator)
}

// ---- Previews (dados fictícios) ----

internal fun previewResource(
    id: String,
    name: String,
    username: String = "",
    uris: List<String> = emptyList(),
    folder: String = "",
    type: String = "v5-default",
    hasPassword: Boolean = true,
    hasTotp: Boolean = false,
    favorite: Boolean = false,
    owned: Boolean = true,
    expired: String = "",
    unreadable: Boolean = false,
) = Resource(
    id, name, username, uris, "", folder, type, hasPassword, hasTotp, favorite, owned,
    emptyList(), "2026-12-20T10:00:00+00:00", expired, unreadable,
)

internal val previewData = PasswordData(
    resources = listOf(
        previewResource("1", "Wi-Fi escritório", "admin", favorite = true),
        previewResource("2", "Roteador núcleo", "", listOf("https://roteador.example.test"), folder = "f1"),
        previewResource("3", "Painel de DNS", "noc", type = "v5-default-with-totp", hasTotp = true, owned = false),
        previewResource("4", "VPN", type = "v5-totp-standalone", hasPassword = false, hasTotp = true),
        previewResource("5", "", type = "v5-default", unreadable = true),
        previewResource("6", "Item antigo", type = "", hasPassword = false, expired = "2026-01-01T00:00:00+00:00"),
    ),
    folders = listOf(Folder("f1", "Infra", "", false), Folder("f2", "Redes", "f1", false)),
)

@Composable
private fun PasswordsPreviewFrame(
    passwords: Loadable<PasswordData>,
    state: PasswordsUiState = PasswordsUiState(),
    folderUi: FolderListUi? = null,
) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            PasswordsScreen(
                passwords = passwords, state = state, groups = Loadable(), me = Loadable(),
                now = Instant.parse("2026-12-27T12:00:00Z"),
                onQueryChange = {}, onFilterChange = {}, onClearFilter = {}, onOpenPicker = {},
                onDismissPicker = {}, onOpenFolder = {}, onGoUp = {}, onRefresh = {}, onRetryGroups = {},
                onOpenItem = {},
                onNewPassword = if (folderUi != null) ({}) else null,
                folderUi = folderUi,
            )
        }
    }
}

private fun previewFolderUi(state: FolderWriteState = FolderWriteState()) = FolderListUi(
    state = state, lockBusy = false, onNew = {}, onRename = { _, _ -> }, onNameChange = {},
    onConfirm = { _, _ -> }, onDismiss = {},
)

private val previewWritableData = previewData.copy(
    folders = previewData.folders.map { it.copy(permission = app.passgestor.data.PermissionLevel.OWNER) },
)

@ThemePreviews
@Composable
private fun PasswordsWritesPreview() =
    PasswordsPreviewFrame(Loadable(previewWritableData), PasswordsUiState(folderId = "f1"), previewFolderUi())

@ThemePreviews
@Composable
private fun PasswordsNewFolderPreview() = PasswordsPreviewFrame(
    Loadable(previewWritableData),
    PasswordsUiState(folderId = "f1"),
    previewFolderUi(
        FolderWriteState(dialog = FolderDialog(FolderWrite.CREATE, "f1", name = "Redes", issue = FolderNameIssue.DUPLICATE)),
    ),
)

@ThemePreviews
@Composable
private fun PasswordsPreview() = PasswordsPreviewFrame(Loadable(previewData))

@ThemePreviews
@Composable
private fun PasswordsSearchPreview() = PasswordsPreviewFrame(Loadable(previewData), PasswordsUiState(query = "ro"))

@ThemePreviews
@Composable
private fun PasswordsFolderPreview() =
    PasswordsPreviewFrame(Loadable(previewData), PasswordsUiState(folderId = "f2", filter = PasswordFilter.All))

@ThemePreviews
@Composable
private fun PasswordsUnreachablePreview() = PasswordsPreviewFrame(Loadable(error = UiError(ErrorKind.UNREACHABLE)))
