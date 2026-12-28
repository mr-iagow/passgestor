package app.passgestor.ui.main

import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupDeleteBlock
import app.passgestor.data.GroupDeleteCheck
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.security.ActivityOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fase 6 (contrato 12.1 `deleteGroup`, 12.5 item 4) · "Excluir grupo" nunca chama `deleteGroup`
 * sem a simulação ter liberado **este** grupo: durante a simulação, com a simulação falha, com
 * bloqueio, depois de `DELETE_BLOCKED` relido como bloqueio e com simulação de outro grupo.
 * Dados fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupDeleteGuardTest {

    private val h = GroupHarness()
    private val fake = h.fake
    private val noc = group("NOC", member("id-ana", true), member("id-bruno"), id = "g-noc")
    private val sup = group("Suporte N2", member("id-carla", true), id = "g-sup")

    init {
        fake.groups = listOf(noc, sup)
    }

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm() =
        GroupActionsViewModel(clock = { h.now }, scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    private val deleteCalls get() = fake.calls.count { it == "deleteGroup" }

    @Test
    fun duranteASimulacaoNaoDigitaNemExclui() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        runCurrent()
        assertEquals(GroupDeletePhase.CHECKING, vm.state.value.delete?.phase)
        vm.onDeleteTyped("NOC")
        assertEquals("campo ignorado durante a simulação", "", vm.state.value.delete?.typed)
        vm.confirmDelete(h.env())
        runCurrent()
        assertFalse(vm.state.value.running)
        fake.gate = null
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.CONFIRM, vm.state.value.delete?.phase)
        assertFalse("liberado, mas ainda sem o nome digitado", vm.state.value.delete!!.confirmed)
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun simulacaoFalhaNaoExclui() = runTest {
        fake.readErrors["simulateGroupDelete"] = error(ErrorKind.PERMISSION_DENIED)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.CHECK_FAILED, vm.state.value.delete?.phase)
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
        assertEquals("", vm.state.value.delete?.typed)
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun bloqueadoNaoRefazSimulacaoPeloTentarDeNovo() = runTest {
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, 1, 0, GroupDeleteBlock.SOLE_OWNER)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        // "Tentar novamente" só vale para simulação que falhou: o bloqueio não vira liberado sozinho.
        fake.groupDeleteChecks.remove("g-noc")
        vm.retryCheck(h.env())
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.BLOCKED, vm.state.value.delete?.phase)
        assertEquals(1, fake.calls.count { it == "simulateGroupDelete" })
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
    }

    @Test
    fun deleteBlockedRelidoComoBloqueioNaoTentaDeNovo() = runTest {
        fake.writeResults.addLast(error(ErrorKind.DELETE_BLOCKED))
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        vm.onDeleteTyped("NOC")
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, 0, 2, GroupDeleteBlock.HAS_ACCESS)
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(1, deleteCalls)
        assertEquals(GroupDeletePhase.BLOCKED, vm.state.value.delete?.phase)
        // O nome digitado antes não volta a liberar: tocar de novo não chama.
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals("nada é repetido sozinho nem com bloqueio", 1, deleteCalls)
        assertEquals(listOf(ActivityOutcome.BLOCKED), h.entries().map { it.outcome })
        assertEquals(listOf("DELETE_BLOCKED"), h.entries().map { it.errorCode })
    }

    @Test
    fun deleteBlockedRelidoComoLiberadoExigeDigitarDeNovo() = runTest {
        fake.writeResults.addLast(error(ErrorKind.DELETE_BLOCKED))
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        // A simulação relida liberou (corrida resolvida): o campo volta vazio, sem excluir sozinho.
        assertEquals(GroupDeletePhase.CONFIRM, vm.state.value.delete?.phase)
        assertEquals("", vm.state.value.delete?.typed)
        assertEquals(1, deleteCalls)
    }

    @Test
    fun simulacaoDeOutroGrupoNaoLiberaEste() = runTest {
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, 3, 0, GroupDeleteBlock.SOLE_OWNER)
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val vm = newVm()
        vm.openDelete(h.env(), sup) // liberado, mas fica esperando
        runCurrent()
        vm.dismiss()
        vm.openDelete(h.env(), noc) // bloqueado
        runCurrent()
        fake.gate = null
        gate.complete(Unit)
        advanceUntilIdle()
        val d = vm.state.value.delete!!
        assertEquals("g-noc", d.groupId)
        assertEquals(GroupDeletePhase.BLOCKED, d.phase)
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(0, deleteCalls)
    }

    @Test
    fun excluiSoOGrupoLiberadoUmaVez() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = newVm()
        vm.openDelete(h.env(), sup)
        advanceUntilIdle()
        vm.onDeleteTyped("suporte n2")
        fake.gate = gate
        vm.confirmDelete(h.env())
        runCurrent()
        assertTrue(vm.state.value.running)
        vm.confirmDelete(h.env()) // toque duplo durante o envio
        vm.dismiss()
        vm.openDelete(h.env(), noc)
        runCurrent()
        fake.gate = null
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("g-sup"), fake.writes.filter { it.op == "deleteGroup" }.map { it.args.single() })
        assertEquals(GroupActionsState(done = GroupWriteDone(GroupWrite.DELETE, "g-sup")), vm.state.value)
    }
}
