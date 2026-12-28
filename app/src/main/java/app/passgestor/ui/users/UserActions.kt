package app.passgestor.ui.users

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.security.ActivityLog
import app.passgestor.ui.UiError
import app.passgestor.ui.WriteKind
import app.passgestor.ui.components.FieldLabel
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.writeMessage

// Telas de escrita de A (docs/CONTRATO.md 7.4); B só chama, nas rotas MainScreen.InviteUser
// e MainScreen.EditUser. Os ViewModels ficam no store do MainShell (LocalViewModelStoreOwner):
// trocar de aba no meio de uma escrita não perde o resultado nem a entrada de atividade (C15).

/**
 * O que as telas de escrita de A precisam da área logada (B monta a partir de MainDeps e do repositório).
 *
 * @param actor `me()` atual, para registrar quem fez (null: ainda carregando; grava "").
 * @param reloadUsers recarrega a lista de usuários do repositório de B (dispara e retorna).
 * @param onSessionExpired SESSION_EXPIRED numa ação: B leva ao Desbloqueio (C13).
 * @param onMessage mensagem curta de resultado (snackbar do MainShell).
 * @param writesEnabled C28: "Permitir alterações" agora (B liga em `writesVm.enabled.value`);
 *   conferido pelos ViewModels imediatamente antes de cada escrita.
 * @param reloadGroups recarrega os grupos (B liga em `repo::refreshGroups`); usado depois de
 *   tirar alguém dos grupos no "Desligar colaborador" (Fase 6).
 */
class UserActionsDeps(
    val gateway: PassboltGateway,
    val activityLog: ActivityLog,
    val actor: User?,
    val reloadUsers: () -> Unit,
    val onSessionExpired: () -> Unit,
    val onMessage: (String) -> Unit,
    val writesEnabled: () -> Boolean = { true },
    val reloadGroups: () -> Unit = {},
)

/**
 * Tela "Convidar usuário" (F3-01). [users] é a lista já carregada (e-mail repetido).
 * [onDone] depois do sucesso (B volta a Usuários); [onOpenUser] pelo link "Abrir usuário".
 */
