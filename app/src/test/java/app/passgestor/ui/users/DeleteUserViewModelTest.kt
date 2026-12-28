package app.passgestor.ui.users

import app.passgestor.data.DeleteBlock
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupRef
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F6-01 (contrato 12.4 itens 1 e 2) · "Excluir usuário" com gateway falso, `ActivityLog` em pasta
 * temporária e relógio fixo. Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteUserViewModelTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false }
    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val bruno = user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")

    private var reloads = 0
    private var expired = 0
    private var writesOn = true
    private val deps = UserActionsDeps(fake, activity.log, ana, { reloads++ }, { expired++ }, {}, writesEnabled = { writesOn })

    @After
    fun cleanup() = activity.delete()

    private fun TestScope.scope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    private suspend fun entries(): List<ActivityEntry> = activity.log.list()
    private val deleteCalls get() = fake.calls.count { it == "deleteUser" }
    private val checkCalls get() = fake.calls.count { it == "checkDelete" }

    private fun TestScope.open(): DeleteUserViewModel = DeleteUserViewModel({ now }, scope()).also {
        it.start(deps, bruno)
        advanceUntilIdle()
    }

    private val blockedAll = DeleteCheck(
        deletable = false,
        reasons = setOf(DeleteBlock.GROUP_MANAGER, DeleteBlock.RESOURCE_OWNER, DeleteBlock.FOLDER_OWNER),
        groups = listOf(GroupRef("g1", "Grupo A"), GroupRef("g2", "Grupo B")),
        resourceCount = 3,
        folderCount = 2,
    )

    // ================================================================ ações no Detalhe (item 1)

    @Test
    fun acoesDoDetalhePorStatusEPropriaConta() {
        for (st in UserStatus.entries) assertTrue("própria conta ($st): nenhuma", phase6Actions(st, self = true).isEmpty())
        assertEquals(listOf(UserPhase6Action.OFFBOARD, UserPhase6Action.DELETE), phase6Actions(UserStatus.ACTIVE, false))
        assertEquals(listOf(UserPhase6Action.OFFBOARD, UserPhase6Action.DELETE), phase6Actions(UserStatus.SUSPENDED, false))
        assertEquals("pendente: só excluir", listOf(UserPhase6Action.DELETE), phase6Actions(UserStatus.PENDING, false))
    }

    // ================================================================ simulação ao abrir

    @Test
    fun abrirSimulaUmaVezSemAtividade() = runTest {
        val vm = open()
        assertEquals(1, checkCalls)
        assertTrue(vm.state.value.ready)
        vm.start(deps, bruno)
        advanceUntilIdle()
        assertEquals("start de novo não repete", 1, checkCalls)
        assertTrue("simulação não grava atividade", entries().isEmpty())
    }

    @Test
    fun bloqueadaComTodosOsMotivosGruposEContagens() = runTest {
        fake.deleteChecks[bruno.id] = blockedAll
        val vm = open()
        val s = vm.state.value
        assertTrue(s.blocked)
        assertFalse(s.ready)
        assertEquals(
            listOf(DeleteReason.Groups(listOf("Grupo A", "Grupo B")), DeleteReason.Resources(3), DeleteReason.Folders(2)),
            deleteReasons(s.check!!),
        )
        vm.onEmailChange(bruno.email)
        assertFalse("bloqueada: nunca habilita", vm.state.value.canDelete(bruno))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals("nada é excluído", 0, deleteCalls)
        assertTrue(entries().isEmpty())
    }

    @Test
    fun cadaMotivoSozinho() {
        assertEquals(
            listOf(DeleteReason.Groups(listOf("NOC"))),
            deleteReasons(DeleteCheck(false, setOf(DeleteBlock.GROUP_MANAGER), listOf(GroupRef("g", "NOC")))),
        )
        assertEquals(
            "gerente sem nomes",
            listOf(DeleteReason.Groups(emptyList())),
            deleteReasons(DeleteCheck(false, setOf(DeleteBlock.GROUP_MANAGER))),
        )
        assertEquals(listOf(DeleteReason.Resources(1)), deleteReasons(DeleteCheck(false, setOf(DeleteBlock.RESOURCE_OWNER), resourceCount = 1)))
        assertEquals("dono sem contagem", listOf(DeleteReason.Resources(0)), deleteReasons(DeleteCheck(false, setOf(DeleteBlock.RESOURCE_OWNER))))
        assertEquals(listOf(DeleteReason.Folders(4)), deleteReasons(DeleteCheck(false, setOf(DeleteBlock.FOLDER_OWNER), folderCount = 4)))
        assertEquals("sem motivo conhecido", listOf(DeleteReason.Unknown), deleteReasons(DeleteCheck(false, emptySet())))
        assertTrue("liberada", deleteReasons(DeleteCheck(true, emptySet())).isEmpty())
    }

    @Test
    fun erroNaSimulacaoETentarDeNovo() = runTest {
        fake.readErrors["checkDelete"] = error(ErrorKind.UNREACHABLE)
        val vm = open()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.checkError?.kind)
        assertNull(vm.state.value.check)
        fake.readErrors.clear()
        vm.retryCheck(deps, bruno)
        advanceUntilIdle()
        assertNull(vm.state.value.checkError)
        assertTrue(vm.state.value.ready)
        assertEquals(2, checkCalls)
    }

    @Test
    fun sessaoExpiradaNaSimulacao() = runTest {
        fake.readErrors["checkDelete"] = error(ErrorKind.SESSION_EXPIRED)
        val vm = open()
        assertEquals(ErrorKind.SESSION_EXPIRED, vm.state.value.checkError?.kind)
        assertEquals(1, expired)
    }

    // ================================================================ e-mail

    @Test
    fun emailDiferenteNaoHabilita() = runTest {
        val vm = open()
        assertFalse("vazio", vm.state.value.canDelete(bruno))
        vm.onEmailChange("outro@example.com")
        assertFalse(vm.state.value.canDelete(bruno))
        vm.onEmailChange("bruno@example.co")
        assertFalse("prefixo não basta", vm.state.value.canDelete(bruno))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
        assertTrue(entries().isEmpty())
    }

    @Test
    fun emailSemDiferenciarMaiusculasNemEspacos() = runTest {
        assertTrue(deleteEmailMatches("  BRUNO@Example.COM \n", "bruno@example.com"))
        assertFalse(deleteEmailMatches("   ", "bruno@example.com"))
        assertFalse(deleteEmailMatches("bru no@example.com", "bruno@example.com"))
        val vm = open()
        vm.onEmailChange("  BRUNO@Example.COM ")
        assertTrue(vm.state.value.canDelete(bruno))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals("envia aparado", FakePassboltGateway.Write("deleteUser", listOf(bruno.id, "BRUNO@Example.COM")), fake.writes.single())
    }

    @Test
    fun emailNaoFicaNoToString() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        assertFalse(vm.state.value.toString().contains("bruno@"))
    }

    // ================================================================ envio

    @Test
    fun sucessoGravaAtividadeRecarregaEFecha() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(DeleteOutcome.DELETED, vm.state.value.done)
        assertEquals(1, deleteCalls)
        assertEquals("recarrega Usuários", 1, reloads)
        val e = entries().single()
        assertEquals(ActivityAction.DELETE, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals(bruno.id, e.targetId)
        assertEquals("Bruno Lima", e.targetName)
        assertEquals(bruno.email, e.targetEmail)
        assertEquals("Ana Souza", e.actorName)
        assertEquals("", e.detail)
        assertEquals("", e.errorCode)
        vm.consumeDone()
        assertEquals(DeleteUserState(), vm.state.value)
    }

    @Test
    fun duranteOEnvioNadaMudaENaoRepete() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.gate = CompletableDeferred()
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertTrue(vm.state.value.submitting)
        assertFalse("botão desabilitado (C12)", vm.state.value.canDelete(bruno))
        vm.onEmailChange("outro@example.com")
        assertEquals(bruno.email, vm.state.value.email)
        vm.submit(deps, bruno)
        vm.discard()
        assertTrue("discard ignorado com chamada em andamento", vm.state.value.submitting)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("uma chamada só", 1, deleteCalls)
        assertEquals(DeleteOutcome.DELETED, vm.state.value.done)
    }

    @Test
    fun deleteBlockedReleASimulacaoEVoltaAoBloqueio() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.writeResults.add(error(ErrorKind.DELETE_BLOCKED))
        fake.deleteChecks[bruno.id] = DeleteCheck(false, setOf(DeleteBlock.RESOURCE_OWNER), resourceCount = 1)
        vm.submit(deps, bruno)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("relida", 2, checkCalls)
        assertTrue(s.blocked)
        assertTrue(s.blockedOnSend)
        assertEquals("", s.email)
        assertNull(s.done)
        assertNull(s.error)
        val e = entries().single()
        assertEquals(ActivityOutcome.BLOCKED, e.outcome)
        assertEquals("DELETE_BLOCKED", e.errorCode)
        assertEquals(0, reloads)
    }

    @Test
    fun semRespostaAvisaRecarregaEFecha() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(DeleteOutcome.NO_RESPONSE, vm.state.value.done)
        assertEquals(1, reloads)
        assertEquals(ActivityOutcome.NO_RESPONSE, entries().single().outcome)
        assertEquals(1, deleteCalls)
    }

    @Test
    fun sessaoExpiradaNoEnvio() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(1, expired)
        assertEquals(ErrorKind.SESSION_EXPIRED, vm.state.value.error?.kind)
        assertNull(vm.state.value.done)
        assertEquals(ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun outrosErrosFicamNaTelaComOEmail() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.writeResults.add(error(ErrorKind.LAST_ADMIN))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(ErrorKind.LAST_ADMIN, vm.state.value.error?.kind)
        assertEquals(bruno.email, vm.state.value.email)
        assertEquals(ActivityOutcome.BLOCKED, entries().single().outcome)
        vm.onEmailChange(bruno.email + " ")
        assertNull("digitar limpa o erro", vm.state.value.error)
    }

    @Test
    fun usuarioQueJaSumiuRecarregaALista() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(ErrorKind.RESOURCE_GONE, vm.state.value.error?.kind)
        assertEquals(1, reloads)
    }

    @Test
    fun c28ModoDesligadoLogoAntesNaoChamaNemGrava() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        writesOn = false
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
        assertTrue(entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertEquals(0, reloads)
    }

    @Test
    fun somenteLeituraNoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        val vm = open()
        assertTrue("simulação não exige o modo", vm.state.value.ready)
        vm.onEmailChange(bruno.email)
        vm.submit(deps, bruno)
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertEquals(ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun sairDescartaOEmailEARefazASimulacao() = runTest {
        val vm = open()
        vm.onEmailChange(bruno.email)
        vm.discard()
        assertEquals(DeleteUserState(), vm.state.value)
        vm.start(deps, bruno)
        advanceUntilIdle()
        assertEquals(2, checkCalls)
        assertEquals("", vm.state.value.email)
    }
}
