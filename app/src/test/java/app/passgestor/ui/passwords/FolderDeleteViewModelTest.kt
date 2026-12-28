package app.passgestor.ui.passwords

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Folder
import app.passgestor.data.PermissionLevel
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.ActivityTarget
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

/** Excluir pasta, só vazia (contrato 12.6; C12, C15, C21, C26, C28). Só dados fictícios. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderDeleteViewModelTest {

    private val h = WriteHarness()
    private val fake = h.fake

    private val infra = Folder("f1", "Infra", "", false, PermissionLevel.OWNER)
    private val redes = Folder("f2", "Redes", "f1", false, PermissionLevel.UPDATE)
    private val vazia = Folder("f3", "Antiga", "f1", false, PermissionLevel.OWNER)
    private val leitura = Folder("f4", "Leitura", "", false, PermissionLevel.READ)
    private val ilegivel = Folder("f5", "", "", true, PermissionLevel.OWNER)
    private val naRaiz = Folder("f6", "Arquivo", "", false, PermissionLevel.OWNER)
    private val item = res("r1", "Roteador", folder = "f2")
    private val tree = FolderTree(listOf(infra, redes, vazia, leitura, ilegivel, naRaiz), listOf(item))

    private val deleteCalls get() = fake.calls.filter { it == "deleteFolder" }

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm(scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))) =
        FolderActionsViewModel(clock = { h.now }, scope = scope)

    // ------------------------------------------------------------ vazia ou não

    @Test
    fun vaziaSegundoAArvoreCarregada() {
        assertTrue(folderIsEmpty(tree, "f3"))
        assertTrue(folderIsEmpty(tree, "f6"))
        assertFalse("tem subpastas", folderIsEmpty(tree, "f1"))
        assertFalse("tem item", folderIsEmpty(tree, "f2"))
    }

    @Test
    fun naoVaziaAbreSoOAvisoSemChamar() = runTest {
        val vm = newVm()
        vm.openDelete(infra, tree)
        assertEquals(FolderDeleteDialog("f1", "Infra", "", notEmpty = true), vm.state.value.delete)
        vm.confirmDelete(h.env(), tree, null)
        vm.openDelete(redes, tree)
        assertEquals("só um item dentro também bloqueia", true, vm.state.value.delete?.notEmpty)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertTrue(deleteCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals("C28 nem consultado", 0, h.enabledChecks)
        assertEquals(0, h.refreshes)
        vm.dismiss()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun excluirVaziaSobeParaAMaeERecarrega() = runTest {
        val vm = newVm()
        vm.openDelete(vazia, tree)
        assertEquals(FolderDeleteDialog("f3", "Antiga", "f1", notEmpty = false), vm.state.value.delete)
        vm.confirmDelete(h.env(), tree, parentName = "Infra")
        assertTrue("carregando", vm.state.value.running)
        advanceUntilIdle()
        assertEquals(listOf("f3"), fake.writes.single { it.op == "deleteFolder" }.args)
        assertEquals(
            FolderWriteState(done = FolderWriteDone(FolderWrite.DELETE, "f3"), leaveTo = "f1"),
            vm.state.value,
        )
        assertEquals("C26", 1, h.refreshes)
        assertFalse(h.lock.busy.value)
        val e = h.entries().single()
        assertEquals(ActivityAction.FOLDER_DELETE, e.action)
        assertEquals(ActivityTarget.FOLDER, e.action.target)
        assertEquals("f3", e.targetId)
        assertEquals("Antiga", e.targetName)
        assertEquals("em Infra", e.detail)
        assertEquals("", e.targetEmail)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals("Ana Souza", e.actorName)
        vm.consumeDone()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun excluirNaRaizDetalheEmRaiz() = runTest {
        val vm = newVm()
        vm.openDelete(naRaiz, tree)
        vm.confirmDelete(h.env(), tree, parentName = null)
        advanceUntilIdle()
        assertEquals("", vm.state.value.leaveTo)
        assertEquals("em Raiz", h.entries().single().detail)
    }

    @Test
    fun arvoreRecarregadaComConteudoViraAviso() = runTest {
        val vm = newVm()
        vm.openDelete(vazia, tree)
        val reloaded = FolderTree(
            listOf(infra, redes, vazia),
            listOf(res("r9", "Nova", folder = "f3")),
        )
        vm.confirmDelete(h.env(), reloaded, "Infra")
        advanceUntilIdle()
        assertEquals(true, vm.state.value.delete?.notEmpty)
        assertFalse(vm.state.value.running)
        assertTrue(deleteCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun naoVazioDoNucleoMostraOAvisoERecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.NOT_EMPTY, "a pasta não está vazia"))
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(FolderWriteState(delete = FolderDeleteDialog("f3", "Antiga", "f1", notEmpty = true)), vm.state.value)
        assertEquals("recarrega para mostrar o conteúdo", 1, h.refreshes)
        assertFalse(h.lock.busy.value)
        val e = h.entries().single()
        assertEquals("NOT_EMPTY", e.errorCode)
        assertEquals(ActivityOutcome.BLOCKED, e.outcome)
        assertFalse("texto do servidor nunca na atividade", e.containsAny(listOf("vazia")))
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals("aviso não tem 'Excluir' (C12)", 1, deleteCalls.size)
    }

    // ------------------------------------------------------------ nível (mesmas condições de renomear)

    @Test
    fun acaoConformeNivelDaPasta() {
        assertFalse("raiz não se exclui", folderListActions(tree, "", true, true).delete)
        assertTrue("dono", folderListActions(tree, "f1", true, true).delete)
        assertTrue("pode editar", folderListActions(tree, "f2", true, true).delete)
        assertFalse("pode ler", folderListActions(tree, "f4", true, true).delete)
        assertFalse("ilegível", folderListActions(tree, "f5", true, true).delete)
        val unknown = FolderTree(listOf(Folder("u", "Antiga", "", false)), emptyList())
        assertFalse("nível desconhecido", folderListActions(unknown, "u", true, true).delete)
        assertFalse("C11", folderListActions(tree, "f3", true, writesOn = false).delete)
        assertFalse("busca ou filtro", folderListActions(tree, "f3", browsing = false, writesOn = true).delete)
        assertFalse("pasta sumiu", folderListActions(tree, "sumiu", true, true).delete)
    }

    @Test
    fun pastaIlegivelNaoAbreExcluir() = runTest {
        val vm = newVm()
        vm.openDelete(ilegivel, tree)
        assertNull(vm.state.value.delete)
    }

    @Test
    fun nomeDaMaeParaAAtividade() {
        assertNull("raiz", folderParentName(tree, "", "Pasta sem nome legível"))
        assertEquals("Infra", folderParentName(tree, "f1", "Pasta sem nome legível"))
        assertEquals("Pasta sem nome legível", folderParentName(tree, "f5", "Pasta sem nome legível"))
    }

    // ------------------------------------------------------------ C28, C12 e erros

    @Test
    fun cancelarNaoChamaNada() = runTest {
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.dismiss()
        advanceUntilIdle()
        assertEquals(FolderWriteState(), vm.state.value)
        assertTrue(deleteCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
    }

    @Test
    fun modoDesligadoNoMeioNaoChamaNemRegistra() = runTest {
        val vm = newVm()
        vm.openDelete(vazia, tree)
        h.enabled = false
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertTrue(deleteCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertFalse(vm.state.value.running)
        assertFalse(h.lock.busy.value)
        vm.discard()
        assertEquals("tela fecha ao desligar", FolderWriteState(), vm.state.value)
    }

    @Test
    fun semRespostaFechaAvisaSobeERecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(FolderWriteState(uncertain = FolderWrite.DELETE, leaveTo = "f1"), vm.state.value)
        assertEquals(1, h.refreshes)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertEquals("nenhuma repetição (C12)", 1, fake.writes.size)
        vm.consumeUncertain()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun pastaSumiuRecarregaEAvisa() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(FolderWriteState(gone = FolderWrite.DELETE, leaveTo = "f1"), vm.state.value)
        assertEquals("C21: recarrega", 1, h.refreshes)
        assertEquals("RESOURCE_GONE", h.entries().single().errorCode)
        vm.consumeGone()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun sessaoExpirada() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(FolderWriteState(), vm.state.value)
        assertEquals(0, h.refreshes)
    }

    @Test
    fun permissaoNegadaFicaNoDialogoERecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.PERMISSION_DENIED, s.error?.kind)
        assertEquals("f3", s.delete?.folderId)
        assertFalse(s.running)
        assertEquals(1, h.refreshes)
        assertEquals(ActivityOutcome.FAILED, h.entries().single().outcome)
    }

    @Test
    fun readOnlyDoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertEquals("READ_ONLY", h.entries().single().errorCode)
    }

    @Test
    fun umaEscritaPorVezNoApp() = runTest {
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        runCurrent()
        assertTrue(h.lock.busy.value)
        vm.dismiss()
        vm.openDelete(naRaiz, tree)
        vm.openCreate("")
        assertEquals("não fecha nem troca durante o envio", "f3", vm.state.value.delete?.folderId)
        val other = newVm()
        other.openDelete(naRaiz, tree)
        other.confirmDelete(h.env(), tree, null)
        runCurrent()
        assertEquals(listOf("deleteFolder"), deleteCalls)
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
        vm.openDelete(vazia, tree)
        vm.confirmDelete(h.env(), tree, "Infra")
        runCurrent()
        scope.coroutineContext[Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun nomeDaPastaForaDoToString() = runTest {
        val vm = newVm()
        vm.openDelete(vazia, tree)
        assertFalse(vm.state.value.toString().contains("Antiga"))
    }

    // ------------------------------------------------------------ textos

    @Test
    fun textos() {
        fun t(k: ErrorKind) = passwordWriteErrorRes(k, PasswordWriteContext.FOLDER_DELETE)?.let { TestStrings.get(it) }
        assertEquals("Você não pode excluir esta pasta.", t(ErrorKind.PERMISSION_DENIED))
        assertEquals("Esta pasta não está mais disponível para você.", t(ErrorKind.RESOURCE_GONE))
        assertEquals("Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista.", t(ErrorKind.UNREACHABLE))
        assertEquals("A pasta não está vazia. Mova ou exclua o que está dentro antes.", t(ErrorKind.NOT_EMPTY))
        assertEquals("Pasta excluída.", TestStrings.get(folderDoneMessageRes(FolderWrite.DELETE)))
        assertEquals("Pasta criada.", TestStrings.get(folderDoneMessageRes(FolderWrite.CREATE)))
        assertEquals("Pasta renomeada.", TestStrings.get(folderDoneMessageRes(FolderWrite.RENAME)))
        assertEquals("Excluir pasta", TestStrings.get(R.string.passwords_folder_delete))
        assertEquals("Excluir a pasta Antiga?", TestStrings.get(R.string.passwords_folder_delete_title, "Antiga"))
        assertEquals("Não é possível excluir Infra", TestStrings.get(R.string.passwords_folder_not_empty_title, "Infra"))
    }
}
