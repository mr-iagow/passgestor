package app.passgestor.ui.share

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.SharePerson
import app.passgestor.data.User
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.message
import app.passgestor.ui.passwords.PasswordsDeps
import app.passgestor.ui.passwords.writeEnv
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.writeMessage

/** Implementação de [SharePasswordContent] (F5-05, decisão 7). */
@Composable
internal fun ShareRoot(
    deps: PasswordsDeps,
    resourceId: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val writes = deps.writes ?: return // só com "Permitir alterações" (C11)
    val vm: ShareViewModel = viewModel(key = "share:$resourceId") { ShareViewModel(resourceId) }
    val state by vm.state.collectAsState()
    val passwords by deps.repo.passwords.collectAsState()
    val users by deps.repo.users.collectAsState()
    val groups by deps.repo.groups.collectAsState()
    val resource = passwords.data?.resources?.firstOrNull { it.id == resourceId }
    val resourceName = resource?.takeIf { !it.unreadable }?.name.orEmpty()
    val env = remember(deps) { deps.writeEnv() } ?: return
    val shareDeps = remember(env, resourceName) {
        ShareDeps(env = env, resourceName = resourceName, onResourceGone = deps.repo::onResourceGone)
    }
    // C28: outra escrita de senha em andamento em qualquer tela desabilita Confirmar.
    val otherWriteBusy by env.lock.busy.collectAsState()
    val savedText = stringResource(R.string.share_saved)
    val activity = LocalActivity.current

    LaunchedEffect(vm) { vm.load(shareDeps) }
    DisposableEffect(vm) {
        onDispose {
            // Girar a tela mantém o rascunho; sair (voltar, bloqueio) descarta.
            if (activity?.isChangingConfigurations != true) vm.reset()
        }
    }
    LaunchedEffect(state.done) {
        if (state.done) {
            writes.onMessage(savedText)
            vm.consumeDone()
            onDone()
        }
    }

    var adding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var askDiscard by remember { mutableStateOf(false) }

    // C12: nada de sair no meio da chamada. Resumo → rascunho. Rascunho mudado → C27.
    BackHandler(enabled = state.busy || state.phase == SharePhase.REVIEW || state.dirty || adding) {
        when {
            state.busy -> Unit
            adding -> {
                adding = false
                query = ""
            }
            state.phase == SharePhase.REVIEW -> vm.backToDraft()
            state.dirty -> askDiscard = true
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(stringResource(R.string.share_discard_title)) },
            text = { Text(stringResource(R.string.share_discard_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askDiscard = false
                    vm.reset()
                    onDone()
                }) { Text(stringResource(R.string.share_discard_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askDiscard = false }) { Text(stringResource(R.string.share_discard_keep)) }
            },
        )
    }

    Box(modifier.fillMaxSize()) {
        when {
            // F5-12/C23: só dono compartilha (o Detalhe já esconde; o núcleo confere de novo).
            resource != null && resource.permission != PermissionLevel.OWNER &&
                resource.permission != PermissionLevel.UNKNOWN -> MessageCard(
                text = UiError(ErrorKind.PERMISSION_DENIED).message(),
                modifier = Modifier.padding(16.dp),
            )
            !state.loaded && state.loadError != null -> LoadErrorContent(
                error = state.loadError!!,
                onRetry = { vm.load(shareDeps, force = true) },
                loading = state.loading,
                title = stringResource(R.string.share_load_error),
            )
            !state.loaded -> CenteredProgress()
            state.phase == SharePhase.REVIEW -> ReviewContent(
                state = state,
                writeBusy = otherWriteBusy,
                resourceName = resourceName,
                onConfirm = { vm.confirm(shareDeps) },
                onBack = vm::backToDraft,
            )
            else -> DraftContent(
                state = state,
                resourceName = resourceName,
                adding = adding,
                query = query,
                onQueryChange = { query = it },
                onOpenAdd = {
                    adding = true
                    deps.repo.ensureUsers()
                    deps.repo.ensureGroups()
                },
                onCloseAdd = {
                    adding = false
                    query = ""
                },
                users = users.data,
                groups = groups.data,
                peopleLoading = users.loading || groups.loading,
                onAdd = {
                    vm.add(it)
                    adding = false
                    query = ""
                },
                onLevel = vm::setLevel,
                onRemove = vm::remove,
                onRestore = vm::restore,
                onContinue = { vm.review(shareDeps) },
            )
        }
    }
}

@Composable
private fun levelText(level: PermissionLevel?): String = stringResource(
    when (level) {
        PermissionLevel.OWNER -> R.string.share_level_owner
        PermissionLevel.UPDATE -> R.string.share_level_update
        PermissionLevel.READ -> R.string.share_level_read
        else -> R.string.share_level_unknown
    },
)

@Composable
private fun levelLower(level: PermissionLevel): String = stringResource(
    when (level) {
        PermissionLevel.OWNER -> R.string.share_level_owner_lower
        PermissionLevel.UPDATE -> R.string.share_level_update_lower
        PermissionLevel.READ -> R.string.share_level_read_lower
        PermissionLevel.UNKNOWN -> R.string.share_level_unknown_lower
    },
)

