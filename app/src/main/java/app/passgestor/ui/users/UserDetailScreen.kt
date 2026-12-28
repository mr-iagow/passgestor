package app.passgestor.ui.users

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.User
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.ui.UiError
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InitialsAvatar
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.main.userGroups
import app.passgestor.ui.theme.PassGestorTheme

/**
 * Detalhe do usuário (F2-11, F3-03/04/06/07, F6-01/04): dados do usuário já carregado na lista,
 * os grupos dele (de `listGroups()`) e, com alterações permitidas, as ações conforme o status
 * (tabela "O que aparece na Fase 3" e [phase6Actions]). Na própria conta nenhuma ação aparece (C14).
 *
 * @param user null: não está (mais) na lista; [usersLoading] mostra o indicador em vez do aviso.
 * @param writesEnabled "Permitir alterações" ligado (B). Desligado: tela da Fase 2 (C11).
 * @param actions dependências das escritas; null: sem ações (como desligado).
 * @param onEdit "Editar dados e papel" (B abre MainScreen.EditUser).
 * @param onDoneToUsers sucesso de suspender ou reativar: B volta a Usuários.
 */
@Composable
fun UserDetailContent(
    user: User?,
    usersLoading: Boolean,
    self: Boolean,
    groups: Loadable<List<Group>>,
    onRetryGroups: () -> Unit,
    onOpenGroup: (Group) -> Unit,
    modifier: Modifier = Modifier,
    writesEnabled: Boolean = false,
    actions: UserActionsDeps? = null,
    onEdit: () -> Unit = {},
    onDoneToUsers: () -> Unit = {},
    /** Fase 6 (F6-01): "Excluir usuário" (B abre MainScreen.DeleteUser). */
    onDelete: () -> Unit = {},
    /** Fase 6 (F6-04): "Desligar colaborador" (B abre MainScreen.OffboardUser). */
    onOffboard: () -> Unit = {},
) {
    // ViewModel por usuário no store do MainShell: o resultado chega mesmo trocando de aba (C15).
    val vm: UserDetailActionsViewModel =
        viewModel(key = DETAIL_KEY + ":" + user?.id.orEmpty()) { UserDetailActionsViewModel() }
    val actionsState by vm.state.collectAsState()
    // Resultado de uma ação iniciada em outra visita a esta tela: só a mensagem, sem sair dela.
    var sawRunning by remember(vm) { mutableStateOf(false) }
    SideEffect { if (actionsState.busy) sawRunning = true }
    val resources = LocalResources.current
    val currentDeps by rememberUpdatedState(actions)
    val currentOnDone by rememberUpdatedState(onDoneToUsers)
    LaunchedEffect(actionsState.done) {
        val done = actionsState.done ?: return@LaunchedEffect
        currentDeps?.onMessage?.invoke(detailDoneMessage(resources, done))
        vm.consumeDone()
        if (done.action.backToUsers && sawRunning) currentOnDone()
        sawRunning = false
    }
    DiscardOnLeave(vm::discard)
    // C12: "Voltar" ignorado durante a chamada.
    BackHandler(enabled = actionsState.busy) {}

    if (user == null) {
        if (usersLoading) {
            CenteredProgress(modifier)
        } else {
            Column(modifier.fillMaxSize().padding(16.dp)) {
                MessageCard(text = stringResource(R.string.main_detail_not_found), tone = MessageTone.INFO)
            }
        }
        return
    }
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Header(user)
        if (self) {
            MessageCard(
                text = stringResource(R.string.users_detail_own),
                tone = MessageTone.INFO,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
        }
        val deps = actions
        val showActions = writesEnabled && deps != null && !self
        val available = if (showActions) detailActions(user.status, self) else emptyList()
        val busy = actionsState.busy
        val onAction: (DetailAction) -> Unit = { a -> if (deps != null) vm.onAction(deps, user, a) }
        if (showActions) {
            if (DetailAction.REACTIVATE in available) {
                ReactivateBlock(
                    running = actionsState.running == DetailAction.REACTIVATE,
                    enabled = !busy,
                    onClick = { onAction(DetailAction.REACTIVATE) },
                )
            }
            // Erro de ação sem confirmação (reativar, reenviar) ou de confirmação já fechada.
            val error = actionsState.error
            if (error != null && actionsState.confirm == null) {
                WriteErrorCard(
                    error = error,
                    targetName = user.fullName,
                    kind = writeKindOf(actionsState.errorAction),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                )
            }
            SectionHeader(stringResource(R.string.users_detail_actions))
            ActionRow(stringResource(R.string.users_action_edit), enabled = !busy, onClick = onEdit)
            if (DetailAction.RESEND_INVITE in available) {
                ActionRow(
                    stringResource(R.string.users_action_resend),
                    enabled = !busy,
                    running = actionsState.running == DetailAction.RESEND_INVITE,
                    onClick = { onAction(DetailAction.RESEND_INVITE) },
                )
            }
            if (DetailAction.RESET_MFA in available) {
                ActionRow(
                    stringResource(R.string.users_action_reset_mfa),
                    enabled = !busy,
                    onClick = { onAction(DetailAction.RESET_MFA) },
                )
            }
        }
        SectionHeader(stringResource(R.string.main_detail_groups))
        // C12: durante a escrita os grupos não levam para fora da tela.
        GroupsSection(user, groups, onRetryGroups, onOpenGroup = { if (!busy) onOpenGroup(it) })
        // Fase 6 (contrato 12.4 item 1): Desligar e Excluir no fim; Excluir em vermelho.
        val phase6 = if (showActions) phase6Actions(user.status, self) else emptyList()
        if (DetailAction.SUSPEND in available || phase6.isNotEmpty()) {
            SectionHeader(stringResource(R.string.users_detail_danger))
        }
        if (DetailAction.SUSPEND in available) {
            ActionRow(
                stringResource(R.string.users_action_suspend),
                enabled = !busy,
                danger = true,
                onClick = { onAction(DetailAction.SUSPEND) },
            )
        }
        if (UserPhase6Action.OFFBOARD in phase6) {
            ActionRow(stringResource(R.string.users_action_offboard), enabled = !busy, onClick = onOffboard)
        }
        if (UserPhase6Action.DELETE in phase6) {
            ActionRow(stringResource(R.string.users_action_delete), enabled = !busy, danger = true, onClick = onDelete)
        }
        Spacer(Modifier.padding(bottom = 16.dp))
    }
    val deps = actions
    if (deps != null) {
        DetailConfirmDialog(
            state = actionsState,
            targetName = user.fullName,
            onConfirm = { vm.confirm(deps, user) },
            onDismiss = vm::dismiss,
        )
    }
}

