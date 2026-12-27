package app.passgestor.ui.users

import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.raw
import app.passgestor.fakes.FakePassboltGateway.Companion.sampleUsers
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F1-06 · Lista de usuários, com núcleo falso. Usuários fictícios (@example.com). */
@OptIn(ExperimentalCoroutinesApi::class)
class UsersViewModelTest {

    private val fake = FakePassboltGateway().apply {
        strict = false // a lista não depende do fluxo de login nestes testes
        users = sampleUsers()
    }

    /** Escopo no relógio do teste (`backgroundScope` não roda em `advanceUntilIdle`). */
    private fun TestScope.newVm() =
        UsersViewModel(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    private fun TestScope.started(): UsersViewModel {
        val vm = newVm()
        vm.start(1)
        advanceUntilIdle()
        return vm
    }

    private fun UsersViewModel.emails() = state.value.visibleUsers.map { it.email }

    // ------------------------------------------------------------ carga

    @Test
    fun carregaListaEContagens() = runTest {
        val vm = newVm()
        vm.start(1)
        assertTrue("primeira carga", vm.state.value.loading)
        assertFalse(vm.state.value.loaded)
        advanceUntilIdle()

        val s = vm.state.value
        assertFalse(s.loading)
        assertTrue(s.loaded)
        assertNull(s.error)
        assertEquals(sampleUsers(), s.users)
        assertEquals(UserCounts(all = 5, pending = 1, suspended = 1, admins = 1), s.counts)
        assertEquals(5, s.visibleUsers.size)
        assertEquals(1, fake.listUsersCalls)
    }

    @Test
    fun totalIgualAoDoServidor() = runTest {
        fake.users = List(137) { user("u$it@example.com") }
        val vm = started()
        assertEquals(137, vm.state.value.counts.all)
        assertEquals(137, vm.state.value.visibleUsers.size)
    }

    @Test
    fun listaVazia() = runTest {
        fake.users = emptyList()
        val vm = started()
        val s = vm.state.value
        assertTrue(s.loaded)
        assertFalse(s.loading)
        assertNull(s.error)
        assertTrue(s.users.isEmpty())
        assertTrue(s.visibleUsers.isEmpty())
        assertEquals(UserCounts(0, 0, 0, 0), s.counts)
    }

    @Test
    fun startComMesmoIdNaoRecarrega() = runTest {
        val vm = started()
        vm.onQueryChange("ana")
        vm.start(1)
        advanceUntilIdle()
        assertEquals(1, fake.listUsersCalls)
        assertEquals("ana", vm.state.value.query)
    }

    @Test
    fun startComNovoIdRecarregaDoZero() = runTest {
        val vm = started()
        vm.onQueryChange("ana")
        vm.onFilterChange(UserFilter.ADMINS)
        fake.users = listOf(user("novo@example.com"))
        vm.start(2)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(2, fake.listUsersCalls)
        assertEquals(2L, s.sessionId)
        assertEquals("", s.query)
        assertEquals(UserFilter.ALL, s.filter)
        assertEquals(listOf("novo@example.com"), vm.emails())
    }

    @Test
    fun respostaDeSessaoAntigaEhDescartada() = runTest {
        val vm = newVm()
        fake.gate = CompletableDeferred()
        vm.start(1)
        runCurrent()
        vm.start(2)
        fake.users = listOf(user("sessao2@example.com"))
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(2L, vm.state.value.sessionId)
        assertEquals(listOf("sessao2@example.com"), vm.emails())
    }

    // ------------------------------------------------------------ filtros e busca

    @Test
    fun filtros() = runTest {
        val vm = started()
        vm.onFilterChange(UserFilter.PENDING)
        assertEquals(listOf("carla@example.com"), vm.emails())
        vm.onFilterChange(UserFilter.SUSPENDED)
        assertEquals(listOf("diego@example.com"), vm.emails())
        vm.onFilterChange(UserFilter.ADMINS)
        assertEquals(listOf("ana@example.com"), vm.emails())
        vm.onFilterChange(UserFilter.ALL)
        assertEquals(5, vm.emails().size)
        assertEquals("contagem não muda com filtro", 5, vm.state.value.counts.all)
        assertEquals(1, vm.state.value.counts.of(UserFilter.ADMINS))
    }

    @Test
    fun buscaPorNomeEEmailSemMaiusculasNemAcentos() = runTest {
        fake.users = sampleUsers() + user("joao@example.com", "João", "Conceição") +
            user("MARIA.X@EXAMPLE.COM", "Maria", "Xavier")
        val vm = started()

        vm.onQueryChange("joao")
        assertEquals("sem acento acha com acento", listOf("joao@example.com"), vm.emails())
        vm.onQueryChange("JOÃO")
        assertEquals(listOf("joao@example.com"), vm.emails())
        vm.onQueryChange("conceicao")
        assertEquals("sobrenome", listOf("joao@example.com"), vm.emails())
        vm.onQueryChange("joão conceição")
        assertEquals("nome completo", listOf("joao@example.com"), vm.emails())
        vm.onQueryChange("maria.x@example")
        assertEquals("e-mail sem diferenciar maiúsculas", listOf("MARIA.X@EXAMPLE.COM"), vm.emails())
        vm.onQueryChange("  bruno  ")
        assertEquals("espaços ignorados", listOf("bruno@example.com"), vm.emails())
        vm.onQueryChange("ninguem-assim")
        assertTrue(vm.emails().isEmpty())
        vm.onQueryChange("")
        assertEquals(7, vm.emails().size)
        assertEquals("busca não muda contagem", 7, vm.state.value.counts.all)
    }

    @Test
    fun buscaComFiltro() = runTest {
        val vm = started()
        vm.onQueryChange("example.com")
        vm.onFilterChange(UserFilter.SUSPENDED)
        assertEquals(listOf("diego@example.com"), vm.emails())
        vm.onQueryChange("ana")
        assertTrue(vm.emails().isEmpty())
    }

    @Test
    fun usuarioSemNomeBuscadoPeloEmail() = runTest {
        val vm = started()
        vm.onQueryChange("semnome")
        assertEquals(listOf("semnome@example.com"), vm.emails())
    }

    @Test
    fun filterUsersECountUsersPuros() {
        val list = listOf(
            user("a@example.com", role = "admin", status = UserStatus.PENDING),
            user("b@example.com", role = "admin", status = UserStatus.SUSPENDED),
            user("c@example.com"),
        )
        assertEquals(UserCounts(all = 3, pending = 1, suspended = 1, admins = 2), countUsers(list))
        assertEquals(2, filterUsers(list, "", UserFilter.ADMINS).size)
        assertEquals(listOf("b@example.com"), filterUsers(list, "B@", UserFilter.ADMINS).map { it.email })
    }

    // ------------------------------------------------------------ atualizar e erros

    @Test
    fun puxarParaAtualizar() = runTest {
        val vm = started()
        fake.users = sampleUsers().take(2)
        fake.gate = CompletableDeferred()

        vm.refresh()
        runCurrent()
        assertTrue(vm.state.value.refreshing)
        assertFalse("lista continua na tela", vm.state.value.loading)
        assertEquals(5, vm.state.value.users.size)
        vm.refresh()
        vm.retry()
        runCurrent()
        assertEquals("repetição ignorada enquanto ocupado", 2, fake.listUsersCalls)

        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.refreshing)
        assertEquals(2, vm.state.value.users.size)
        assertEquals(2, vm.state.value.counts.all)
    }

