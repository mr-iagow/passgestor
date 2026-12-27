package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.security.CallEntry
import app.passgestor.security.CallLog
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** O que a tela usa do [CallLog] (só leitura e apagar). Substituível nos testes. */
interface CallLogSource {
    suspend fun list(): List<CallEntry>
    suspend fun clear()
}

fun CallLog.asSource(): CallLogSource = object : CallLogSource {
    override suspend fun list() = this@asSource.list()
    override suspend fun clear() = this@asSource.clear()
}

@Immutable
data class CallLogUiState(
    /** Mais recentes primeiro, já sem as vencidas. */
    val entries: List<CallEntry> = emptyList(),
    val onlyErrors: Boolean = false,
    /** Primeira leitura. */
    val loading: Boolean = false,
    /** Puxar para atualizar. */
    val refreshing: Boolean = false,
    val loaded: Boolean = false,
    /** Falha ao ler o registro local (raro: o CallLog descarta registro ilegível). */
    val failed: Boolean = false,
    /** Confirmação "Apagar as N entradas..." aberta. */
    val confirmingClear: Boolean = false,
    val clearing: Boolean = false,
) {
    val errorCount: Int get() = entries.count(::isErrorCall)
    val visible: List<CallEntry> get() = filterCalls(entries, onlyErrors)

    /** "Apagar registro" desabilitado com a lista vazia ou durante uma operação (F2-17 item 16). */
    val canClear: Boolean get() = entries.isNotEmpty() && !clearing && !loading && !refreshing
}

/**
 * Registro de chamadas à API (F2-17). Só lê o registro local: não chama o servidor.
 *
 * @param scope teste: passe um escopo com o dispatcher de teste. O [CallLog] já roda em IO.
 */
class CallLogViewModel(
    private val source: CallLogSource,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(CallLogUiState())
    val state: StateFlow<CallLogUiState> = _state.asStateFlow()

    /** Fim da área logada: solta as entradas lidas. */
    override fun onCleared() {
        _state.value = CallLogUiState()
    }

    /** Ao abrir a tela: lê o registro (de novo, se já leu: chegam chamadas novas a todo momento). */
    fun open() {
        if (_state.value.loaded) refresh() else read(first = true)
    }

    /** Puxar para atualizar. */
    fun refresh() {
        read(first = false)
    }

    fun setOnlyErrors(value: Boolean) {
        _state.update { it.copy(onlyErrors = value) }
    }

    /** Abre a confirmação; não faz nada com a lista vazia. */
    fun askClear() {
        if (!_state.value.canClear) return
        _state.update { it.copy(confirmingClear = true) }
    }

    fun dismissClear() {
        _state.update { it.copy(confirmingClear = false) }
    }

    /** "Apagar" na confirmação. */
    fun confirmClear() {
        val s = _state.value
        if (!s.confirmingClear || s.clearing) return
        _state.update { it.copy(confirmingClear = false, clearing = true) }
        viewModelScope.launch {
            try {
                source.clear()
                _state.update { it.copy(entries = emptyList(), clearing = false, failed = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(clearing = false, failed = true) }
            }
        }
    }

    private fun read(first: Boolean) {
        val s = _state.value
        if (s.loading || s.refreshing || s.clearing) return
        _state.update { if (first) it.copy(loading = true, failed = false) else it.copy(refreshing = true, failed = false) }
        viewModelScope.launch {
            try {
                val entries = source.list()
                _state.update { it.copy(entries = entries, loading = false, refreshing = false, loaded = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, refreshing = false, loaded = true, failed = true) }
            }
        }
    }
}
