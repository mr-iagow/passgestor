package app.passgestor.ui.main

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupDeleteBlock
import app.passgestor.data.User
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.InitialsAvatar
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.initialsOf
import app.passgestor.ui.users.previewUsers

// Interface das escritas de grupo (contrato 12.5). Só existe com "Permitir alterações" (C11).

// ================================================================ textos

/** Texto de cada problema de nome (testes conferem o texto em pt-BR). */
internal fun groupIssueRes(issue: GroupNameIssue): Int = when (issue) {
    GroupNameIssue.REQUIRED -> R.string.main_group_name_required
    GroupNameIssue.TOO_LONG -> R.string.main_group_name_too_long
    GroupNameIssue.CONTROL -> R.string.main_group_name_control
    GroupNameIssue.DUPLICATE -> R.string.main_group_name_duplicate
}

/** Mensagem de sucesso de cada escrita. */
internal fun groupDoneRes(kind: GroupWrite): Int = when (kind) {
    GroupWrite.CREATE -> R.string.main_group_created
    GroupWrite.RENAME -> R.string.main_group_renamed
    GroupWrite.DELETE -> R.string.main_group_deleted
}

/**
 * Recurso do texto de erro de uma escrita de grupo; null = texto genérico do erro ([message],
 * com o texto do servidor quando houver). [withAdditions]: gravação de membros com quem entrava.
 */
internal fun groupErrorRes(error: UiError, withAdditions: Boolean = false): Int? = when (error.kind) {
    ErrorKind.UNREACHABLE -> R.string.main_group_uncertain
    ErrorKind.RESOURCE_GONE -> R.string.main_group_gone
    ErrorKind.PERMISSION_DENIED ->
        if (withAdditions) R.string.main_members_permission_add else R.string.main_group_permission_denied
    else -> null
}

@Composable
internal fun groupErrorText(error: UiError, withAdditions: Boolean = false): String =
    groupErrorRes(error, withAdditions)?.let { stringResource(it) } ?: error.message()

@Composable
private fun groupIssueText(issue: GroupNameIssue): String =
    if (issue == GroupNameIssue.TOO_LONG) stringResource(R.string.main_group_name_too_long, GROUP_NAME_MAX)
    else stringResource(groupIssueRes(issue))

@Composable
private fun roleLower(manager: Boolean): String =
    stringResource(if (manager) R.string.main_role_manager_lower else R.string.main_role_member_lower)

@Composable
private fun roleText(manager: Boolean): String =
    stringResource(if (manager) R.string.main_role_manager else R.string.main_role_member)

// ================================================================ diálogos

