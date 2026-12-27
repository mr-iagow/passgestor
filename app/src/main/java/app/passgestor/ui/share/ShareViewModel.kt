package app.passgestor.ui.share

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.PermissionLevel
import app.passgestor.data.ShareSimulation
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.ResourceActivity
import app.passgestor.ui.UiError
import app.passgestor.ui.passwords.PasswordWriteEnv
import app.passgestor.ui.passwords.ResourceTarget
import app.passgestor.ui.passwords.WriteResult
import app.passgestor.ui.passwords.runPasswordWrite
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

/**
 * O que "Compartilhar" precisa, montado pela tela a cada composição (muda com a tela). [env] é o
 * mesmo das outras escritas de senha (dev-android A): trava global de uma escrita por vez, C28,
 * atividade e C26 por `runPasswordWrite`.
 */
class ShareDeps(
    val env: PasswordWriteEnv,
    /** Nome do item no momento da ação (atividade); "" se ilegível. */
    val resourceName: String,
    val onResourceGone: () -> Unit,
) {
    val gateway: PassboltGateway get() = env.gateway
    val selfId: String? get() = env.actor?.id
    val onSessionExpired: () -> Unit get() = env.onSessionExpired
    val refreshPasswords: () -> Unit get() = env.refreshPasswords
}

enum class SharePhase {
    /** Rascunho: mudar nível, remover, acrescentar (F5-05 itens 1 a 3). */
    DRAFT,

    /** Resumo da simulação: quem ganha e quem perde acesso (item 4). */
    REVIEW,
}

@Immutable
data class ShareUiState(
    val loading: Boolean = false,
    /** Erro ao ler "Quem tem acesso" (C2, C3); com "Tentar novamente". */
    val loadError: UiError? = null,
    val loaded: Boolean = false,
    val rows: List<ShareRow> = emptyList(),
    /** Sem `me()` a própria linha não é reconhecível: nada editável. */
    val editable: Boolean = false,
    val phase: SharePhase = SharePhase.DRAFT,
    val simulating: Boolean = false,
    val simulation: ShareSimulation? = null,
    val saving: Boolean = false,
    /** Erro da simulação ou da gravação, com a mensagem do servidor (C2) ou "Sem resposta" (C12). */
    val error: UiError? = null,
    /** [error] veio da gravação ("Sem resposta" diz que pode ter sido feita, C12). */
    val errorOnSave: Boolean = false,
    /** Sucesso: a tela mostra "Compartilhamento salvo." e volta ao Detalhe. */
    val done: Boolean = false,
) {
    val busy: Boolean get() = loading || simulating || saving
    val dirty: Boolean get() = rows.any { it.changed }
    val hasOwner: Boolean get() = hasOwner(rows)

    /** "Continuar": alguma mudança, pelo menos um dono, nada em andamento (F5-05 item 3). */
    val canContinue: Boolean
        get() = loaded && editable && phase == SharePhase.DRAFT && dirty && hasOwner && !busy && !done

    val canConfirm: Boolean
        get() = phase == SharePhase.REVIEW && simulation != null && dirty && hasOwner && !busy && !done
}

/**
 * "Compartilhar" de um item (F5-05, decisão 7). Vive no store do MainShell, uma instância por
 * item; a tela chama [reset] ao sair (nada fica para a próxima vez) e o bloqueio descarta tudo.
 * A simulação não grava nada nem atividade; a gravação grava uma entrada (C15, C28).
 *
 * @param scope teste: escopo com o dispatcher de teste. O gateway já roda fora da thread principal.
 */
