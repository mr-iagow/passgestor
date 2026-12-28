package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.User
import app.passgestor.security.ActivityAction
import app.passgestor.ui.UiError
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// "Gerenciar membros" (contrato 12.5 item 3). Um ViewModel no store do MainShell para a tela
// aberta (um grupo por vez): as mudanças ficam pendentes aqui (memória) até "Salvar", que grava
// tudo com uma chamada. O MainShell chama [reset] quando a tela sai de todas as pilhas.

enum class MembersPhase { EDIT, REVIEW }

@Immutable
data class GroupMembersState(
    /** Grupo aberto ("" = nenhum). */
    val groupId: String = "",
    /** false até o grupo aparecer na lista carregada. */
    val started: Boolean = false,
    val rows: List<MemberEdit> = emptyList(),
    val phase: MembersPhase = MembersPhase.EDIT,
    /** Busca de "Adicionar membro" aberta e o texto digitado. */
    val adding: Boolean = false,
    val query: String = "",
    /** "Descartar alterações?" aberto. */
    val askDiscard: Boolean = false,
    val running: Boolean = false,
    /** Erro da gravação (mostrado no resumo). [errorWithAdditions]: a gravação tinha quem entrava. */
    val error: UiError? = null,
    val errorWithAdditions: Boolean = false,
    /** Sucesso: a tela mostra "Membros salvos." e volta ao grupo. */
    val done: Boolean = false,
    /** RESOURCE_GONE: a tela fecha e avisa (grupos recarregados). */
    val gone: Boolean = false,
    /** UNREACHABLE: a tela fecha e avisa "pode ou não ter sido feita" (sem repetir). */
    val uncertain: Boolean = false,
) {
    val dirty: Boolean get() = rows.any { it.changed }
    val hasManager: Boolean get() = hasManager(rows)
    val canReview: Boolean get() = started && dirty && hasManager && !running
    val canSave: Boolean get() = phase == MembersPhase.REVIEW && dirty && hasManager && !running

    override fun toString() =
        "GroupMembersState(groupId=$groupId, rows=${rows.size}, phase=$phase, adding=$adding, query=${query.length} chars, " +
            "running=$running, error=${error?.kind}, done=$done, gone=$gone, uncertain=$uncertain)"
}

class GroupMembersViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(GroupMembersState())
    val state: StateFlow<GroupMembersState> = _state.asStateFlow()

    /**
     * Abre (ou continua) a tela do [group]. Outro grupo começa do zero; o mesmo grupo sem mudanças
     * pendentes acompanha a lista recarregada; com mudanças, o rascunho fica.
     */
    fun start(group: Group) {
        val s = _state.value
        if (s.running || s.done || s.gone || s.uncertain) return
        if (s.groupId != group.id) {
            _state.value = GroupMembersState(groupId = group.id, started = true, rows = memberEdits(group.members))
            return
        }
        if (!s.started || (!s.dirty && s.phase == MembersPhase.EDIT)) {
            val rows = memberEdits(group.members)
            if (!s.started || rows != s.rows) _state.update { it.copy(started = true, rows = rows) }
        }
    }

    // ------------------------------------------------------------ edição

    fun openAdd() = edit { it.copy(adding = true, query = "") }

    fun closeAdd() = edit { it.copy(adding = false, query = "") }

    fun onQueryChange(value: String) = edit { if (it.adding) it.copy(query = value) else it }

    /** Entra como Membro (contrato 12.5 item 3). Só usuário ativo que ainda não está nas linhas. */
    fun add(user: User) = edit { s ->
        if (memberCandidates(listOf(user), s.rows, "").isEmpty()) s
        else s.copy(rows = s.rows + MemberEdit(user.id, original = null, current = false), adding = false, query = "")
    }

    /** Remover: quem entrou agora some; membro do servidor fica marcado "Sai" (com "Desfazer"). */
    fun remove(userId: String) = edit { s ->
        s.copy(
            rows = s.rows.mapNotNull { r ->
                when {
                    r.userId != userId -> r
                    r.original == null -> null
                    else -> r.copy(current = null)
                }
            },
        )
    }

    fun undoRemove(userId: String) = edit { s ->
        s.copy(rows = s.rows.map { r -> if (r.userId == userId && r.removed) r.copy(current = r.original) else r })
    }

    fun setManager(userId: String, manager: Boolean) = edit { s ->
        s.copy(rows = s.rows.map { r -> if (r.userId == userId && r.current != null) r.copy(current = manager) else r })
    }

    /** "Revisar": só com mudanças e pelo menos um gerente no resultado. */
    fun review() = edit { s -> if (s.canReview) s.copy(phase = MembersPhase.REVIEW, adding = false, query = "") else s }

    /** Voltar do resumo para a edição (o rascunho fica). */
    fun backToEdit() = edit { s -> s.copy(phase = MembersPhase.EDIT) }

    /** Toque em voltar com mudanças pendentes: "Descartar alterações?". */
    fun askDiscard() = edit { s -> if (s.dirty) s.copy(askDiscard = true) else s }

    fun keepEditing() = edit { s -> s.copy(askDiscard = false) }

    private inline fun edit(crossinline f: (GroupMembersState) -> GroupMembersState) {
        _state.update { s -> if (s.running || s.done) s else f(s).copy(error = null) }
    }

    // ------------------------------------------------------------ salvar

    /**
     * "Salvar": uma chamada com todas as mudanças. Sem gerente no resultado não chama (o botão já
     * fica desabilitado). [groupName] e [users] vão para a atividade (nomes, nunca e-mail).
     */
    fun save(env: GroupWriteEnv, groupName: String, users: List<User>) {
        val s = _state.value
        if (!s.canSave) return
        val changes = memberChanges(s.rows)
        if (changes.isEmpty()) return
        if (!env.lock.tryAcquire()) return
        val byId = users.associateBy { it.id }
        val detail = membersActivityDetail(s.rows, byId)
        val withAdditions = s.rows.any { it.added }
        _state.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            try {
                val result = runGroupWrite(
                    env = env,
                    action = ActivityAction.GROUP_MEMBERS,
                    target = { g -> GroupTarget(s.groupId, g?.name?.takeIf { it.isNotBlank() } ?: groupName) },
                    detail = detail,
                    clock = clock,
                ) { env.gateway.updateGroupMembers(s.groupId, changes) }
                _state.update { cur ->
                    when (result) {
                        is GroupWriteResult.Ok -> GroupMembersState(groupId = s.groupId, done = true)
                        GroupWriteResult.Refused -> cur.copy(running = false, error = UiError(ErrorKind.READ_ONLY), errorWithAdditions = false)
                        is GroupWriteResult.Failed -> when (result.error.kind) {
                            ErrorKind.SESSION_EXPIRED -> GroupMembersState()
                            ErrorKind.RESOURCE_GONE -> GroupMembersState(groupId = s.groupId, gone = true)
                            ErrorKind.UNREACHABLE -> GroupMembersState(groupId = s.groupId, uncertain = true)
                            else -> cur.copy(running = false, error = result.error, errorWithAdditions = withAdditions)
                        }
                    }
                }
            } finally {
                env.lock.release()
            }
        }
    }

    // ------------------------------------------------------------ fim

    /** Depois de mostrar sucesso, sumiço ou sem resposta: tudo some. */
    fun consumeOutcome() {
        _state.update { if (it.done || it.gone || it.uncertain) GroupMembersState() else it }
    }

    /** Descartar (confirmado) ou a tela saiu de todas as pilhas. Ignorado durante o envio (C12). */
    fun reset() {
        _state.update { if (it.running || it.done || it.gone || it.uncertain) it else GroupMembersState() }
    }

    override fun onCleared() {
        _state.value = GroupMembersState()
    }
}
