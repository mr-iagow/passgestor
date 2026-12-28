package app.passgestor.ui.users

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.DeleteBlock
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupRef
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.ui.UiError
import app.passgestor.ui.WriteKind
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.writeMessage

// Tela "Desligar colaborador" (F6-04). Regras no OffboardUserViewModel.

@Composable
internal fun OffboardUserScreenImpl(
    deps: UserActionsDeps,
    user: User?,
    self: Boolean,
    groups: List<Group>?,
    onDone: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    val keyId = remember { user?.id.orEmpty() }
    val vm: OffboardUserViewModel = viewModel(key = "$OFFBOARD_KEY:$keyId") { OffboardUserViewModel() }
    val state by vm.state.collectAsState()
    val currentDeps by rememberUpdatedState(deps)

    LaunchedEffect(user?.id) { if (user != null) vm.start(user) }
    DiscardOnLeave(vm::discard)
    // C12: "Voltar" ignorado enquanto as etapas rodam.
    BackHandler(enabled = state.running) {}

    when {
        user == null -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(text = stringResource(R.string.main_detail_not_found), tone = MessageTone.INFO)
        }
        self -> Column(modifier.fillMaxSize().padding(16.dp)) {
            MessageCard(text = stringResource(R.string.users_detail_own), tone = MessageTone.INFO)
        }
        else -> {
            val memberOf = groups?.let { offboardGroups(user.id, it) }
            OffboardContent(
                user = user,
                state = state,
                memberOf = memberOf,
                onToggle = vm::toggle,
                onRun = { vm.requestRun(user, groups) },
                onRetryGroups = { runCatching { currentDeps.reloadGroups() } },
                onDone = onDone,
                onDelete = onDelete,
                modifier = modifier,
            )
            if (state.confirming) {
                val suspend = OffboardStep.SUSPEND !in state.unchecked && user.status == UserStatus.ACTIVE
                ConfirmDialog(
                    title = stringResource(R.string.users_offboard_confirm_title, user.fullName),
                    text = stringResource(
                        if (suspend) R.string.users_offboard_confirm_text_suspend else R.string.users_offboard_confirm_text,
                    ),
                    confirmText = stringResource(R.string.users_offboard_confirm),
                    destructive = true,
                    busy = false,
                    error = null,
                    onConfirm = { vm.confirm(currentDeps, user, groups) },
                    onDismiss = vm::dismissConfirm,
                )
            }
        }
    }
}

private const val OFFBOARD_KEY = "app.passgestor.ui.users.Offboard"

/**
 * Conteúdo sem ViewModel (previews). Antes de começar: caixas por etapa e "Executar etapas".
 * Depois: o resultado de cada etapa (e de cada grupo), o aviso fixo e "Excluir agora"/"Concluir".
 * [memberOf] null: grupos ainda não carregados.
 */
@Composable
internal fun OffboardContent(
    user: User,
    state: OffboardState,
    memberOf: List<GroupRef>?,
    onToggle: (OffboardStep) -> Unit,
    onRun: () -> Unit,
    onRetryGroups: () -> Unit,
    onDone: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = offboardSteps(user.status, memberOf?.size)
    val steps = state.plan ?: available
    val selected = available.filter { it !in state.unchecked }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScreenHeading(stringResource(R.string.users_offboard_title, user.fullName))
            BodyText(stringResource(R.string.users_offboard_text))
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
        steps.forEach { step ->
            StepRow(
                step = step,
                user = user,
                state = state,
                memberOf = memberOf,
                onToggle = { onToggle(step) },
            )
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!state.started) {
                if (memberOf == null) {
                    MessageCard(text = stringResource(R.string.users_offboard_groups_missing), tone = MessageTone.INFO) {
                        TextButton(onClick = onRetryGroups, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }
                if (selected.isEmpty()) BodyText(stringResource(R.string.users_offboard_none_selected))
                DangerButton(
                    text = stringResource(R.string.users_offboard_run),
                    onClick = onRun,
                    enabled = !state.confirming && memberOf != null && selected.isNotEmpty(),
                    loading = false,
                )
            } else {
                if (state.stopped) MessageCard(text = stringResource(R.string.users_offboard_stopped))
                if (state.finished) {
                    MessageCard(text = stringResource(R.string.users_offboard_warning), tone = MessageTone.INFO)
                    if (state.canDeleteNow) {
                        DangerButton(
                            text = stringResource(R.string.users_offboard_delete_now),
                            onClick = onDelete,
                            enabled = true,
                            loading = false,
                        )
                    }
                    PrimaryButton(stringResource(R.string.users_offboard_finish), onDone)
                }
            }
        }
    }
}

