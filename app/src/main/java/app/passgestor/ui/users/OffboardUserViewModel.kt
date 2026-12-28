package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMemberChange
import app.passgestor.data.GroupRef
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.GroupActivity
import app.passgestor.ui.UiError
import app.passgestor.ui.main.userGroups
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import app.passgestor.ui.passwords.PasswordWriteLock
import kotlinx.coroutines.launch

// "Desligar colaborador" (F6-04; contrato 12.4 item 3). Etapas em ordem, uma por vez, cada uma
// com o próprio resultado e a própria atividade. Nada é repetido sozinho (C12).

/** Etapas na ordem de execução. */
enum class OffboardStep { SUSPEND, REMOVE_GROUPS, RESET_MFA, SIMULATE_DELETE }

/**
 * Etapas que aparecem para o usuário:
 * - "Suspender acesso" só se ativo;
 * - "Remover dos grupos" só se for membro de algum ([groupCount] null = grupos ainda não
 *   carregados: aparece, mas a execução espera a lista);
 * - "Redefinir MFA" só para quem já ativou a conta (ativo ou suspenso). O app não sabe se há MFA
 *   configurado; sem MFA o servidor responde sucesso (contrato 6.2);
 * - "Simular exclusão" sempre.
 */
fun offboardSteps(status: UserStatus, groupCount: Int?): List<OffboardStep> = buildList {
    if (status == UserStatus.ACTIVE) add(OffboardStep.SUSPEND)
    if (groupCount == null || groupCount > 0) add(OffboardStep.REMOVE_GROUPS)
    if (status != UserStatus.PENDING) add(OffboardStep.RESET_MFA)
    add(OffboardStep.SIMULATE_DELETE)
}

/** Grupos de que [userId] é membro, em ordem alfabética (o que "Remover dos grupos" percorre). */
fun offboardGroups(userId: String, groups: List<Group>): List<GroupRef> =
    userGroups(userId, groups).map { GroupRef(it.group.id, it.group.name) }

/** Resultado de uma etapa (ou de um grupo dentro de "Remover dos grupos"). */
sealed interface StepStatus {
    /** Marcada, esperando a vez. */
    data object Waiting : StepStatus
    data object Running : StepStatus
    data object Done : StepStatus
    data class Failed(val error: UiError) : StepStatus

    /** Desmarcada pelo usuário. */
    data object Skipped : StepStatus

    /** A execução parou antes (sessão expirada, somente leitura, servidor sem resposta). */
    data object NotRun : StepStatus
}

@Immutable
data class GroupStep(val group: GroupRef, val status: StepStatus)

@Immutable
data class OffboardState(
    val userId: String? = null,
    /** Etapas desmarcadas (todas começam marcadas). */
    val unchecked: Set<OffboardStep> = emptySet(),
    val confirming: Boolean = false,
    /** Etapas desta execução, na ordem (null: ainda não começou). Fixas depois da confirmação. */
    val plan: List<OffboardStep>? = null,
    val status: Map<OffboardStep, StepStatus> = emptyMap(),
    /** Um resultado por grupo de "Remover dos grupos". */
    val groups: List<GroupStep> = emptyList(),
    /** Resultado de "Simular exclusão". */
    val simulation: DeleteCheck? = null,
    val running: Boolean = false,
    /** Parou no meio: as etapas seguintes ficaram "Não executada". */
    val stopped: Boolean = false,
) {
    val started: Boolean get() = plan != null
    val finished: Boolean get() = plan != null && !running

    /** "Excluir agora" só quando a simulação desta execução liberou. */
    val canDeleteNow: Boolean get() = finished && simulation?.deletable == true
}

/** Erros que param tudo: as etapas seguintes ficam "Não executada" (contrato 12.4 item 3). */
private fun stopsAll(kind: ErrorKind?): Boolean =
    kind == ErrorKind.SESSION_EXPIRED || kind == ErrorKind.READ_ONLY || kind == ErrorKind.UNREACHABLE

class OffboardUserViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(OffboardState())
    val state: StateFlow<OffboardState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = OffboardState()
    }

    fun start(user: User) {
        if (_state.value.userId != user.id) _state.value = OffboardState(userId = user.id)
    }

    /** Marca ou desmarca uma etapa (só antes de começar). */
    fun toggle(step: OffboardStep) {
        _state.update {
            if (it.started || it.confirming) it
            else it.copy(unchecked = if (step in it.unchecked) it.unchecked - step else it.unchecked + step)
        }
    }

    /** Etapas marcadas entre as disponíveis. */
    fun selected(user: User, groups: List<Group>?): List<OffboardStep> {
        val s = _state.value
        return offboardSteps(user.status, groups?.let { offboardGroups(user.id, it).size }).filter { it !in s.unchecked }
    }

    /** "Executar etapas" habilitado: grupos carregados, ao menos uma marcada, nada começado. */
    fun canRun(user: User, groups: List<Group>?): Boolean {
        val s = _state.value
        return !s.started && !s.confirming && s.userId == user.id && groups != null && selected(user, groups).isNotEmpty()
    }

    /** "Executar etapas": abre a confirmação. */
    fun requestRun(user: User, groups: List<Group>?) {
        if (canRun(user, groups)) _state.update { it.copy(confirming = true) }
    }

    /** "Cancelar" na confirmação: nada é chamado nem registrado. */
    fun dismissConfirm() {
        _state.update { if (it.started) it else it.copy(confirming = false) }
    }

    /** "Desligar" na confirmação: fixa o plano e executa em ordem. */
    fun confirm(deps: UserActionsDeps, user: User, groups: List<Group>?) {
        val s = _state.value
        if (!s.confirming || s.started || groups == null || s.userId != user.id) return
        // Defesa extra: nunca desligar a própria conta (a interface já esconde a ação).
        if (deps.actor?.id == user.id) return
        val memberOf = offboardGroups(user.id, groups)
        val plan = offboardSteps(user.status, memberOf.size)
        val selected = plan.filter { it !in s.unchecked }
        if (selected.isEmpty()) {
            _state.update { it.copy(confirming = false) }
            return
        }
        // Uma escrita por vez no app, do começo ao fim do desligamento (B2 da revisão da Fase 6):
        // ocupada = fica na confirmação, nada começa.
        if (!PasswordWriteLock.Global.tryAcquire()) return
        _state.update {
            it.copy(
                confirming = false,
                plan = plan,
                status = plan.associateWith { step -> if (step in selected) StepStatus.Waiting else StepStatus.Skipped },
                groups = if (OffboardStep.REMOVE_GROUPS in selected) memberOf.map { g -> GroupStep(g, StepStatus.Waiting) }
                else emptyList(),
                running = true,
            )
        }
        viewModelScope.launch {
            try {
                execute(deps, user, selected, memberOf)
            } finally {
                PasswordWriteLock.Global.release()
            }
        }
    }

    private suspend fun execute(deps: UserActionsDeps, user: User, selected: List<OffboardStep>, memberOf: List<GroupRef>) {
        val target = WriteTarget.of(user)
        var stopped = false
        for (step in selected) {
            if (stopped) {
                setStatus(step, StepStatus.NotRun)
                if (step == OffboardStep.REMOVE_GROUPS) memberOf.forEach { setGroup(it.id, StepStatus.NotRun) }
                continue
            }
            setStatus(step, StepStatus.Running)
            val error: UiError? = when (step) {
                OffboardStep.SUSPEND -> runWrite(deps, ActivityAction.SUSPEND, { target }, "", clock) {
                    deps.gateway.suspendUser(user.id)
                }
                OffboardStep.REMOVE_GROUPS -> removeFromGroups(deps, user, memberOf).also { stopped = it.second }.first
                OffboardStep.RESET_MFA -> runWrite(deps, ActivityAction.RESET_MFA, { target }, "", clock) {
                    deps.gateway.resetMfa(user.id)
                }
                OffboardStep.SIMULATE_DELETE -> simulate(deps, user)
            }
            setStatus(step, if (error == null) StepStatus.Done else StepStatus.Failed(error))
            if (stopsAll(error?.kind)) stopped = true
        }
        _state.update { it.copy(running = false, stopped = stopped) }
    }

    /**
     * Um `updateGroupMembers(grupo, [ele → sai])` por grupo, cada um com a própria atividade
     * (GROUP_MEMBERS, detalhe "−Nome"). NO_MANAGER falha só aquele grupo.
     * @return o primeiro erro (null: todos feitos) e se a execução deve parar.
     */
    private suspend fun removeFromGroups(deps: UserActionsDeps, user: User, memberOf: List<GroupRef>): Pair<UiError?, Boolean> {
        var first: UiError? = null
        var stop = false
        var wrote = false
        val detail = GroupActivity.membersDetail(listOf(GroupActivity.MemberChange.Removed(personName(user))))
        for (g in memberOf) {
            if (stop) {
                setGroup(g.id, StepStatus.NotRun)
                continue
            }
            setGroup(g.id, StepStatus.Running)
            val error = runLoggedWrite(
                deps = deps,
                entry = { kind ->
                    GroupActivity.entry(
                        at = clock(),
                        actorName = deps.actor?.fullName.orEmpty(),
                        actorEmail = deps.actor?.email.orEmpty(),
                        action = ActivityAction.GROUP_MEMBERS,
                        groupId = g.id,
                        groupName = g.name,
                        detail = detail,
                        outcome = outcomeOf(kind),
                        errorCode = kind?.name.orEmpty(),
                    )
                },
                reload = null, // uma recarga só, no fim da etapa
            ) {
                wrote = true
                deps.gateway.updateGroupMembers(g.id, listOf(GroupMemberChange(user.id, manager = null)))
            }
            setGroup(g.id, if (error == null) StepStatus.Done else StepStatus.Failed(error))
            if (error != null && first == null) first = error
            if (stopsAll(error?.kind)) stop = true
        }
        if (wrote) runCatching { deps.reloadGroups() }
        return first to stop
    }

    /** Dry-run (só leitura, sem atividade). Guarda o resultado para "Excluir agora". */
    private suspend fun simulate(deps: UserActionsDeps, user: User): UiError? = try {
        val check = deps.gateway.checkDelete(user.id)
        _state.update { it.copy(simulation = check) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val err = classify(e)
        if (err.kind == ErrorKind.SESSION_EXPIRED) runCatching { deps.onSessionExpired() }
        UiError.from(err)
    }

    private fun setStatus(step: OffboardStep, status: StepStatus) {
        _state.update { it.copy(status = it.status + (step to status)) }
    }

    private fun setGroup(groupId: String, status: StepStatus) {
        _state.update { s -> s.copy(groups = s.groups.map { if (it.group.id == groupId) it.copy(status = status) else it }) }
    }

    /** Saiu da tela: com nada em andamento, volta ao início (as caixas voltam a marcadas). */
    fun discard() {
        if (!_state.value.running) _state.value = OffboardState()
    }
}

/** Nome para a atividade: nome completo ou o começo do id, nunca o e-mail (B1 da revisão da Fase 6). */
internal fun personName(user: User): String =
    "${user.firstName} ${user.lastName}".trim().ifEmpty { user.id.take(8) }