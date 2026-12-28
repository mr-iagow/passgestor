package app.passgestor.ui.users

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.DeleteBlock
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupRef
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.UnreachableContent
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.writeMessage

// Tela "Excluir usuário" (F6-01; especificação, telas 10 e 11). Regras no DeleteUserViewModel.

@Composable
internal fun DeleteUserScreenImpl(
    deps: UserActionsDeps,
    user: User?,
    self: Boolean,
    onDone: () -> Unit,
    onSuspendInstead: () -> Unit,
    modifier: Modifier,
) {
    // Chave fixa na primeira composição: depois do sucesso o usuário some da lista (user = null)
    // e o resultado ainda precisa chegar a esta tela.
    val keyId = remember { user?.id.orEmpty() }
    val vm: DeleteUserViewModel = viewModel(key = "$DELETE_KEY:$keyId") { DeleteUserViewModel() }
    val state by vm.state.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val currentOnDone by rememberUpdatedState(onDone)
    val resources = LocalResources.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val goBack: () -> Unit = { backDispatcher?.onBackPressed() }

    LaunchedEffect(user?.id, self) { if (user != null && !self) vm.start(currentDeps, user) }
    LaunchedEffect(state.done) {
        val done = state.done ?: return@LaunchedEffect
        currentDeps.onMessage(
            resources.getString(
                if (done == DeleteOutcome.DELETED) R.string.users_delete_done else R.string.users_error_no_response,
            ),
        )
        vm.consumeDone()
        currentOnDone()
    }
    DiscardOnLeave(vm::discard)
    // C12: "Voltar" (gesto e seta da barra) ignorado até a resposta.
    BackHandler(enabled = state.submitting) {}

    when {
        state.done != null -> CenteredProgress(modifier)
        user == null -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(text = stringResource(R.string.main_detail_not_found), tone = MessageTone.INFO)
        }
        self -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(text = stringResource(R.string.users_detail_own), tone = MessageTone.INFO)
        }
        state.check != null && state.blocked -> DeleteBlockedContent(
            user = user,
            check = state.check!!,
            blockedOnSend = state.blockedOnSend,
            onSuspendInstead = onSuspendInstead,
            onBack = goBack,
            modifier = modifier,
        )
        state.ready -> DeleteReadyContent(
            user = user,
            email = state.email,
            onEmailChange = vm::onEmailChange,
            error = state.error,
            submitting = state.submitting,
            canDelete = state.canDelete(user),
            onDelete = { vm.submit(currentDeps, user) },
            onCancel = goBack,
            modifier = modifier,
        )
        state.checkError != null -> {
            val error = state.checkError!!
            if (error.kind == ErrorKind.UNREACHABLE) {
                UnreachableContent(
                    onRetry = { vm.retryCheck(currentDeps, user) },
                    loading = state.checking,
                    onBack = goBack,
                    modifier = modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LoadErrorCard(
                        error = error,
                        prefix = stringResource(R.string.users_delete_check_error),
                        onRetry = { vm.retryCheck(currentDeps, user) },
                        retryEnabled = !state.checking,
                    )
                    SecondaryButton(stringResource(R.string.action_back), goBack)
                }
            }
        }
        else -> CheckingContent(modifier)
    }
}

private const val DELETE_KEY = "app.passgestor.ui.users.Delete"

@Composable
private fun CheckingContent(modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.users_delete_checking),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Tela 11: motivos, o que fazer, "Suspender em vez de excluir" (só ativo) e "Voltar". Nada é excluído. */
@Composable
internal fun DeleteBlockedContent(
    user: User,
    check: DeleteCheck,
    blockedOnSend: Boolean,
    onSuspendInstead: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScreenHeading(stringResource(R.string.users_delete_blocked_title, user.fullName))
            BodyText(stringResource(R.string.users_delete_blocked_text))
            if (blockedOnSend) {
                MessageCard(text = stringResource(R.string.users_delete_blocked_on_send), tone = MessageTone.INFO)
            }
        }
        deleteReasonLines(check).forEach { line -> ListRow(title = line.text, subtitle = line.hint) }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (user.status == UserStatus.ACTIVE) {
                PrimaryButton(stringResource(R.string.users_delete_suspend_instead), onSuspendInstead)
            }
            SecondaryButton(stringResource(R.string.action_back), onBack)
        }
    }
}