    @Test
    fun refreshAntesDoStartEhIgnorado() = runTest {
        val vm = newVm()
        vm.refresh()
        vm.retry()
        advanceUntilIdle()
        assertEquals(0, fake.listUsersCalls)
    }

    @Test
    fun inacessivelNoRefreshMantemListaETentarNovamente() = runTest {
        val vm = started()
        fake.listUsersResults.addLast(Result.failure(raw("dial tcp 10.0.0.1:443: i/o timeout")))
        vm.refresh()
        advanceUntilIdle()

        var s = vm.state.value
        assertEquals(ErrorKind.UNREACHABLE, s.error?.kind)
        assertEquals("lista mantida", sampleUsers(), s.users)
        assertTrue(s.loaded)
        assertFalse(s.refreshing)
        assertNull(s.exit)
        assertEquals(0, fake.clearCalls)

        vm.retry()
        assertTrue("com dados: tentar de novo atualiza por cima", vm.state.value.refreshing)
        assertNull(vm.state.value.error)
        advanceUntilIdle()
        s = vm.state.value
        assertNull(s.error)
        assertFalse(s.refreshing)
        assertEquals(3, fake.listUsersCalls)
    }

    @Test
    fun inacessivelNaPrimeiraCargaETentarNovamente() = runTest {
        fake.listUsersResults.addLast(Result.failure(error(ErrorKind.UNREACHABLE)))
        val vm = started()
        var s = vm.state.value
        assertEquals(ErrorKind.UNREACHABLE, s.error?.kind)
        assertFalse(s.loading)
        assertFalse(s.loaded)
        assertTrue(s.users.isEmpty())

        vm.retry()
        assertTrue("sem dados: tentar de novo mostra carregando", vm.state.value.loading)
        advanceUntilIdle()
        s = vm.state.value
        assertTrue(s.loaded)
        assertEquals(5, s.users.size)
        assertNull(s.error)
    }

