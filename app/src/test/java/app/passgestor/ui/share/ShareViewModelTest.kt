package app.passgestor.ui.share

import app.passgestor.data.ErrorKind
import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.ShareChange
import app.passgestor.data.SharePerson
import app.passgestor.data.ShareSimulation
import app.passgestor.data.User
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.main.MetadataKeyCheck
import app.passgestor.ui.main.MetadataKeyGate
import app.passgestor.ui.passwords.PasswordWriteEnv
import app.passgestor.ui.passwords.PasswordWriteLock
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

/**
 * F5-05 · Compartilhar com gateway falso e `ActivityLog` real (pasta temporária): própria linha,
 * sem dono, simulação (não grava), confirmar (uma entrada de atividade), C28 (modo conferido antes,
 * cancelado antes de chegar não grava) e erros. Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareViewModelTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val actor = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val fake = FakePassboltGateway().apply {
        forceLoggedIn()
        readOnly = false
        permissions = mapOf(
            "r1" to listOf(
                Permission(PermissionKind.USER, "id-ana", "Ana Souza", "ana@example.com", PermissionLevel.OWNER),
                Permission(PermissionKind.USER, "id-bruno", "Bruno Lima", "bruno@example.com", PermissionLevel.READ),
            ),
        )
        shareSimulation = ShareSimulation(
            added = emptyList(),
            removed = listOf(SharePerson("id-bruno", "Bruno Lima", "bruno@example.com")),
        )
    }

    private var enabled = true
    private var expired = 0
    private var gone = 0
    private var refreshes = 0
    private val bruno = ShareKey(PermissionKind.USER, "id-bruno")
    private val ana = ShareKey(PermissionKind.USER, "id-ana")

    @After
    fun tearDown() = activity.delete()

    private val lock = PasswordWriteLock()

    private fun deps(actor: User? = this.actor) = ShareDeps(
        env = PasswordWriteEnv(
            gateway = fake,
            enabled = { enabled },
            activityLog = activity.log,
            actor = actor,
            metadataKey = object : MetadataKeyGate {
                override suspend fun ensureTrusted() = MetadataKeyCheck.Ready
            },
            refreshPasswords = { refreshes++ },
            onSessionExpired = { expired++ },
            lock = lock,
        ),
        resourceName = "PG teste 1",
        onResourceGone = { gone++ },
    )

    private fun TestScope.vm(scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))) =
        ShareViewModel("r1", clock = { now }, scope = scope)

    private suspend fun entries() = activity.log.list()

    @Test
    fun carregaComAPropriaLinhaTravada() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.loaded)
        assertTrue(s.editable)
        assertTrue(s.rows.first().self)
        vm.setLevel(ana, PermissionLevel.READ)
        vm.remove(ana)
        assertFalse("própria linha não muda", vm.state.value.dirty)
        assertFalse("sem mudança não continua", vm.state.value.canContinue)
    }

    @Test
    fun semMeNaoEditaNada() = runTest {
        val vm = vm()
        vm.load(deps(actor = null))
        advanceUntilIdle()
        assertFalse(vm.state.value.editable)
        vm.remove(bruno)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun semDonoNaoContinua() = runTest {
        fake.permissions = mapOf(
            "r1" to listOf(
                Permission(PermissionKind.GROUP, "grp-noc", "NOC", "", PermissionLevel.OWNER),
                Permission(PermissionKind.USER, "id-ana", "Ana Souza", "ana@example.com", PermissionLevel.UPDATE),
            ),
        )
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.setLevel(ShareKey(PermissionKind.GROUP, "grp-noc"), PermissionLevel.READ)
        assertTrue(vm.state.value.dirty)
        assertFalse(vm.state.value.hasOwner)
        assertFalse(vm.state.value.canContinue)
        vm.review(deps())
        advanceUntilIdle()
        assertFalse(fake.calls.contains("simulateShare"))
    }

    @Test
    fun simulacaoMostraResumoENaoGrava() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        assertTrue(vm.state.value.simulating)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(SharePhase.REVIEW, s.phase)
        assertEquals(listOf("id-bruno"), s.simulation!!.removed.map { it.id })
        assertEquals(listOf(listOf(ShareChange(PermissionKind.USER, "id-bruno", null))), fake.shareChanges)
        assertFalse(fake.calls.contains("shareResource"))
        assertTrue("simulação não grava atividade", entries().isEmpty())

        vm.backToDraft()
        assertEquals(SharePhase.DRAFT, vm.state.value.phase)
        assertTrue("rascunho mantido", vm.state.value.dirty)
        assertFalse(fake.calls.contains("shareResource"))
    }

    @Test
    fun confirmarGravaTudoEUmaEntradaDeAtividade() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.setLevel(bruno, PermissionLevel.OWNER)
        vm.review(deps())
        advanceUntilIdle()
        vm.confirm(deps())
        assertTrue(vm.state.value.saving)
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertEquals(listOf(FakePassboltGateway.Write("shareResource", listOf("r1"))), fake.writes)
        assertEquals(listOf(ShareChange(PermissionKind.USER, "id-bruno", PermissionLevel.OWNER)), fake.shareChanges.last())
        assertEquals("C26: lista recarregada", 1, refreshes)
        val e = entries().single()
        assertEquals(ActivityAction.RESOURCE_SHARE, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals("r1", e.targetId)
        assertEquals("PG teste 1", e.targetName)
        assertEquals("", e.targetEmail)
        assertEquals("Bruno Lima → dono", e.detail)
        assertEquals("Ana Souza", e.actorName)

        vm.consumeDone()
        assertFalse(vm.state.value.loaded)
    }

    @Test
    fun modoDesligadoAntesDeConfirmarNaoChamaNemGrava() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        enabled = false
        vm.confirm(deps())
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        assertFalse(fake.calls.contains("shareResource"))
        assertTrue(entries().isEmpty())
    }

    @Test
    fun semDonoDoServidorFicaBloqueada() = runTest {
        fake.writeResults.add(error(ErrorKind.NO_OWNER))
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        vm.confirm(deps())
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.NO_OWNER, s.error?.kind)
        assertTrue(s.errorOnSave)
        assertFalse(s.done)
        assertEquals("rascunho recomeça de quem tem acesso", SharePhase.DRAFT, s.phase)
        assertFalse(s.dirty)
        val e = entries().single()
        assertEquals(ActivityOutcome.BLOCKED, e.outcome)
        assertEquals("NO_OWNER", e.errorCode)
    }

    @Test
    fun semRespostaGravaSemRespostaERecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        val before = fake.calls.count { it == "resourcePermissions" }
        vm.confirm(deps())
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.error?.kind)
        assertEquals(ActivityOutcome.NO_RESPONSE, entries().single().outcome)
        assertEquals("C12: lista recarregada uma vez", 1, refreshes)
        assertEquals(before + 1, fake.calls.count { it == "resourcePermissions" })
        assertEquals("só uma chamada de gravação", 1, fake.writes.size)
    }

    @Test
    fun recusaDoServidorMostraAMensagemERecarregaQuemTemAcesso() = runTest {
        fake.writeResults.add(error(ErrorKind.INVALID_INPUT, "O acesso mudou."))
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.setLevel(bruno, PermissionLevel.UPDATE)
        vm.review(deps())
        advanceUntilIdle()
        fake.permissions = mapOf(
            "r1" to listOf(Permission(PermissionKind.USER, "id-ana", "Ana Souza", "ana@example.com", PermissionLevel.OWNER)),
        )
        vm.confirm(deps())
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("O acesso mudou.", s.error?.detail)
        assertEquals(1, s.rows.size)
        assertEquals(ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun semPermissaoRecarregaALista() = runTest {
        fake.readErrors["simulateShare"] = error(ErrorKind.PERMISSION_DENIED)
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertEquals(SharePhase.DRAFT, vm.state.value.phase)
        assertEquals(1, refreshes)
        assertTrue(entries().isEmpty())
    }

    @Test
    fun itemSumidoAoCarregar() = runTest {
        fake.readErrors["resourcePermissions"] = error(ErrorKind.RESOURCE_GONE)
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        assertEquals(ErrorKind.RESOURCE_GONE, vm.state.value.loadError?.kind)
        assertEquals(1, gone)
        assertFalse(vm.state.value.loaded)
    }

    @Test
    fun sessaoExpiradaNaGravacao() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        vm.confirm(deps())
        advanceUntilIdle()
        assertEquals(1, expired)
        assertEquals("chegou ao núcleo: grava o resultado", ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun outraEscritaDeSenhaEmAndamentoImpedeConfirmar() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        assertTrue(lock.tryAcquire()) // outra tela gravando (C28)
        vm.confirm(deps())
        advanceUntilIdle()
        assertFalse(fake.calls.contains("shareResource"))
        assertFalse(vm.state.value.saving)
        assertTrue(entries().isEmpty())
        lock.release()
        vm.confirm(deps())
        advanceUntilIdle()
        assertTrue(vm.state.value.done)
        assertFalse("trava solta no fim", lock.busy.value)
    }

    @Test
    fun bloqueioDuranteAChamadaGravaSemRespostaESoltaATrava() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = vm(scope)
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.review(deps())
        advanceUntilIdle()
        fake.gate = CompletableDeferred()
        vm.confirm(deps())
        runCurrent()
        assertTrue(lock.busy.value)
        scope.cancel()
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, entries().single().outcome)
        assertFalse(lock.busy.value)
    }

    @Test
    fun resetDescartaORascunho() = runTest {
        val vm = vm()
        vm.load(deps())
        advanceUntilIdle()
        vm.remove(bruno)
        vm.reset()
        assertFalse(vm.state.value.loaded)
        assertFalse(vm.state.value.dirty)
        assertNull(vm.state.value.simulation)
    }
}
