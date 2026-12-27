package app.passgestor.ui.passwords

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.ui.UiError
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow

// Sheets do filtro "Por grupo" e "Por pasta" (F4-07 itens 3, 4 e 8). Escolher aplica e fecha.

/**
 * Grupos de que a conta é membro, com a quantidade de itens. [choices] null: ainda carregando
 * (ou erro). Falha mostra o erro com "Tentar novamente"; os outros filtros seguem funcionando.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupPickerSheet(
    choices: List<GroupChoice>?,
    loading: Boolean,
    error: UiError?,
    selected: String?,
    onPick: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    PickerSheet(
        title = stringResource(R.string.passwords_groups_title),
        hint = stringResource(R.string.passwords_groups_hint),
        onDismiss = onDismiss,
    ) {
        when {
            choices == null && error != null -> item(key = "error") {
                InlineError(
                    prefix = stringResource(R.string.passwords_groups_error),
                    error = error,
                    onRetry = onRetry,
                    enabled = !loading,
                    modifier = Modifier.padding(16.dp),
                )
            }
            choices == null -> item(key = "loading") {
                Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
            choices.isEmpty() -> item(key = "empty") { EmptyText(stringResource(R.string.passwords_groups_empty)) }
            else -> items(choices, key = { it.group.id }) { choice ->
                ListRow(
                    title = choice.group.name,
                    subtitle = pluralStringResource(R.plurals.passwords_count, choice.count, choice.count),
                    onClick = { onPick(choice.group.id) },
                    showChevron = false,
                    trailing = if (choice.group.id == selected) {
                        { SelectedMark() }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** Árvore de pastas com recuo; o número é de itens diretos (o filtro não inclui subpastas). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerSheet(
    tree: FolderTree,
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val rows = tree.flatten()
    PickerSheet(
        title = stringResource(R.string.passwords_folders_title),
        hint = stringResource(R.string.passwords_folders_hint),
        onDismiss = onDismiss,
    ) {
        if (rows.isEmpty()) {
            item(key = "empty") { EmptyText(stringResource(R.string.passwords_folders_empty)) }
        } else {
            items(rows, key = { it.first.id }) { (folder, depth) ->
                val count = tree.itemsIn(folder.id).size
                ListRow(
                    title = folderName(folder),
                    subtitle = pluralStringResource(R.plurals.passwords_count, count, count),
                    onClick = { onPick(folder.id) },
                    showChevron = false,
                    leading = {
                        Spacer(Modifier.padding(start = (depth.coerceAtMost(6) * 16).dp))
                        FolderIcon()
                    },
                    trailing = if (folder.id == selected) {
                        { SelectedMark() }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectedMark() {
    Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerSheet(
    title: String,
    hint: String,
    onDismiss: () -> Unit,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .semantics { heading() },
            )
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxWidth(), content = content)
            Spacer(Modifier.height(16.dp))
        }
    }
}
