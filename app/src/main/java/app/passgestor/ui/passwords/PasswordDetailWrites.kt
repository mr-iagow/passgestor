package app.passgestor.ui.passwords

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.passgestor.R
import app.passgestor.data.Permission
import app.passgestor.data.Resource
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.main.Loadable

// Partes de escrita do Detalhe (F5-03, F5-06, F5-07, F5-12). Só aparecem com `deps.writes`.

/** O que o corpo do Detalhe precisa para mostrar as ações de escrita. */
internal class DetailWriteUi(
    val actions: DetailWriteActions,
    val state: DetailWriteState,
    /** Alguma escrita de senha em andamento no app (C28). */
    val lockBusy: Boolean,
    val onFavorite: () -> Unit,
    val onEdit: () -> Unit,
    val onShare: () -> Unit,
    val onMove: () -> Unit,
    val onDelete: () -> Unit,
    val onDismissError: () -> Unit,
) {
    /** Botões de escrita desabilitados (esta ou outra escrita em andamento, C12/C28). */
    val disabled: Boolean get() = lockBusy || state.busy
}

/** Estrela-botão (F5-07): carregando durante a chamada; leitor de tela diz a ação. */
@Composable
internal fun FavoriteToggle(favorite: Boolean, ui: DetailWriteUi) {
    val label = stringResource(if (favorite) R.string.passwords_favorite_off else R.string.passwords_favorite_on)
    IconButton(
        onClick = ui.onFavorite,
        enabled = !ui.disabled,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        if (ui.state.running == DetailWrite.FAVORITE) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
        } else {
            Icon(
                if (favorite) Icons.Filled.Star else PasswordIcons.StarOutline,
                contentDescription = null,
                tint = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Ações": Editar, Compartilhar, Mover (tabela de F5-12), erro da última ação. */
@Composable
internal fun DetailWriteSection(ui: DetailWriteUi, cardModifier: Modifier) {
    val s = ui.state
    if (s.originBlocked) {
        MessageCard(stringResource(R.string.passwords_move_origin_blocked), cardModifier, tone = MessageTone.INFO)
    }
    // Erro fora das confirmações (favoritar; mover/excluir mostram dentro do diálogo).
    val error = s.error
    if (error != null && s.moveTarget == null && !s.deleteConfirm) {
        val context = when (s.errorAction) {
            DetailWrite.MOVE -> PasswordWriteContext.MOVE
            DetailWrite.DELETE -> PasswordWriteContext.DELETE
            DetailWrite.FAVORITE -> PasswordWriteContext.FAVORITE
            null -> null
        }
        MessageCard(passwordWriteMessage(error, context), cardModifier) {
            TextButton(onClick = ui.onDismissError) { Text(stringResource(R.string.passwords_action_close)) }
        }
    }
    val a = ui.actions
    if (a.edit == EditAvailability.HIDDEN && !a.share && !a.move) return
    SectionHeader(stringResource(R.string.passwords_actions_title))
    when (a.edit) {
        EditAvailability.ENABLED -> ListRow(
            title = stringResource(R.string.passwords_action_edit),
            onClick = ui.onEdit,
            enabled = !ui.disabled,
        )
        EditAvailability.UNSUPPORTED_TYPE -> ListRow(
            title = stringResource(R.string.passwords_action_edit),
            subtitle = stringResource(R.string.passwords_form_unsupported),
            titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        EditAvailability.HIDDEN -> Unit
    }
    if (a.share) {
        ListRow(title = stringResource(R.string.passwords_action_share), onClick = ui.onShare, enabled = !ui.disabled)
    }
    if (a.move) {
        ListRow(
            title = stringResource(R.string.passwords_action_move),
            onClick = ui.onMove,
            enabled = !ui.disabled,
            trailing = if (s.running == DetailWrite.MOVE) {
                { BusyIndicator() }
            } else {
                null
            },
        )
    }
}

/** Título "Quem tem acesso" com "Gerenciar" (só dono, F5-12 item 4). */
@Composable
internal fun AccessHeader(onManage: (() -> Unit)?, enabled: Boolean) {
    if (onManage == null) {
        SectionHeader(stringResource(R.string.passwords_section_access))
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(stringResource(R.string.passwords_section_access), Modifier.weight(1f))
        TextButton(onClick = onManage, enabled = enabled, modifier = Modifier.padding(end = 8.dp, top = 8.dp)) {
            Text(stringResource(R.string.passwords_action_manage))
        }
    }
}

/** "Zona de risco" > "Excluir item" em vermelho (F5-03 item 1). */
@Composable
internal fun DangerZone(ui: DetailWriteUi) {
    SectionHeader(stringResource(R.string.passwords_danger_zone))
    ListRow(
        title = stringResource(R.string.passwords_action_delete),
        onClick = ui.onDelete,
        enabled = !ui.disabled,
        titleColor = MaterialTheme.colorScheme.error,
        showChevron = false,
    )
}

@Composable
private fun BusyIndicator() {
    val label = stringResource(R.string.passwords_action_saving)
    CircularProgressIndicator(
        modifier = Modifier
            .size(18.dp)
            .semantics { contentDescription = label },
        strokeWidth = 2.dp,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Folha "Mover para", confirmação de mover e confirmação de excluir. */
@Composable
internal fun DetailWriteDialogs(
    resource: Resource,
    tree: FolderTree,
    state: DetailWriteState,
    permissions: Loadable<List<Permission>>,
    vm: PasswordActionsViewModel,
    env: () -> PasswordWriteEnv?,
) {
    val origin = tree.folderOf(resource)
    if (state.moveSheet) {
        FolderChoiceSheet(
            title = stringResource(R.string.passwords_move_title),
            tree = tree,
            current = origin,
            selected = null,
            onPick = vm::pickMoveTarget,
            onDismiss = vm::dismissMoveSheet,
        )
    }
    val target = state.moveTarget
    if (target != null) {
        val root = stringResource(R.string.passwords_root)
        val unreadable = stringResource(R.string.passwords_unreadable_folder)
        fun nameOf(id: String): String? =
            tree.folder(id)?.let { if (it.unreadable || it.name.isBlank()) unreadable else it.name }
        val toName = nameOf(target)
        WriteConfirmDialog(
            title = stringResource(R.string.passwords_move_confirm_title, toName ?: root),
            busy = state.running == DetailWrite.MOVE,
            confirmText = stringResource(R.string.passwords_move_confirm),
            destructive = false,
            enabled = true,
            error = state.error?.takeIf { state.errorAction == DetailWrite.MOVE }?.let { passwordWriteMessage(it, PasswordWriteContext.MOVE) },
            onConfirm = { env()?.let { vm.confirmMove(it, resource, nameOf(origin), toName) } },
            onDismiss = vm::cancelMove,
        ) {
            Text(stringResource(R.string.passwords_move_warning))
        }
    }
    if (state.deleteConfirm) {
        val scope = deleteScope(permissions.data)
        val name = resourceName(resource)
        WriteConfirmDialog(
            title = stringResource(R.string.passwords_delete_title, name),
            busy = state.running == DetailWrite.DELETE,
            confirmText = stringResource(R.string.passwords_delete_confirm),
            destructive = true,
            enabled = vm.canConfirmDelete(resource, scope),
            error = state.error?.takeIf { state.errorAction == DetailWrite.DELETE }?.let { passwordWriteMessage(it, PasswordWriteContext.DELETE) },
            onConfirm = { env()?.let { vm.confirmDelete(it, resource, scope) } },
            onDismiss = vm::dismissDelete,
        ) {
            Text(
                if (scope.known) {
                    stringResource(
                        R.string.passwords_delete_text,
                        pluralStringResource(R.plurals.passwords_delete_people, scope.people, scope.people),
                        pluralStringResource(R.plurals.passwords_delete_groups, scope.groups, scope.groups),
                    )
                } else {
                    stringResource(R.string.passwords_delete_text_unknown)
                },
            )
            if (scope.shared) {
                val word = resource.unreadable || resource.name.isBlank()
                NoPersonalizedLearning {
                    OutlinedTextField(
                        value = state.deleteTyped,
                        onValueChange = vm::onDeleteTyped,
                        label = {
                            Text(stringResource(if (word) R.string.passwords_delete_type_word else R.string.passwords_delete_type_name))
                        },
                        singleLine = true,
                        enabled = state.running == null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                        shape = MaterialTheme.shapes.medium,
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Confirmação com carregando no botão; durante a chamada não fecha (C12). */
@Composable
internal fun WriteConfirmDialog(
    title: String,
    busy: Boolean,
    confirmText: String,
    destructive: Boolean,
    enabled: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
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
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.action_cancel)) }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}
