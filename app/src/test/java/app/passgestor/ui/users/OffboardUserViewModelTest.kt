package app.passgestor.ui.users

import app.passgestor.data.DeleteBlock
import app.passgestor.data.DeleteCheck
import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupMemberChange
import app.passgestor.data.GroupRef
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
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
 * F6-04 (contrato 12.4 item 3) · "Desligar colaborador": etapas por status, grupos e MFA, ordem,
 * falha por grupo, paradas, atividade por etapa e nada repetido. Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OffboardUserViewModelTest {

    private val start = Instant.parse("2026-12-27T13:00:00Z")
    private var tick = 0L
    /** Um segundo a mais por entrada: a atividade (mais recente primeiro) mostra a ordem. */
    private val clock: () -> Instant = { start.plusSeconds(tick++) }
    private val activity = TestActivityLog { start }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false }
    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val bruno = user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")
    private val noc = group("NOC", member("id-bruno"), member("id-ana", manager = true), id = "g-noc")
    private val suporte = group("Suporte N2", member("id-bruno", manager = true), id = "g-sup")
    private val outro = group("Financeiro", member("id-ana", manager = true), id = "g-fin")
    private val groups = listOf(suporte, outro, noc)

    private var reloads = 0
    private var groupReloads = 0
    private var expired = 0
    private var writesOn = true
    private val deps = UserActionsDeps(
        fake, activity.log, ana, { reloads++ }, { expired++ }, {},
        writesEnabled = { writesOn },
        reloadGroups = { groupReloads++ },
    )

    @After
    fun cleanup() = activity.delete()

    private fun TestScope.scope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    /** Entradas na ordem em que foram gravadas. */
    private suspend fun entries(): List<ActivityEntry> = activity.log.list().sortedBy { it.at }

    private val ops = setOf("suspendUser", "updateGroupMembers", "resetMfa", "checkDelete")
    private fun opCalls() = fake.calls.filter { it in ops }

    private fun vm(): OffboardUserViewModel = OffboardUserViewModel(clock, scope = CoroutineScope(SupervisorJob()))
        .also { it.start(bruno) }

    private fun TestScope.runAll(
        vm: OffboardUserViewModel = OffboardUserViewModel(clock, scope()).also { it.start(bruno) },
        user: app.passgestor.data.User = bruno,
        groups: List<app.passgestor.data.Group>? = this@OffboardUserViewModelTest.groups,
    ): OffboardUserViewModel {
        vm.requestRun(user, groups)
        vm.confirm(deps, user, groups)
        advanceUntilIdle()
        return vm
    }

    // ================================================================ etapas disponíveis

    @Test
    fun etapasConformeStatusGruposEMfa() {
        val all = OffboardStep.entries.toList()
        assertEquals(all, offboardSteps(UserStatus.ACTIVE, 2))
        assertEquals("sem grupos", listOf(OffboardStep.SUSPEND, OffboardStep.RESET_MFA, OffboardStep.SIMULATE_DELETE),
            offboardSteps(UserStatus.ACTIVE, 0))
        assertEquals("suspenso: sem Suspender", listOf(OffboardStep.REMOVE_GROUPS, OffboardStep.RESET_MFA, OffboardStep.SIMULATE_DELETE),
            offboardSteps(UserStatus.SUSPENDED, 1))
        assertEquals("pendente: sem Suspender nem MFA", listOf(OffboardStep.REMOVE_GROUPS, OffboardStep.SIMULATE_DELETE),
            offboardSteps(UserStatus.PENDING, 1))
        assertEquals("grupos não carregados: a etapa aparece", all, offboardSteps(UserStatus.ACTIVE, null))
    }

    @Test
    fun gruposDeleEmOrdemAlfabetica() {
        assertEquals(listOf(GroupRef("g-noc", "NOC"), GroupRef("g-sup", "Suporte N2")), offboardGroups(bruno.id, groups))
        assertTrue(offboardGroups("id-ninguem", groups).isEmpty())
    }

    @Test
    fun semGruposCarregadosNaoExecuta() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        assertFalse(vm.canRun(bruno, null))
        vm.requestRun(bruno, null)
        assertFalse(vm.state.value.confirming)
        vm.confirm(deps, bruno, null)
        advanceUntilIdle()
        assertTrue(opCalls().isEmpty())
    }

    @Test
    fun todasDesmarcadasNaoExecuta() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        OffboardStep.entries.forEach(vm::toggle)
        assertTrue(vm.selected(bruno, groups).isEmpty())
        assertFalse(vm.canRun(bruno, groups))
        vm.toggle(OffboardStep.SIMULATE_DELETE)
        assertEquals(listOf(OffboardStep.SIMULATE_DELETE), vm.selected(bruno, groups))
        assertTrue(vm.canRun(bruno, groups))
    }

    @Test
    fun cancelarAConfirmacaoNaoChamaNada() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        vm.requestRun(bruno, groups)
        assertTrue(vm.state.value.confirming)
        vm.toggle(OffboardStep.SUSPEND)
        assertFalse("caixas travadas com a confirmação aberta", OffboardStep.SUSPEND in vm.state.value.unchecked)
        vm.dismissConfirm()
        advanceUntilIdle()
        assertFalse(vm.state.value.confirming)
        assertFalse(vm.state.value.started)
        assertTrue(opCalls().isEmpty())
        assertTrue(entries().isEmpty())
    }

    @Test
    fun confirmarSemPedirNaoExecuta() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        vm.confirm(deps, bruno, groups)
        advanceUntilIdle()
        assertTrue(opCalls().isEmpty())
    }

    // ================================================================ execução

    @Test
    fun executaEmOrdemUmaPorVez() = runTest {
        val vm = runAll()
        assertEquals(
            listOf("suspendUser", "updateGroupMembers", "updateGroupMembers", "resetMfa", "checkDelete"),
            opCalls(),
        )
        assertEquals(
            "um grupo por chamada, em ordem alfabética, ele sai",
            listOf(
                "g-noc" to listOf(GroupMemberChange(bruno.id, null)),
                "g-sup" to listOf(GroupMemberChange(bruno.id, null)),
            ),
            fake.memberChanges,
        )
        val s = vm.state.value
        assertEquals(OffboardStep.entries.toList(), s.plan)
        OffboardStep.entries.forEach { assertEquals("$it", StepStatus.Done, s.status[it]) }
        assertTrue(s.groups.all { it.status == StepStatus.Done })
        assertTrue(s.finished)
        assertFalse(s.stopped)
        assertTrue("simulação liberou: Excluir agora", s.canDeleteNow)
        assertEquals("grupos recarregados uma vez", 1, groupReloads)
    }

    @Test
    fun cadaEtapaEsperaAAnterior() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        fake.gate = CompletableDeferred()
        vm.requestRun(bruno, groups)
        vm.confirm(deps, bruno, groups)
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.running)
        assertEquals(StepStatus.Running, s.status[OffboardStep.SUSPEND])
        assertEquals(StepStatus.Waiting, s.status[OffboardStep.REMOVE_GROUPS])
        assertEquals(listOf("suspendUser"), opCalls())
        vm.discard()
        assertTrue("sair durante a execução não apaga", vm.state.value.running)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.finished)
    }

    @Test
    fun desmarcadasFicamPuladas() = runTest {
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(bruno) }
        vm.toggle(OffboardStep.REMOVE_GROUPS)
        vm.toggle(OffboardStep.RESET_MFA)
        runAll(vm)
        assertEquals(listOf("suspendUser", "checkDelete"), opCalls())
        val s = vm.state.value
        assertEquals(StepStatus.Skipped, s.status[OffboardStep.REMOVE_GROUPS])
        assertEquals(StepStatus.Skipped, s.status[OffboardStep.RESET_MFA])
        assertTrue(s.groups.isEmpty())
        assertEquals(0, groupReloads)
    }

    @Test
    fun suspensoSemGruposPulaAsEtapasQueNaoSeAplicam() = runTest {
        val diego = user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED, id = "id-diego")
        val vm = OffboardUserViewModel(clock, scope()).also { it.start(diego) }
        runAll(vm, user = diego)
        assertEquals(listOf("resetMfa", "checkDelete"), opCalls())
        assertEquals(listOf(OffboardStep.RESET_MFA, OffboardStep.SIMULATE_DELETE), vm.state.value.plan)
    }

    @Test
    fun noManagerFalhaSoAqueleGrupo() = runTest {
        // suspender ok; NOC (primeiro) ok; Suporte N2: único gerente; MFA ok.
        fake.writeResults.addAll(listOf(null, null, error(ErrorKind.NO_MANAGER), null))
        val vm = runAll()
        val s = vm.state.value
        assertEquals(StepStatus.Done, s.status[OffboardStep.SUSPEND])
        val groupsStatus = s.status[OffboardStep.REMOVE_GROUPS]
        assertTrue(groupsStatus is StepStatus.Failed)
        assertEquals(ErrorKind.NO_MANAGER, (groupsStatus as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.Done, s.groups.first { it.group.id == "g-noc" }.status)
        val sup = s.groups.first { it.group.id == "g-sup" }.status
        assertEquals(ErrorKind.NO_MANAGER, (sup as StepStatus.Failed).error.kind)
        assertEquals("as seguintes continuam", StepStatus.Done, s.status[OffboardStep.RESET_MFA])
        assertEquals(StepStatus.Done, s.status[OffboardStep.SIMULATE_DELETE])
        assertFalse(s.stopped)
        val sup2 = entries().filter { it.action == ActivityAction.GROUP_MEMBERS }.first { it.targetId == "g-sup" }
        assertEquals(ActivityOutcome.BLOCKED, sup2.outcome)
        assertEquals("NO_MANAGER", sup2.errorCode)
    }

    @Test
    fun sessaoExpiradaParaTudo() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.SESSION_EXPIRED, (s.status[OffboardStep.SUSPEND] as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.REMOVE_GROUPS])
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.RESET_MFA])
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.SIMULATE_DELETE])
        assertTrue(s.groups.all { it.status == StepStatus.NotRun })
        assertTrue(s.stopped)
        assertTrue(s.finished)
        assertFalse(s.canDeleteNow)
        assertEquals(1, expired)
        assertEquals(listOf("suspendUser"), opCalls())
        assertEquals(1, entries().size)
    }

    @Test
    fun sessaoExpiradaNumGrupoParaOsOutrosEAsSeguintes() = runTest {
        fake.writeResults.addAll(listOf(null, error(ErrorKind.SESSION_EXPIRED)))
        val vm = runAll()
        val s = vm.state.value
        assertTrue(s.status[OffboardStep.REMOVE_GROUPS] is StepStatus.Failed)
        assertEquals(StepStatus.NotRun, s.groups.first { it.group.id == "g-sup" }.status)
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.RESET_MFA])
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.SIMULATE_DELETE])
        assertEquals(listOf("suspendUser", "updateGroupMembers"), opCalls())
        assertEquals(1, expired)
    }

    @Test
    fun somenteLeituraNoNucleoParaTudo() = runTest {
        fake.readOnly = true
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.READ_ONLY, (s.status[OffboardStep.SUSPEND] as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.SIMULATE_DELETE])
        assertTrue(s.stopped)
        assertEquals(listOf("suspendUser"), opCalls())
        assertEquals(ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun c28ModoDesligadoNaoChamaNemGrava() = runTest {
        writesOn = false
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.READ_ONLY, (s.status[OffboardStep.SUSPEND] as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.REMOVE_GROUPS])
        assertTrue(s.stopped)
        assertTrue("nada chega ao núcleo", opCalls().isEmpty())
        assertTrue(entries().isEmpty())
    }

    @Test
    fun semRespostaParaAsSeguintes() = runTest {
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.UNREACHABLE, (s.status[OffboardStep.SUSPEND] as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.NotRun, s.status[OffboardStep.REMOVE_GROUPS])
        assertTrue(s.stopped)
        assertEquals(listOf("suspendUser"), opCalls())
        assertEquals(ActivityOutcome.NO_RESPONSE, entries().single().outcome)
        assertEquals("recarrega a lista (C12)", 1, reloads)
    }

    @Test
    fun mfaIndisponivelFalhaSoAEtapa() = runTest {
        fake.writeResults.addAll(listOf(null, null, null, error(ErrorKind.ACTION_UNAVAILABLE)))
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.ACTION_UNAVAILABLE, (s.status[OffboardStep.RESET_MFA] as StepStatus.Failed).error.kind)
        assertEquals(StepStatus.Done, s.status[OffboardStep.SIMULATE_DELETE])
        assertFalse(s.stopped)
    }

    @Test
    fun simulacaoBloqueadaNaoOfereceExcluir() = runTest {
        fake.deleteChecks[bruno.id] = DeleteCheck(false, setOf(DeleteBlock.RESOURCE_OWNER), resourceCount = 2)
        val vm = runAll()
        val s = vm.state.value
        assertEquals(StepStatus.Done, s.status[OffboardStep.SIMULATE_DELETE])
        assertEquals(2, s.simulation?.resourceCount)
        assertFalse(s.canDeleteNow)
    }

    @Test
    fun erroNaSimulacaoFalhaAEtapa() = runTest {
        fake.readErrors["checkDelete"] = error(ErrorKind.UNKNOWN, "erro fictício")
        val vm = runAll()
        val s = vm.state.value
        assertEquals(ErrorKind.UNKNOWN, (s.status[OffboardStep.SIMULATE_DELETE] as StepStatus.Failed).error.kind)
        assertNull(s.simulation)
        assertFalse(s.canDeleteNow)
    }

    // ================================================================ atividade e repetição

    @Test
    fun atividadePorEtapa() = runTest {
        runAll()
        val list = entries()
        assertEquals(
            listOf(ActivityAction.SUSPEND, ActivityAction.GROUP_MEMBERS, ActivityAction.GROUP_MEMBERS, ActivityAction.RESET_MFA),
            list.map { it.action },
        )
        assertTrue(list.all { it.outcome == ActivityOutcome.SUCCESS && it.actorEmail == ana.email })
        val suspend = list[0]
        assertEquals(bruno.id, suspend.targetId)
        assertEquals(bruno.email, suspend.targetEmail)
        val g = list[1]
        assertEquals("g-noc", g.targetId)
        assertEquals("NOC", g.targetName)
        assertEquals("grupo sem e-mail de alvo", "", g.targetEmail)
        assertEquals("−Bruno Lima", g.detail)
        assertEquals("g-sup", list[2].targetId)
        assertFalse("nenhum e-mail no detalhe", list.any { it.detail.contains("@") })
    }

    @Test
    fun nadaERepetido() = runTest {
        fake.writeResults.addAll(listOf(error(ErrorKind.UNKNOWN, "falha fictícia")))
        val vm = runAll()
        val before = opCalls()
        assertEquals("cada operação uma vez", listOf("suspendUser", "updateGroupMembers", "updateGroupMembers", "resetMfa", "checkDelete"), before)
        vm.requestRun(bruno, groups)
        vm.confirm(deps, bruno, groups)
        vm.toggle(OffboardStep.SUSPEND)
        advanceUntilIdle()
        assertEquals("depois de terminar, nada roda de novo", before, opCalls())
        assertFalse(OffboardStep.SUSPEND in vm.state.value.unchecked)
        assertEquals(4, entries().size)
    }

    @Test
    fun sairDepoisDeTerminarRecomeca() = runTest {
        val vm = runAll()
        vm.discard()
        assertEquals(OffboardState(), vm.state.value)
        assertNull(vm.state.value.plan)
    }

    @Test
    fun outroUsuarioRecomeca() {
        val vm = vm()
        vm.toggle(OffboardStep.SUSPEND)
        vm.start(bruno)
        assertTrue("mesmo usuário mantém", OffboardStep.SUSPEND in vm.state.value.unchecked)
        val carla = user("carla@example.com", "Carla", "Dias", id = "id-carla")
        vm.start(carla)
        assertEquals(OffboardState(userId = "id-carla"), vm.state.value)
    }
}
