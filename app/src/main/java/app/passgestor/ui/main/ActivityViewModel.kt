package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityLog
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** O que a tela usa do [ActivityLog] (só leitura). Substituível nos testes. */
fun interface ActivitySource {
    suspend fun list(): List<ActivityEntry>
}

fun ActivityLog.asSource(): ActivitySource = ActivitySource { this@asSource.list() }

/** Resultado da exportação, mostrado uma vez (snackbar) e consumido. */
sealed interface ExportResult {
    data class Saved(val lines: Int) : ExportResult
    data object Failed : ExportResult
}

@Immutable
data class ActivityUiState(
    /** Mais recentes primeiro, já sem as vencidas. */
    val entries: List<ActivityEntry> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val loaded: Boolean = false,
    /** Aviso "O arquivo terá nomes e e-mails..." aberto (F3-05 item 13). */
    val confirmingExport: Boolean = false,
    val exporting: Boolean = false,
    val exportResult: ExportResult? = null,
) {
    /** "Atividade recente" do Painel (F3-05 item 10). */
    val recent: List<ActivityEntry> get() = entries.take(RECENT_COUNT)

    /** "Exportar CSV" desabilitado com a lista vazia ou durante uma operação. */
    val canExport: Boolean get() = entries.isNotEmpty() && !exporting && !loading && !refreshing

    companion object {
        const val RECENT_COUNT = 3
    }
}

/**
 * Aba Atividade e "Atividade recente" do Painel (F3-05). Só lê o registro local: funciona
 * com "Permitir alterações" desligado e sem VPN.
 *
 * @param scope teste: escopo com o dispatcher de teste.
 * @param io onde o CSV é montado e gravado (teste: o dispatcher de teste).
 */
class ActivityViewModel(
    private val source: ActivitySource,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel(scope) {

    private val _state = MutableStateFlow(ActivityUiState())
    val state: StateFlow<ActivityUiState> = _state.asStateFlow()

    /** Fim da área logada: solta as entradas lidas. */
    override fun onCleared() {
        _state.value = ActivityUiState()
    }

    /** Ao mostrar a aba ou o Painel: lê de novo (ações novas chegam a qualquer momento). */
    fun open() {
        if (_state.value.loaded) refresh() else read(first = true)
    }

    fun refresh() {
        read(first = false)
    }

    /** "Exportar CSV": abre o aviso antes do seletor. Lista vazia: nada. */
    fun askExport() {
        if (!_state.value.canExport) return
        _state.update { it.copy(confirmingExport = true) }
    }

    fun dismissExport() {
        _state.update { it.copy(confirmingExport = false) }
    }

    /** "Continuar" no aviso: fecha o aviso; true se a tela deve abrir o seletor. */
    fun confirmExport(): Boolean {
        val s = _state.value
        if (!s.confirmingExport) return false
        _state.update { it.copy(confirmingExport = false) }
        return s.canExport
    }

    /**
     * Arquivo escolhido no seletor: monta o CSV ([encode]) e grava ([write]) fora da thread
     * principal. Cancelar o seletor não chama isto (nada é gravado).
     */
    fun export(encode: (List<ActivityEntry>) -> ByteArray, write: suspend (ByteArray) -> Unit) {
        val s = _state.value
        if (s.exporting || s.entries.isEmpty()) return
        val entries = s.entries
        _state.update { it.copy(exporting = true, exportResult = null) }
        viewModelScope.launch {
            val result = try {
                withContext(io) {
                    val bytes = encode(entries)
                    try {
                        write(bytes)
                    } finally {
                        bytes.fill(0)
                    }
                }
                ExportResult.Saved(entries.size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ExportResult.Failed
            }
            _state.update { it.copy(exporting = false, exportResult = result) }
        }
    }

    fun consumeExportResult() {
        _state.update { it.copy(exportResult = null) }
    }

    private fun read(first: Boolean) {
        val s = _state.value
        if (s.loading || s.refreshing || s.exporting) return
        _state.update { if (first) it.copy(loading = true) else it.copy(refreshing = true) }
        viewModelScope.launch {
            val entries = try {
                source.list()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // o ActivityLog já devolve vazio em falha de leitura; por garantia mantém o que tinha
            }
            _state.update {
                it.copy(entries = entries ?: it.entries, loading = false, refreshing = false, loaded = true)
            }
        }
    }
}
