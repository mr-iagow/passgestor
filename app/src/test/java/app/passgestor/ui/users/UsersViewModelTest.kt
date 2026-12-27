package app.passgestor.ui.users

import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway.Companion.sampleUsers
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Aba Usuários (F1-06 adaptado à Fase 2): o ViewModel só guarda busca e filtro; a lista vem do
 * MainRepository (carga, atualizar e sessão expirada são testados lá, na rodada seguinte).
 * Usuários fictícios (@example.com).
 */
class UsersViewModelTest {

    private var users: List<User> = sampleUsers()
    private val vm = UsersViewModel()

    /** O que a tela mostra: lista do repositório + estado do ViewModel. */
    private fun emails() = vm.state.value.let { s -> filterUsers(users, s.query, s.filter).map { it.email } }

    // ------------------------------------------------------------ estado

    @Test
    fun estadoInicial() {
        assertEquals(UsersUiState(query = "", filter = UserFilter.ALL), vm.state.value)
        assertEquals(5, emails().size)
    }

    @Test
    fun onQueryChangeEOnFilterChangeSaoIndependentes() {
        vm.onQueryChange("ana")
        vm.onFilterChange(UserFilter.ADMINS)
        assertEquals(UsersUiState("ana", UserFilter.ADMINS), vm.state.value)
        vm.onQueryChange("")
        assertEquals(UserFilter.ADMINS, vm.state.value.filter)
        vm.onFilterChange(UserFilter.ALL)
        assertEquals(UsersUiState(), vm.state.value)
    }

    @Test
    fun openWithAplicaFiltroELimpaBusca() {
        vm.onQueryChange("bruno")
        vm.onFilterChange(UserFilter.ADMINS)
        vm.openWith(UserFilter.PENDING)
        assertEquals(UsersUiState(query = "", filter = UserFilter.PENDING), vm.state.value)
        assertEquals(listOf("carla@example.com"), emails())
        vm.openWith(UserFilter.ALL)
        assertEquals(UsersUiState(), vm.state.value)
    }

    // ------------------------------------------------------------ filtros e busca

    @Test
    fun filtros() {
        vm.onFilterChange(UserFilter.PENDING)
        assertEquals(listOf("carla@example.com"), emails())
        vm.onFilterChange(UserFilter.SUSPENDED)
        assertEquals(listOf("diego@example.com"), emails())
        vm.onFilterChange(UserFilter.ADMINS)
        assertEquals(listOf("ana@example.com"), emails())
        vm.onFilterChange(UserFilter.ACTIVE)
        assertEquals(listOf("ana@example.com", "bruno@example.com", "semnome@example.com"), emails())
        vm.onFilterChange(UserFilter.ALL)
        assertEquals(5, emails().size)
        assertEquals("contagem não muda com filtro", 5, countUsers(users).all)
    }

    @Test
    fun buscaPorNomeEEmailSemMaiusculasNemAcentos() {
        users = sampleUsers() + user("joao@example.com", "João", "Conceição") +
            user("MARIA.X@EXAMPLE.COM", "Maria", "Xavier")

        vm.onQueryChange("joao")
        assertEquals("sem acento acha com acento", listOf("joao@example.com"), emails())
        vm.onQueryChange("JOÃO")
        assertEquals(listOf("joao@example.com"), emails())
        vm.onQueryChange("conceicao")
        assertEquals("sobrenome", listOf("joao@example.com"), emails())
        vm.onQueryChange("joão conceição")
        assertEquals("nome completo", listOf("joao@example.com"), emails())
        vm.onQueryChange("maria.x@example")
        assertEquals("e-mail sem diferenciar maiúsculas", listOf("MARIA.X@EXAMPLE.COM"), emails())
        vm.onQueryChange("  bruno  ")
        assertEquals("espaços ignorados", listOf("bruno@example.com"), emails())
        assertEquals("busca guardada como digitada", "  bruno  ", vm.state.value.query)
        vm.onQueryChange("ninguem-assim")
        assertTrue(emails().isEmpty())
        vm.onQueryChange("")
        assertEquals(7, emails().size)
        assertEquals("busca não muda contagem", 7, countUsers(users).all)
    }

