package app.passgestor.ui.users

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.Group
import app.passgestor.data.UserStatus
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.main.sortedGroups
import app.passgestor.ui.theme.PassGestorTheme

// Filtro avançado (BACKLOG F3-12): sheet "Filtros" e chips dos critérios ativos.

/**
 * Sheet "Filtros" (item 2): Status, Papel, Grupo e Último acesso. Mexe só no [draft];
 * "Aplicar (N)" aplica, "Limpar" zera o rascunho; arrastar ou "Voltar" descarta.
 *
 * @param roles papéis presentes na lista carregada.
 * @param previewCount resultados com o rascunho (e a busca atual).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun UsersFilterSheet(
    draft: UserFilters,
    roles: List<String>,
    groups: Loadable<List<Group>>,
    previewCount: Int,
    onDraftChange: (UserFilters) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    onRetryGroups: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.users_filters_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .semantics { heading() },
            )
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                SheetSection(stringResource(R.string.users_filters_status))
                ChipFlow {
                    UserStatus.entries.forEach { status ->
                        FilterChoice(
                            statusLabel(status),
                            selected = status in draft.statuses,
                            onClick = { onDraftChange(draft.toggleStatus(status)) },
                        )
                    }
                }

                SheetSection(stringResource(R.string.users_filters_role))
                // Papel escolhido que sumiu da lista recarregada continua visível para poder tirar.
                val roleOptions = (roles + draft.roles).distinct()
                if (roleOptions.isEmpty()) {
                    SheetNote(stringResource(R.string.users_filters_no_roles))
                } else {
                    ChipFlow {
                        roleOptions.forEach { role ->
                            FilterChoice(
                                role,
                                selected = role in draft.roles,
                                onClick = { onDraftChange(draft.toggleRole(role)) },
                            )
                        }
                    }
                }

                SheetSection(stringResource(R.string.users_filters_group))
                GroupChoices(draft, groups, onDraftChange, onRetryGroups)

                SheetSection(stringResource(R.string.users_filters_last_access))
                ChipFlow {
                    LastAccess.entries.forEach { option ->
                        FilterChoice(
                            lastAccessOption(option),
                            selected = draft.lastAccess == option,
                            onClick = { onDraftChange(draft.copy(lastAccess = option)) },
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            HorizontalDivider(color = PassGestorTheme.colors.line)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SecondaryButton(
                    stringResource(R.string.users_filters_clear),
                    onClick = { onDraftChange(UserFilters()) },
                    enabled = !draft.isEmpty,
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    stringResource(R.string.users_filters_apply, previewCount),
                    onClick = onApply,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupChoices(
    draft: UserFilters,
    groups: Loadable<List<Group>>,
    onDraftChange: (UserFilters) -> Unit,
    onRetry: () -> Unit,
) {
    val data = groups.data
    val error = groups.error
    // Item 8: falha nos grupos não impede os outros critérios.
    if (error != null) {
        LoadErrorCard(
            error = error,
            prefix = stringResource(R.string.users_filters_groups_error),
            onRetry = onRetry,
            retryEnabled = !groups.loading,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
    when {
        data == null && error == null -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            SheetNote(stringResource(R.string.loading))
        }
        data != null -> ChipFlow {
            FilterChoice(
                stringResource(R.string.users_filters_no_group),
                selected = draft.noGroup,
                onClick = { onDraftChange(draft.toggleNoGroup()) },
            )
            sortedGroups(data).forEach { g ->
                FilterChoice(
                    g.name,
                    selected = g.id in draft.groupIds,
                    onClick = { onDraftChange(draft.toggleGroup(g.id)) },
                )
            }
        }
    }
    if (data != null && data.isEmpty()) SheetNote(stringResource(R.string.users_filters_no_groups))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) { content() }
}

@Composable
private fun SheetSection(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SheetNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun lastAccessOption(option: LastAccess): String = when (option) {
    LastAccess.ANY -> stringResource(R.string.users_filters_any)
    LastAccess.NEVER -> stringResource(R.string.users_filters_never)
    else -> stringResource(R.string.users_filters_over_days, option.days!!.toInt())
}

/** Texto de um chip de critério ativo ("Status: Ativo, Pendente"). */
@Composable
private fun criterionText(c: FilterCriterion, filters: UserFilters, groups: List<Group>?): String {
    val sep = stringResource(R.string.users_chip_separator)
    return when (c) {
        FilterCriterion.STATUS -> stringResource(
            R.string.users_chip_status,
            UserStatus.entries.filter { it in filters.statuses }.map { statusLabel(it) }.joinToString(sep),
        )
        FilterCriterion.ROLE -> stringResource(
            R.string.users_chip_role,
            filters.roles.sortedBy { normalizeForSearch(it) }.joinToString(sep),
        )
        FilterCriterion.GROUP -> {
            val names = buildList {
                if (filters.noGroup) add(stringResource(R.string.users_filters_no_group))
                val byId = groups.orEmpty().associateBy { it.id }
                filters.groupIds
                    .mapNotNull { byId[it]?.name }
                    .sortedBy { normalizeForSearch(it) }
                    .forEach { add(it) }
            }
            stringResource(R.string.users_chip_group, names.joinToString(sep))
        }
        FilterCriterion.LAST_ACCESS -> stringResource(
            R.string.users_chip_last_access,
            when (filters.lastAccess) {
                LastAccess.NEVER -> stringResource(R.string.users_chip_never)
                else -> stringResource(R.string.users_chip_over_days, filters.lastAccess.days?.toInt() ?: 0)
            },
        )
    }
}

/**
 * Chips dos critérios ativos (cada um com "x"), "Limpar tudo" e o contador "N de M usuários"
 * (item 6). Sem critério ativo, só o contador quando há busca.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActiveFiltersBar(
    filters: UserFilters,
    groups: List<Group>?,
    visible: Int,
    total: Int,
    showCounter: Boolean,
    onRemove: (FilterCriterion) -> Unit,
    onClearAll: () -> Unit,
) {
    if (filters.isEmpty && !showCounter) return
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        if (!filters.isEmpty) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                filters.active.forEach { c ->
                    val text = criterionText(c, filters, groups)
                    val removeLabel = stringResource(R.string.users_chip_remove, text)
                    AssistChip(
                        onClick = { onRemove(c) },
                        label = { Text(text, style = MaterialTheme.typography.labelLarge) },
                        trailingIcon = {
                            Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        shape = MaterialTheme.shapes.small,
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            trailingIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                        border = null,
                        modifier = Modifier.semantics { contentDescription = removeLabel },
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.users_filters_counter, total, visible, total),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (!filters.isEmpty) {
                TextButton(onClick = onClearAll, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.users_filters_clear_all))
                }
            }
        }
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}
