package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Lista aberta no sheet de filtro: grupos ou árvore de pastas (F4-07 itens 3 e 4). */
enum class FilterPicker { GROUP, FOLDER }

/**
 * Estado da aba Senhas que não vem do servidor: busca, filtro, pasta atual e sheet aberto.
 * Só memória (C17, C19): nada vai para `rememberSaveable`/Bundle; `toString` sem a busca.
 */
@Immutable
data class PasswordsUiState(
    val query: String = "",
    val filter: PasswordFilter = PasswordFilter.All,
    /** Pasta aberta na navegação ("" = raiz). */
    val folderId: String = "",
    val picker: FilterPicker? = null,
) {
    override fun toString() = "PasswordsUiState(query=${query.length} chars, filter=$filter, folder=${folderId.isNotEmpty()}, picker=$picker)"
}

/**
 * Busca, filtro e pasta da aba Senhas (F4-06, F4-07). Os itens vêm do
 * [app.passgestor.ui.main.MainRepository] (mesma carga da aba Códigos). Vive no store do
 * MainShell: mantido ao trocar de aba, some no bloqueio e no logoff.
 */
class PasswordsViewModel : ViewModel() {

    private val _state = MutableStateFlow(PasswordsUiState())
    val state: StateFlow<PasswordsUiState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = PasswordsUiState()
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    /** Um filtro de cada vez; escolher fecha o sheet. */
    fun onFilterChange(filter: PasswordFilter) {
        _state.update { it.copy(filter = filter, picker = null) }
    }

    /** "x" do chip do filtro ativo: volta a Todas (F4-07 item 5). */
    fun clearFilter() = onFilterChange(PasswordFilter.All)

    fun openPicker(picker: FilterPicker) {
        _state.update { it.copy(picker = picker) }
    }

    fun dismissPicker() {
        _state.update { it.copy(picker = null) }
    }

    /** Tocar numa pasta da navegação. */
    fun openFolder(folderId: String) {
        _state.update { it.copy(folderId = folderId) }
    }

    /** Toque na trilha: sobe até [folderId] ("" = raiz). */
    fun openCrumb(folderId: String) = openFolder(folderId)

    /** "Voltar" dentro de uma pasta: sobe um nível (F4-06 item 4). */
    fun goUp(tree: FolderTree) {
        _state.update { s ->
            val parent = tree.folder(s.folderId)?.let(tree::parentOf).orEmpty()
            s.copy(folderId = parent)
        }
    }
}