/** Tela 10: aviso de definitivo, e-mail para confirmar e "Excluir definitivamente" em vermelho. */
@Composable
internal fun DeleteReadyContent(
    user: User,
    email: String,
    onEmailChange: (String) -> Unit,
    error: UiError?,
    submitting: Boolean,
    canDelete: Boolean,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeading(stringResource(R.string.users_delete_title, user.fullName))
        BodyText(stringResource(R.string.users_delete_text))
        // Aviso só quando o que foi digitado já não pode virar o e-mail certo (colar é permitido).
        val typed = email.trim()
        val mismatch = typed.isNotEmpty() && !user.email.trim().startsWith(typed, ignoreCase = true)
        OutlinedTextField(
            value = email,
            onValueChange = onEmailChange,
            label = { Text(stringResource(R.string.users_delete_email_label, user.fullName)) },
            isError = mismatch,
            supportingText = if (mismatch) {
                { Text(stringResource(R.string.users_delete_email_mismatch)) }
            } else {
                null
            },
            singleLine = true,
            enabled = !submitting,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
            ),
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        if (error != null) MessageCard(text = deleteErrorMessage(error, user.fullName))
        DangerButton(
            text = stringResource(R.string.users_delete_confirm),
            onClick = onDelete,
            enabled = canDelete,
            loading = submitting,
        )
        SecondaryButton(stringResource(R.string.action_cancel), onCancel, enabled = !submitting)
    }
}

/** Erro do envio: e-mail que não confere e usuário que já sumiu têm texto próprio. */
@Composable
private fun deleteErrorMessage(error: UiError, name: String): String = when (error.kind) {
    ErrorKind.CONFIRMATION_MISMATCH -> stringResource(R.string.users_delete_email_mismatch)
    ErrorKind.RESOURCE_GONE -> stringResource(R.string.users_delete_gone)
    else -> error.writeMessage(name)
}

/** Uma linha de motivo da exclusão bloqueada, com o que fazer. */
internal data class ReasonLine(val text: String, val hint: String?)

/**
 * Motivos do dry-run em pt-BR ([deleteReasons]): "É o único gerente de: Grupo A, Grupo B", "É o
 * único dono de N senhas", "É o único dono de N pastas" (só contagens, nunca nomes de itens).
 */
@Composable
internal fun deleteReasonLines(check: DeleteCheck): List<ReasonLine> {
    val ownerHint = stringResource(R.string.users_delete_reason_owner_hint)
    val separator = stringResource(R.string.users_activity_separator)
    return deleteReasons(check).map { r ->
        when (r) {
            is DeleteReason.Groups -> ReasonLine(
                if (r.names.isEmpty()) stringResource(R.string.users_delete_reason_groups_unknown)
                else stringResource(R.string.users_delete_reason_groups, r.names.joinToString(separator)),
                stringResource(R.string.users_delete_reason_groups_hint),
            )
            is DeleteReason.Resources -> ReasonLine(
                if (r.count > 0) pluralStringResource(R.plurals.users_delete_reason_resources, r.count, r.count)
                else stringResource(R.string.users_delete_reason_resources_unknown),
                ownerHint,
            )
            is DeleteReason.Folders -> ReasonLine(
                if (r.count > 0) pluralStringResource(R.plurals.users_delete_reason_folders, r.count, r.count)
                else stringResource(R.string.users_delete_reason_folders_unknown),
                ownerHint,
            )
            DeleteReason.Unknown -> ReasonLine(stringResource(R.string.users_delete_reason_unknown), null)
        }
    }
}

@Composable
internal fun ScreenHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun BodyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Botão vermelho (ação definitiva): desabilitado com indicador enquanto [loading]. */
@Composable
internal fun DangerButton(text: String, onClick: () -> Unit, enabled: Boolean, loading: Boolean) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

// ---------------------------------------------------------------- previews (dados fictícios)

private val previewTarget = User("2", "bruno.lima@example.com", "Bruno", "Lima", "user", UserStatus.ACTIVE, "")

@ThemePreviews
@Composable
private fun DeleteBlockedPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            DeleteBlockedContent(
                user = previewTarget,
                check = DeleteCheck(
                    deletable = false,
                    reasons = setOf(DeleteBlock.GROUP_MANAGER, DeleteBlock.RESOURCE_OWNER, DeleteBlock.FOLDER_OWNER),
                    groups = listOf(GroupRef("g1", "NOC"), GroupRef("g2", "Suporte N2")),
                    resourceCount = 2,
                    folderCount = 1,
                ),
                blockedOnSend = true,
                onSuspendInstead = {},
                onBack = {},
            )
        }
    }
}

@ThemePreviews
@Composable
private fun DeleteReadyPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            DeleteReadyContent(
                user = previewTarget,
                email = "bruno.lima@exemplo",
                onEmailChange = {},
                error = UiError(ErrorKind.UNREACHABLE),
                submitting = false,
                canDelete = false,
                onDelete = {},
                onCancel = {},
            )
        }
    }
}
