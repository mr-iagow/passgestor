package app.passgestor.ui.main

import app.passgestor.data.ErrorKind
import app.passgestor.data.HealthLevel
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.healthOf
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.FakePassboltGateway.Companion.raw
import app.passgestor.fakes.FakePassboltGateway.Companion.sampleUsers
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dados em memória da área logada (F2-07, F2-08 item 9, C1, C3, C5, C6). Inclui os casos que
 * saíram do antigo UsersViewModelTest (carga, atualizar, sessão expirada, inacessível).
 * Usuários fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainRepositoryTest {

    private val fake = FakePassboltGateway().apply {
        strict = false
        users = sampleUsers()
        groups = listOf(group("Financeiro", member("id-ana", manager = true)))
    }

    private fun TestScope.newRepo() =
        MainRepository(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    // ------------------------------------------------------------ carga inicial

    @Test
    fun startCarregaMeUsuariosESaude() = runTest {
        val repo = newRepo()
        repo.start()
        assertTrue("indicador de primeira carga", repo.users.value.initialLoading)
        assertTrue(repo.me.value.loading)
        assertTrue(repo.health.value.loading)
        assertFalse(repo.groups.value.loading)
        advanceUntilIdle()

        assertEquals(sampleUsers(), repo.users.value.data)
        assertEquals(fake.meUser, repo.me.value.data)
        assertEquals(fake.health, repo.health.value.data)
        assertNull("grupos só quando a aba pedir", repo.groups.value.data)
        assertEquals(1, fake.listUsersCalls)
        assertEquals(1, fake.meCalls)
        assertEquals(1, fake.healthCheckCalls)
        assertEquals(0, fake.listGroupsCalls)
        assertFalse(repo.users.value.loading)
        assertFalse(repo.sessionExpired.value)
    }

    @Test
    fun ensureNaoRepeteNemComCargaEmAndamento() = runTest {
        val repo = newRepo()
        repo.start()
        repo.start()
        repo.ensureUsers()
        advanceUntilIdle()
        repo.start()
        repo.ensureUsers()
        repo.ensureGroups()
        repo.ensureGroups()
        advanceUntilIdle()
        repo.ensureGroups()
        advanceUntilIdle()
        assertEquals(1, fake.listUsersCalls)
        assertEquals(1, fake.meCalls)
        assertEquals(1, fake.healthCheckCalls)
        assertEquals(1, fake.listGroupsCalls)
        assertEquals(fake.groups, repo.groups.value.data)
    }

    @Test
    fun ensureDepoisDeErroNaoRepeteSoRefresh() = runTest {
        fake.listUsersResults.addLast(Result.failure(error(ErrorKind.UNKNOWN, "falhou")))
        val repo = newRepo()
        repo.ensureUsers()
        advanceUntilIdle()
        assertEquals(ErrorKind.UNKNOWN, repo.users.value.error?.kind)
        repo.ensureUsers()
        advanceUntilIdle()
        assertEquals("abrir a aba de novo não repete", 1, fake.listUsersCalls)

        repo.refreshUsers() // "Tentar novamente"
        advanceUntilIdle()
        assertEquals(2, fake.listUsersCalls)
        assertNull(repo.users.value.error)
        assertEquals(sampleUsers(), repo.users.value.data)
    }

    // ------------------------------------------------------------ atualizar

    @Test
    fun refreshMantemDadosAteChegarENaoDuplica() = runTest {
        val repo = newRepo()
        repo.ensureUsers()
        advanceUntilIdle()

        val novos = listOf(user("nova@example.com"))
        fake.users = novos
        fake.gate = CompletableDeferred()
        repo.refreshUsers()
        assertTrue("puxar para atualizar", repo.users.value.refreshing)
        assertFalse(repo.users.value.initialLoading)
        assertEquals("dados antigos na tela", sampleUsers(), repo.users.value.data)
        repo.refreshUsers()
        advanceUntilIdle()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("pedido com carga em andamento ignorado (C1)", 2, fake.listUsersCalls)
        assertEquals(novos, repo.users.value.data)
        assertFalse(repo.users.value.loading)
    }

    @Test
    fun refreshDashboardAtualizaUsuariosESaudeEMeSoSeFaltou() = runTest {
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        repo.refreshDashboard()
        advanceUntilIdle()
        assertEquals(2, fake.listUsersCalls)
        assertEquals(2, fake.healthCheckCalls)
        assertEquals("me() já veio", 1, fake.meCalls)
        assertEquals(0, fake.listGroupsCalls)

        val repo2 = newRepo()
        fake.meResults.addLast(Result.failure(error(ErrorKind.UNKNOWN)))
        repo2.start()
        advanceUntilIdle()
        assertNull(repo2.me.value.data)
        repo2.refreshDashboard()
        advanceUntilIdle()
        assertEquals("me() faltou: tenta de novo", fake.meUser, repo2.me.value.data)
    }

    @Test
    fun refreshGroupsAndUsersAtualizaOsDois() = runTest {
        val repo = newRepo()
        repo.refreshGroupsAndUsers()
        advanceUntilIdle()
        assertEquals(1, fake.listGroupsCalls)
        assertEquals(1, fake.listUsersCalls)
        repo.refreshGroups()
        repo.refreshMe()
        repo.refreshHealth()
        advanceUntilIdle()
        assertEquals(2, fake.listGroupsCalls)
        assertEquals(1, fake.meCalls)
        assertEquals(1, fake.healthCheckCalls)
    }

    @Test
    fun listaVaziaECarregada() = runTest {
        fake.users = emptyList()
        val repo = newRepo()
        repo.ensureUsers()
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), repo.users.value.data)
        assertNull(repo.users.value.error)
    }

    // ------------------------------------------------------------ servidor inacessível (C3)

    @Test
    fun inacessivelNaPrimeiraCargaMostraErro() = runTest {
        fake.listUsersError = raw("dial tcp 10.0.0.1:443: i/o timeout")
        val repo = newRepo()
        repo.ensureUsers()
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, repo.users.value.error?.kind)
        assertNull(repo.users.value.data)
        assertFalse(repo.users.value.loading)
        assertFalse(repo.sessionExpired.value)
    }

    @Test
    fun inacessivelNoRefreshMantemDados() = runTest {
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        fake.listUsersError = error(ErrorKind.UNREACHABLE)
        fake.healthCheckError = error(ErrorKind.UNREACHABLE)
        repo.refreshDashboard()
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, repo.users.value.error?.kind)
        assertEquals("dados antigos continuam", sampleUsers(), repo.users.value.data)
        assertEquals(ErrorKind.UNREACHABLE, repo.health.value.error?.kind)
        assertEquals(fake.health, repo.health.value.data)
        assertFalse(repo.sessionExpired.value)

        fake.listUsersError = null
        repo.refreshUsers()
        advanceUntilIdle()
        assertNull(repo.users.value.error)
    }

    @Test
    fun erroDoServidorGuardaODetalhe() = runTest {
        fake.listGroupsError = error(ErrorKind.UNKNOWN, "HTTP 500: Internal Server Error")
        val repo = newRepo()
        repo.ensureGroups()
        advanceUntilIdle()
        assertEquals("HTTP 500: Internal Server Error", repo.groups.value.error?.detail)
    }

    // ------------------------------------------------------------ sessão expirada (C5)

    @Test
    fun sessaoExpiradaEmUsuariosGruposOuMeApagaTudo() = runTest {
        for (where in listOf("users", "groups", "me")) {
            fake.listUsersError = null; fake.listGroupsError = null; fake.meError = null
            val repo = newRepo()
            repo.start()
            repo.ensureGroups()
            advanceUntilIdle()
            assertTrue(repo.users.value.data != null)

            val expired = error(ErrorKind.SESSION_EXPIRED, "401")
            when (where) {
                "users" -> { fake.listUsersError = expired; repo.refreshUsers() }
                "groups" -> { fake.listGroupsError = expired; repo.refreshGroups() }
                else -> { fake.meError = expired; repo.refreshMe() }
            }
            advanceUntilIdle()
            assertTrue(where, repo.sessionExpired.value)
            assertEquals(where, Loadable<Any>(), repo.users.value)
            assertEquals(where, Loadable<Any>(), repo.groups.value)
            assertEquals(where, Loadable<Any>(), repo.me.value)
            assertEquals(where, Loadable<Any>(), repo.health.value)

            // Depois de expirar, nada mais é pedido ao servidor.
            val before = fake.listUsersCalls + fake.listGroupsCalls + fake.meCalls + fake.healthCheckCalls
            repo.refreshDashboard()
            repo.refreshGroupsAndUsers()
            repo.start()
            advanceUntilIdle()
            assertEquals(where, before, fake.listUsersCalls + fake.listGroupsCalls + fake.meCalls + fake.healthCheckCalls)
        }
    }

    @Test
    fun sessaoExpiradaComGatewayEstrito() = runTest {
        fake.strict = true // sem login: o falso responde SESSION_EXPIRED
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        assertTrue(repo.sessionExpired.value)
        assertNull(repo.users.value.data)
    }

    @Test
    fun sessaoExpiradaCancelaCargasEmAndamento() = runTest {
        val repo = newRepo()
        fake.listUsersError = error(ErrorKind.SESSION_EXPIRED)
        repo.ensureUsers()
        advanceUntilIdle()
        assertTrue(repo.sessionExpired.value)
        // Resultado atrasado de outra carga não repõe dados.
        assertNull(repo.health.value.data)
    }

    @Test
    fun saudeIndisponivelNaoExpiraSessaoNemDerrubaContadores() = runTest {
        fake.healthCheckError = error(ErrorKind.HEALTH_UNAVAILABLE, "HTTP 403")
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        assertEquals(ErrorKind.HEALTH_UNAVAILABLE, repo.health.value.error?.kind)
        assertNull(repo.health.value.data)
        assertFalse(repo.sessionExpired.value)
        assertEquals(sampleUsers(), repo.users.value.data)
    }

    @Test
    fun saudeComSessionExpiredTambemNaoExpira() = runTest {
        fake.healthCheckError = error(ErrorKind.SESSION_EXPIRED, "403")
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        assertFalse("C5: exceto no healthCheck", repo.sessionExpired.value)
        assertEquals(ErrorKind.SESSION_EXPIRED, repo.health.value.error?.kind)
        assertEquals(sampleUsers(), repo.users.value.data)
    }

    @Test
    fun saudeComWarnEFail() = runTest {
        fake.health = healthOf(smtp = HealthLevel.WARN, gpg = HealthLevel.FAIL)
        val repo = newRepo()
        repo.ensureHealth()
        advanceUntilIdle()
        assertEquals(HealthLevel.FAIL, repo.health.value.data?.worst)
    }

    // ------------------------------------------------------------ wipe

    @Test
    fun wipeApagaTudoECancelaCargas() = runTest {
        val repo = newRepo()
        repo.start()
        advanceUntilIdle()
        fake.gate = CompletableDeferred()
        repo.refreshUsers()
        repo.ensureGroups()
        advanceUntilIdle()
        repo.wipe()
        assertEquals(Loadable<Any>(), repo.users.value)
        assertEquals(Loadable<Any>(), repo.groups.value)
        assertEquals(Loadable<Any>(), repo.me.value)
        assertEquals(Loadable<Any>(), repo.health.value)

        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull("carga cancelada não repõe dados", repo.users.value.data)
        assertNull(repo.groups.value.data)
        assertFalse(repo.sessionExpired.value)
    }

    @Test
    fun loadableEstados() {
        assertTrue(Loadable<Int>(loading = true).initialLoading)
        assertFalse(Loadable<Int>(loading = true).refreshing)
        assertTrue(Loadable(data = 1, loading = true).refreshing)
        assertFalse(Loadable(data = 1, loading = true).initialLoading)
        assertFalse(Loadable(data = 1).refreshing)
    }
}
