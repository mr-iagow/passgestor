package app.passgestor.ui.passwords

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.security.CharClass
import app.passgestor.security.ExcludeFromAutofill
import app.passgestor.security.GeneratorOptions
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.security.StrengthLevel
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.fieldColors

// Folhas da Fase 5: "Gerar senha" (F5-04) e o seletor de pasta de criar e mover (F5-01 item 3,
// F5-06). A senha gerada vem do ViewModel e não é copiável (sem "Copiar"; texto simples).

/**
 * Folha "Gerar senha". [password] = senha gerada (monoespaçada); [onOptions] gera outra com as
 * opções novas; "Usar" preenche o campo; fechar descarta (F5-04 item 5).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GeneratorSheet(
    ui: GeneratorUi,
    password: String?,
    onOptions: (GeneratorOptions) -> Unit,
    onRegenerate: () -> Unit,
    onUse: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        // A folha é outra janela: também fora do preenchimento automático (C24).
        ExcludeFromAutofill()
        val o = ui.options
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.passwords_gen_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            val label = stringResource(R.string.passwords_gen_preview_description)
            Text(
                password.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)
                    .padding(12.dp)
                    .semantics { contentDescription = label },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.passwords_gen_strength),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                val (text, tone) = when (ui.strength.level) {
                    StrengthLevel.WEAK -> stringResource(R.string.security_strength_weak) to PillTone.NEGATIVE
                    StrengthLevel.MEDIUM -> stringResource(R.string.security_strength_medium) to PillTone.WARNING
                    StrengthLevel.STRONG -> stringResource(R.string.security_strength_strong) to PillTone.POSITIVE
                }
                Pill(text, tone)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.passwords_gen_length), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.passwords_gen_length_value, o.length),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            // Arrastar muda o número; a senha nova sai ao soltar (sem gerar dezenas no caminho).
            var dragging by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragging ?: o.length.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { onOptions(o.withLength(Math.round(it))) }
                    dragging = null
                },
                valueRange = GeneratorOptions.MIN_LENGTH.toFloat()..GeneratorOptions.MAX_LENGTH.toFloat(),
                steps = GeneratorOptions.MAX_LENGTH - GeneratorOptions.MIN_LENGTH - 1,
                modifier = Modifier.semantics {
                    stateDescription = (dragging?.let { Math.round(it) } ?: o.length).toString()
                },
            )
            ClassSwitch(stringResource(R.string.passwords_gen_upper), o, CharClass.UPPER, onOptions)
            ClassSwitch(stringResource(R.string.passwords_gen_lower), o, CharClass.LOWER, onOptions)
            ClassSwitch(stringResource(R.string.passwords_gen_digits), o, CharClass.DIGITS, onOptions)
            ClassSwitch(stringResource(R.string.passwords_gen_symbols), o, CharClass.SYMBOLS, onOptions)
            SwitchRow(stringResource(R.string.passwords_gen_avoid), o.avoidAmbiguous, enabled = true) {
                onOptions(o.copy(avoidAmbiguous = it))
            }
            if (o.classes.size == 1) {
                Text(
                    stringResource(R.string.passwords_gen_last_class),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            SecondaryButton(stringResource(R.string.passwords_gen_again), onRegenerate)
            PrimaryButton(stringResource(R.string.passwords_gen_use), onUse, enabled = password != null)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ClassSwitch(label: String, o: GeneratorOptions, c: CharClass, onOptions: (GeneratorOptions) -> Unit) {
    val on = o.isOn(c)
    // A última classe ligada não desliga (F5-04 item 3).
    SwitchRow(label, on, enabled = !(on && o.classes.size == 1)) { onOptions(o.withClass(c, it)) }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/**
 * Seletor de pasta (F5-06 item 1; F5-01 item 3): "Raiz (sem pasta)" e a árvore, com busca.
 * [current] (Mover) = pasta atual, marcada e desabilitada; [selected] (Nova senha) = escolhida.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderChoiceSheet(
    title: String,
    tree: FolderTree,
    current: String?,
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Linha da raiz: "Raiz (sem pasta)"; Nova senha passa "Raiz (só você)" (contrato 11.8 item 5). */
    rootLabel: String = stringResource(R.string.passwords_folder_root_choice),
) {
    var query by remember { mutableStateOf("") }
    val choices = remember(tree, current, query) { folderChoices(tree, current, query) }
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
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .semantics { heading() },
            )
            Text(
                stringResource(R.string.passwords_folder_pick_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            NoPersonalizedLearning {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.passwords_folder_search)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                    shape = MaterialTheme.shapes.medium,
                    colors = fieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                if (choices.isEmpty()) {
                    item(key = "empty") { EmptyText(stringResource(R.string.passwords_folder_none_found)) }
                }
                items(choices, key = { "c:" + it.id }) { choice ->
                    val f = choice.folder
                    val name = if (f == null) rootLabel else folderName(f)
                    val subtitle = when (choice.block) {
                        FolderBlock.CURRENT -> stringResource(R.string.passwords_folder_current)
                        FolderBlock.NO_PERMISSION -> stringResource(R.string.passwords_folder_no_permission)
                        null -> if (f != null && query.isNotBlank()) {
                            pathText(
                                tree.pathTo(tree.parentOf(f)),
                                stringResource(R.string.passwords_root),
                                stringResource(R.string.passwords_path_separator),
                            )
                        } else {
                            null
                        }
                    }
                    ListRow(
                        title = name,
                        subtitle = subtitle,
                        onClick = { onPick(choice.id) },
                        enabled = choice.block == null,
                        showChevron = false,
                        titleColor = if (choice.block == null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        leading = {
                            Spacer(Modifier.padding(start = (choice.depth.coerceAtMost(6) * 16).dp))
                            FolderIcon()
                        },
                        trailing = if (choice.id == selected || (choice.block == FolderBlock.CURRENT)) {
                            { Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else {
                            null
                        },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
