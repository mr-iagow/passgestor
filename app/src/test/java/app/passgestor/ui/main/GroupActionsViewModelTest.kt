package app.passgestor.ui.main

import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupDeleteBlock
import app.passgestor.data.GroupDeleteCheck
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.ActivityTarget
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Criar, renomear e excluir grupo (contrato 12.5 itens 1, 2 e 4; C12, C15, C21, C28). */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupActionsViewModelTest {

    private val h = GroupHarness()
    private val fake = h.fake
    private val noc = group("NOC", member("id-ana", true), member("id-bruno"), id = "g-noc")
    private val suporte = group("Suporte N2", member("id-carla", true), id = "g-sup")
    private val groups = listOf(noc, suporte)

    init {
        fake.groups = groups
    }

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm() =
        GroupActionsViewModel(clock = { h.now }, scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    // ------------------------------------------------------------ criar

    @Test
    fun criarComSucesso() = runTest {
        fake.writtenGroup = Group("g-novo", "PG teste", emptyList())
        val vm = newVm()
        vm.openCreate()
        assertEquals(GroupWrite.CREATE, vm.state.value.nameDialog?.kind)
        vm.onNameChange("  PG teste  ")
        vm.confirmName(h.env(), groups)
        assertTrue("carregando", vm.state.value.running)
        assertTrue("trava pega", h.lock.busy.value)
        advanceUntilIdle()
        assertEquals(listOf("PG teste"), fake.writes.single { it.op == "createGroup" }.args)
        assertEquals(GroupActionsState(done = GroupWriteDone(GroupWrite.CREATE, "g-novo")), vm.state.value)
        assertEquals("recarrega grupos e usuários", 1, h.refreshes)
        assertFalse(h.lock.busy.value)
        val e = h.entries().single()
        assertEquals(ActivityAction.GROUP_CREATE, e.action)
        assertEquals(ActivityTarget.GROUP, e.action.target)
        assertEquals("g-novo", e.targetId)
        assertEquals("PG teste", e.targetName)
        assertEquals("", e.targetEmail)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals("Ana Souza", e.actorName)
        vm.consumeDone()
        assertEquals(GroupActionsState(), vm.state.value)
    }

    @Test
    fun criarValidaSemChamarOGateway() = runTest {
        val vm = newVm()
        vm.openCreate()
        for ((typed, issue) in listOf(
            "  " to GroupNameIssue.REQUIRED,
            "a".repeat(GROUP_NAME_MAX + 1) to GroupNameIssue.TOO_LONG,
            "Gr\u0000upo" to GroupNameIssue.CONTROL,
            " noc " to GroupNameIssue.DUPLICATE,
            "suporte N2" to GroupNameIssue.DUPLICATE,
        )) {
            vm.onNameChange(typed)
            vm.confirmName(h.env(), groups)
            assertEquals(typed, issue, vm.state.value.nameDialog?.issue)
        }
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals("C28 nem consultado", 0, h.enabledChecks)
        vm.onNameChange("NOC 2")
        assertNull("digitar limpa o aviso", vm.state.value.nameDialog?.issue)
    }

    @Test
    fun nomeRepetidoNoServidorMostraErro() = runTest {
        fake.writeResults.addLast(error(ErrorKind.INVALID_INPUT, "já existe um grupo com esse nome"))
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.INVALID_INPUT, s.error?.kind)
        assertFalse(s.running)
        assertEquals("diálogo continua", "Novo", s.nameDialog?.name)
        assertEquals(ActivityOutcome.FAILED, h.entries().single().outcome)
        assertEquals("INVALID_INPUT", h.entries().single().errorCode)
        assertEquals(0, h.refreshes)
    }

    @Test
    fun c28ModoDesligadoLogoAntes() = runTest {
        h.enabled = false
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(1, h.enabledChecks)
        assertTrue("nada chamado", h.groupCalls.isEmpty())
        assertTrue("nada gravado", h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun outraEscritaEmAndamentoNaoChama() = runTest {
        assertTrue(h.lock.tryAcquire())
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
        assertFalse(vm.state.value.running)
    }

    @Test
    fun semRespostaFechaEAvisa() = runTest {
        fake.writeResults.addLast(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(GroupActionsState(uncertain = GroupWrite.CREATE), vm.state.value)
        assertEquals(1, h.refreshes)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertEquals("nunca repete", 1, h.groupCalls.size)
        vm.consumeUncertain()
        assertNull(vm.state.value.uncertain)
    }

    @Test
    fun sessaoExpirada() = runTest {
        fake.writeResults.addLast(error(ErrorKind.SESSION_EXPIRED))
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(GroupActionsState(), vm.state.value)
    }

    @Test
    fun naoFechaDuranteOEnvio() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val vm = newVm()
        vm.openCreate()
        vm.onNameChange("Novo")
        vm.confirmName(h.env(), groups)
        runCurrent()
        vm.dismiss()
        vm.onNameChange("Outro")
        vm.discard()
        assertTrue(vm.state.value.running)
        assertEquals("Novo", vm.state.value.nameDialog?.name)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(GroupWrite.CREATE, vm.state.value.done?.kind)
    }

    // ------------------------------------------------------------ renomear

    @Test
    fun renomear() = runTest {
        val vm = newVm()
        vm.openRename(noc)
        assertEquals("NOC", vm.state.value.nameDialog?.name)
        vm.onNameChange("NOC Central")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(listOf("g-noc", "NOC Central"), fake.writes.single { it.op == "renameGroup" }.args)
        assertEquals(GroupWriteDone(GroupWrite.RENAME, "g-noc"), vm.state.value.done)
        val e = h.entries().single()
        assertEquals(ActivityAction.GROUP_RENAME, e.action)
        assertEquals("NOC → NOC Central", e.detail)
        assertEquals("NOC Central", e.targetName)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun renomearMesmoNomeFechaSemGravar() = runTest {
        val vm = newVm()
        vm.openRename(noc)
        vm.onNameChange(" NOC ")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(GroupActionsState(), vm.state.value)
        assertTrue(h.groupCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun renomearSoMaiusculasPodeERepetidoNao() = runTest {
        val vm = newVm()
        vm.openRename(noc)
        vm.onNameChange("Suporte n2")
        vm.confirmName(h.env(), groups)
        assertEquals(GroupNameIssue.DUPLICATE, vm.state.value.nameDialog?.issue)
        vm.onNameChange("noc")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(listOf("g-noc", "noc"), fake.writes.single().args)
    }

    @Test
    fun renomearGrupoQueSumiu() = runTest {
        fake.writeResults.addLast(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.openRename(noc)
        vm.onNameChange("Outro")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(GroupActionsState(gone = GroupWrite.RENAME), vm.state.value)
        assertEquals("recarrega", 1, h.refreshes)
    }

    @Test
    fun renomearSemPermissao() = runTest {
        fake.writeResults.addLast(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        vm.openRename(noc)
        vm.onNameChange("Outro")
        vm.confirmName(h.env(), groups)
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertEquals(1, h.refreshes)
    }

    // ------------------------------------------------------------ excluir

    @Test
    fun excluirBloqueadoMostraContagens() = runTest {
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, resourceCount = 3, folderCount = 1, reason = GroupDeleteBlock.SOLE_OWNER)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        assertEquals(GroupDeletePhase.CHECKING, vm.state.value.delete?.phase)
        advanceUntilIdle()
        val d = vm.state.value.delete!!
        assertEquals(GroupDeletePhase.BLOCKED, d.phase)
        assertEquals(GroupDeleteBlock.SOLE_OWNER, d.reason)
        assertEquals(3, d.resourceCount)
        assertEquals(1, d.folderCount)
        // Bloqueado: confirmar não faz nada.
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertTrue("simulação é leitura", "simulateGroupDelete" in fake.calls)
    }

    @Test
    fun excluirBloqueadoPorAindaTerAcesso() = runTest {
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, 2, 0, GroupDeleteBlock.HAS_ACCESS)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        val d = vm.state.value.delete!!
        assertEquals(GroupDeletePhase.BLOCKED, d.phase)
        assertEquals(GroupDeleteBlock.HAS_ACCESS, d.reason)
        assertEquals(2, d.resourceCount)
        assertEquals(0, d.folderCount)
        vm.onDeleteTyped("NOC")
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertTrue("nada é excluído", h.groupCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        // Sem motivo informado e bloqueado: o mais cauteloso (ainda tem acesso).
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false)
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(GroupDeleteBlock.HAS_ACCESS, vm.state.value.delete?.reason)
        vm.dismiss()
        assertEquals(GroupActionsState(), vm.state.value)
    }

    @Test
    fun excluirComConfirmacaoPeloNome() = runTest {
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.CONFIRM, vm.state.value.delete?.phase)
        vm.onDeleteTyped("NO")
        assertFalse(vm.state.value.delete!!.confirmed)
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertTrue("nome errado não chama", h.groupCalls.isEmpty())
        vm.onDeleteTyped(" noc ")
        assertTrue(vm.state.value.delete!!.confirmed)
        vm.confirmDelete(h.env())
        assertTrue(vm.state.value.running)
        advanceUntilIdle()
        assertEquals(listOf("g-noc"), fake.writes.single { it.op == "deleteGroup" }.args)
        assertEquals(GroupActionsState(done = GroupWriteDone(GroupWrite.DELETE, "g-noc")), vm.state.value)
        val e = h.entries().single()
        assertEquals(ActivityAction.GROUP_DELETE, e.action)
        assertEquals("NOC", e.targetName)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun excluirBloqueadoNoEnvioRelêASimulacao() = runTest {
        fake.writeResults.addLast(error(ErrorKind.DELETE_BLOCKED))
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        vm.onDeleteTyped("NOC")
        fake.groupDeleteChecks["g-noc"] = GroupDeleteCheck(false, 2, 1, GroupDeleteBlock.HAS_ACCESS)
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        val d = vm.state.value.delete!!
        assertEquals(GroupDeletePhase.BLOCKED, d.phase)
        assertEquals(GroupDeleteBlock.HAS_ACCESS, d.reason)
        assertEquals(2, d.resourceCount)
        assertEquals(1, d.folderCount)
        assertEquals("", d.typed)
        assertEquals(2, fake.calls.count { it == "simulateGroupDelete" })
        assertEquals(ActivityOutcome.BLOCKED, h.entries().single().outcome)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun simulacaoFalhaETentaDeNovo() = runTest {
        fake.readErrors["simulateGroupDelete"] = error(ErrorKind.UNREACHABLE)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.CHECK_FAILED, vm.state.value.delete?.phase)
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.delete?.checkError?.kind)
        fake.readErrors.remove("simulateGroupDelete")
        vm.retryCheck(h.env())
        advanceUntilIdle()
        assertEquals(GroupDeletePhase.CONFIRM, vm.state.value.delete?.phase)
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun simulacaoComSessaoExpiradaOuGrupoSumido() = runTest {
        fake.readErrors["simulateGroupDelete"] = error(ErrorKind.SESSION_EXPIRED)
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(GroupActionsState(), vm.state.value)

        fake.readErrors["simulateGroupDelete"] = error(ErrorKind.RESOURCE_GONE)
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        assertEquals(GroupActionsState(gone = GroupWrite.DELETE), vm.state.value)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun excluirSemRespostaEC28() = runTest {
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        advanceUntilIdle()
        vm.onDeleteTyped("NOC")
        h.enabled = false
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertTrue("C28: nada chamado", h.groupCalls.isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)

        h.enabled = true
        fake.writeResults.addLast(error(ErrorKind.UNREACHABLE))
        vm.confirmDelete(h.env())
        advanceUntilIdle()
        assertEquals(GroupActionsState(uncertain = GroupWrite.DELETE), vm.state.value)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
    }

    @Test
    fun cancelarFechaSemNada() = runTest {
        val vm = newVm()
        vm.openDelete(h.env(), noc)
        vm.dismiss()
        advanceUntilIdle()
        assertEquals(GroupActionsState(), vm.state.value)
        vm.openCreate()
        vm.onNameChange("Algo")
        vm.discard()
        assertEquals("modo desligado solta o texto", GroupActionsState(), vm.state.value)
        assertTrue(h.groupCalls.isEmpty())
    }
}
