package app.passgestor.ui.codes

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.Resource
import app.passgestor.data.TotpCode
import app.passgestor.data.classify
import app.passgestor.ui.UiError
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
 * Estado da aba Códigos. Só memória (C19): nunca vai para `rememberSaveable`, Bundle ou log.
 * - [codes]: último resultado de `totpCodes()` por id de item.
 * - [loading]: busca em andamento; [error]: falha geral (C2/C3/C4), sem códigos velhos na tela.
 */
@Immutable
data class CodesState(
    val query: String = "",
    val codes: Map<String, TotpCode> = emptyMap(),
    val loading: Boolean = false,
    val error: UiError? = null,
) {
    override fun toString() =
        "CodesState(query=${query.length} chars, codes=${codes.size}, loading=$loading, error=${error?.kind})"
}

/**
 * Aba Códigos (F4-11, F4-13). Chama `gateway.totpCodes()` ao abrir a aba (com a carga de C17 já
 * na memória) e de novo quando algum código troca de período ([onRollover]). O núcleo guarda os
 * segredos TOTP na memória da sessão: buscar a cada período não vai à rede.
 *
 * - `SESSION_EXPIRED` → [onSessionExpired] (o repositório apaga tudo, C20).
 * - `RESOURCE_GONE` numa linha → [onResourceGone] uma vez por item (a lista recarrega, C21).
 * - Busca já em andamento: o pedido fica pendente e roda uma vez ao terminar.
 * - Resposta que atravessou a troca de período: busca de novo uma vez (código pode estar velho).
 */
class CodesViewModel(
    private val gateway: PassboltGateway,
    private val onSessionExpired: () -> Unit,
    private val onResourceGone: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(CodesState())
    val state: StateFlow<CodesState> = _state.asStateFlow()

    private var job: Job? = null
    private var pending = false
    private var hasTotpItems = false
    private val reportedGone = mutableSetOf<String>()

    /**
     * A aba apareceu ou a carga de itens mudou. [resources] null: lista ainda não veio (nada a
     * calcular). Sem itens com TOTP, não chama o núcleo (estado vazio).
     */
    fun open(resources: List<Resource>?) {
        if (resources == null) return
        hasTotpItems = resources.any { it.hasTotp }
        if (!hasTotpItems) {
            job?.cancel()
            job = null
            pending = false
            _state.update { it.copy(codes = emptyMap(), loading = false, error = null) }
            return
        }
        fetch()
    }

    /** Algum código visível zerou a contagem (TotpCodeView). */
    fun onRollover() {
        if (hasTotpItems) fetch()
    }

    /** "Tentar novamente" do erro geral e puxar para atualizar. */
    fun retry() {
        if (hasTotpItems) fetch()
    }

    fun onQueryChange(query: String) {
        _state.update { it.copy(query = query) }
    }

    private fun fetch(again: Boolean = false) {
        if (job?.isActive == true) {
            pending = true
            return
        }
        pending = false
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            val start = clock()
            try {
                val list = gateway.totpCodes()
                val end = clock()
                _state.update { it.copy(codes = list.associateBy(TotpCode::id), loading = false, error = null) }
                val gone = list.filter { it.error == ErrorKind.RESOURCE_GONE }.map { it.id }.filter { it !in reportedGone }
                if (gone.isNotEmpty()) {
                    reportedGone += gone
                    onResourceGone()
                }
                val stale = !again && crossedPeriod(list, start, end)
                if (pending || stale) {
                    job = null
                    fetch(again = stale)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pending = false
                val error = UiError.from(classify(e))
                // Erro: nenhum código anterior fica na tela como se fosse atual (F4-13 item 1).
                _state.update { it.copy(codes = emptyMap(), loading = false, error = error.takeIf { error.kind != ErrorKind.SESSION_EXPIRED }) }
                if (error.kind == ErrorKind.SESSION_EXPIRED) onSessionExpired()
            }
        }
    }

    override fun onCleared() {
        job?.cancel()
        _state.value = CodesState()
    }
}