/** Linha de etapa: caixa antes de começar; selo de resultado depois (status também em texto). */
@Composable
private fun StepRow(
    step: OffboardStep,
    user: User,
    state: OffboardState,
    memberOf: List<GroupRef>?,
    onToggle: () -> Unit,
) {
    val title = stringResource(
        when (step) {
            OffboardStep.SUSPEND -> R.string.users_offboard_step_suspend
            OffboardStep.REMOVE_GROUPS -> R.string.users_offboard_step_groups
            OffboardStep.RESET_MFA -> R.string.users_offboard_step_mfa
            OffboardStep.SIMULATE_DELETE -> R.string.users_offboard_step_simulate
        },
    )
    val status = state.status[step]
    val hint = when (step) {
        OffboardStep.SUSPEND -> stringResource(R.string.users_offboard_step_suspend_hint)
        OffboardStep.REMOVE_GROUPS -> {
            val names = if (state.started) state.groups.map { it.group.name } else memberOf?.map { it.name }
            names?.joinToString(stringResource(R.string.users_activity_separator))
                ?: stringResource(R.string.users_offboard_step_groups_loading)
        }
        OffboardStep.RESET_MFA -> stringResource(R.string.users_offboard_step_mfa_hint)
        OffboardStep.SIMULATE_DELETE -> stringResource(R.string.users_offboard_step_simulate_hint)
    }
    val result: String? = when {
        status is StepStatus.Failed && step != OffboardStep.REMOVE_GROUPS ->
            stringResource(R.string.users_offboard_failed_reason, stepErrorText(status.error, step, user.fullName))
        status == StepStatus.Done && step == OffboardStep.SIMULATE_DELETE -> simulationText(state.simulation)
        else -> null
    }
    val checked = step !in state.unchecked
    val rowModifier = if (!state.started) {
        Modifier.toggleable(
            value = checked,
            enabled = !state.confirming,
            role = Role.Checkbox,
            onValueChange = { onToggle() },
        )
    } else {
        Modifier
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        Row(
            rowModifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!state.started) {
                // A linha inteira é a caixa (toggleable): a Checkbox só desenha.
                Checkbox(checked = checked, onCheckedChange = null, enabled = !state.confirming)
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (result != null) {
                    Text(result, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (status != null) {
                Spacer(Modifier.width(8.dp))
                StatusPill(status)
            }
        }
        if (step == OffboardStep.REMOVE_GROUPS && state.started) {
            state.groups.forEach { g -> GroupResultRow(g, user.fullName) }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

@Composable
private fun GroupResultRow(g: GroupStep, name: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(g.group.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            val status = g.status
            if (status is StepStatus.Failed) {
                Text(
                    stringResource(R.string.users_offboard_failed_reason, stepErrorText(status.error, OffboardStep.REMOVE_GROUPS, name)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        StatusPill(g.status)
    }
}

@Composable
private fun StatusPill(status: StepStatus) {
    val (text, tone) = when (status) {
        StepStatus.Waiting -> stringResource(R.string.users_offboard_status_waiting) to PillTone.NEUTRAL
        StepStatus.Running -> stringResource(R.string.users_offboard_status_running) to PillTone.WARNING
        StepStatus.Done -> stringResource(R.string.users_offboard_status_done) to PillTone.POSITIVE
        is StepStatus.Failed -> stringResource(R.string.users_offboard_status_failed) to PillTone.NEGATIVE
        StepStatus.Skipped -> stringResource(R.string.users_offboard_status_skipped) to PillTone.NEUTRAL
        StepStatus.NotRun -> stringResource(R.string.users_offboard_status_not_run) to PillTone.NEUTRAL
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (status == StepStatus.Running) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
        }
        Pill(text, tone)
    }
}

/** Motivo da falha: NO_MANAGER num grupo vira "é o único gerente deste grupo". */
@Composable
private fun stepErrorText(error: UiError, step: OffboardStep, name: String): String = when {
    error.kind == ErrorKind.NO_MANAGER -> stringResource(R.string.users_offboard_no_manager)
    else -> error.writeMessage(name, if (step == OffboardStep.RESET_MFA) WriteKind.RESET_MFA else WriteKind.GENERIC)
}

@Composable
private fun simulationText(check: DeleteCheck?): String? {
    check ?: return null
    if (check.deletable) return stringResource(R.string.users_offboard_sim_ok)
    val reasons = deleteReasonLines(check).joinToString(stringResource(R.string.users_delete_reason_separator)) { it.text }
    return stringResource(R.string.users_offboard_sim_blocked, reasons)
}

// ---------------------------------------------------------------- previews (dados fictícios)

private val previewOffboardUser = User("2", "bruno.lima@example.com", "Bruno", "Lima", "user", UserStatus.ACTIVE, "")
private val previewMemberOf = listOf(GroupRef("g1", "NOC"), GroupRef("g2", "Suporte N2"))

@ThemePreviews
@Composable
private fun OffboardChoosePreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            OffboardContent(
                user = previewOffboardUser,
                state = OffboardState(userId = "2", unchecked = setOf(OffboardStep.RESET_MFA)),
                memberOf = previewMemberOf,
                onToggle = {}, onRun = {}, onRetryGroups = {}, onDone = {}, onDelete = {},
            )
        }
    }
}

@ThemePreviews
@Composable
private fun OffboardResultPreview() {
    val plan = OffboardStep.entries.toList()
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            OffboardContent(
                user = previewOffboardUser,
                state = OffboardState(
                    userId = "2",
                    plan = plan,
                    status = mapOf(
                        OffboardStep.SUSPEND to StepStatus.Done,
                        OffboardStep.REMOVE_GROUPS to StepStatus.Failed(UiError(ErrorKind.NO_MANAGER)),
                        OffboardStep.RESET_MFA to StepStatus.Skipped,
                        OffboardStep.SIMULATE_DELETE to StepStatus.Done,
                    ),
                    groups = listOf(
                        GroupStep(previewMemberOf[0], StepStatus.Failed(UiError(ErrorKind.NO_MANAGER))),
                        GroupStep(previewMemberOf[1], StepStatus.Done),
                    ),
                    simulation = DeleteCheck(false, setOf(DeleteBlock.GROUP_MANAGER), listOf(previewMemberOf[0])),
                ),
                memberOf = previewMemberOf,
                onToggle = {}, onRun = {}, onRetryGroups = {}, onDone = {}, onDelete = {},
            )
        }
    }
}
