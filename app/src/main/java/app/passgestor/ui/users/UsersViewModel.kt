package app.passgestor.ui.users

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Busca e filtro da aba Usuários (somente leitura). A lista vem do
 * [app.passgestor.ui.main.MainRepository], compartilhada com o Painel.
 * Vive no escopo do MainShell: some no bloqueio e no logoff.
 */
class UsersViewModel : ViewModel() {

    private val _state = MutableStateFlow(UsersUiState())
    val state: StateFlow<UsersUiState> = _state.asStateFlow()

    /** Fim da área logada: solta a busca digitada. */
    override fun onCleared() {
        _state.value = UsersUiState()
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun onFilterChange(filter: UserFilter) {
        _state.update { it.copy(filter = filter) }
    }

    /** Aberta pelo Painel ou pela Central de ações: aplica [filter] e limpa a busca. */
    fun openWith(filter: UserFilter) {
        _state.value = UsersUiState(filter = filter)
    }
}
