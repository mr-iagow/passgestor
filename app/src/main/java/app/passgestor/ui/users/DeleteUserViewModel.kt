package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.DeleteBlock
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.ui.UiError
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

// "Excluir usuário" (F6-01; contrato 12.4 item 2). ViewModel por usuário no store do MainShell:
// trocar de aba no meio do envio não perde o resultado nem a atividade (C15). O e-mail digitado
// só vive aqui (nada de estado salvo) e some ao sair da tela.

/** Ações da Fase 6 no Detalhe (contrato 12.4 item 1), na ordem da tela. */
enum class UserPhase6Action { OFFBOARD, DELETE }

/**
 * "Desligar colaborador" só para ativo ou suspenso; "Excluir usuário" para qualquer status.
 * Própria conta: nenhuma (C14).
 */
fun phase6Actions(status: UserStatus, self: Boolean): List<UserPhase6Action> = when {
    self -> emptyList()
    status == UserStatus.PENDING -> listOf(UserPhase6Action.DELETE)
    else -> listOf(UserPhase6Action.OFFBOARD, UserPhase6Action.DELETE)
}

/** E-mail digitado igual ao do usuário: sem diferenciar maiúsculas e sem espaços nas pontas. */
fun deleteEmailMatches(typed: String, email: String): Boolean {
    val t = typed.trim()
    return t.isNotEmpty() && t.equals(email.trim(), ignoreCase = true)
}

/** Um motivo da exclusão bloqueada, na ordem da tela (a UI põe o texto). */
sealed interface DeleteReason {
    /** Único gerente destes grupos (nomes vazios: o servidor não disse quais). */
    data class Groups(val names: List<String>) : DeleteReason

    /** Único dono de [count] senhas (0: o servidor não disse quantas). */
    data class Resources(val count: Int) : DeleteReason

    data class Folders(val count: Int) : DeleteReason

    /** Bloqueada sem motivo conhecido. */
    data object Unknown : DeleteReason
}

/** Motivos do dry-run: grupos, senhas, pastas; bloqueada sem nenhum → [DeleteReason.Unknown]. */
fun deleteReasons(check: DeleteCheck): List<DeleteReason> = buildList {
    if (DeleteBlock.GROUP_MANAGER in check.reasons || check.groups.isNotEmpty()) {
        add(DeleteReason.Groups(check.groups.map { it.name }))
    }
    if (DeleteBlock.RESOURCE_OWNER in check.reasons || check.resourceCount > 0) {
        add(DeleteReason.Resources(check.resourceCount))
    }
    if (DeleteBlock.FOLDER_OWNER in check.reasons || check.folderCount > 0) {
        add(DeleteReason.Folders(check.folderCount))
    }
    if (isEmpty() && !check.deletable) add(DeleteReason.Unknown)
}

/** Como a exclusão terminou (a tela mostra a mensagem e volta a Usuários). */
enum class DeleteOutcome { DELETED, NO_RESPONSE }

@Immutable
data class DeleteUserState(
    /** Usuário da simulação (null: ainda não começou). */
    val userId: String? = null,
    val checking: Boolean = false,
    /** Resultado do dry-run (`checkDelete`). */
    val check: DeleteCheck? = null,
    val checkError: UiError? = null,
    val email: String = "",
    val submitting: Boolean = false,
    /** Erro do envio, mostrado com o e-mail ainda digitado. */
    val error: UiError? = null,
    /** O núcleo recusou com DELETE_BLOCKED no envio: a simulação foi relida. */
    val blockedOnSend: Boolean = false,
    val done: DeleteOutcome? = null,
) {
    val blocked: Boolean get() = check != null && !check.deletable
    val ready: Boolean get() = check?.deletable == true

    /** O e-mail não entra em logs nem mensagens de falha dos testes. */
    override fun toString(): String =
        "DeleteUserState(userId=$userId, checking=$checking, check=$check, checkError=$checkError, " +
            "email=${email.length} chars, submitting=$submitting, error=$error, " +
            "blockedOnSend=$blockedOnSend, done=$done)"
}

