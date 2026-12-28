package app.passgestor.ui.main

import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupMemberChange
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.ActivityTarget
import app.passgestor.ui.main.GroupHarness.Companion.bruno
import app.passgestor.ui.main.GroupHarness.Companion.carla
import app.passgestor.ui.main.GroupHarness.Companion.diego
import app.passgestor.ui.main.GroupHarness.Companion.pendente
import app.passgestor.ui.main.GroupHarness.Companion.users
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

/** "Gerenciar membros" (contrato 12.5 item 3; C12, C15, C21, C28). Só dados fictícios. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupMembersViewModelTest {

    private val h = GroupHarness()
    private val fake = h.fake
    private val noc = group("NOC", member("id-ana", true), member("id-bruno"), id = "g-noc")

    init {
        fake.groups = listOf(noc)
    }

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm() =
        GroupMembersViewModel(clock = { h.now }, scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    private fun TestScope.started() = newVm().apply { start(noc) }

    @Test
    fun comecaComOsMembrosSemMudanca() = runTest {
        val vm = started()
        val s = vm.state.value
        assertTrue(s.started)
        assertEquals("g-noc", s.groupId)
        assertEquals(2, s.rows.size)
        assertFalse(s.dirty)
        assertFalse("sem mudança não revisa", s.canReview)
        vm.review()
        assertEquals(MembersPhase.EDIT, vm.state.value.phase)
    }

    @Test
    fun adicionarSoAtivoNaoMembroEntraComoMembro() = runTest {
        val vm = started()
        vm.openAdd()
        vm.onQueryChange("car")
        assertEquals("car", vm.state.value.query)
        vm.add(carla)
        val s = vm.state.value
        assertEquals(MemberEdit("id-carla", null, false), s.rows.last())
        assertFalse("busca fecha", s.adding)
        assertEquals("", s.query)
        // Já membro, pendente: ignorados.
        vm.add(bruno)
        vm.add(pendente)
        assertEquals(3, vm.state.value.rows.size)
        assertTrue(vm.state.value.dirty)
    }

    @Test
    fun removerETrocarPapel() = runTest {
        val vm = started()
        vm.remove("id-bruno")
        assertEquals(MemberEdit("id-bruno", false, null), vm.state.value.rows.single { it.userId == "id-bruno" })
        vm.setManager("id-bruno", true)
        assertEquals("quem sai não troca papel", null, vm.state.value.rows.single { it.userId == "id-bruno" }.current)
        vm.undoRemove("id-bruno")
        assertFalse(vm.state.value.dirty)
        vm.setManager("id-bruno", true)
        assertTrue(vm.state.value.rows.single { it.userId == "id-bruno" }.roleChanged)
        // Quem entrou agora e é removido some da lista.
        vm.add(diego)
        vm.remove("id-diego")
        assertTrue(vm.state.value.rows.none { it.userId == "id-diego" })
    }

    @Test
    fun semGerenteBloqueiaRevisarESalvar() = runTest {
        val vm = started()
        vm.setManager("id-ana", false)
        val s = vm.state.value
        assertTrue(s.dirty)
        assertFalse(s.hasManager)
        assertFalse(s.canReview)
        vm.review()
        assertEquals(MembersPhase.EDIT, vm.state.value.phase)
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
    }

    @Test
    fun salvarUmaChamadaComTodasAsMudancas() = runTest {
        val vm = started()
        vm.add(carla)
        vm.remove("id-bruno")
        vm.setManager("id-carla", true)
        vm.setManager("id-ana", false)
        vm.review()
        assertEquals(MembersPhase.REVIEW, vm.state.value.phase)
        val summary = membersSummary(vm.state.value.rows)
        assertEquals(listOf("id-carla"), summary.added.map { it.userId })
        assertEquals(listOf("id-bruno"), summary.removed.map { it.userId })
        assertEquals(listOf("id-ana"), summary.roleChanged.map { it.userId })
        vm.save(h.env(), "NOC", users)
        assertTrue(vm.state.value.running)
        advanceUntilIdle()
        val (id, changes) = fake.memberChanges.single()
        assertEquals("g-noc", id)
        assertEquals(
            setOf(GroupMemberChange("id-ana", false), GroupMemberChange("id-bruno", null), GroupMemberChange("id-carla", true)),
            changes.toSet(),
        )
        assertEquals(1, h.groupCalls.size)
        assertTrue(vm.state.value.done)
        assertEquals(1, h.refreshes)
        assertFalse(h.lock.busy.value)
        val e = h.entries().single()
        assertEquals(ActivityAction.GROUP_MEMBERS, e.action)
        assertEquals(ActivityTarget.GROUP, e.action.target)
        assertEquals("g-noc", e.targetId)
        assertEquals("NOC", e.targetName)
        assertEquals("+Carla Dias (gerente); −Bruno Lima; Ana Souza → membro", e.detail)
        assertFalse("nunca e-mail", e.detail.contains("@"))
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        vm.consumeOutcome()
        assertEquals(GroupMembersState(), vm.state.value)
    }

    @Test
    fun semPermissaoParaAdicionar() = runTest {
        fake.writeResults.addLast(error(ErrorKind.PERMISSION_DENIED))
        val vm = started()
        vm.add(carla)
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.PERMISSION_DENIED, s.error?.kind)
        assertTrue("texto de adicionar", s.errorWithAdditions)
        assertFalse(s.running)
        assertEquals("fica no resumo com o rascunho", MembersPhase.REVIEW, s.phase)
        assertTrue(s.dirty)
        assertEquals(ActivityOutcome.FAILED, h.entries().single().outcome)
        assertEquals("PERMISSION_DENIED", h.entries().single().errorCode)
        assertEquals("recarrega", 1, h.refreshes)
    }

    @Test
    fun semGerenteNoNucleo() = runTest {
        fake.writeResults.addLast(error(ErrorKind.NO_MANAGER))
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertEquals(ErrorKind.NO_MANAGER, vm.state.value.error?.kind)
        assertFalse(vm.state.value.errorWithAdditions)
        assertEquals(ActivityOutcome.BLOCKED, h.entries().single().outcome)
    }

    @Test
    fun c28ModoDesligadoLogoAntes() = runTest {
        h.enabled = false
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertEquals(1, h.enabledChecks)
    }

    @Test
    fun semRespostaFechaEAvisa() = runTest {
        fake.writeResults.addLast(error(ErrorKind.UNREACHABLE))
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertTrue(vm.state.value.uncertain)
        assertEquals(1, h.refreshes)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertEquals("nunca repete", 1, h.groupCalls.size)
    }

    @Test
    fun grupoSumiuESessaoExpirada() = runTest {
        fake.writeResults.addLast(error(ErrorKind.RESOURCE_GONE))
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertTrue(vm.state.value.gone)
        vm.consumeOutcome()

        fake.writeResults.addLast(error(ErrorKind.SESSION_EXPIRED))
        vm.start(noc)
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals(GroupMembersState(), vm.state.value)
    }

    @Test
    fun descartarETrocarDeGrupo() = runTest {
        val vm = started()
        vm.askDiscard()
        assertFalse("sem mudança não pergunta", vm.state.value.askDiscard)
        vm.remove("id-bruno")
        vm.askDiscard()
        assertTrue(vm.state.value.askDiscard)
        vm.keepEditing()
        assertFalse(vm.state.value.askDiscard)
        assertTrue("rascunho fica", vm.state.value.dirty)
        // Lista recarregada com o mesmo grupo não apaga o rascunho.
        vm.start(noc.copy(name = "NOC renomeado"))
        assertTrue(vm.state.value.dirty)
        vm.reset()
        assertEquals(GroupMembersState(), vm.state.value)
        // Outro grupo começa do zero.
        vm.start(noc)
        vm.remove("id-bruno")
        val outro = group("Outro", member("id-carla", true), id = "g-outro")
        vm.start(outro)
        assertEquals("g-outro", vm.state.value.groupId)
        assertFalse(vm.state.value.dirty)
        assertTrue(h.groupCalls.isEmpty())
    }

    @Test
    fun semMudancaAcompanhaALista() = runTest {
        val vm = started()
        val atualizado = noc.copy(members = noc.members + member("id-carla"))
        vm.start(atualizado)
        assertEquals(3, vm.state.value.rows.size)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun naoEditaNemDescartaDuranteOEnvio() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        runCurrent()
        vm.add(carla)
        vm.backToEdit()
        vm.reset()
        vm.save(h.env(), "NOC", users)
        val s = vm.state.value
        assertTrue(s.running)
        assertEquals(MembersPhase.REVIEW, s.phase)
        assertTrue(s.rows.none { it.userId == "id-carla" })
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("uma chamada só", 1, fake.memberChanges.size)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun outraEscritaEmAndamentoNaoChama() = runTest {
        assertTrue(h.lock.tryAcquire())
        val vm = started()
        vm.remove("id-bruno")
        vm.review()
        vm.save(h.env(), "NOC", users)
        advanceUntilIdle()
        assertTrue(h.groupCalls.isEmpty())
        assertFalse(vm.state.value.running)
    }
}