/** Prefixo da chave do ViewModel de ações (uma por usuário, no store do MainShell). */
private const val DETAIL_KEY = "app.passgestor.ui.users.DetailActions"

/** Usuário suspenso: "Reativar acesso" como botão principal (tela 16 do mockup). */
@Composable
private fun ReactivateBlock(running: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        PrimaryButton(
            text = stringResource(R.string.users_action_reactivate),
            onClick = onClick,
            enabled = enabled,
            loading = running,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.users_action_reactivate_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Linha de ação; [danger] em vermelho ("Zona de risco"); [running] mostra carregando. */
@Composable
private fun ActionRow(
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false,
    running: Boolean = false,
) {
    val busyLabel = stringResource(R.string.users_action_busy)
    ListRow(
        title = title,
        onClick = onClick,
        enabled = enabled,
        titleColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        showChevron = !running,
        trailing = if (running) {
            {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .semantics { contentDescription = busyLabel },
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun Header(user: User) {
    val lastLogin = formatLastLogin(user.lastLogin, pattern = LAST_LOGIN_SHORT)
    val meta = if (lastLogin != null) stringResource(R.string.main_detail_meta, user.role, lastLogin)
    else stringResource(R.string.main_detail_never, user.role)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InitialsAvatar(initialsOf(user), size = 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    user.fullName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    user.email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(user.status)
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun GroupsSection(
    user: User,
    groups: Loadable<List<Group>>,
    onRetry: () -> Unit,
    onOpenGroup: (Group) -> Unit,
) {
    val data = groups.data
    val error = groups.error
    when {
        data == null && error != null -> InlineError(
            prefix = stringResource(R.string.main_detail_groups_error),
            error = error,
            onRetry = onRetry,
            enabled = !groups.loading,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        data == null -> Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        else -> {
            if (error != null) {
                InlineError(
                    prefix = stringResource(R.string.main_detail_groups_error),
                    error = error,
                    onRetry = onRetry,
                    enabled = !groups.loading,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            val rows = userGroups(user.id, data)
            if (rows.isEmpty()) {
                EmptyText(stringResource(R.string.main_detail_no_groups))
            } else {
                rows.forEach { row ->
                    ListRow(
                        title = row.group.name,
                        onClick = { onOpenGroup(row.group) },
                        trailing = {
                            Pill(
                                stringResource(if (row.manager) R.string.main_role_manager else R.string.main_role_member),
                                if (row.manager) PillTone.POSITIVE else PillTone.NEUTRAL,
                            )
                        },
                    )
                }
            }
        }
    }
}

// ---- Previews (dados fictícios) ----

private val previewGroups = listOf(
    Group("g1", "NOC", listOf(GroupMember("2", true), GroupMember("3", false))),
    Group("g2", "Suporte N2", listOf(GroupMember("2", false))),
    Group("g3", "Financeiro", listOf(GroupMember("4", true))),
)

@ThemePreviews
@Composable
private fun UserDetailPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UserDetailContent(previewUsers[1], false, false, Loadable(previewGroups), {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun UserDetailSelfPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            UserDetailContent(
                previewUsers[0], false, true,
                Loadable(error = UiError(ErrorKind.UNREACHABLE)), {}, {},
            )
        }
    }
}
