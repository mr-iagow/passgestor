package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupDeleteBlock
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.GroupActivity
import app.passgestor.ui.UiError
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Criar, renomear e excluir grupo (contrato 12.5 itens 1, 2 e 4). Um ViewModel no store do
// MainShell; os diálogos são desenhados pelo MainShell. O texto digitado fica só aqui (memória,
// C19). Uma escrita por vez no app ([GroupWriteEnv.lock]); nada é repetido sozinho (C12).

enum class GroupWrite { CREATE, RENAME, DELETE }

/** Diálogo "Novo grupo" / "Renomear grupo". */
@Immutable
data class GroupNameDialog(
    val kind: GroupWrite,
    /** Renomear: grupo renomeado. */
    val groupId: String = "",
    /** Renomear: nome atual. */
    val originalName: String = "",
    val name: String = "",
    /** Validação local do último "Criar"/"Salvar"; some ao digitar. */
    val issue: GroupNameIssue? = null,
) {
    override fun toString() = "GroupNameDialog(kind=$kind, name=${name.length} chars, issue=$issue)"
}

enum class GroupDeletePhase {
    /** `simulateGroupDelete` em andamento. */
    CHECKING,

    /** A simulação falhou (servidor inacessível etc.): "Tentar novamente". */
    CHECK_FAILED,

    /**
     * Nada é excluído; motivo em [GroupDeleteDialog.reason]: único dono de itens ou pastas, ou ainda
     * tem acesso a itens ou pastas (o Passbolt apagaria junto os que só o grupo acessa).
     */
    BLOCKED,

    /** Liberado: confirmar digitando o nome do grupo. */
    CONFIRM,
}

/** Diálogo "Excluir grupo". */
@Immutable
data class GroupDeleteDialog(
    val groupId: String,
    val groupName: String,
    val phase: GroupDeletePhase = GroupDeletePhase.CHECKING,
    val resourceCount: Int = 0,
    val folderCount: Int = 0,
    /** Motivo do bloqueio ([GroupDeletePhase.BLOCKED]); null = liberado ou ainda não simulado. */
    val reason: GroupDeleteBlock? = null,
    /** Erro da simulação ([GroupDeletePhase.CHECK_FAILED]). */
    val checkError: UiError? = null,
    /** Nome digitado para confirmar. */
    val typed: String = "",
) {
    val confirmed: Boolean get() = groupDeleteConfirmMatches(typed, groupName)

    override fun toString() = "GroupDeleteDialog(groupId=$groupId, phase=$phase, reason=$reason, resources=$resourceCount, folders=$folderCount)"
}

/** Sucesso, até a tela mostrar a mensagem (e abrir o grupo novo ou voltar à lista). */
@Immutable
data class GroupWriteDone(val kind: GroupWrite, val groupId: String)

@Immutable
data class GroupActionsState(
    val nameDialog: GroupNameDialog? = null,
    val delete: GroupDeleteDialog? = null,
    /** Gravação em andamento (botão com indicador; o diálogo não fecha, C12). */
    val running: Boolean = false,
    /** Erro da gravação, mostrado no diálogo. */
    val error: UiError? = null,
    val done: GroupWriteDone? = null,
    /** RESOURCE_GONE: o diálogo fecha e a tela avisa (grupos já recarregados, C21). */
    val gone: GroupWrite? = null,
    /** UNREACHABLE: o diálogo fecha e a tela avisa "pode ou não ter sido feita" (sem repetir). */
    val uncertain: GroupWrite? = null,
) {
    override fun toString() =
        "GroupActionsState(nameDialog=$nameDialog, delete=$delete, running=$running, error=${error?.kind}, done=$done, gone=$gone, uncertain=$uncertain)"
}

class GroupActionsViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(GroupActionsState())
    val state: StateFlow<GroupActionsState> = _state.asStateFlow()

    private var checkJob: Job? = null

    // ------------------------------------------------------------ criar e renomear

    /** "+ Novo grupo". */
    fun openCreate() {
        if (_state.value.running) return
        cancelCheck()
        _state.value = GroupActionsState(nameDialog = GroupNameDialog(GroupWrite.CREATE))
    }

    /** "Renomear": o campo começa com o nome atual. */
    fun openRename(group: Group) {
        if (_state.value.running) return
        cancelCheck()
        _state.value = GroupActionsState(
            nameDialog = GroupNameDialog(GroupWrite.RENAME, group.id, group.name, group.name),
        )
    }

    fun onNameChange(value: String) {
        _state.update { s ->
            val d = s.nameDialog
            if (d == null || s.running) s else s.copy(nameDialog = d.copy(name = value, issue = null), error = null)
        }
    }

    /**
     * "Criar"/"Salvar". Validação local antes (vazio, longo, controle, nome repetido na lista);
     * renomear sem mudar o nome fecha sem gravar. [groups] = lista carregada (null = ainda não).
     */
    fun confirmName(env: GroupWriteEnv, groups: List<Group>?) {
        val s = _state.value
        val d = s.nameDialog ?: return
        if (s.running) return
        val name = d.name.trim()
        if (d.kind == GroupWrite.RENAME && name == d.originalName.trim()) {
            _state.value = GroupActionsState()
            return
        }
        val issue = validateGroupName(name, groups, d.groupId.takeIf { d.kind == GroupWrite.RENAME })
        if (issue != null) {
            _state.update { it.copy(nameDialog = d.copy(issue = issue), error = null) }
            return
        }
        if (!env.lock.tryAcquire()) return
        _state.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            try {
                val result = when (d.kind) {
                    GroupWrite.RENAME -> runGroupWrite(
                        env = env,
                        action = ActivityAction.GROUP_RENAME,
                        target = { g -> GroupTarget(d.groupId, g?.name ?: d.originalName) },
                        detail = GroupActivity.renameDetail(d.originalName, name),
                        clock = clock,
                    ) { env.gateway.renameGroup(d.groupId, name) }
                    else -> runGroupWrite(
                        env = env,
                        action = ActivityAction.GROUP_CREATE,
                        target = { g -> GroupTarget(g?.id.orEmpty(), g?.name ?: name) },
                        detail = "",
                        clock = clock,
                    ) { env.gateway.createGroup(name) }
                }
                _state.update { cur ->
                    when (result) {
                        is GroupWriteResult.Ok -> GroupActionsState(done = GroupWriteDone(d.kind, result.value.id.ifEmpty { d.groupId }))
                        GroupWriteResult.Refused -> cur.copy(running = false, error = UiError(ErrorKind.READ_ONLY))
                        is GroupWriteResult.Failed -> afterFailure(cur, d.kind, result.error)
                    }
                }
            } finally {
                env.lock.release()
            }
        }
    }

    // ------------------------------------------------------------ excluir

    /** "Excluir grupo": simula no servidor (não grava; não exige o modo, mas só aparece com ele). */
    fun openDelete(env: GroupWriteEnv, group: Group) {
        if (_state.value.running) return
        _state.value = GroupActionsState(delete = GroupDeleteDialog(group.id, group.name))
        simulate(env)
    }

    /** "Tentar novamente" depois de a simulação falhar. */
    fun retryCheck(env: GroupWriteEnv) {
        val d = _state.value.delete ?: return
        if (_state.value.running || d.phase != GroupDeletePhase.CHECK_FAILED) return
        simulate(env)
    }

    private fun simulate(env: GroupWriteEnv) {
        val d = _state.value.delete ?: return
        cancelCheck()
        _state.update {
            it.copy(delete = d.copy(phase = GroupDeletePhase.CHECKING, checkError = null, typed = "", reason = null), error = null)
        }
        checkJob = viewModelScope.launch {
            val next: GroupActionsState = try {
                val check = env.gateway.simulateGroupDelete(d.groupId)
                val cur = _state.value
                val dialog = cur.delete ?: return@launch
                cur.copy(
                    delete = dialog.copy(
                        phase = if (check.deletable) GroupDeletePhase.CONFIRM else GroupDeletePhase.BLOCKED,
                        resourceCount = check.resourceCount,
                        folderCount = check.folderCount,
                        // Sem motivo informado e bloqueado: trata como "ainda tem acesso" (o mais cauteloso).
                        reason = if (check.deletable) null else check.reason ?: GroupDeleteBlock.HAS_ACCESS,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = UiError.from(classify(e))
                when (error.kind) {
                    ErrorKind.SESSION_EXPIRED -> {
                        runCatching { env.onSessionExpired() }
                        GroupActionsState()
                    }
                    ErrorKind.RESOURCE_GONE -> {
                        runCatching { env.refresh() }
                        GroupActionsState(gone = GroupWrite.DELETE)
                    }
                    else -> {
                        val cur = _state.value
                        val dialog = cur.delete ?: return@launch
                        cur.copy(delete = dialog.copy(phase = GroupDeletePhase.CHECK_FAILED, checkError = error))
                    }
                }
            }
            if (_state.value.delete?.groupId == d.groupId || next.delete == null) _state.value = next
        }
    }

    fun onDeleteTyped(value: String) {
        _state.update { s ->
            val d = s.delete
            if (d == null || s.running || d.phase != GroupDeletePhase.CONFIRM) s
            else s.copy(delete = d.copy(typed = value), error = null)
        }
    }

    /** "Excluir": só com o nome digitado conferido. DELETE_BLOCKED → volta ao bloqueio relendo a simulação. */
    fun confirmDelete(env: GroupWriteEnv) {
        val s = _state.value
        val d = s.delete ?: return
        if (s.running || d.phase != GroupDeletePhase.CONFIRM || !d.confirmed) return
        if (!env.lock.tryAcquire()) return
        _state.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            try {
                val result = runGroupWrite(
                    env = env,
                    action = ActivityAction.GROUP_DELETE,
                    target = { _: Unit? -> GroupTarget(d.groupId, d.groupName) },
                    detail = "",
                    clock = clock,
                ) { env.gateway.deleteGroup(d.groupId) }
                var recheck = false
                _state.update { cur ->
                    when (result) {
                        is GroupWriteResult.Ok -> GroupActionsState(done = GroupWriteDone(GroupWrite.DELETE, d.groupId))
                        GroupWriteResult.Refused -> cur.copy(running = false, error = UiError(ErrorKind.READ_ONLY))
                        is GroupWriteResult.Failed -> if (result.error.kind == ErrorKind.DELETE_BLOCKED) {
                            recheck = true
                            cur.copy(running = false, error = null)
                        } else {
                            afterFailure(cur, GroupWrite.DELETE, result.error)
                        }
                    }
                }
                if (recheck) simulate(env)
            } finally {
                env.lock.release()
            }
        }
    }

    // ------------------------------------------------------------ comum

    private fun afterFailure(cur: GroupActionsState, kind: GroupWrite, error: UiError): GroupActionsState = when (error.kind) {
        ErrorKind.SESSION_EXPIRED -> GroupActionsState()
        ErrorKind.RESOURCE_GONE -> GroupActionsState(gone = kind)
        ErrorKind.UNREACHABLE -> GroupActionsState(uncertain = kind)
        else -> cur.copy(running = false, error = error)
    }

    /** "Cancelar"/"Fechar": nenhuma chamada nem atividade. Ignorado durante o envio (C12). */
    fun dismiss() {
        if (_state.value.running) return
        cancelCheck()
        _state.value = GroupActionsState()
    }

    fun consumeDone() {
        _state.update { if (it.done != null) it.copy(done = null) else it }
    }

    fun consumeGone() {
        _state.update { if (it.gone != null) it.copy(gone = null) else it }
    }

    fun consumeUncertain() {
        _state.update { if (it.uncertain != null) it.copy(uncertain = null) else it }
    }

    /** Modo desligado: fecha os diálogos e solta o texto digitado (nada em andamento). */
    fun discard() {
        if (_state.value.running) return
        cancelCheck()
        _state.update { if (it.done != null) it else GroupActionsState() }
    }

    private fun cancelCheck() {
        checkJob?.cancel()
        checkJob = null
    }

    override fun onCleared() {
        cancelCheck()
        _state.value = GroupActionsState()
    }
}
