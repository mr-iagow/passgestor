package app.passgestor.ui.codes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.TotpCode
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.message
import app.passgestor.ui.passwords.PasswordsDeps
import app.passgestor.ui.passwords.TotpCodeView
import app.passgestor.ui.theme.PassGestorTheme

/**
 * Raiz da aba Códigos (F4-11, F4-13): itens com TOTP da carga de C17, com busca, código e
 * contagem de cada um. Tocar no código copia (F4-04); tocar no nome abre o Detalhe.
 * Rodapé fixo com o aviso do código de login (item 7).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodesContent(
    deps: PasswordsDeps,
    vm: CodesViewModel,
    onOpenItem: (resourceId: String) -> Unit,
    onMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val repo = deps.repo
    val passwords by repo.passwords.collectAsState()
    val state by vm.state.collectAsState()
    val copiedText = stringResource(R.string.codes_copied)
    val clipLabel = stringResource(R.string.codes_clip_label)

    LaunchedEffect(repo) { repo.ensurePasswords() }
    // Ao abrir a aba e a cada carga nova de itens: códigos calculados de novo (sem rede no núcleo).
    val resources = passwords.data?.resources
    LaunchedEffect(resources) { vm.open(resources) }

    val onCopy: (TotpCode) -> Unit = { code ->
        if (code.code.isNotEmpty()) {
            deps.clipboard.copySensitive(clipLabel, code.code)
            if (!deps.clipboard.systemShowsCopyConfirmation) onMessage(copiedText)
        }
    }

    Column(modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val itemsError = passwords.error
            when {
                resources == null && itemsError != null -> LoadErrorContent(
                    error = itemsError,
                    onRetry = repo::refreshPasswords,
                    loading = passwords.loading,
                    title = stringResource(R.string.codes_load_items_failed),
                )
                resources == null -> CenteredProgress()
                totpResources(resources).isEmpty() -> PullToRefreshBox(
                    isRefreshing = passwords.refreshing,
                    onRefresh = repo::refreshPasswords,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (itemsError != null) item { ItemsRefreshError(itemsError, repo::refreshPasswords, passwords.loading) }
                        item { EmptyText(stringResource(R.string.codes_empty)) }
                    }
                }
                state.error != null && state.codes.isEmpty() -> LoadErrorContent(
                    error = state.error!!,
                    onRetry = vm::retry,
                    loading = state.loading,
                    title = stringResource(R.string.codes_load_failed),
                )
                else -> {
                    SearchField(state.query, vm::onQueryChange)
                    val rows = remember(resources, state.codes, state.query) {
                        codeRows(resources, state.codes, state.query)
                    }
                    PullToRefreshBox(
                        isRefreshing = passwords.refreshing,
                        onRefresh = {
                            repo.refreshPasswords()
                            vm.retry()
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        LazyColumn(Modifier.fillMaxSize(), state = listState) {
                            if (itemsError != null) item { ItemsRefreshError(itemsError, repo::refreshPasswords, passwords.loading) }
                            if (rows.isEmpty()) {
                                item { EmptyText(stringResource(R.string.codes_no_match, state.query.trim())) }
                            }
                            items(rows, key = { it.resource.id }) { row ->
                                CodeRowView(
                                    row = row,
                                    loading = state.loading,
                                    clock = deps.clock,
                                    onOpen = { onOpenItem(row.resource.id) },
                                    onCopy = onCopy,
                                    onRollover = vm::onRollover,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
        Text(
            stringResource(R.string.codes_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun ItemsRefreshError(error: UiError, onRetry: () -> Unit, loading: Boolean) {
    InlineError(
        prefix = stringResource(R.string.codes_load_items_failed),
        error = error,
        onRetry = onRetry,
        enabled = !loading,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(stringResource(R.string.codes_search_label)) },
        placeholder = { Text(stringResource(R.string.codes_search_placeholder)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.codes_search_clear))
                }
            }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        shape = MaterialTheme.shapes.medium,
        colors = fieldColors(),
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun CodeRowView(
    row: CodeRow,
    loading: Boolean,
    clock: () -> Long,
    onOpen: () -> Unit,
    onCopy: (TotpCode) -> Unit,
    onRollover: () -> Unit,
) {
    val r = row.resource
    val name = if (r.unreadable || r.name.isBlank()) stringResource(R.string.main_item_unnamed) else r.name
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .heightIn(min = 64.dp)
                .padding(end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .heightIn(min = 64.dp)
                    .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                codeSubtitle(r)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            val code = row.code
            when {
                code == null -> RowNote(
                    stringResource(if (loading) R.string.codes_calculating else R.string.codes_unavailable),
                    error = false,
                )
                code.error != null -> RowNote(rowErrorText(code.error), error = true)
                code.code.isEmpty() -> RowNote(stringResource(R.string.codes_unavailable), error = false)
                else -> TotpCodeView(
                    code = code,
                    clock = clock,
                    onCopy = { onCopy(code) },
                    onRollover = onRollover,
                    compact = true,
                )
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun rowErrorText(kind: ErrorKind): String = when (kind) {
    ErrorKind.RESOURCE_GONE -> stringResource(R.string.codes_error_gone)
    ErrorKind.TOTP_INVALID -> stringResource(R.string.codes_error_totp_invalid)
    ErrorKind.DECRYPT_FAILED -> stringResource(R.string.codes_error_decrypt)
    else -> UiError(kind).message()
}

@Composable
private fun RowNote(text: String, error: Boolean) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        modifier = Modifier.widthIn(max = 160.dp),
    )
}
