package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.Resource
import app.passgestor.security.ActivityAction
import app.passgestor.security.ResourceActivity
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

// Ações de escrita do Detalhe (F5-03 excluir, F5-06 mover, F5-07 favoritar). Um ViewModel por
// item, no store do MainShell. Uma escrita de senha por vez no app ([PasswordWriteLock], C28);
// nenhuma é repetida sozinha (C12). Editar e Compartilhar só navegam (onEdit, onShare).

enum class DetailWrite { FAVORITE, MOVE, DELETE }

/** Sucesso, até a tela mostrar a mensagem. [folderName] = destino do Mover; [on] = favoritou. */
@Immutable
data class DetailWriteDone(
    val action: DetailWrite,
    val name: String,
    val on: Boolean = false,
    val folderName: String = "",
    /** Excluir: o item já não existia (RESOURCE_GONE): a tela também volta à lista. */
    val alreadyGone: Boolean = false,
)

@Immutable
data class DetailWriteState(
    val running: DetailWrite? = null,
    /** Folha "Mover para" aberta. */
    val moveSheet: Boolean = false,
    /** Pasta escolhida aguardando "Mover" ("" = raiz). */
    val moveTarget: String? = null,
    val deleteConfirm: Boolean = false,
    /** Texto digitado na confirmação de item compartilhado (nome do item; não é segredo). */
    val deleteTyped: String = "",
    val error: UiError? = null,
    val errorAction: DetailWrite? = null,
    /** "Você não pode tirar itens desta pasta." (F5-06 item 1). */
    val originBlocked: Boolean = false,
    val done: DetailWriteDone? = null,
) {
    val busy: Boolean get() = running != null

    override fun toString() =
        "DetailWriteState(running=$running, move=${moveTarget != null}, delete=$deleteConfirm, error=${error?.kind})"
}

class PasswordActionsViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(DetailWriteState())
    val state: StateFlow<DetailWriteState> = _state.asStateFlow()

    // ------------------------------------------------------------ favoritar (F5-07)

    /** Estrela (decisão 3: só com o modo ligado; qualquer nível). */
    fun toggleFavorite(env: PasswordWriteEnv, resource: Resource) {
        if (_state.value.busy) return
        val on = !resource.favorite
        val action = if (on) ActivityAction.RESOURCE_FAVORITE else ActivityAction.RESOURCE_UNFAVORITE
        run(env, DetailWrite.FAVORITE, resource, action, detail = "") {
            env.gateway.setFavorite(resource.id, on)
            DetailWriteDone(DetailWrite.FAVORITE, ResourceTarget.of(resource).name, on = on)
        }
    }

    // ------------------------------------------------------------ mover (F5-06)

    /** "Mover": abre o seletor, ou avisa que a pasta de origem não deixa tirar itens. */
    fun openMove(originBlocked: Boolean) {
        val s = _state.value
        if (s.busy) return
        _state.update {
            if (originBlocked) it.copy(originBlocked = true, error = null, errorAction = null)
            else it.copy(moveSheet = true, originBlocked = false, error = null, errorAction = null)
        }
    }

    fun dismissMoveSheet() {
        _state.update { it.copy(moveSheet = false) }
    }

    /** Pasta escolhida: fecha a folha e pede "Mover para <pasta>" com o aviso da decisão 8. */
    fun pickMoveTarget(folderId: String) {
        if (_state.value.busy) return
        _state.update { it.copy(moveSheet = false, moveTarget = folderId, error = null, errorAction = null) }
    }

    fun cancelMove() {
        _state.update { if (it.busy) it else it.copy(moveTarget = null, error = null, errorAction = null) }
    }

    /** "Mover" na confirmação. [fromName]/[toName]: nomes das pastas (atividade e mensagem). */
    fun confirmMove(env: PasswordWriteEnv, resource: Resource, fromName: String?, toName: String?) {
        val target = _state.value.moveTarget ?: return
        if (_state.value.busy) return
        run(env, DetailWrite.MOVE, resource, ActivityAction.RESOURCE_MOVE, ResourceActivity.moveDetail(fromName, toName)) {
            env.gateway.moveResource(resource.id, target)
            DetailWriteDone(DetailWrite.MOVE, ResourceTarget.of(resource).name, folderName = toName.orEmpty())
        }
    }

    // ------------------------------------------------------------ excluir (F5-03, decisões 1 e 2)

    fun openDelete() {
        if (_state.value.busy) return
        _state.update { it.copy(deleteConfirm = true, deleteTyped = "", error = null, errorAction = null) }
    }

    fun onDeleteTyped(v: String) {
        _state.update { if (it.busy) it else it.copy(deleteTyped = v) }
    }

    /** "Cancelar": nenhuma chamada nem atividade (F5-03 item 3). */
    fun dismissDelete() {
        _state.update { if (it.busy) it else it.copy(deleteConfirm = false, deleteTyped = "", error = null, errorAction = null) }
    }

    /** "Excluir" habilitado: item só seu, ou nome digitado igual (compartilhado ou alcance desconhecido). */
    fun canConfirmDelete(resource: Resource, scope: DeleteScope): Boolean {
        val s = _state.value
        if (!s.deleteConfirm || s.busy) return false
        return !scope.shared || deleteConfirmMatches(s.deleteTyped, resource)
    }

    fun confirmDelete(env: PasswordWriteEnv, resource: Resource, scope: DeleteScope) {
        if (!canConfirmDelete(resource, scope)) return
        run(env, DetailWrite.DELETE, resource, ActivityAction.RESOURCE_DELETE, detail = "") {
            env.gateway.deleteResource(resource.id)
            DetailWriteDone(DetailWrite.DELETE, ResourceTarget.of(resource).name)
        }
    }

    // ------------------------------------------------------------ comum

    private fun run(
        env: PasswordWriteEnv,
        kind: DetailWrite,
        resource: Resource,
        action: ActivityAction,
        detail: String,
        block: suspend () -> DetailWriteDone,
    ) {
        if (!env.lock.tryAcquire()) return
        _state.update { it.copy(running = kind, error = null, errorAction = null, originBlocked = false) }
        viewModelScope.launch {
            try {
                val result = runPasswordWrite(env, action, { ResourceTarget.of(resource) }, detail, clock, block)
                _state.update { s ->
                    when (result) {
                        is WriteResult.Ok -> DetailWriteState(done = result.value)
                        WriteResult.Refused -> s.copy(running = null, error = UiError(ErrorKind.READ_ONLY), errorAction = kind)
                        is WriteResult.Failed -> when {
                            result.error.kind == ErrorKind.SESSION_EXPIRED -> DetailWriteState()
                            kind == DetailWrite.DELETE && result.error.kind == ErrorKind.RESOURCE_GONE ->
                                DetailWriteState(done = DetailWriteDone(DetailWrite.DELETE, ResourceTarget.of(resource).name, alreadyGone = true))
                            else -> s.copy(running = null, error = result.error, errorAction = kind)
                        }
                    }
                }
            } finally {
                env.lock.release()
            }
        }
    }

    fun consumeDone() {
        _state.update { if (it.done != null) it.copy(done = null) else it }
    }

    fun dismissError() {
        _state.update { if (it.busy) it else it.copy(error = null, errorAction = null, originBlocked = false) }
    }

    /** Saiu do Detalhe: fecha folhas, confirmações e erro (nada em andamento). */
    fun discard() {
        _state.update { if (it.busy || it.done != null) it else DetailWriteState() }
    }

    override fun onCleared() {
        _state.value = DetailWriteState()
    }
}
