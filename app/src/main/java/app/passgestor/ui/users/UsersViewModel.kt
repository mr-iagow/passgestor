package app.passgestor.ui.users

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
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
 * Lista de usuários (somente leitura).
 *
 * @param scope escopo do ViewModel (teste: passe um escopo com o dispatcher de teste).
 */
class UsersViewModel(
    private val gateway: PassboltGateway,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(UsersUiState())
    val state: StateFlow<UsersUiState> = _state.asStateFlow()

    private var job: Job? = null

    /** Começa a lista de um login. Chamar de novo com o mesmo [sessionId] não faz nada. */
    fun start(sessionId: Long) {
        if (sessionId == _state.value.sessionId) return
        job?.cancel()
        _state.value = UsersUiState(sessionId = sessionId, loading = true)
        load()
    }

    /** Puxar para atualizar. */
    fun refresh() {
        val s = _state.value
        if (s.busy) return
        _state.update { it.copy(refreshing = true, error = null) }
        load()
    }

    /** "Tentar novamente" depois de um erro. */
    fun retry() {
        val s = _state.value
        if (s.busy) return
        _state.update {
            it.copy(loading = it.users.isEmpty(), refreshing = it.users.isNotEmpty(), error = null)
        }
        load()
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun onFilterChange(filter: UserFilter) {
        _state.update { it.copy(filter = filter) }
    }

    /** Encerra a sessão no servidor e descarta tudo; termina com [UsersExit.LOGGED_OUT]. */
    fun logout() {
        val s = _state.value
        if (s.loggingOut || s.sessionId == UsersUiState.NO_SESSION) return
        job?.cancel()
        _state.update { it.copy(loggingOut = true, loading = false, refreshing = false) }
        job = viewModelScope.launch {
            try {
                gateway.logout()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Sair sempre funciona localmente.
            }
            _state.value = UsersUiState(sessionId = s.sessionId, exit = UsersExit.LOGGED_OUT)
        }
    }

    /** Depois que a tela tratou [UsersUiState.exit]: limpa a lista da memória. */
    fun reset() {
        job?.cancel()
        _state.value = UsersUiState()
    }

    private val UsersUiState.busy: Boolean
        get() = loading || refreshing || loggingOut || exit != null || sessionId == UsersUiState.NO_SESSION

    private fun load() {
        val sessionId = _state.value.sessionId
        job = viewModelScope.launch {
            try {
                val users = gateway.listUsers()
                if (_state.value.sessionId != sessionId) return@launch
                _state.update {
                    it.copy(users = users, loaded = true, loading = false, refreshing = false, error = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.sessionId != sessionId) return@launch
                val error = UiError.from(classify(e))
                if (error.kind == ErrorKind.SESSION_EXPIRED) {
                    gateway.clear()
                    _state.value = UsersUiState(sessionId = sessionId, exit = UsersExit.SESSION_EXPIRED)
                } else {
                    _state.update { it.copy(loading = false, refreshing = false, error = error) }
                }
            }
        }
    }
}
