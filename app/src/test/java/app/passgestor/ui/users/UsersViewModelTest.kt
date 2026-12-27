package app.passgestor.ui.users

import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.sampleUsers
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.security.VaultResult
import app.passgestor.ui.main.WritesViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Aba Usuários (F1-06 adaptado à Fase 2): o ViewModel só guarda busca e filtro; a lista vem do
 * MainRepository (carga, atualizar e sessão expirada são testados lá, na rodada seguinte).
 * Usuários fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

    // ------------------------------------------------------------ modo de alterações (C11)

    /**
     * Substitui `gatewaySemEscrita` (Fase 2): o gateway agora tem escrita (contrato 7.1), mas com
     * "Permitir alterações" desligado nenhuma escrita chega ao núcleo. Busca, atalhos e filtro
     * avançado não falam com o gateway; o interruptor começa desligado e só `Ok` da biometria
     * pede `setReadOnly(false)`.
     */
    @Test
    fun modoDesligadoNenhumaEscritaChegaAoNucleo() = runTest {
        val fake = FakePassboltGateway().apply { forceLoggedIn(); users = sampleUsers() }
        val writes = WritesViewModel(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        assertFalse("desligado ao entrar (F3-08 item 1)", writes.enabled.value)

        // Tudo o que a aba Usuários faz com o modo desligado.
        exerciseUsersViewModel()

        // Ligar sem confirmar a biometria: continua desligado e o núcleo nem é chamado.
        for (r in listOf(VaultResult.Cancelled, VaultResult.Error, VaultResult.TooManyFailures, VaultResult.LockedOut, VaultResult.NoAccount)) {
            writes.enable { r }
            advanceUntilIdle()
            writes.consumeNotice()
            assertFalse("$r", writes.enabled.value)
        }

        assertTrue("nenhuma escrita chegou ao núcleo: ${fake.calls}", fake.writeAttempts.isEmpty())
        assertTrue(fake.writes.isEmpty())
        assertFalse("setReadOnly(false) nunca pedido", false in fake.readOnlyRequests)
        assertTrue("núcleo continua em somente leitura", fake.readOnly)
    }

    /** Trava final (C11): se mesmo assim uma escrita for chamada, o núcleo recusa com READ_ONLY e nada muda. */
    @Test
    fun nucleoEmSomenteLeituraRecusaCadaEscrita() = runTest {
        val fake = FakePassboltGateway().apply { forceLoggedIn() }
        val ops: List<Pair<String, suspend () -> Unit>> = listOf(
            "inviteUser" to { fake.inviteUser("novo@example.com", "Novo", "Teste", "user") },
            "updateUser" to { fake.updateUser("id-bruno", "Bruno", "Lima", "admin") },
            "suspendUser" to { fake.suspendUser("id-bruno") },
            "reactivateUser" to { fake.reactivateUser("id-diego") },
            "resendInvite" to { fake.resendInvite("id-carla") },
            "resetMfa" to { fake.resetMfa("id-bruno") },
        )
        assertEquals(FakePassboltGateway.WRITE_OPS, ops.map { it.first }.toSet())
        for ((name, op) in ops) {
            val e = try {
                op(); null
            } catch (e: CoreException) {
                e
            }
            assertEquals(name, ErrorKind.READ_ONLY, e?.kind)
        }
        assertTrue("nenhuma escrita passou do somente leitura", fake.writes.isEmpty())
    }

    /**
     * Substitui `viewModelNaoTemAcaoDeEscrita` (Fase 2): o UsersViewModel ganhou o filtro
     * avançado (F3-12), mas continua sem gateway e sem ação de escrita; as escritas ficam nos
     * ViewModels das telas de ação, que só aparecem com o modo ligado.
     */
    @Test
    fun usersViewModelSemGatewayNemAcaoDeEscrita() {
        val cls = UsersViewModel::class.java
        val gatewayParams = cls.declaredConstructors.flatMap { it.parameterTypes.toList() }
            .filter { PassboltGateway::class.java.isAssignableFrom(it) }
        assertTrue("construtor sem gateway", gatewayParams.isEmpty())
        val gatewayFields = cls.declaredFields.filter { PassboltGateway::class.java.isAssignableFrom(it.type) }
        assertTrue("sem campo de gateway", gatewayFields.isEmpty())

        val writeWords = listOf("invite", "update", "suspend", "reactivate", "resend", "reset", "readonly", "delete", "save", "submit")
        val public = cls.declaredMethods
            .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
        val offending = public.filter { n -> writeWords.any { n.lowercase().contains(it) } }
        assertTrue("métodos de escrita no UsersViewModel: $offending", offending.isEmpty())
        assertTrue("filtro avançado presente (F3-12)", "applyFilters" in public && "clearFilters" in public)
    }

    /** Usa cada operação pública do ViewModel (busca, atalhos, sheet de filtros). */
    private fun exerciseUsersViewModel() {
        vm.onQueryChange("ana")
        vm.onFilterChange(UserFilter.ADMINS)
        vm.openWith(UserFilter.PENDING)
        vm.openFilters()
        vm.onDraftChange(UserFilters())
        vm.applyFilters()
        vm.openFilters()
        vm.dismissFilters()
        vm.clearFilters()
        vm.visible(users, null)
        vm.previewCount(users, emptyList())
    }
}