/** Mensagem de erro da simulação ou da gravação (C2, C12, decisão 7). */
@Composable
private fun shareErrorText(error: UiError, onSave: Boolean, resourceName: String): String = when (error.kind) {
    ErrorKind.NO_OWNER -> stringResource(R.string.share_no_owner)
    ErrorKind.SELF_ACTION -> stringResource(R.string.share_self_action)
    else -> if (onSave) error.writeMessage(resourceName) else error.message()
}

@Composable
private fun DraftContent(
    state: ShareUiState,
    resourceName: String,
    adding: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenAdd: () -> Unit,
    onCloseAdd: () -> Unit,
    users: List<User>?,
    groups: List<Group>?,
    peopleLoading: Boolean,
    onAdd: (ShareCandidate) -> Unit,
    onLevel: (ShareKey, PermissionLevel) -> Unit,
    onRemove: (ShareKey) -> Unit,
    onRestore: (ShareKey) -> Unit,
    onContinue: () -> Unit,
) {
    val candidates = remember(query, users, groups, state.rows, adding) {
        if (!adding) emptyList() else shareCandidates(query, users.orEmpty(), groups.orEmpty(), state.rows)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            item { SectionHeader(stringResource(R.string.share_section_access)) }
            if (state.rows.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.share_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(state.rows, key = { "${it.kind}:${it.id}" }) { row ->
                ShareRowItem(
                    row = row,
                    editable = state.editable && !state.busy,
                    onLevel = { onLevel(row.key, it) },
                    onRemove = { onRemove(row.key) },
                    onRestore = { onRestore(row.key) },
                )
            }
            item {
                if (!adding) {
                    TextButton(
                        onClick = onOpenAdd,
                        enabled = state.editable && !state.busy,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.share_add))
                    }
                } else {
                    NoPersonalizedLearning {
                        OutlinedTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            label = { Text(stringResource(R.string.share_search_label)) },
                            singleLine = true,
                            colors = fieldColors(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            trailingIcon = {
                                IconButton(onClick = onCloseAdd) {
                                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.share_close_search))
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            if (adding) {
                if (candidates.isEmpty()) {
                    item {
                        Text(
                            stringResource(if (peopleLoading) R.string.share_search_loading else R.string.share_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(candidates.take(MAX_CANDIDATES), key = { "c:${it.kind}:${it.id}" }) { c ->
                    CandidateItem(c, onClick = { onAdd(c) })
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                !state.editable -> MessageCard(text = stringResource(R.string.share_no_self))
                state.error != null -> MessageCard(text = shareErrorText(state.error, state.errorOnSave, resourceName))
                !state.hasOwner -> MessageCard(text = stringResource(R.string.share_no_owner))
            }
            PrimaryButton(
                stringResource(R.string.share_continue),
                onContinue,
                enabled = state.canContinue,
                loading = state.simulating,
            )
        }
    }
}

private const val MAX_CANDIDATES = 50

@Composable
private fun ShareRowItem(
    row: ShareRow,
    editable: Boolean,
    onLevel: (PermissionLevel) -> Unit,
    onRemove: () -> Unit,
    onRestore: () -> Unit,
) {
    val name = row.name.ifBlank { row.email }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (row.removed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        textDecoration = if (row.removed) TextDecoration.LineThrough else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.self) {
                        Spacer(Modifier.width(8.dp))
                        Pill(stringResource(R.string.share_you), PillTone.NEUTRAL)
                    }
                }
                val sub = when {
                    row.removed -> stringResource(R.string.share_removed)
                    row.self -> stringResource(R.string.share_self_locked)
                    row.original == null -> stringResource(R.string.share_new)
                    row.kind == PermissionKind.GROUP -> stringResource(R.string.share_group)
                    else -> row.email
                }
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                row.removed -> TextButton(onClick = onRestore, enabled = editable) {
                    Text(stringResource(R.string.share_undo))
                }
                row.self || !editable -> Text(
                    levelText(row.level),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                else -> LevelPicker(name, row.level, onLevel, onRemove)
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun LevelPicker(
    name: String,
    level: PermissionLevel?,
    onLevel: (PermissionLevel) -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val current = levelText(level)
    val description = stringResource(R.string.share_level_of, name, current)
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = description }) {
            Text(current)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SHARE_LEVELS.forEach { l ->
                DropdownMenuItem(
                    text = { Text(levelText(l)) },
                    onClick = {
                        open = false
                        onLevel(l)
                    },
                )
            }
            HorizontalDivider(color = PassGestorTheme.colors.line)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.share_remove), color = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    onRemove()
                },
            )
        }
    }
}

@Composable
private fun CandidateItem(c: ShareCandidate, onClick: () -> Unit) {
    val sub = when {
        !c.enabled -> stringResource(R.string.share_pending)
        c.kind == PermissionKind.GROUP -> pluralStringResource(R.plurals.share_group_members, c.members, c.members)
        else -> c.email
    }
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(enabled = c.enabled, role = Role.Button, onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                c.name.ifBlank { c.email },
                style = MaterialTheme.typography.bodyLarge,
                color = if (c.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun ReviewContent(
    state: ShareUiState,
    writeBusy: Boolean,
    resourceName: String,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    val sim = state.simulation
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            item { SectionHeader(stringResource(R.string.share_review_changes)) }
            items(state.rows.filter { it.changed }, key = { "ch:${it.kind}:${it.id}" }) { row ->
                val name = row.name.ifBlank { row.email }
                val level = row.level
                val text = when {
                    level == null -> stringResource(R.string.share_change_removed, name)
                    row.original == null && row.kind == PermissionKind.GROUP ->
                        stringResource(R.string.share_change_added_group, name, levelLower(level))
                    row.original == null -> stringResource(R.string.share_change_added, name, levelLower(level))
                    else -> stringResource(R.string.share_change_level, name, levelLower(row.original), levelLower(level))
                }
                ReviewLine(text)
            }
            item { SectionHeader(stringResource(R.string.share_review_gain)) }
            val added = sim?.added.orEmpty()
            if (added.isEmpty()) item { ReviewLine(stringResource(R.string.share_review_nobody_gain), muted = true) }
            items(added, key = { "a:${it.id}" }) { PersonLine(it) }
            item { SectionHeader(stringResource(R.string.share_review_lose)) }
            val removed = sim?.removed.orEmpty()
            if (removed.isEmpty()) item { ReviewLine(stringResource(R.string.share_review_nobody_lose), muted = true) }
            items(removed, key = { "r:${it.id}" }) { PersonLine(it) }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (sim?.removed?.isNotEmpty() == true) {
                MessageCard(text = stringResource(R.string.share_review_lose_warning), tone = MessageTone.INFO)
            }
            state.error?.let { MessageCard(text = shareErrorText(it, state.errorOnSave, resourceName)) }
            PrimaryButton(
                stringResource(R.string.share_confirm),
                onConfirm,
                enabled = state.canConfirm && !writeBusy,
                loading = state.saving,
            )
            SecondaryButton(stringResource(R.string.share_back), onBack, enabled = !state.busy)
        }
    }
}

@Composable
private fun ReviewLine(text: String, muted: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun PersonLine(p: SharePerson) {
    val sub = listOfNotNull(
        p.email.takeIf { it.isNotBlank() && it != p.name },
        if (p.missingMetadataKey) stringResource(R.string.share_review_missing_key) else null,
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(p.name.ifBlank { p.email }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (sub.isNotEmpty()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

// ---- Previews (dados fictícios) ----

@app.passgestor.ui.components.ThemePreviews
@Composable
private fun SharePreview() {
    val rows = listOf(
        ShareRow(PermissionKind.USER, "1", "Ana Souza", "ana@example.com", PermissionLevel.OWNER, PermissionLevel.OWNER, self = true),
        ShareRow(PermissionKind.GROUP, "g", "NOC", "", PermissionLevel.READ, PermissionLevel.UPDATE),
        ShareRow(PermissionKind.USER, "2", "Bruno Lima", "bruno@example.com", PermissionLevel.READ, null),
        ShareRow(PermissionKind.USER, "3", "Carla Dias", "carla@example.com", null, PermissionLevel.READ),
    )
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            DraftContent(
                state = ShareUiState(loaded = true, rows = rows, editable = true),
                resourceName = "PG teste 1",
                adding = false, query = "", onQueryChange = {}, onOpenAdd = {}, onCloseAdd = {},
                users = null, groups = null, peopleLoading = false, onAdd = {},
                onLevel = { _, _ -> }, onRemove = {}, onRestore = {}, onContinue = {},
            )
        }
    }
}

@app.passgestor.ui.components.ThemePreviews
@Composable
private fun ShareReviewPreview() {
    val rows = listOf(
        ShareRow(PermissionKind.USER, "1", "Ana Souza", "ana@example.com", PermissionLevel.OWNER, PermissionLevel.OWNER, self = true),
        ShareRow(PermissionKind.USER, "2", "Bruno Lima", "bruno@example.com", PermissionLevel.READ, null),
        ShareRow(PermissionKind.GROUP, "g", "NOC", "", null, PermissionLevel.READ),
    )
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ReviewContent(
                writeBusy = false,
                state = ShareUiState(
                    loaded = true, rows = rows, editable = true, phase = SharePhase.REVIEW,
                    simulation = app.passgestor.data.ShareSimulation(
                        added = listOf(SharePerson("4", "Diego Rocha", "diego@example.com")),
                        removed = listOf(SharePerson("2", "Bruno Lima", "bruno@example.com")),
                    ),
                ),
                resourceName = "PG teste 1",
                onConfirm = {}, onBack = {},
            )
        }
    }
}
