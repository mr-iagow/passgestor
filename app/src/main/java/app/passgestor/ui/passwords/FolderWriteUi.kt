package app.passgestor.ui.passwords

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import app.passgestor.R
import app.passgestor.data.Folder
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.ui.components.fieldColors

// Interface de criar, renomear (contrato 11.8) e excluir pastas (12.6). Só existe com
// `deps.writes` (C11).

/** O que a lista precisa para mostrar "Nova pasta", "Renomear pasta", "Excluir pasta" e os diálogos. */
internal class FolderListUi(
    val state: FolderWriteState,
    /** Alguma escrita de senha ou pasta em andamento no app (C28). */
    val lockBusy: Boolean,
    val onNew: (parentId: String) -> Unit,
    val onRename: (folder: Folder, parentId: String) -> Unit,
    val onNameChange: (String) -> Unit,
    /** [parentName] = nome da pasta-mãe para a atividade (null = raiz). */
    val onConfirm: (tree: FolderTree, parentName: String?) -> Unit,
    /** Fecha qualquer diálogo de pasta (ignorado durante o envio, C12). */
    val onDismiss: () -> Unit,
    /** "Excluir pasta" na pasta aberta: aviso (não vazia) ou confirmação. */
    val onDelete: (folder: Folder, tree: FolderTree) -> Unit = { _, _ -> },
    /** "Excluir" da confirmação; [parentName] = pasta-mãe para a atividade (null = raiz). */
    val onConfirmDelete: (tree: FolderTree, parentName: String?) -> Unit = { _, _ -> },
)

/** Diálogo com "Nome da pasta" (texto comum), "Criar"/"Salvar" e "Cancelar". */
@Composable
internal fun FolderNameDialog(ui: FolderListUi, tree: FolderTree) {
    val state = ui.state
    val d = state.dialog ?: return
    val create = d.kind == FolderWrite.CREATE
    val parentName = folderParentName(tree, d.parentId, stringResource(R.string.passwords_unreadable_folder))
    val confirm = { if (d.name.isNotBlank()) ui.onConfirm(tree, parentName) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(d.kind, d.folderId) { runCatching { focus.requestFocus() } }
    WriteConfirmDialog(
        title = stringResource(if (create) R.string.passwords_folder_new else R.string.passwords_folder_rename),
        busy = state.running,
        confirmText = stringResource(if (create) R.string.passwords_folder_create else R.string.passwords_folder_save),
        destructive = false,
        enabled = d.name.isNotBlank() && !ui.lockBusy,
        error = state.error?.let {
            passwordWriteMessage(it, if (create) PasswordWriteContext.FOLDER_CREATE else PasswordWriteContext.FOLDER_RENAME)
        },
        onConfirm = confirm,
        onDismiss = ui.onDismiss,
    ) {
        if (create) {
            val path = pathText(
                tree.pathTo(d.parentId),
                stringResource(R.string.passwords_root),
                stringResource(R.string.passwords_path_separator),
            )
            Text(
                stringResource(R.string.passwords_folder_new_in, path),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NoPersonalizedLearning {
            OutlinedTextField(
                value = d.name,
                onValueChange = ui.onNameChange,
                label = { Text(stringResource(R.string.passwords_folder_name)) },
                isError = d.issue != null,
                supportingText = d.issue?.let { issue -> { Text(folderIssueText(issue)) } },
                singleLine = true,
                enabled = !state.running,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                keyboardActions = KeyboardActions(onDone = { if (!ui.lockBusy) confirm() }),
                shape = MaterialTheme.shapes.medium,
                colors = fieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        }
        if (create) {
            Text(
                stringResource(R.string.passwords_folder_new_private),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * "Excluir pasta" (12.6): pasta não vazia → aviso com "Entendi", sem chamar o gateway; vazia →
 * confirmação simples com "Excluir" em vermelho. Durante o envio não fecha (C12).
 */
@Composable
internal fun FolderDeleteDialogs(ui: FolderListUi, tree: FolderTree) {
    val state = ui.state
    val d = state.delete ?: return
    if (d.notEmpty) {
        AlertDialog(
            onDismissRequest = ui.onDismiss,
            title = {
                Text(
                    stringResource(R.string.passwords_folder_not_empty_title, d.name),
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = { Text(stringResource(R.string.error_not_empty)) },
            confirmButton = {
                TextButton(onClick = ui.onDismiss) { Text(stringResource(R.string.passwords_folder_not_empty_ok)) }
            },
        )
        return
    }
    val parentName = folderParentName(tree, d.parentId, stringResource(R.string.passwords_unreadable_folder))
    WriteConfirmDialog(
        title = stringResource(R.string.passwords_folder_delete_title, d.name),
        busy = state.running,
        confirmText = stringResource(R.string.passwords_folder_delete_confirm),
        destructive = true,
        enabled = !ui.lockBusy,
        error = state.error?.let { passwordWriteMessage(it, PasswordWriteContext.FOLDER_DELETE) },
        onConfirm = { ui.onConfirmDelete(tree, parentName) },
        onDismiss = ui.onDismiss,
    ) {
        Text(
            stringResource(R.string.passwords_folder_delete_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun folderIssueText(issue: FolderNameIssue): String =
    if (issue == FolderNameIssue.TOO_LONG) stringResource(R.string.passwords_folder_name_too_long, FOLDER_NAME_MAX)
    else stringResource(folderIssueRes(issue))

/** Texto de cada problema de nome (testes conferem o texto em pt-BR). */
internal fun folderIssueRes(issue: FolderNameIssue): Int = when (issue) {
    FolderNameIssue.REQUIRED -> R.string.passwords_folder_name_required
    FolderNameIssue.TOO_LONG -> R.string.passwords_folder_name_too_long
    FolderNameIssue.CONTROL -> R.string.passwords_folder_name_control
    FolderNameIssue.DUPLICATE -> R.string.passwords_folder_name_duplicate
}
