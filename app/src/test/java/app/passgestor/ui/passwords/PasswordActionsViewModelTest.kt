package app.passgestor.ui.passwords

import app.passgestor.data.ErrorKind
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Favoritar, mover e excluir no Detalhe (F5-03, F5-06, F5-07, C12, C15, C21, C23, C26, C28). */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordActionsViewModelTest {

    private val h = WriteHarness()
    private val fake = h.fake
    private val item = res("r1", "PG teste 1", folder = "f1").copy(permission = PermissionLevel.OWNER)
    private val onlyMine = deleteScope(listOf(perm("Ana", PermissionLevel.OWNER)))
    private val shared = deleteScope(listOf(perm("Ana", PermissionLevel.OWNER), perm("NOC", PermissionLevel.READ, PermissionKind.GROUP)))

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm(scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))) =
        PasswordActionsViewModel(clock = { h.now }, scope = scope)

    // ------------------------------------------------------------ favoritar (F5-07)

    @Test
    fun favoritarEDesfavoritar() = runTest {
        fake.writtenResource = item
        val vm = newVm()
        vm.toggleFavorite(h.env(), item)
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("r1", "true"), fake.writes.single().args)
        assertEquals(DetailWriteDone(DetailWrite.FAVORITE, "PG teste 1", on = true), vm.state.value.done)
        vm.consumeDone()
        vm.toggleFavorite(h.env(), item.copy(favorite = true))
        advanceUntilIdle()
        assertEquals(listOf("r1", "false"), fake.writes.last().args)
        assertFalse(vm.state.value.done!!.on)
        val e = h.entries()
        assertEquals(listOf(ActivityAction.RESOURCE_UNFAVORITE, ActivityAction.RESOURCE_FAVORITE), e.map { it.action })
        assertTrue(e.all { it.outcome == ActivityOutcome.SUCCESS && it.detail.isEmpty() && it.targetEmail.isEmpty() })
        assertEquals("C26", 2, h.refreshes)
    }

    @Test
    fun favoritarLeitorTambem() = runTest {
        fake.writtenResource = item
        val reader = item.copy(permission = PermissionLevel.READ)
        assertTrue(detailWriteActions(reader, true).favorite)
        val vm = newVm()
        vm.toggleFavorite(h.env(), reader)
        advanceUntilIdle()
        assertEquals(1, fake.writes.size)
    }

    @Test
    fun favoritarErroMostraNaTela() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.toggleFavorite(h.env(), item)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.RESOURCE_GONE, s.error?.kind)
        assertEquals(DetailWrite.FAVORITE, s.errorAction)
        assertNull(s.running)
        assertEquals("C21: recarrega", 1, h.refreshes)
        assertEquals("RESOURCE_GONE", h.entries().single().errorCode)
    }

    @Test
    fun favoritarSemRespostaGravaSemResposta() = runTest {
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.toggleFavorite(h.env(), item)
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertEquals(1, h.refreshes)
    }

    // ------------------------------------------------------------ mover (F5-06)

    @Test
    fun moverParaOutraPasta() = runTest {
        val vm = newVm()
        vm.openMove(originBlocked = false)
        assertTrue(vm.state.value.moveSheet)
        vm.pickMoveTarget("f2")
        assertFalse(vm.state.value.moveSheet)
        assertEquals("f2", vm.state.value.moveTarget)
        assertTrue("nada chamado antes de confirmar", fake.writes.isEmpty())
        vm.confirmMove(h.env(), item, "Infra", "Redes")
        advanceUntilIdle()
        assertEquals(listOf("r1", "f2"), fake.writes.single().args)
        assertEquals(DetailWriteDone(DetailWrite.MOVE, "PG teste 1", folderName = "Redes"), vm.state.value.done)
        val e = h.entries().single()
        assertEquals(ActivityAction.RESOURCE_MOVE, e.action)
        assertEquals("Infra → Redes", e.detail)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun moverParaRaiz() = runTest {
        val vm = newVm()
        vm.openMove(false)
        vm.pickMoveTarget("")
        vm.confirmMove(h.env(), item, "Infra", null)
        advanceUntilIdle()
        assertEquals(listOf("r1", ""), fake.writes.single().args)
        assertEquals("Infra → Raiz", h.entries().single().detail)
    }

    @Test
    fun origemSemPermissaoNaoAbreOSeletor() = runTest {
        val vm = newVm()
        vm.openMove(originBlocked = true)
        assertTrue(vm.state.value.originBlocked)
        assertFalse(vm.state.value.moveSheet)
    }

    @Test
    fun cancelarMoverNaoChama() = runTest {
        val vm = newVm()
        vm.openMove(false)
        vm.pickMoveTarget("f2")
        vm.cancelMove()
        advanceUntilIdle()
        assertNull(vm.state.value.moveTarget)
        assertTrue(fake.calls.none { it == "moveResource" })
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun moverSemPermissaoNoDestino() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        vm.openMove(false)
        vm.pickMoveTarget("f2")
        vm.confirmMove(h.env(), item, "Infra", "Redes")
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.PERMISSION_DENIED, s.error?.kind)
        assertEquals(DetailWrite.MOVE, s.errorAction)
        assertEquals("confirmação continua aberta com o erro", "f2", s.moveTarget)
        assertEquals("C23: recarrega", 1, h.refreshes)
        assertEquals(ActivityOutcome.FAILED, h.entries().single().outcome)
    }

    // ------------------------------------------------------------ excluir (F5-03, decisões 1 e 2)

    @Test
    fun excluirItemSoSeuConfirmacaoSimples() = runTest {
        val vm = newVm()
        vm.openDelete()
        assertTrue(vm.canConfirmDelete(item, onlyMine))
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertEquals("deleteResource", fake.writes.single().op)
        assertEquals(DetailWriteDone(DetailWrite.DELETE, "PG teste 1"), vm.state.value.done)
        val e = h.entries().single()
        assertEquals(ActivityAction.RESOURCE_DELETE, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun excluirCompartilhadoExigeDigitarONome() = runTest {
        val vm = newVm()
        vm.openDelete()
        assertFalse(vm.canConfirmDelete(item, shared))
        vm.confirmDelete(h.env(), item, shared)
        advanceUntilIdle()
        assertTrue(fake.calls.none { it == "deleteResource" })
        vm.onDeleteTyped("PG teste")
        assertFalse(vm.canConfirmDelete(item, shared))
        vm.onDeleteTyped("  pg teste 1 ")
        assertTrue(vm.canConfirmDelete(item, shared))
        vm.confirmDelete(h.env(), item, shared)
        advanceUntilIdle()
        assertEquals(1, fake.writes.size)
    }

    @Test
    fun alcanceDesconhecidoTrataComoCompartilhado() = runTest {
        val vm = newVm()
        vm.openDelete()
        assertFalse(vm.canConfirmDelete(item, deleteScope(null)))
    }

    @Test
    fun cancelarExcluirNaoChamaNemRegistra() = runTest {
        val vm = newVm()
        vm.openDelete()
        vm.onDeleteTyped("PG teste 1")
        vm.dismissDelete()
        advanceUntilIdle()
        assertFalse(vm.state.value.deleteConfirm)
        assertEquals("", vm.state.value.deleteTyped)
        assertTrue(fake.calls.none { it == "deleteResource" })
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun excluirItemQueJaTinhaSido() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.openDelete()
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertTrue(vm.state.value.done!!.alreadyGone)
        assertEquals(1, h.refreshes)
        assertEquals("RESOURCE_GONE", h.entries().single().errorCode)
    }

    @Test
    fun excluirSemPermissao() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        vm.openDelete()
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertTrue("confirmação aberta com o erro", vm.state.value.deleteConfirm)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun excluirSessaoExpirada() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = newVm()
        vm.openDelete()
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(DetailWriteState(), vm.state.value)
    }

    @Test
    fun excluirErroDoServidorComTexto() = runTest {
        fake.writeResults.add(error(ErrorKind.UNKNOWN, "recusado pelo servidor"))
        val vm = newVm()
        vm.openDelete()
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertEquals("recusado pelo servidor", vm.state.value.error?.detail)
        assertFalse("texto do servidor nunca na atividade", h.entries().single().containsAny(listOf("recusado")))
    }

    // ------------------------------------------------------------ C28 e C12

    @Test
    fun modoDesligadoNaoChamaNemRegistra() = runTest {
        h.enabled = false
        val vm = newVm()
        vm.toggleFavorite(h.env(), item)
        vm.openDelete()
        advanceUntilIdle()
        vm.confirmDelete(h.env(), item, onlyMine)
        advanceUntilIdle()
        assertTrue(h.resourceCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun readOnlyDoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        val vm = newVm()
        vm.toggleFavorite(h.env(), item)
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertEquals("READ_ONLY", h.entries().single().errorCode)
    }

    @Test
    fun umaAcaoPorVezNoApp() = runTest {
        fake.gate = CompletableDeferred()
        val vm = newVm()
        val other = newVm()
        vm.toggleFavorite(h.env(), item)
        runCurrent()
        assertEquals(DetailWrite.FAVORITE, vm.state.value.running)
        assertTrue(h.lock.busy.value)
        vm.toggleFavorite(h.env(), item)
        other.openDelete()
        other.confirmDelete(h.env(), item, onlyMine)
        runCurrent()
        assertEquals(listOf("setFavorite"), h.resourceCalls)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(h.lock.busy.value)
        assertEquals(1, h.entries().size)
    }

    @Test
    fun bloqueioNoMeioGravaSemResposta() = runTest {
        fake.gate = CompletableDeferred()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = newVm(scope)
        vm.toggleFavorite(h.env(), item)
        runCurrent()
        scope.coroutineContext[Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun sairFechaConfirmacoes() = runTest {
        val vm = newVm()
        vm.openDelete()
        vm.onDeleteTyped("x")
        vm.discard()
        assertEquals(DetailWriteState(), vm.state.value)
    }
}