@Composable
fun InviteUserContent(
    deps: UserActionsDeps,
    users: List<User>?,
    onDone: () -> Unit,
    onOpenUser: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: InviteUserViewModel = viewModel(key = INVITE_KEY) { InviteUserViewModel() }
    val state by vm.state.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val currentOnDone by rememberUpdatedState(onDone)
    val resources = LocalResources.current
    val texts = rememberActivityTexts()

    LaunchedEffect(vm) { vm.loadRoles(currentDeps) }
    LaunchedEffect(state.doneEmail) {
        val email = state.doneEmail ?: return@LaunchedEffect
        currentDeps.onMessage(resources.getString(R.string.users_invite_done, email))
        vm.consumeDone()
        currentOnDone()
    }
    DiscardOnLeave(vm::discard)
    // C12: "Voltar" (gesto e seta da barra, que passa pelo dispatcher) ignorado até a resposta.
    BackHandler(enabled = state.submitting) {}

    val existing = findByEmail(users, state.email)
    val enabled = !state.submitting
    FormColumn(modifier) {
        val emailError = when {
            state.email.isNotBlank() && !state.emailValid -> stringResource(R.string.users_invalid_email)
            existing != null -> stringResource(R.string.users_invite_exists, statusText(existing.status))
            else -> null
        }
        FormField(
            label = stringResource(R.string.users_invite_email_label),
            value = state.email,
            onValueChange = vm::onEmailChange,
            enabled = enabled,
            error = emailError,
            placeholder = stringResource(R.string.users_invite_email_placeholder),
            keyboard = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
            ),
        )
        if (existing != null) {
            TextButton(
                onClick = { onOpenUser(existing.id) },
                enabled = enabled,
                contentPadding = PaddingValues(0.dp),
            ) { Text(stringResource(R.string.users_invite_open_user)) }
        }
        NameFields(
            firstName = state.firstName,
            lastName = state.lastName,
            firstError = state.touchedFirstName && !state.firstNameValid,
            lastError = state.touchedLastName && !state.lastNameValid,
            onFirstName = vm::onFirstNameChange,
            onLastName = vm::onLastNameChange,
            enabled = enabled,
        )
        RoleField(
            roles = state.roles,
            options = state.roles.data.orEmpty(),
            selected = state.role,
            currentRole = null,
            onSelect = vm::onRoleChange,
            onRetry = { vm.loadRoles(currentDeps, force = true) },
            enabled = enabled,
        )
        Text(
            stringResource(R.string.users_invite_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.error?.let { WriteErrorCard(it, targetName = "") }
        PrimaryButton(
            text = stringResource(R.string.users_invite_send),
            onClick = { vm.submit(currentDeps, users, texts) },
            enabled = state.canSubmit(existing),
            loading = state.submitting,
        )
    }
}

/** Tela "Editar usuário" (F3-02). [user] null: sumiu da lista. [onDone] volta ao Detalhe. */
@Composable
fun EditUserContent(
    deps: UserActionsDeps,
    user: User?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: EditUserViewModel = viewModel(key = EDIT_KEY) { EditUserViewModel() }
    val state by vm.state.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val currentOnDone by rememberUpdatedState(onDone)
    val resources = LocalResources.current
    val texts = rememberActivityTexts()

    LaunchedEffect(user?.id) { if (user != null) vm.start(user) }
    LaunchedEffect(vm) { vm.loadRoles(currentDeps) }
    LaunchedEffect(state.done) {
        if (!state.done) return@LaunchedEffect
        currentDeps.onMessage(resources.getString(R.string.users_edit_done))
        vm.consumeDone()
        currentOnDone()
    }
    DiscardOnLeave(vm::discard)
    BackHandler(enabled = state.submitting) {}

    val original = state.original
    if (original == null || (user != null && original.id != user.id)) {
        if (user == null) {
            Column(modifier.fillMaxSize().padding(16.dp)) {
                MessageCard(text = stringResource(R.string.main_detail_not_found), tone = MessageTone.INFO)
            }
        } else {
            // Primeiro quadro, antes do start(): nada de formulário vazio.
            Spacer(modifier.fillMaxSize())
        }
        return
    }
    val enabled = !state.submitting && state.confirm == null
    FormColumn(modifier) {
        FormField(
            label = stringResource(R.string.users_edit_email_label),
            value = original.email,
            onValueChange = {},
            enabled = true,
            readOnly = true,
        )
        NameFields(
            firstName = state.firstName,
            lastName = state.lastName,
            firstError = state.touchedFirstName && !state.firstNameValid,
            lastError = state.touchedLastName && !state.lastNameValid,
            onFirstName = vm::onFirstNameChange,
            onLastName = vm::onLastNameChange,
            enabled = enabled,
        )
        val serverRoles = state.roles.data
        RoleField(
            roles = state.roles,
            options = state.roleOptions,
            selected = state.role,
            currentRole = original.role.takeIf { serverRoles != null && it !in serverRoles },
            onSelect = vm::onRoleChange,
            onRetry = { vm.loadRoles(currentDeps, force = true) },
            enabled = enabled,
        )
        state.error?.let { WriteErrorCard(it, targetName = original.fullName) }
        PrimaryButton(
            text = stringResource(R.string.users_edit_save),
            onClick = { vm.save(currentDeps, texts) },
            enabled = state.canSave,
            loading = state.submitting,
        )
    }
    state.confirm?.let { change ->
        val promote = change == AdminChange.PROMOTE
        ConfirmDialog(
            title = stringResource(
                if (promote) R.string.users_edit_promote_title else R.string.users_edit_demote_title,
                original.fullName,
            ),
            text = if (promote) stringResource(R.string.users_edit_promote_text) else null,
            confirmText = stringResource(
                if (promote) R.string.users_edit_promote_confirm else R.string.users_edit_demote_confirm,
            ),
            destructive = !promote,
            busy = false,
            error = null,
            onConfirm = { vm.confirm(currentDeps, texts) },
            onDismiss = vm::dismissConfirm,
        )
    }
}

private const val INVITE_KEY = "app.passgestor.ui.users.Invite"
private const val EDIT_KEY = "app.passgestor.ui.users.Edit"

// ---------------------------------------------------------------- peças comuns

/** Textos do detalhe da atividade em pt-BR (strings_users.xml). */
@Composable
internal fun rememberActivityTexts(): ActivityTexts {
    val res = LocalResources.current
    return remember(res) {
        ActivityTexts(
            inviteRole = { res.getString(R.string.users_activity_invite_role, it) },
            firstName = res.getString(R.string.users_activity_first_name),
            lastName = res.getString(R.string.users_activity_last_name),
            roleChange = { a, b -> res.getString(R.string.users_activity_role_change, a, b) },
            separator = res.getString(R.string.users_activity_separator),
        )
    }
}

/**
 * Ao sair da tela (voltar, trocar de aba), solta o que foi digitado. Girar a tela não conta.
 * Com chamada em andamento, o ViewModel ignora (o resultado ainda chega).
 */
@Composable
internal fun DiscardOnLeave(discard: () -> Unit) {
    val activity = LocalActivity.current
    val current by rememberUpdatedState(discard)
    DisposableEffect(Unit) {
        onDispose { if (activity?.isChangingConfigurations != true) current() }
    }
}

@Composable
private fun FormColumn(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    error: String? = null,
    placeholder: String? = null,
    readOnly: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions(
        imeAction = ImeAction.Next,
        capitalization = KeyboardCapitalization.Words,
    ),
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        singleLine = true,
        enabled = enabled,
        readOnly = readOnly,
        keyboardOptions = keyboard,
        shape = MaterialTheme.shapes.medium,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NameFields(
    firstName: String,
    lastName: String,
    firstError: Boolean,
    lastError: Boolean,
    onFirstName: (String) -> Unit,
    onLastName: (String) -> Unit,
    enabled: Boolean,
) {
    FormField(
        label = stringResource(R.string.users_field_first_name),
        value = firstName,
        onValueChange = onFirstName,
        enabled = enabled,
        error = if (firstError) stringResource(R.string.users_invalid_first_name) else null,
    )
    FormField(
        label = stringResource(R.string.users_field_last_name),
        value = lastName,
        onValueChange = onLastName,
        enabled = enabled,
        error = if (lastError) stringResource(R.string.users_invalid_last_name) else null,
    )
}

/**
 * Papel (F3-01 item 2, F3-02 item 2): chips de escolha única com a lista de `listRoles()`.
 * Carregando: indicador; erro: mensagem com "Tentar novamente" (o envio fica desabilitado).
 * [currentRole]: papel atual fora da lista, marcado "(atual)".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoleField(
    roles: Loadable<List<String>>,
    options: List<String>,
    selected: String?,
    currentRole: String?,
    onSelect: (String) -> Unit,
    onRetry: () -> Unit,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldLabel(stringResource(R.string.users_field_role))
        val error = roles.error
        when {
            roles.data == null && error != null -> LoadErrorCard(
                error = error,
                prefix = stringResource(R.string.users_roles_error),
                onRetry = onRetry,
                retryEnabled = !roles.loading,
            )
            roles.data == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.users_roles_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options.forEach { role ->
                        val label = if (role == currentRole) {
                            stringResource(R.string.users_field_role_current, role)
                        } else {
                            role
                        }
                        FilterChoice(label, selected = role == selected, onClick = { onSelect(role) }, enabled = enabled)
                    }
                }
                if (selected == null) {
                    Text(
                        stringResource(R.string.users_field_role_choose),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Erro de escrita na tela (C2/C12). Sem "Tentar novamente": o usuário toca a ação de novo. */
@Composable
internal fun WriteErrorCard(
    error: UiError,
    targetName: String,
    modifier: Modifier = Modifier,
    kind: WriteKind = WriteKind.GENERIC,
) {
    MessageCard(text = error.writeMessage(targetName, kind), modifier = modifier)
}

/** Erro de carga (papéis, grupos do filtro): aviso de VPN (C3) ou texto do servidor (C2), com "Tentar novamente". */
@Composable
internal fun LoadErrorCard(
    error: UiError,
    prefix: String,
    onRetry: () -> Unit,
    retryEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val text = if (error.kind == ErrorKind.UNREACHABLE) {
        stringResource(R.string.unreachable_title) + ". " + stringResource(R.string.unreachable_text)
    } else {
        prefix + " " + error.message()
    }
    MessageCard(text = text, modifier = modifier) {
        TextButton(onClick = onRetry, enabled = retryEnabled, contentPadding = PaddingValues(0.dp)) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

/**
 * Confirmação (suspender, MFA, papel admin). Durante a chamada ([busy]) o botão mostra
 * carregando e nem "Voltar" nem toque fora fecham (C12); [error] aparece dentro dela.
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String?,
    confirmText: String,
    destructive: Boolean,
    busy: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(title, modifier = Modifier.semantics { heading() }) },
        text = if (text != null || error != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (text != null) Text(text)
                    if (error != null) MessageCard(text = error)
                }
            }
        } else {
            null
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !busy,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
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

/** "Ativo", "Pendente" ou "Suspenso". */
@Composable
internal fun statusLabel(status: UserStatus): String = stringResource(
    when (status) {
        UserStatus.ACTIVE -> R.string.status_active
        UserStatus.PENDING -> R.string.status_pending
        UserStatus.SUSPENDED -> R.string.status_suspended
    },
)

/** Status em minúsculas, no meio da frase ("Já existe um usuário com este e-mail (pendente)."). */
@Composable
private fun statusText(status: UserStatus): String = statusLabel(status).lowercase()

// ---------------------------------------------------------------- previews (dados fictícios)

@ThemePreviews
@Composable
private fun InviteFormPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            FormColumn(Modifier) {
                FormField(
                    label = stringResource(R.string.users_invite_email_label),
                    value = "diego.rocha@example.com",
                    onValueChange = {},
                    enabled = true,
                    error = stringResource(R.string.users_invite_exists, statusText(UserStatus.PENDING)),
                )
                NameFields("Diego", "", false, true, {}, {}, true)
                RoleField(Loadable(listOf("admin", "user")), listOf("admin", "user"), "user", null, {}, {}, true)
                WriteErrorCard(UiError(ErrorKind.UNREACHABLE), targetName = "")
                PrimaryButton(stringResource(R.string.users_invite_send), {}, loading = true)
            }
        }
    }
}

@ThemePreviews
@Composable
private fun EditConfirmPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ConfirmDialog(
                title = stringResource(R.string.users_edit_promote_title, "Bruno Lima"),
                text = stringResource(R.string.users_edit_promote_text),
                confirmText = stringResource(R.string.users_edit_promote_confirm),
                destructive = false,
                busy = false,
                error = null,
                onConfirm = {},
                onDismiss = {},
            )
        }
    }
}