class ShareViewModel(
    private val resourceId: String,
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(ShareUiState())
    val state: StateFlow<ShareUiState> = _state.asStateFlow()

    private var job: Job? = null

    override fun onCleared() {
        _state.value = ShareUiState()
    }

    /** Ao abrir a tela (uma vez) e em "Tentar novamente" ([force]). */
    fun load(deps: ShareDeps, force: Boolean = false) {
        val s = _state.value
        if (s.busy || (!force && (s.loaded || s.loadError != null))) return
        _state.update { it.copy(loading = true, loadError = null) }
        job = viewModelScope.launch {
            try {
                val perms = deps.gateway.resourcePermissions(resourceId)
                val self = deps.selfId
                _state.value = ShareUiState(
                    loaded = true,
                    rows = shareRowsOf(perms, self),
                    editable = canEditShare(self),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = classify(e)
                _state.update { it.copy(loading = false, loadError = UiError.from(err)) }
                afterError(deps, err.kind)
            }
        }
    }

    fun setLevel(key: ShareKey, level: PermissionLevel) = edit { setShareLevel(it, key, level) }
    fun remove(key: ShareKey) = edit { removeShareRow(it, key) }
    fun restore(key: ShareKey) = edit { restoreShareRow(it, key) }
    fun add(candidate: ShareCandidate) = edit { addShareRow(it, candidate) }

    private fun edit(f: (List<ShareRow>) -> List<ShareRow>) {
        _state.update {
            if (!it.editable || it.phase != SharePhase.DRAFT || it.busy || it.done) it
            else it.copy(rows = f(it.rows), error = null)
        }
    }

    /** "Continuar": `simulateShare` (C12; não grava nada) e abre o resumo. */
    fun review(deps: ShareDeps) {
        val s = _state.value
        if (!s.canContinue) return
        val changes = shareChanges(s.rows)
        _state.update { it.copy(simulating = true, error = null) }
        job = viewModelScope.launch {
            try {
                val sim = deps.gateway.simulateShare(resourceId, changes)
                _state.update { it.copy(simulating = false, simulation = sim, phase = SharePhase.REVIEW) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = classify(e)
                _state.update { it.copy(simulating = false, error = UiError.from(err), errorOnSave = false) }
                afterError(deps, err.kind)
            }
        }
    }

    /** "Voltar" do resumo: volta ao rascunho, nada gravado (F5-05 item 4). */
    fun backToDraft() {
        _state.update {
            if (it.phase != SharePhase.REVIEW || it.saving) it
            else it.copy(phase = SharePhase.DRAFT, simulation = null, error = null)
        }
    }

    /**
     * "Confirmar": `shareResource` grava tudo de uma vez (C12, uma chamada, sem repetição).
     * Confere o modo de alterações logo antes (C28): desligado, nada é chamado nem gravado.
     */
    fun confirm(deps: ShareDeps) {
        val s = _state.value
        if (!s.canConfirm) return
        if (!deps.env.enabled()) {
            _state.update { it.copy(error = UiError(ErrorKind.READ_ONLY), errorOnSave = true) }
            return
        }
        // C28: uma escrita de senha por vez em todo o app (outra em andamento: o botão já fica desabilitado).
        if (!deps.env.lock.tryAcquire()) return
        val changes = shareChanges(s.rows)
        val detail = ResourceActivity.shareDetail(shareActivityChanges(s.rows))
        val target = ResourceTarget(resourceId, deps.resourceName)
        _state.update { it.copy(saving = true, error = null) }
        job = viewModelScope.launch {
            val result = try {
                runPasswordWrite(deps.env, ActivityAction.RESOURCE_SHARE, { _: Unit? -> target }, detail, clock) {
                    deps.gateway.shareResource(resourceId, changes)
                    Unit
                }
            } finally {
                deps.env.lock.release()
            }
            val error = when (result) {
                is WriteResult.Ok -> {
                    _state.update { it.copy(saving = false, done = true) }
                    return@launch
                }
                is WriteResult.Failed -> result.error
                WriteResult.Refused -> UiError(ErrorKind.READ_ONLY)
            }
            _state.update { it.copy(saving = false, error = error, errorOnSave = true) }
            // runPasswordWrite já recarregou a lista (sem resposta, sem permissão, item sumido) e
            // tratou a sessão expirada; aqui só o item sumido no repositório.
            if (error.kind == ErrorKind.RESOURCE_GONE) runCatching { deps.onResourceGone() }
            // F5-05 item 7: recusa do servidor (o acesso pode ter mudado desde a simulação) ou
            // "sem resposta" (pode ter sido feito): o rascunho recomeça de "Quem tem acesso" atual.
            if (error.kind != ErrorKind.SESSION_EXPIRED && error.kind != ErrorKind.READ_ONLY) {
                reloadKeepingError(deps)
            }
        }
    }

    private suspend fun reloadKeepingError(deps: ShareDeps) {
        try {
            val perms = deps.gateway.resourcePermissions(resourceId)
            val self = deps.selfId
            _state.update {
                it.copy(
                    rows = shareRowsOf(perms, self),
                    editable = canEditShare(self),
                    phase = SharePhase.DRAFT,
                    simulation = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = classify(e)
            _state.update { it.copy(phase = SharePhase.DRAFT, simulation = null) }
            if (err.kind == ErrorKind.SESSION_EXPIRED) runCatching { deps.onSessionExpired() }
        }
    }

    /** C5/C20, C21, C23: sessão expirada, item sumido, sem permissão (recarrega a lista). */
    private fun afterError(deps: ShareDeps, kind: ErrorKind) {
        when (kind) {
            ErrorKind.SESSION_EXPIRED -> runCatching { deps.onSessionExpired() }
            ErrorKind.RESOURCE_GONE -> runCatching { deps.onResourceGone() }
            ErrorKind.PERMISSION_DENIED -> runCatching { deps.refreshPasswords() }
            else -> Unit
        }
    }

    /** A tela mostrou "Compartilhamento salvo." e voltou. */
    fun consumeDone() {
        _state.value = ShareUiState()
    }

    /** Saiu da tela ("Voltar" depois de descartar): nada do rascunho fica guardado. */
    fun reset() {
        if (_state.value.saving) return // a gravação termina e grava a atividade; a tela já saiu
        job?.cancel()
        _state.value = ShareUiState()
    }
}
