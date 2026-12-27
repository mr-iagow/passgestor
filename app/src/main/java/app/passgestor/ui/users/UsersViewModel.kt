package app.passgestor.ui.users

import androidx.lifecycle.ViewModel
import app.passgestor.data.Group
import app.passgestor.data.User
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * O que a tela Usuários pede ao filtro avançado (F3-12). O [UsersViewModel] implementa;
 * [None] serve a previews e a quem ainda não liga o filtro.
 */
interface UserFilterActions {
    /** Abre o sheet "Filtros" com o filtro aplicado como rascunho. */
    fun openFilters()

    /** Mudança no sheet (só o rascunho; a lista não muda até [applyFilters]). */
    fun onDraftChange(draft: UserFilters)

    /** "Aplicar (N)": o rascunho vira o filtro e o sheet fecha. */
    fun applyFilters()

    /** Fechar arrastando ou "Voltar": descarta o rascunho. */
    fun dismissFilters()

    /** "x" de um chip: tira o critério inteiro. */
    fun clearCriterion(criterion: FilterCriterion)

    /** "Limpar tudo" / "Limpar filtros": volta à lista completa (a busca fica). */
    fun clearFilters()

    /** Relógio de "mais de N dias" (o [UsersViewModel] usa o injetado). */
    fun now(): Instant = Instant.now()

    object None : UserFilterActions {
        override fun openFilters() = Unit
        override fun onDraftChange(draft: UserFilters) = Unit
        override fun applyFilters() = Unit
        override fun dismissFilters() = Unit
        override fun clearCriterion(criterion: FilterCriterion) = Unit
        override fun clearFilters() = Unit
    }
}

/**
 * Busca, atalhos e filtro avançado da aba Usuários. A lista vem do
 * [app.passgestor.ui.main.MainRepository], compartilhada com o Painel.
 * Vive no escopo do MainShell: some no bloqueio e no logoff; nada é gravado no aparelho.
 *
 * @param clock relógio de "mais de N dias" (testes passam um fixo).
 */
class UsersViewModel(
    private val clock: () -> Instant = { Instant.now() },
) : ViewModel(), UserFilterActions {

    private val _state = MutableStateFlow(UsersUiState())
    val state: StateFlow<UsersUiState> = _state.asStateFlow()

    /** Fim da área logada: solta a busca e os filtros. */
    override fun onCleared() {
        _state.value = UsersUiState()
    }

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    /** Atalho (Todos, Ativos, Pendentes, Suspensos, Admins): troca o filtro avançado inteiro. */
    fun onFilterChange(filter: UserFilter) {
        _state.update { it.copy(filters = filter.toFilters(), draft = null) }
    }

    /** Aberta pelo Painel ou pela Central de ações: aplica [filter] e limpa a busca. */
    fun openWith(filter: UserFilter) {
        _state.value = UsersUiState(filter = filter)
    }

    override fun openFilters() {
        _state.update { it.copy(draft = it.filters) }
    }

    override fun onDraftChange(draft: UserFilters) {
        _state.update { if (it.draft == null) it else it.copy(draft = draft) }
    }

    override fun applyFilters() {
        _state.update { s -> s.draft?.let { s.copy(filters = it, draft = null) } ?: s }
    }

    override fun dismissFilters() {
        _state.update { it.copy(draft = null) }
    }

    override fun clearCriterion(criterion: FilterCriterion) {
        _state.update { it.copy(filters = it.filters.without(criterion)) }
    }

    override fun clearFilters() {
        _state.update { it.copy(filters = UserFilters()) }
    }

    /** Lista visível com o filtro aplicado (mesma regra da tela). */
    fun visible(users: List<User>, groups: List<Group>?): List<User> =
        _state.value.let { filterUsers(users, it.query, it.filters, groups, clock()) }

    /** Prévia do "Aplicar (N)": resultados com o rascunho (e a busca atual). */
    fun previewCount(users: List<User>, groups: List<Group>?): Int =
        _state.value.let { s -> filterUsers(users, s.query, s.draft ?: s.filters, groups, clock()).size }

    /** Relógio usado pela tela (o mesmo dos testes). */
    override fun now(): Instant = clock()
}
