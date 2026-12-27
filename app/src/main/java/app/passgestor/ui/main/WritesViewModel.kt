package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.classify
import app.passgestor.security.VaultResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Mensagem curta de "Permitir alterações" (F3-08 item 2), mostrada uma vez e consumida. */
enum class WritesNotice {
    /** TooManyFailures / LockedOut. */
    TOO_MANY_ATTEMPTS,

    /** Error do prompt. */
    BIOMETRIC_ERROR,

    /** NoAccount (cofre sumiu): mesmo texto do interruptor desabilitado (item 4). */
    NO_BIOMETRIC,

    /** setReadOnly(false) falhou (raro: é local ao núcleo). */
    ENABLE_FAILED,

    /** setReadOnly(true) falhou: a tela já está em somente leitura. */
    DISABLE_FAILED,
}

@Immutable
data class WritesUiState(
    val enabled: Boolean = false,
    /** Prompt aberto ou setReadOnly em andamento: interruptor e botões desabilitados (C1). */
    val busy: Boolean = false,
    val notice: WritesNotice? = null,
    /** Biometria trocada: o cofre foi apagado; a tela avisa e leva a "Configurar este aparelho". */
    val invalidated: Boolean = false,
    /** SESSION_EXPIRED no setReadOnly: o MainShell vai ao Desbloqueio (C5). */
    val sessionExpired: Boolean = false,
)

/**
 * "Permitir alterações" (F3-08). Vive no store do MainShell: some em qualquer bloqueio, sessão
 * expirada ou logoff, e a sessão nova do núcleo já começa em somente leitura. Nada é gravado.
 *
 * @param scope teste: escopo com o dispatcher de teste. O gateway já roda fora da thread principal.
 */
class WritesViewModel(
    private val gateway: PassboltGateway,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(WritesUiState())
    val state: StateFlow<WritesUiState> = _state.asStateFlow()

    private val _enabled = MutableStateFlow(false)

    /** Alterações permitidas: as telas mostram as ações de escrita (C11). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    override fun onCleared() {
        set(enabled = false)
    }

    /**
     * Ligar: [confirm] abre o prompt biométrico (Vault.confirmWrites). Só com `Ok` chama
     * `setReadOnly(false)`; os demais resultados deixam desligado.
     */
    fun enable(confirm: suspend () -> VaultResult<Unit>) {
        val s = _state.value
        if (s.busy || s.enabled || s.invalidated || s.sessionExpired) return
        _state.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            val result = try {
                confirm()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                VaultResult.Error
            }
            when (result) {
                is VaultResult.Ok -> try {
                    gateway.setReadOnly(false)
                    set(enabled = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Por garantia: o núcleo fica como estava (somente leitura) e a tela também.
                    fail(e, WritesNotice.ENABLE_FAILED)
                }
                VaultResult.Cancelled -> Unit
                VaultResult.TooManyFailures, VaultResult.LockedOut -> notice(WritesNotice.TOO_MANY_ATTEMPTS)
                VaultResult.Invalidated -> _state.update { it.copy(invalidated = true) }
                VaultResult.NoAccount -> notice(WritesNotice.NO_BIOMETRIC)
                VaultResult.Error -> notice(WritesNotice.BIOMETRIC_ERROR)
            }
            _state.update { it.copy(busy = false) }
        }
    }

    /** Desligar (F3-08 item 5): sem biometria; as ações somem na hora e o núcleo volta a somente leitura. */
    fun disable() {
        val s = _state.value
        if (!s.enabled) return
        set(enabled = false)
        _state.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            try {
                gateway.setReadOnly(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e, WritesNotice.DISABLE_FAILED)
            }
            _state.update { it.copy(busy = false) }
        }
    }

    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }

    private fun fail(e: Exception, otherwise: WritesNotice) {
        if (classify(e).kind == ErrorKind.SESSION_EXPIRED) {
            set(enabled = false)
            _state.update { it.copy(sessionExpired = true) }
        } else {
            notice(otherwise)
        }
    }

    private fun notice(n: WritesNotice) {
        _state.update { it.copy(notice = n) }
    }

    private fun set(enabled: Boolean) {
        _enabled.value = enabled
        _state.update { it.copy(enabled = enabled) }
    }
}
