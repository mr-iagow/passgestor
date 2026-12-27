package app.passgestor.ui.passwords

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.security.NoPersonalizedLearning
import app.passgestor.security.PasswordGeneratorPrefs
import app.passgestor.security.SecretTextField
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.FieldLabel
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.main.MetadataKeyCheck
import app.passgestor.ui.totp.TotpEditor
import java.time.Instant
import app.passgestor.data.ResourceKind as FormKind

private const val FORM_KEY = "app.passgestor.ui.passwords.Form"

/** Nova senha e Editar (ver [PasswordFormContent]). Só com `deps.writes` (C11). */
@Composable
internal fun PasswordFormRoot(
    deps: PasswordsDeps,
    mode: PasswordFormMode,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    val key = when (mode) {
        is PasswordFormMode.New -> "$FORM_KEY:new"
        is PasswordFormMode.Edit -> "$FORM_KEY:edit:${mode.resourceId}"
    }
    val vm: PasswordFormViewModel = viewModel(key = key) { PasswordFormViewModel(clock = { Instant.ofEpochMilli(deps.clock()) }) }
    val state by vm.state.collectAsState()
    val repo = deps.repo
    val passwords by repo.passwords.collectAsState()
    val groups by repo.groups.collectAsState()
    val lockBusy by PasswordWriteLock.Global.busy.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val currentOnDone by rememberUpdatedState(onDone)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val res = LocalResources.current
    val context = LocalContext.current
    val prefs = remember(context) { PasswordGeneratorPrefs(context) }

    LaunchedEffect(Unit) { repo.ensurePasswords() }
    val data = passwords.data
    val tree = remember(data) { data?.let { FolderTree(it.folders, it.resources) } }

    when (mode) {
        is PasswordFormMode.New -> LaunchedEffect(mode, tree != null, passwords.error != null) {
            when {
                tree != null -> vm.startNew(mode, defaultFolderFor(tree, mode.folderId))
                passwords.error != null -> vm.startNew(mode, "")
            }
        }
        is PasswordFormMode.Edit -> {
            val resource = data?.resources?.firstOrNull { it.id == mode.resourceId }
            LaunchedEffect(mode, resource, passwords.loading, data != null, state.reloadPending, state.ready) {
                if (data != null) {
                    vm.bindEdit(currentDeps.gateway, mode, resource, passwords.loading, repo::reportSessionExpired)
                }
            }
        }
    }
    // Grupos só para contar quem recebe a senha nova (F5-02 item 3).
    val needGroups = state.permissions?.any { it.kind == app.passgestor.data.PermissionKind.GROUP } == true
    LaunchedEffect(needGroups) { if (needGroups) repo.ensureGroups() }

    LaunchedEffect(state.doneId) {
        val id = state.doneId ?: return@LaunchedEffect
        val text = res.getString(if (state.doneKind == FormDone.CREATED) R.string.passwords_form_created else R.string.passwords_form_saved)
        currentDeps.writes?.onMessage?.invoke(text)
        vm.consumeDone()
        currentOnDone(id)
    }
    // Item sumiu (C21, F5-13 item 3): avisa e volta.
    LaunchedEffect(state.gone) {
        if (!state.gone) return@LaunchedEffect
        val text = res.getString(
            if (state.errorContext == PasswordWriteContext.EDIT) R.string.passwords_form_gone_while_editing
            else R.string.passwords_detail_gone,
        )
        currentDeps.writes?.onMessage?.invoke(text)
        vm.discard()
        currentOnCancel()
    }
    // Opções do gerador lembradas no aparelho (nunca a senha, F5-04 item 6).
    LaunchedEffect(state.generator?.options) { state.generator?.options?.let(prefs::save) }
    FormLeaveEffect(vm::discard)
    // "Informe a senha." só depois de digitar algo no campo (o valor nunca sai do TextFieldState).
    LaunchedEffect(vm) {
        snapshotFlow { vm.password.text.isNotEmpty() }.collect { if (it) vm.markPasswordTouched() }
    }
    // C27 e C12: "Voltar" (gesto e seta da barra) pergunta com algo mudado; ignorado durante o envio.
    BackHandler(enabled = state.submitting || vm.dirty) { if (vm.requestBack()) currentOnCancel() }

    val writes = deps.writes
    if (writes == null) {
        // Modo desligado: B tira a tela (C11); nada de formulário.
        return
    }
    when {
        state.opening || (!state.ready && state.openError == null && !state.unsupported && !state.gone) ->
            CenteredProgress(modifier)
        state.unsupported -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(stringResource(R.string.passwords_form_unsupported), tone = MessageTone.INFO)
        }
        state.openError != null -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(
                text = stringResource(R.string.passwords_form_open_error) + " " + passwordErrorMessage(state.openError!!),
            ) {
                TextButton(
                    onClick = {
                        val r = repo.passwords.value.data?.resources?.firstOrNull { it.id == (mode as? PasswordFormMode.Edit)?.resourceId }
                        vm.retryOpen(currentDeps.gateway, r, repo::reportSessionExpired)
                    },
                    contentPadding = PaddingValues(0.dp),
                ) { Text(stringResource(R.string.action_retry)) }
            }
        }
        state.ready -> {
            val unreadableFolder = stringResource(R.string.passwords_unreadable_folder)
            PasswordForm(
                vm = vm,
                state = state,
                tree = tree,
                groups = groups.data,
                deps = deps,
                lockBusy = lockBusy,
                onSave = {
                    val env = currentDeps.writeEnv() ?: return@PasswordForm
                    vm.save(env) { id ->
                        tree?.folder(id)?.let { f -> if (f.unreadable || f.name.isBlank()) unreadableFolder else f.name }
                    }
                },
                onOpenGenerator = { vm.openGenerator(prefs.load()) },
                modifier = modifier,
            )
        }
    }

    // ---- diálogos e folhas
    if (state.confirmDiscard) {
        FormDialog(
            title = stringResource(R.string.passwords_form_discard_title),
            text = null,
            confirm = stringResource(R.string.passwords_form_discard_confirm),
            dismiss = stringResource(R.string.passwords_form_discard_keep),
            destructive = true,
            onConfirm = {
                vm.dismissDiscard()
                vm.discard()
                currentOnCancel()
            },
            onDismiss = vm::dismissDiscard,
        )
    }
    if (state.conflict) {
        FormDialog(
            title = stringResource(R.string.error_conflict),
            text = stringResource(R.string.passwords_form_conflict_text),
            confirm = stringResource(R.string.passwords_form_conflict_reload),
            dismiss = stringResource(R.string.action_cancel),
            destructive = false,
            onConfirm = { vm.reload(repo::refreshPasswords) },
            onDismiss = vm::dismissConflict,
        )
    }
    state.generator?.let { g ->
        GeneratorSheet(
            ui = g,
            password = vm.generatedText(),
            onOptions = vm::setGeneratorOptions,
            onRegenerate = vm::regenerate,
            onUse = vm::useGenerated,
            onDismiss = vm::closeGenerator,
        )
    }
    if (state.folderPicker && tree != null) {
        FolderChoiceSheet(
            title = stringResource(R.string.passwords_folder_pick_title),
            tree = tree,
            current = null,
            selected = state.folderId,
            onPick = vm::onFolderPicked,
            onDismiss = vm::dismissFolderPicker,
            rootLabel = stringResource(R.string.passwords_root_private),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PasswordForm(
    vm: PasswordFormViewModel,
    state: PasswordFormState,
    tree: FolderTree?,
    groups: List<app.passgestor.data.Group>?,
    deps: PasswordsDeps,
    lockBusy: Boolean,
    onSave: () -> Unit,
    onOpenGenerator: () -> Unit,
    modifier: Modifier,
) {
    val enabled = !state.submitting
    val isNew = state.mode is PasswordFormMode.New
    val kind = state.kind
    val v = vm.validation
    // C24: nenhum campo do formulário ensina o teclado.
    NoPersonalizedLearning {
        Column(
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // F5-14: item expirado.
            val original = state.original
            if (original != null && isExpired(original, Instant.ofEpochMilli(deps.clock())) && kind.hasPassword()) {
                MessageCard(
                    text = stringResource(R.string.passwords_form_expired, formatDate(original.expired).orEmpty()),
                    tone = MessageTone.INFO,
                ) {
                    TextButton(onClick = onOpenGenerator, enabled = enabled, contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.passwords_form_generate_new))
                    }
                }
            }
            if (isNew) {
                Column {
                    FieldLabel(stringResource(R.string.passwords_form_type))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        KindChoice(stringResource(R.string.passwords_form_type_password), kind == FormKind.PASSWORD, enabled) {
                            vm.onKindChange(FormKind.PASSWORD)
                        }
                        KindChoice(stringResource(R.string.passwords_form_type_password_totp), kind == FormKind.PASSWORD_TOTP, enabled) {
                            vm.onKindChange(FormKind.PASSWORD_TOTP)
                        }
                        KindChoice(stringResource(R.string.passwords_form_type_totp), kind == FormKind.TOTP, enabled) {
                            vm.onKindChange(FormKind.TOTP)
                        }
                    }
                }
            }
            TextInput(
                label = stringResource(R.string.passwords_form_name),
                value = state.name,
                onValueChange = vm::onNameChange,
                enabled = enabled,
                // "Informe o nome." só depois de mexer no campo.
                error = issueText(v.name.takeUnless { it == FieldIssue.Required && !state.nameTouched }),
                capitalization = KeyboardCapitalization.Sentences,
            )
            if (kind.hasUsername()) {
                TextInput(
                    label = stringResource(R.string.passwords_form_username),
                    value = state.username,
                    onValueChange = vm::onUsernameChange,
                    enabled = enabled,
                    error = issueText(v.username),
                    keyboardType = KeyboardType.Email,
                )
            }
            state.uris.forEachIndexed { i, uri ->
                Row {
                    TextInput(
                        label = stringResource(R.string.passwords_form_url),
                        value = uri,
                        onValueChange = { vm.onUriChange(i, it) },
                        enabled = enabled,
                        error = issueText(v.uris.getOrNull(i)),
                        keyboardType = KeyboardType.Uri,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.uris.size > 1) {
                        IconButton(onClick = { vm.removeUri(i) }, enabled = enabled) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.passwords_form_remove_url))
                        }
                    }
                }
            }
            if (v.tooManyUris) {
                Text(
                    stringResource(R.string.passwords_form_too_many_urls, FormLimits.URIS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state.uris.size < FormLimits.URIS) {
                TextButton(onClick = vm::addUri, enabled = enabled, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.passwords_form_add_url))
                }
            }
            if (kind.hasPassword()) {
                val passwordIssue = v.password.takeUnless { it == FieldIssue.Required && !state.passwordTouched }
                SecretTextField(
                    state = vm.password,
                    label = stringResource(R.string.passwords_form_password),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    isError = passwordIssue != null,
                    supportingText = issueText(passwordIssue, R.string.passwords_form_required_password),
                    imeAction = ImeAction.Next,
                    revealed = state.passwordRevealed,
                    onRevealedChange = vm::setPasswordRevealed,
                    actions = {
                        TextButton(onClick = onOpenGenerator, enabled = enabled) {
                            Text(stringResource(R.string.passwords_form_generate))
                        }
                    },
                )
                val perms = state.permissions
                if (!isNew && perms != null && isShared(perms)) {
                    val n = recipientsCount(perms, groups)
                    Text(
                        if (n != null) stringResource(R.string.passwords_form_recipients, n)
                        else stringResource(R.string.passwords_form_recipients_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (kind.hasNotes()) {
                SecretTextField(
                    state = vm.notes,
                    label = stringResource(R.string.passwords_form_notes),
                    modifier = Modifier.fillMaxWidth(),
                    multiLine = true,
                    enabled = enabled,
                    isError = v.note != null,
                    supportingText = issueText(v.note) ?: stringResource(R.string.passwords_form_notes_hint),
                    keyboardType = KeyboardType.Text,
                )
            }
            // Seção TOTP de dev-android B (F5-08). Editar um item Senha mostra "Adicionar TOTP".
            val editorState = vm.totp.editorState
            if (editorState != null && (kind.hasTotp() || !isNew)) {
                Text(
                    stringResource(R.string.passwords_form_totp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                androidx.compose.runtime.key(state.totpVersion) {
                    TotpEditor(
                        state = editorState,
                        gateway = deps.gateway,
                        clock = deps.clock,
                        onSuggestName = vm::suggestName,
                        onSuggestUsername = vm::suggestUsername,
                    )
                }
            }
            if (isNew) {
                FolderField(state.folderId, tree, enabled, vm::openFolderPicker)
                if (state.folderId.isNotEmpty()) {
                    Text(
                        stringResource(R.string.passwords_form_folder_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            state.error?.let { MessageCard(text = passwordWriteMessage(it, state.errorContext)) }
            state.metadataChanged?.let { MetadataChangedCard(it) }
            PrimaryButton(
                text = stringResource(if (isNew) R.string.passwords_form_save_new else R.string.passwords_form_save_edit),
                onClick = onSave,
                enabled = vm.canSave(lockBusy && !state.submitting),
                loading = state.submitting,
            )
        }
    }
}

/** Texto sob o campo: obrigatório ([required]) ou "Muito longo (máx. N caracteres).". */
@Composable
private fun issueText(issue: FieldIssue?, @StringRes required: Int = R.string.passwords_form_required_name): String? =
    when (issue) {
        null -> null
        FieldIssue.Required -> stringResource(required)
        is FieldIssue.TooLong -> stringResource(R.string.passwords_form_too_long, issue.max)
    }

@Composable
private fun KindChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@Composable
private fun TextInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    error: String?,
    modifier: Modifier = Modifier.fillMaxWidth(),
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = ImeAction.Next,
            autoCorrectEnabled = false,
            capitalization = capitalization,
        ),
        shape = MaterialTheme.shapes.medium,
        colors = fieldColors(),
        modifier = modifier,
    )
}

/** Pasta de destino (F5-01 item 1): toque abre o seletor de F5-06. */
@Composable
private fun FolderField(folderId: String, tree: FolderTree?, enabled: Boolean, onClick: () -> Unit) {
    val root = stringResource(R.string.passwords_root)
    val sep = stringResource(R.string.passwords_path_separator)
    // Contrato 11.8 item 5: na raiz o item fica só da conta.
    val path = tree?.pathTo(folderId)?.takeIf { it.isNotEmpty() }?.let { pathText(it, root, sep) }
        ?: stringResource(R.string.passwords_root_private)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && tree != null, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        FieldLabel(stringResource(R.string.passwords_form_folder))
        Text(path, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        Text(
            stringResource(R.string.passwords_form_folder_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** F5-17 item 4: chave mudou; as duas impressões digitais, troca só por Ajustes. */
@Composable
private fun MetadataChangedCard(check: MetadataKeyCheck.Changed) {
    MessageCard(text = stringResource(R.string.passwords_form_metadata_changed)) {
        Text(
            stringResource(R.string.passwords_form_metadata_trusted, fingerprintBlocks(check.trusted)),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            stringResource(R.string.passwords_form_metadata_current, fingerprintBlocks(check.current)),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/** "ABCD EF01 ..." (blocos de 4, F5-17 item 1). */
internal fun fingerprintBlocks(fp: String): String =
    fp.filter { !it.isWhitespace() }.uppercase().chunked(4).joinToString(" ")

@Composable
internal fun FormDialog(
    title: String,
    text: String?,
    confirm: String,
    dismiss: String,
    destructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, modifier = Modifier.semantics { heading() }) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) { Text(confirm, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}

/** Saiu da tela (voltar, trocar de aba, bloqueio): solta o que foi digitado. Girar não conta. */
@Composable
internal fun FormLeaveEffect(discard: () -> Unit) {
    val activity = LocalActivity.current
    val current by rememberUpdatedState(discard)
    DisposableEffect(Unit) {
        onDispose { if (activity?.isChangingConfigurations != true) current() }
    }
}