    @Test
    fun sessaoExpiradaVoltaAoLogin() = runTest {
        // Sem login no falso estrito: listUsers lança SESSION_EXPIRED (NO_SESSION).
        fake.strict = true
        val vm = started()
        val s = vm.state.value
        assertEquals(UsersExit.SESSION_EXPIRED, s.exit)
        assertEquals(1, fake.clearCalls)
        assertTrue(s.users.isEmpty())
        assertNull(s.error)
    }

    @Test
    fun http401NoRefreshApagaListaEVoltaAoLogin() = runTest {
        val vm = started()
        fake.listUsersResults.addLast(Result.failure(raw("doing Request: API error (code 401): unauthorized")))
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(UsersExit.SESSION_EXPIRED, s.exit)
        assertTrue("lista sai da memória", s.users.isEmpty())
        assertEquals(1, fake.clearCalls)

        vm.refresh()
        advanceUntilIdle()
        assertEquals("depois de sair não recarrega", 2, fake.listUsersCalls)
    }

    @Test
    fun outroErroNaoVoltaAoLogin() = runTest {
        val vm = started()
        fake.listUsersResults.addLast(Result.failure(error(ErrorKind.NOT_ADMIN)))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(ErrorKind.NOT_ADMIN, vm.state.value.error?.kind)
        assertNull(vm.state.value.exit)
        assertEquals(5, vm.state.value.users.size)
    }

    // ------------------------------------------------------------ sair

    @Test
    fun logout() = runTest {
        val vm = started()
        vm.logout()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(UsersExit.LOGGED_OUT, s.exit)
        assertEquals(1, fake.logoutCalls)
        assertTrue(s.users.isEmpty())
        assertFalse(s.loggingOut)
    }

    @Test
    fun logoutFuncionaMesmoSeOServidorFalhar() = runTest {
        fake.logoutError = error(ErrorKind.UNREACHABLE)
        val vm = started()
        vm.logout()
        advanceUntilIdle()
        assertEquals(UsersExit.LOGGED_OUT, vm.state.value.exit)
        assertTrue(vm.state.value.users.isEmpty())
    }

    @Test
    fun logoutDuranteCargaEDuploToque() = runTest {
        val vm = newVm()
        fake.gate = CompletableDeferred()
        vm.start(1)
        runCurrent()
        vm.logout()
        runCurrent()
        assertTrue(vm.state.value.loggingOut)
        vm.logout()
        runCurrent()
        assertEquals(1, fake.logoutCalls)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(UsersExit.LOGGED_OUT, vm.state.value.exit)
        assertTrue("carga cancelada não repõe a lista", vm.state.value.users.isEmpty())
    }

    @Test
    fun logoutSemSessaoEhIgnorado() = runTest {
        val vm = newVm()
        vm.logout()
        advanceUntilIdle()
        assertEquals(0, fake.logoutCalls)
        assertNull(vm.state.value.exit)
    }

    @Test
    fun resetLimpaTudo() = runTest {
        val vm = started()
        vm.logout()
        advanceUntilIdle()
        vm.reset()
        assertEquals(UsersUiState(), vm.state.value)

        // Novo login com o mesmo id volta a carregar depois do reset.
        vm.start(1)
        advanceUntilIdle()
        assertEquals(2, fake.listUsersCalls)
    }

    // ------------------------------------------------------------ somente leitura

    @Test
    fun gatewayDaFase1NaoTemEscrita() {
        val methods = PassboltGateway::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(setOf("prepare", "login", "listUsers", "logout", "clear"), methods)
    }

    @Test
    fun viewModelNaoTemAcaoDeEscrita() {
        val public = UsersViewModel::class.java.declaredMethods
            .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
            .filterNot { it.startsWith("get") }
            .toSet()
        assertEquals(
            setOf("start", "refresh", "retry", "onQueryChange", "onFilterChange", "logout", "reset"),
            public,
        )
    }
}