/** "Excluir definitivamente" habilitado: simulação liberou, e-mail igual e nada em andamento. */
fun DeleteUserState.canDelete(user: User): Boolean =
    ready && !submitting && done == null && userId == user.id && deleteEmailMatches(email, user.email)

class DeleteUserViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(DeleteUserState())
    val state: StateFlow<DeleteUserState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = DeleteUserState()
    }

    /** Ao abrir: simula a exclusão uma vez (de novo só em [retryCheck] ou depois de [discard]). */
    fun start(deps: UserActionsDeps, user: User) {
        val s = _state.value
        if (s.userId == user.id) return
        _state.value = DeleteUserState(userId = user.id)
        check(deps, user)
    }

    /** "Tentar novamente" depois de erro na simulação. */
    fun retryCheck(deps: UserActionsDeps, user: User) {
        val s = _state.value
        if (s.checking || s.submitting || s.userId != user.id) return
        check(deps, user)
    }

    private fun check(deps: UserActionsDeps, user: User) {
        _state.update { it.copy(checking = true, checkError = null) }
        viewModelScope.launch {
            val result = try {
                Result.success(deps.gateway.checkDelete(user.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(classify(e))
            }
            val err = result.exceptionOrNull()?.let { classify(it) }
            _state.update {
                if (it.userId != user.id) it
                else it.copy(
                    checking = false,
                    check = result.getOrNull(),
                    checkError = err?.let(UiError::from),
                )
            }
            if (err?.kind == ErrorKind.SESSION_EXPIRED) runCatching { deps.onSessionExpired() }
        }
    }

    fun onEmailChange(v: String) {
        _state.update { if (it.submitting || it.done != null) it else it.copy(email = v, error = null) }
    }

    /** "Excluir definitivamente" (C12): uma chamada, sem repetição. */
    fun submit(deps: UserActionsDeps, user: User) {
        val s = _state.value
        if (!s.canDelete(user)) return
        val typed = s.email.trim()
        val target = WriteTarget.of(user)
        // Uma escrita por vez no app (B2 da revisão da Fase 6): ocupada = não envia agora.
        if (!PasswordWriteLock.Global.tryAcquire()) return
        _state.update { it.copy(submitting = true, error = null, blockedOnSend = false) }
        viewModelScope.launch {
            val error = try {
                runWrite(deps, ActivityAction.DELETE, { target }, detail = "", clock) {
                    deps.gateway.deleteUser(user.id, typed)
                }
            } finally {
                PasswordWriteLock.Global.release()
            }
            when (error?.kind) {
                null -> _state.update { it.copy(submitting = false, done = DeleteOutcome.DELETED) }
                // C12: pode ou não ter sido feita; runWrite já recarregou a lista. A tela avisa e fecha.
                ErrorKind.UNREACHABLE -> _state.update { it.copy(submitting = false, done = DeleteOutcome.NO_RESPONSE) }
                // A simulação mudou entre abrir e enviar: volta à tela de bloqueio relendo os motivos.
                ErrorKind.DELETE_BLOCKED -> {
                    _state.update {
                        it.copy(submitting = false, email = "", check = null, blockedOnSend = true)
                    }
                    check(deps, user)
                }
                ErrorKind.RESOURCE_GONE -> {
                    runCatching { deps.reloadUsers() }
                    _state.update { it.copy(submitting = false, error = error) }
                }
                else -> _state.update { it.copy(submitting = false, error = error) }
            }
        }
    }

    /** A tela mostrou a mensagem e saiu. */
    fun consumeDone() {
        if (_state.value.done != null) _state.value = DeleteUserState()
    }

    /** Saiu da tela sem enviar: some o e-mail digitado; na volta, a simulação roda de novo. */
    fun discard() {
        val s = _state.value
        if (!s.submitting && s.done == null) _state.value = DeleteUserState()
    }
}