/** Diálogo do app para escritas: não fecha durante o envio (C12); botão com indicador. */
@Composable
private fun GroupWriteDialog(
    title: String,
    busy: Boolean,
    confirmText: String?,
    destructive: Boolean,
    enabled: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = stringResource(R.string.action_cancel),
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(title, modifier = Modifier.semantics { heading() }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
                if (error != null) MessageCard(text = error)
            }
        },
        confirmButton = {
            if (confirmText != null) {
                TextButton(
                    onClick = onConfirm,
                    enabled = enabled && !busy,
                    colors = if (destructive) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(confirmText, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(dismissText) }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * Diálogos de criar, renomear e excluir grupo, desenhados pelo MainShell sobre qualquer tela.
 * [lockBusy]: outra escrita em andamento no app (desabilita confirmar).
 */
@Composable
fun GroupActionDialogs(
    state: GroupActionsState,
    lockBusy: Boolean,
    onNameChange: (String) -> Unit,
    onConfirmName: () -> Unit,
    onDeleteTyped: (String) -> Unit,
    onRetryCheck: () -> Unit,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    state.nameDialog?.let { d -> GroupNameDialogView(d, state, lockBusy, onNameChange, onConfirmName, onDismiss) }
    state.delete?.let { d -> GroupDeleteDialogView(d, state, lockBusy, onDeleteTyped, onRetryCheck, onConfirmDelete, onDismiss) }
}

@Composable
private fun GroupNameDialogView(
    d: GroupNameDialog,
    state: GroupActionsState,
    lockBusy: Boolean,
    onNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val create = d.kind == GroupWrite.CREATE
    val canConfirm = d.name.isNotBlank() && !lockBusy
    GroupWriteDialog(
        title = stringResource(if (create) R.string.main_group_new_title else R.string.main_group_rename_title),
        busy = state.running,
        confirmText = stringResource(if (create) R.string.main_group_create else R.string.main_group_save),
        destructive = false,
        enabled = canConfirm,
        error = state.error?.let { groupErrorText(it) },
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    ) {
        NoPersonalizedLearning {
            OutlinedTextField(
                value = d.name,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.main_group_name_label)) },
                isError = d.issue != null,
                supportingText = d.issue?.let { issue -> { Text(groupIssueText(issue)) } },
                singleLine = true,
                enabled = !state.running,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                keyboardActions = KeyboardActions(onDone = { if (canConfirm) onConfirm() }),
                shape = MaterialTheme.shapes.medium,
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (create) {
            Text(
                stringResource(R.string.main_group_new_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Qual texto de bloqueio usar (testes conferem o texto em pt-BR). */
internal enum class GroupBlockedText { BOTH, ONE, GENERIC }

internal fun groupBlockedTextKind(resourceCount: Int, folderCount: Int): GroupBlockedText = when {
    resourceCount > 0 && folderCount > 0 -> GroupBlockedText.BOTH
    resourceCount > 0 || folderCount > 0 -> GroupBlockedText.ONE
    else -> GroupBlockedText.GENERIC
}

/** Recurso do texto de bloqueio por motivo (null = HAS_ACCESS, o mais cauteloso). */
internal fun groupBlockedRes(reason: GroupDeleteBlock?, kind: GroupBlockedText): Int = when (reason) {
    GroupDeleteBlock.SOLE_OWNER -> when (kind) {
        GroupBlockedText.BOTH -> R.string.main_group_delete_blocked_both
        GroupBlockedText.ONE -> R.string.main_group_delete_blocked_one
        GroupBlockedText.GENERIC -> R.string.main_group_delete_blocked_generic
    }
    else -> when (kind) {
        GroupBlockedText.BOTH -> R.string.main_group_delete_access_both
        GroupBlockedText.ONE -> R.string.main_group_delete_access_one
        GroupBlockedText.GENERIC -> R.string.main_group_delete_access_generic
    }
}

@Composable
internal fun groupDeleteBlockedText(reason: GroupDeleteBlock?, resourceCount: Int, folderCount: Int): String {
    val kind = groupBlockedTextKind(resourceCount, folderCount)
    val res = if (resourceCount > 0) pluralStringResource(R.plurals.main_group_passwords, resourceCount, resourceCount) else null
    val fol = if (folderCount > 0) pluralStringResource(R.plurals.main_group_folders, folderCount, folderCount) else null
    val id = groupBlockedRes(reason, kind)
    return when (kind) {
        GroupBlockedText.BOTH -> stringResource(id, res!!, fol!!)
        GroupBlockedText.ONE -> stringResource(id, res ?: fol!!)
        GroupBlockedText.GENERIC -> stringResource(id)
    }
}

@Composable
private fun GroupDeleteDialogView(
    d: GroupDeleteDialog,
    state: GroupActionsState,
    lockBusy: Boolean,
    onTyped: (String) -> Unit,
    onRetry: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(R.string.main_group_delete_title)
    when (d.phase) {
        GroupDeletePhase.CHECKING -> GroupWriteDialog(
            title = title, busy = false, confirmText = null, destructive = false, enabled = false,
            error = null, onConfirm = {}, onDismiss = onDismiss,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.main_group_delete_checking), style = MaterialTheme.typography.bodyMedium)
            }
        }
        GroupDeletePhase.CHECK_FAILED -> GroupWriteDialog(
            title = title, busy = false, confirmText = stringResource(R.string.action_retry), destructive = false,
            enabled = true, error = d.checkError?.message(), onConfirm = onRetry, onDismiss = onDismiss,
        ) {
            Text(stringResource(R.string.main_group_delete_check_failed), style = MaterialTheme.typography.bodyMedium)
        }
        GroupDeletePhase.BLOCKED -> GroupWriteDialog(
            title = title, busy = false, confirmText = null, destructive = false, enabled = false,
            error = null, onConfirm = {}, onDismiss = onDismiss,
            dismissText = stringResource(R.string.action_back),
        ) {
            MessageCard(text = groupDeleteBlockedText(d.reason, d.resourceCount, d.folderCount), tone = MessageTone.INFO)
        }
        GroupDeletePhase.CONFIRM -> GroupWriteDialog(
            title = title,
            busy = state.running,
            confirmText = stringResource(R.string.main_group_delete_confirm),
            destructive = true,
            enabled = d.confirmed && !lockBusy,
            error = state.error?.let { groupErrorText(it) },
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        ) {
            Text(stringResource(R.string.main_group_delete_warning, d.groupName), style = MaterialTheme.typography.bodyMedium)
            NoPersonalizedLearning {
                OutlinedTextField(
                    value = d.typed,
                    onValueChange = onTyped,
                    label = { Text(stringResource(R.string.main_group_delete_type)) },
                    placeholder = { Text(d.groupName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    enabled = !state.running,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = { if (d.confirmed && !lockBusy) onConfirm() }),
                    shape = MaterialTheme.shapes.medium,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

// ================================================================ Gerenciar membros

/** Ações da tela de membros (o MainShell liga ao ViewModel e ao ambiente de escrita). */
class GroupMembersActions(
    val onOpenAdd: () -> Unit,
    val onCloseAdd: () -> Unit,
    val onQueryChange: (String) -> Unit,
    val onAdd: (User) -> Unit,
    val onRemove: (String) -> Unit,
    val onUndoRemove: (String) -> Unit,
    val onSetManager: (String, Boolean) -> Unit,
    val onReview: () -> Unit,
    val onBackToEdit: () -> Unit,
    val onSave: () -> Unit,
    val onAskDiscard: () -> Unit,
    val onKeepEditing: () -> Unit,
    /** "Descartar" confirmado: o rascunho some e a tela fecha. */
    val onDiscard: () -> Unit,
)

/**
 * "Gerenciar membros" (contrato 12.5 item 3). [group] null: ainda carregando ou não existe mais.
 * [usersLoading]: a lista de usuários (nomes e busca) ainda está vindo.
 */
@Composable
fun GroupMembersContent(
    group: Group?,
    groupsLoading: Boolean,
    state: GroupMembersState,
    users: List<User>,
    usersLoading: Boolean,
    lockBusy: Boolean,
    actions: GroupMembersActions,
    modifier: Modifier = Modifier,
) {
    // C12: nada de sair no meio da chamada. Busca → fecha; resumo → edição; rascunho → "Descartar?".
    BackHandler(enabled = state.running || state.adding || state.phase == MembersPhase.REVIEW || state.dirty) {
        when {
            state.running -> Unit
            state.adding -> actions.onCloseAdd()
            state.phase == MembersPhase.REVIEW -> actions.onBackToEdit()
            state.dirty -> actions.onAskDiscard()
        }
    }
    if (state.askDiscard) {
        AlertDialog(
            onDismissRequest = actions.onKeepEditing,
            title = { Text(stringResource(R.string.main_members_discard_title)) },
            text = { Text(stringResource(R.string.main_members_discard_text)) },
            confirmButton = {
                TextButton(onClick = actions.onDiscard) { Text(stringResource(R.string.main_members_discard_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = actions.onKeepEditing) { Text(stringResource(R.string.main_members_discard_keep)) }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurface,
        )
    }
    val byId = remember(users) { users.associateBy { it.id } }
    Box(modifier.fillMaxSize()) {
        when {
            group == null && groupsLoading -> CenteredProgress()
            group == null -> MessageCard(
                text = stringResource(R.string.main_group_not_found),
                tone = MessageTone.INFO,
                modifier = Modifier.padding(16.dp),
            )
            !state.started || state.groupId != group.id -> CenteredProgress()
            state.phase == MembersPhase.REVIEW -> MembersReview(state, byId, lockBusy, actions)
            else -> MembersEdit(state, users, byId, usersLoading, actions)
        }
    }
}

@Composable
private fun MembersEdit(
    state: GroupMembersState,
    users: List<User>,
    byId: Map<String, User>,
    usersLoading: Boolean,
    actions: GroupMembersActions,
) {
    val rows = remember(state.rows, byId) { sortedMemberEdits(state.rows, byId) }
    val candidates = remember(users, state.rows, state.query, state.adding) {
        if (state.adding) memberCandidates(users, state.rows, state.query) else emptyList()
    }
    val editable = !state.running
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            item(key = "header") {
                SectionHeader(stringResource(R.string.main_members_count, state.rows.count { it.current != null }))
            }
            if (rows.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.main_members_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(rows, key = { "m:${it.userId}" }) { row ->
                MemberEditRow(
                    row = row,
                    user = byId[row.userId],
                    editable = editable,
                    onSetManager = { actions.onSetManager(row.userId, it) },
                    onRemove = { actions.onRemove(row.userId) },
                    onUndo = { actions.onUndoRemove(row.userId) },
                )
            }
            item(key = "add") {
                if (!state.adding) {
                    TextButton(
                        onClick = actions.onOpenAdd,
                        enabled = editable,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.main_members_add))
                    }
                } else {
                    NoPersonalizedLearning {
                        OutlinedTextField(
                            value = state.query,
                            onValueChange = actions.onQueryChange,
                            label = { Text(stringResource(R.string.main_members_search_label)) },
                            singleLine = true,
                            colors = fieldColors(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                            trailingIcon = {
                                IconButton(onClick = actions.onCloseAdd) {
                                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.main_members_close_search))
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            if (state.adding) {
                if (candidates.isEmpty()) {
                    item(key = "no-candidates") {
                        Text(
                            stringResource(if (usersLoading) R.string.main_members_search_loading else R.string.main_members_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(candidates.take(MAX_MEMBER_CANDIDATES), key = { "c:${it.id}" }) { u ->
                    CandidateRow(u, onClick = { actions.onAdd(u) })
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
            if (!state.hasManager) MessageCard(text = stringResource(R.string.main_members_no_manager))
            PrimaryButton(stringResource(R.string.main_members_review), actions.onReview, enabled = state.canReview)
        }
    }
}

private const val MAX_MEMBER_CANDIDATES = 50

@Composable
private fun MemberEditRow(
    row: MemberEdit,
    user: User?,
    editable: Boolean,
    onSetManager: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onUndo: () -> Unit,
) {
    val name = user?.fullName ?: stringResource(R.string.main_group_unknown_user)
    val sub = when {
        row.removed -> stringResource(R.string.main_members_leaving)
        row.added -> stringResource(R.string.main_members_new)
        row.roleChanged -> stringResource(R.string.main_members_role_changed)
        user != null -> user.email
        else -> stringResource(R.string.main_group_unknown_id, row.userId.take(8))
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InitialsAvatar(if (user != null) initialsOf(user) else stringResource(R.string.main_unknown_initials))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (row.removed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (row.removed) TextDecoration.LineThrough else null,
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
            val current = row.current
            if (current == null) {
                TextButton(onClick = onUndo, enabled = editable) { Text(stringResource(R.string.main_members_undo)) }
            } else {
                RolePicker(name, current, editable, onSetManager)
                IconButton(onClick = onRemove, enabled = editable) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.main_members_remove, name))
                }
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun RolePicker(name: String, manager: Boolean, enabled: Boolean, onSet: (Boolean) -> Unit) {
    // Só a abertura do menu (sem texto digitado).
    var open by remember { mutableStateOf(false) }
    val current = roleText(manager)
    val description = stringResource(R.string.main_members_role_of, name, current)
    Box {
        TextButton(
            onClick = { open = true },
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Text(current)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(true, false).forEach { m ->
                DropdownMenuItem(
                    text = { Text(roleText(m)) },
                    onClick = {
                        open = false
                        onSet(m)
                    },
                )
            }
        }
    }
}

@Composable
private fun CandidateRow(user: User, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InitialsAvatar(initialsOf(user))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    user.fullName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    user.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Outlined.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun MembersReview(
    state: GroupMembersState,
    byId: Map<String, User>,
    lockBusy: Boolean,
    actions: GroupMembersActions,
) {
    val summary = remember(state.rows) { membersSummary(state.rows) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            if (summary.added.isNotEmpty()) {
                item(key = "h-added") { SectionHeader(stringResource(R.string.main_members_review_added)) }
                items(summary.added, key = { "a:${it.userId}" }) { r ->
                    ReviewLine(
                        stringResource(R.string.main_members_review_added_line, memberName(r.userId, byId), roleLower(r.current == true)),
                    )
                }
            }
            if (summary.removed.isNotEmpty()) {
                item(key = "h-removed") { SectionHeader(stringResource(R.string.main_members_review_removed)) }
                items(summary.removed, key = { "r:${it.userId}" }) { r -> ReviewLine(memberName(r.userId, byId)) }
            }
            if (summary.roleChanged.isNotEmpty()) {
                item(key = "h-role") { SectionHeader(stringResource(R.string.main_members_review_role)) }
                items(summary.roleChanged, key = { "p:${it.userId}" }) { r ->
                    ReviewLine(
                        stringResource(
                            R.string.main_members_review_role_line,
                            memberName(r.userId, byId),
                            roleLower(r.original == true),
                            roleLower(r.current == true),
                        ),
                    )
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
            if (summary.added.isNotEmpty() || summary.removed.isNotEmpty()) {
                MessageCard(text = stringResource(R.string.main_members_review_reencrypt), tone = MessageTone.INFO)
            }
            if (!state.hasManager) MessageCard(text = stringResource(R.string.main_members_no_manager))
            state.error?.let { MessageCard(text = groupErrorText(it, state.errorWithAdditions)) }
            PrimaryButton(
                stringResource(R.string.main_members_save),
                actions.onSave,
                enabled = state.canSave && !lockBusy,
                loading = state.running,
            )
            SecondaryButton(stringResource(R.string.main_members_back), actions.onBackToEdit, enabled = !state.running)
        }
    }
}

@Composable
private fun ReviewLine(text: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

// ---- Previews (dados fictícios) ----

private val previewMemberActions = GroupMembersActions(
    {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {},
)

private val previewMemberRows = listOf(
    MemberEdit("2", original = true, current = true),
    MemberEdit("3", original = false, current = true),
    MemberEdit("5", original = false, current = null),
    MemberEdit("6", original = null, current = false),
)

@ThemePreviews
@Composable
private fun GroupMembersEditPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            GroupMembersContent(
                group = previewGroups[0],
                groupsLoading = false,
                state = GroupMembersState(groupId = previewGroups[0].id, started = true, rows = previewMemberRows),
                users = previewUsers,
                usersLoading = false,
                lockBusy = false,
                actions = previewMemberActions,
            )
        }
    }
}

@ThemePreviews
@Composable
private fun GroupMembersReviewPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            GroupMembersContent(
                group = previewGroups[0],
                groupsLoading = false,
                state = GroupMembersState(
                    groupId = previewGroups[0].id, started = true, rows = previewMemberRows, phase = MembersPhase.REVIEW,
                ),
                users = previewUsers,
                usersLoading = false,
                lockBusy = false,
                actions = previewMemberActions,
            )
        }
    }
}

@ThemePreviews
@Composable
private fun GroupNameDialogPreview() {
    PassGestorTheme {
        GroupActionDialogs(
            state = GroupActionsState(nameDialog = GroupNameDialog(GroupWrite.CREATE, name = "NOC", issue = GroupNameIssue.DUPLICATE)),
            lockBusy = false, onNameChange = {}, onConfirmName = {}, onDeleteTyped = {}, onRetryCheck = {},
            onConfirmDelete = {}, onDismiss = {},
        )
    }
}

@ThemePreviews
@Composable
private fun GroupDeleteBlockedPreview() {
    PassGestorTheme {
        GroupActionDialogs(
            state = GroupActionsState(
                delete = GroupDeleteDialog(
                    "g1", "NOC", GroupDeletePhase.BLOCKED, resourceCount = 3, folderCount = 1,
                    reason = GroupDeleteBlock.HAS_ACCESS,
                ),
            ),
            lockBusy = false, onNameChange = {}, onConfirmName = {}, onDeleteTyped = {}, onRetryCheck = {},
            onConfirmDelete = {}, onDismiss = {},
        )
    }
}

@ThemePreviews
@Composable
private fun GroupDeleteConfirmPreview() {
    PassGestorTheme {
        GroupActionDialogs(
            state = GroupActionsState(delete = GroupDeleteDialog("g1", "NOC", GroupDeletePhase.CONFIRM, typed = "no")),
            lockBusy = false, onNameChange = {}, onConfirmName = {}, onDeleteTyped = {}, onRetryCheck = {},
            onConfirmDelete = {}, onDismiss = {},
        )
    }
}
