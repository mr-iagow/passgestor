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

/** Criar e renomear pastas (contrato 11.8; C12, C15, C21, C23, C26, C28). Só dados fictícios. */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderActionsViewModelTest {

    private val h = WriteHarness()
    private val fake = h.fake

    private val infra = Folder("f1", "Infra", "", false, PermissionLevel.OWNER)
    private val redes = Folder("f2", "Redes", "f1", false, PermissionLevel.UPDATE)
    private val leitura = Folder("f3", "Leitura", "", false, PermissionLevel.READ)
    private val ilegivel = Folder("f4", "", "", true, PermissionLevel.OWNER)
    private val tree = FolderTree(listOf(infra, redes, leitura, ilegivel), emptyList())

    private val folderOps = setOf("createFolder", "renameFolder")
    private val folderCalls get() = fake.calls.filter { it in folderOps }

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm(scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))) =
        FolderActionsViewModel(clock = { h.now }, scope = scope)

    // ------------------------------------------------------------ criar

    @Test
    fun criarNaRaiz() = runTest {
        fake.writtenFolder = Folder("nova", "Projetos", "", false, PermissionLevel.OWNER)
        val vm = newVm()
        vm.openCreate("")
        assertEquals(FolderWrite.CREATE, vm.state.value.dialog?.kind)
        vm.onNameChange("  Projetos  ")
        vm.confirm(h.env(), tree, parentName = null)
        assertTrue("carregando", vm.state.value.running)
        advanceUntilIdle()
        assertEquals(listOf("Projetos", ""), fake.writes.single { it.op == "createFolder" }.args)
        assertEquals(FolderWriteState(done = FolderWriteDone(FolderWrite.CREATE, "nova")), vm.state.value)
        assertEquals("C26", 1, h.refreshes)
        assertFalse(h.lock.busy.value)
        val e = h.entries().single()
        assertEquals(ActivityAction.FOLDER_CREATE, e.action)
        assertEquals(ActivityTarget.FOLDER, e.action.target)
        assertEquals("nova", e.targetId)
        assertEquals("Projetos", e.targetName)
        assertEquals("em Raiz", e.detail)
        assertEquals("", e.targetEmail)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals("Ana Souza", e.actorName)
        vm.consumeDone()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun criarEmSubpasta() = runTest {
        val vm = newVm()
        vm.openCreate("f1")
        vm.onNameChange("Servidores")
        vm.confirm(h.env(), tree, parentName = "Infra")
        advanceUntilIdle()
        assertEquals(listOf("Servidores", "f1"), fake.writes.single().args)
        assertEquals(FolderWrite.CREATE, vm.state.value.done?.kind)
        assertEquals("pasta-nova", vm.state.value.done?.folderId)
        assertEquals("em Infra", h.entries().single().detail)
    }

    @Test
    fun validacaoLocalNaoChamaOGateway() = runTest {
        val vm = newVm()
        vm.openCreate("")
        for ((typed, issue) in listOf(
            "   " to FolderNameIssue.REQUIRED,
            "a".repeat(FOLDER_NAME_MAX + 1) to FolderNameIssue.TOO_LONG,
            "Pasta\u0007nova" to FolderNameIssue.CONTROL,
            " infra " to FolderNameIssue.DUPLICATE,
            "LEITURA" to FolderNameIssue.DUPLICATE,
        )) {
            vm.onNameChange(typed)
            vm.confirm(h.env(), tree, null)
            assertEquals(typed, issue, vm.state.value.dialog?.issue)
        }
        advanceUntilIdle()
        assertTrue(folderCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals("C28 nem consultado", 0, h.enabledChecks)
        vm.onNameChange("Infra 2")
        assertNull("digitar limpa o aviso", vm.state.value.dialog?.issue)
    }

    @Test
    fun nomeIgualSoContaEntreIrmas() = runTest {
        val vm = newVm()
        vm.openCreate("f1")
        vm.onNameChange("Infra")
        vm.confirm(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals("a mãe não é irmã", listOf("Infra", "f1"), fake.writes.single().args)

        vm.openCreate("f1")
        vm.onNameChange("redes")
        vm.confirm(h.env(), tree, "Infra")
        assertEquals(FolderNameIssue.DUPLICATE, vm.state.value.dialog?.issue)
    }

    @Test
    fun limitesDoNome() {
        assertNull(validateFolderName("a".repeat(FOLDER_NAME_MAX), tree, ""))
        assertNull("emoji conta como um", validateFolderName("\uD83D\uDCC1".repeat(FOLDER_NAME_MAX), tree, ""))
        assertEquals(FolderNameIssue.TOO_LONG, validateFolderName("a".repeat(FOLDER_NAME_MAX + 1), tree, ""))
        assertEquals(FolderNameIssue.CONTROL, validateFolderName("a\u0085b", tree, ""))
        assertNull("ilegível não conta como irmã", validateFolderName("Pasta", tree, ""))
    }

    @Test
    fun cancelarNaoChamaNada() = runTest {
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projetos")
        vm.dismiss()
        advanceUntilIdle()
        assertEquals(FolderWriteState(), vm.state.value)
        assertTrue(folderCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
    }

    // ------------------------------------------------------------ renomear

    @Test
    fun renomear() = runTest {
        fake.folders = listOf(infra, redes)
        val vm = newVm()
        vm.openRename(redes, tree.parentOf(redes))
        val d = vm.state.value.dialog!!
        assertEquals("campo começa com o nome atual", "Redes", d.name)
        assertEquals("f1", d.parentId)
        vm.onNameChange("Redes e Wi-Fi")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(listOf("f2", "Redes e Wi-Fi"), fake.writes.single().args)
        assertEquals(FolderWriteDone(FolderWrite.RENAME, "f2"), vm.state.value.done)
        assertEquals(1, h.refreshes)
        val e = h.entries().single()
        assertEquals(ActivityAction.FOLDER_RENAME, e.action)
        assertEquals("f2", e.targetId)
        assertEquals("Redes e Wi-Fi", e.targetName)
        assertEquals("Redes → Redes e Wi-Fi", e.detail)
        assertEquals("", e.targetEmail)
    }

    @Test
    fun renomearComOMesmoNomeFechaSemGravar() = runTest {
        val vm = newVm()
        vm.openRename(redes, "f1")
        vm.onNameChange("  Redes ")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(FolderWriteState(), vm.state.value)
        assertTrue(folderCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(0, h.refreshes)
    }

    @Test
    fun renomearSoMudandoMaiusculasNaoEDuplicado() = runTest {
        val vm = newVm()
        vm.openRename(infra, "")
        vm.onNameChange("INFRA")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(listOf("f1", "INFRA"), fake.writes.single().args)
    }

    @Test
    fun renomearParaNomeDeIrma() = runTest {
        val vm = newVm()
        vm.openRename(infra, "")
        vm.onNameChange("leitura")
        vm.confirm(h.env(), tree, null)
        assertEquals(FolderNameIssue.DUPLICATE, vm.state.value.dialog?.issue)
        assertTrue(folderCalls.isEmpty())
    }

    @Test
    fun pastaIlegivelNaoAbreRenomear() = runTest {
        val vm = newVm()
        vm.openRename(ilegivel, "")
        assertNull(vm.state.value.dialog)
    }

    // ------------------------------------------------------------ permissão (itens 1 e 2)

    @Test
    fun acoesConformeNivelDaPasta() {
        assertEquals(FolderListActions(create = true), folderListActions(tree, "", browsing = true, writesOn = true))
        assertEquals(FolderListActions(create = true, rename = true, delete = true), folderListActions(tree, "f1", true, true))
        assertEquals("pode editar", FolderListActions(create = true, rename = true, delete = true), folderListActions(tree, "f2", true, true))
        assertEquals("pode ler esconde todas", FolderListActions.NONE, folderListActions(tree, "f3", true, true))
        assertEquals("ilegível: cria, não renomeia nem exclui", FolderListActions(create = true), folderListActions(tree, "f4", true, true))
        val unknown = FolderTree(listOf(Folder("u", "Antiga", "", false)), emptyList())
        assertEquals("nível desconhecido esconde", FolderListActions.NONE, folderListActions(unknown, "u", true, true))
        assertEquals("C11", FolderListActions.NONE, folderListActions(tree, "f1", true, writesOn = false))
        assertEquals("busca ou filtro", FolderListActions.NONE, folderListActions(tree, "", browsing = false, writesOn = true))
        assertEquals("pasta sumiu: falha fechada", FolderListActions.NONE, folderListActions(tree, "sumiu", true, true))
    }

    @Test
    fun acoesSeguemAVisaoDaLista() {
        val view = buildListView(emptyList(), tree, "infra", PasswordFilter.All, "f1", h.now)
        assertEquals(FolderListActions.NONE, folderListActions(tree, view.folderId, view.browsing, true))
        val inFolder = buildListView(emptyList(), tree, "", PasswordFilter.All, "f1", h.now)
        assertEquals(FolderListActions(create = true, rename = true, delete = true), folderListActions(tree, inFolder.folderId, inFolder.browsing, true))
    }

    // ------------------------------------------------------------ C28 e erros

    @Test
    fun modoDesligadoNoMeioNaoChamaNemRegistra() = runTest {
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projetos")
        h.enabled = false // desligado com o diálogo aberto
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertTrue(folderCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertFalse(vm.state.value.running)
        assertFalse(h.lock.busy.value)
        assertEquals("nome mantido no diálogo", "Projetos", vm.state.value.dialog?.name)
        vm.discard()
        assertEquals("tela fecha o diálogo ao desligar", FolderWriteState(), vm.state.value)
    }

    @Test
    fun readOnlyDoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        val vm = newVm()
        vm.openRename(infra, "")
        vm.onNameChange("Infra nova")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        val e = h.entries().single()
        assertEquals("READ_ONLY", e.errorCode)
        assertEquals(ActivityOutcome.FAILED, e.outcome)
    }

    @Test
    fun semRespostaFechaODialogoAvisaERecarrega() = runTest {
        // P2 da revisão: fechar o diálogo evita tocar "Criar" de novo e duplicar a pasta.
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projetos")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(FolderWrite.CREATE, s.uncertain)
        assertNull("diálogo fechado e nome descartado", s.dialog)
        assertNull(s.error)
        assertFalse(s.running)
        vm.consumeUncertain()
        assertNull(vm.state.value.uncertain)
        assertEquals(1, h.refreshes)
        val e = h.entries().single()
        assertEquals(ActivityOutcome.NO_RESPONSE, e.outcome)
        assertEquals("", e.targetId)
        assertEquals("Projetos", e.targetName)
        assertEquals("nenhuma repetição (C12)", 1, fake.writes.size)
    }

    @Test
    fun pastaSumiuFechaEAvisa() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.openRename(redes, "f1")
        vm.onNameChange("Redes 2")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(FolderWriteState(gone = FolderWrite.RENAME), vm.state.value)
        assertEquals("C21: recarrega", 1, h.refreshes)
        val e = h.entries().single()
        assertEquals("RESOURCE_GONE", e.errorCode)
        assertEquals("nome antigo na falha", "Redes", e.targetName)
        vm.consumeGone()
        assertEquals(FolderWriteState(), vm.state.value)
    }

    @Test
    fun maeSumiuAoCriar() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.openCreate("f1")
        vm.onNameChange("Nova")
        vm.confirm(h.env(), tree, "Infra")
        advanceUntilIdle()
        assertEquals(FolderWrite.CREATE, vm.state.value.gone)
    }

    @Test
    fun sessaoExpirada() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projetos")
        vm.confirm(h.env(), tree, null)
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(FolderWriteState(), vm.state.value)
        assertEquals(0, h.refreshes)
    }

    @Test
    fun permissaoNegadaETextoDoServidor() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        fake.writeResults.add(error(ErrorKind.INVALID_INPUT, "nome recusado pelo servidor"))
        val vm = newVm()
        vm.openCreate("f2")
        vm.onNameChange("Nova")
        vm.confirm(h.env(), tree, "Redes")
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertEquals(1, h.refreshes)
        vm.confirm(h.env(), tree, "Redes")
        advanceUntilIdle()
        assertEquals("nome recusado pelo servidor", vm.state.value.error?.detail)
        assertFalse("texto do servidor nunca na atividade", h.entries().any { it.containsAny(listOf("recusado")) })
        assertTrue(h.entries().all { it.targetEmail.isEmpty() })
    }

    @Test
    fun umaEscritaPorVezNoApp() = runTest {
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projetos")
        vm.confirm(h.env(), tree, null)
        runCurrent()
        assertTrue(h.lock.busy.value)
        vm.dismiss()
        vm.onNameChange("Outro")
        assertEquals("não fecha nem edita durante o envio", "Projetos", vm.state.value.dialog?.name)
        val other = newVm()
        other.openRename(infra, "")
        other.onNameChange("Infra 2")
        other.confirm(h.env(), tree, null)
        runCurrent()
        assertEquals(listOf("createFolder"), folderCalls)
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
        vm.openCreate("")
        vm.onNameChange("Projetos")
        vm.confirm(h.env(), tree, null)
        runCurrent()
        scope.coroutineContext[Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun nomeDigitadoForaDoToString() = runTest {
        val vm = newVm()
        vm.openCreate("")
        vm.onNameChange("Projeto secreto")
        assertFalse(vm.state.value.toString().contains("secreto"))
    }

    // ------------------------------------------------------------ textos

    @Test
    fun textos() {
        fun t(k: ErrorKind, c: PasswordWriteContext) = passwordWriteErrorRes(k, c)?.let { TestStrings.get(it) }
        assertEquals("Você não pode criar pastas aqui.", t(ErrorKind.PERMISSION_DENIED, PasswordWriteContext.FOLDER_CREATE))
        assertEquals("Você não pode renomear esta pasta.", t(ErrorKind.PERMISSION_DENIED, PasswordWriteContext.FOLDER_RENAME))
        assertEquals("Esta pasta não está mais disponível para você.", t(ErrorKind.RESOURCE_GONE, PasswordWriteContext.FOLDER_RENAME))
        assertEquals(
            "A pasta onde você ia criar não está mais disponível para você.",
            t(ErrorKind.RESOURCE_GONE, PasswordWriteContext.FOLDER_CREATE),
        )
        assertEquals(
            "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista.",
            t(ErrorKind.UNREACHABLE, PasswordWriteContext.FOLDER_CREATE),
        )
        assertEquals("Já existe uma pasta com esse nome aqui.", TestStrings.get(folderIssueRes(FolderNameIssue.DUPLICATE)))
        assertEquals("Raiz (só você)", TestStrings.get(R.string.passwords_root_private))
        assertEquals("Raiz (sem pasta)", TestStrings.get(R.string.passwords_folder_root_choice))
        assertEquals("Pasta criada.", TestStrings.get(R.string.passwords_folder_created))
        assertEquals("Pasta renomeada.", TestStrings.get(R.string.passwords_folder_renamed))
        assertEquals("Nova pasta", TestStrings.get(R.string.passwords_folder_new))
        assertEquals("Renomear pasta", TestStrings.get(R.string.passwords_folder_rename))
    }
}