    @Test
    fun buscaComFiltro() {
        vm.onQueryChange("example.com")
        vm.onFilterChange(UserFilter.SUSPENDED)
        assertEquals(listOf("diego@example.com"), emails())
        vm.onQueryChange("ana")
        assertTrue(emails().isEmpty())
    }

    @Test
    fun usuarioSemNomeBuscadoPeloEmail() {
        vm.onQueryChange("semnome")
        assertEquals(listOf("semnome@example.com"), emails())
    }

    @Test
    fun listaVazia() {
        users = emptyList()
        vm.onQueryChange("ana")
        assertTrue(emails().isEmpty())
        assertEquals(UserCounts.EMPTY, countUsers(users))
    }

    @Test
    fun totalIgualAoDoServidor() {
        users = List(137) { user("u$it@example.com") }
        assertEquals(137, countUsers(users).all)
        assertEquals(137, emails().size)
    }

    // ------------------------------------------------------------ funções puras

    @Test
    fun countUsersEFilterUsersPuros() {
        val list = listOf(
            user("a@example.com", role = "admin", status = UserStatus.PENDING),
            user("b@example.com", role = "admin", status = UserStatus.SUSPENDED),
            user("c@example.com"),
        )
        assertEquals(UserCounts(all = 3, active = 1, pending = 1, suspended = 1, admins = 2), countUsers(list))
        assertEquals(2, filterUsers(list, "", UserFilter.ADMINS).size)
        assertEquals(listOf("b@example.com"), filterUsers(list, "B@", UserFilter.ADMINS).map { it.email })
        assertEquals(listOf("c@example.com"), filterUsers(list, "", UserFilter.ACTIVE).map { it.email })
    }

    @Test
    fun countsOfCadaFiltro() {
        val c = countUsers(sampleUsers())
        assertEquals(UserCounts(all = 5, active = 3, pending = 1, suspended = 1, admins = 1), c)
        assertEquals(5, c.of(UserFilter.ALL))
        assertEquals(3, c.of(UserFilter.ACTIVE))
        assertEquals(1, c.of(UserFilter.PENDING))
        assertEquals(1, c.of(UserFilter.SUSPENDED))
        assertEquals(1, c.of(UserFilter.ADMINS))
        // Contagem de cada filtro bate com a lista filtrada.
        UserFilter.entries.forEach { f ->
            assertEquals(f.name, c.of(f), filterUsers(sampleUsers(), "", f).size)
        }
    }

    @Test
    fun isSelfSoComIdIgual() {
        val ana = user("ana@example.com", id = "u-ana")
        assertTrue(isSelf(ana, "u-ana"))
        assertFalse(isSelf(ana, "u-bruno"))
        assertFalse(isSelf(ana, null))
        assertFalse(isSelf(ana, ""))
        assertFalse("id vazio não casa com meId vazio", isSelf(user("x@example.com", id = ""), ""))
    }

    @Test
    fun normalizeForSearch() {
        assertEquals("joao conceicao", normalizeForSearch("João Conceição"))
        assertEquals("aeiou c n", normalizeForSearch("ÁÉÍÓÚ Ç Ñ"))
        assertEquals("maria.x@example.com", normalizeForSearch("MARIA.X@EXAMPLE.COM"))
        assertEquals("", normalizeForSearch(""))
    }

    // ------------------------------------------------------------ somente leitura

    @Test
    fun gatewaySemEscrita() {
        val methods = PassboltGateway::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(
            setOf("prepare", "login", "listUsers", "me", "listGroups", "healthCheck", "drainCalls", "logout", "clear"),
            methods,
        )
    }

    @Test
    fun viewModelNaoTemAcaoDeEscrita() {
        val public = UsersViewModel::class.java.declaredMethods
            .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
            .filterNot { it.startsWith("get") }
            .toSet()
        assertEquals(setOf("onQueryChange", "onFilterChange", "openWith"), public)
    }
}
