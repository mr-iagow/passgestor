package app.passgestor.ui.users

import app.passgestor.data.ErrorKind
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityAction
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
 * F3-13 · Menu "⋮" por usuário: itens por status, nada na própria conta, confirmação antes de
 * suspender e redefinir MFA (`confirm(deps)` com o `target` guardado), uma entrada de atividade
 * por ação. Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserMenuTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false }
    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val bruno = user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")
    private val carla = user("carla@example.com", "Carla", "Mendes", status = UserStatus.PENDING, id = "id-carla")
    private val diego = user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED, id = "id-diego")
    private var reloads = 0
    private val deps = UserActionsDeps(fake, activity.log, ana, { reloads++ }, {}, {})

    @After
    fun cleanup() = activity.delete()

    private fun TestScope.vm() = UserDetailActionsViewModel({ now }, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    private fun run(a: DetailAction) = UserMenuItem.Run(a)

    // ------------------------------------------------------------ itens

    @Test
    fun itensPorStatusNaOrdemDaTabela() {
        assertEquals(listOf(UserMenuItem.Edit, run(DetailAction.RESEND_INVITE), UserMenuItem.Delete), userMenuItems(UserStatus.PENDING, self = false))
        assertEquals(
            listOf(UserMenuItem.Edit, run(DetailAction.RESET_MFA), run(DetailAction.SUSPEND), UserMenuItem.Offboard, UserMenuItem.Delete),
            userMenuItems(UserStatus.ACTIVE, self = false),
        )
        assertEquals(
            listOf(run(DetailAction.REACTIVATE), UserMenuItem.Edit, run(DetailAction.RESET_MFA), UserMenuItem.Offboard, UserMenuItem.Delete),
            userMenuItems(UserStatus.SUSPENDED, self = false),
        )
    }

    @Test
    fun propriaContaSemMenu() {
        for (s in UserStatus.entries) assertTrue("$s", userMenuItems(s, self = true).isEmpty())
    }

    @Test
    fun mesmasAcoesDoDetalhe() {
        for (s in UserStatus.entries) {
            val runs = userMenuItems(s, self = false).filterIsInstance<UserMenuItem.Run>().map { it.action }
            assertEquals("$s", detailActions(s, self = false).toSet(), runs.toSet())
            assertEquals("um Editar por menu", 1, userMenuItems(s, self = false).count { it == UserMenuItem.Edit })
        }
    }

    @Test
    fun vermelhoSoSuspenderEMfa() {
        assertTrue(DetailAction.SUSPEND.danger)
        assertTrue(DetailAction.RESET_MFA.danger)
        assertFalse(DetailAction.REACTIVATE.danger)
        assertFalse(DetailAction.RESEND_INVITE.danger)
    }

    // ------------------------------------------------------------ fluxo pelo menu

    @Test
    fun suspenderPeloMenuPedeConfirmacaoEUsaOTargetGuardado() = runTest {
        val vm = vm()
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        val s = vm.state.value
        assertEquals(DetailAction.SUSPEND, s.confirm)
        assertEquals(bruno, s.target)
        assertTrue("nada chamado antes de confirmar", fake.writeAttempts.isEmpty())

        vm.confirm(deps)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("suspendUser", listOf("id-bruno"))), fake.writes)
        assertEquals(DetailAction.SUSPEND, vm.state.value.done?.action)
        assertEquals("id-bruno", vm.state.value.done?.target?.id)
        val e = activity.log.list().single()
        assertEquals(ActivityAction.SUSPEND, e.action)
        assertEquals("Bruno Lima", e.targetName)
    }

    @Test
    fun cancelarPeloMenuNaoChamaELimpaTarget() = runTest {
        val vm = vm()
        vm.onAction(deps, bruno, DetailAction.RESET_MFA)
        vm.dismiss()
        assertNull(vm.state.value.confirm)
        assertNull(vm.state.value.target)
        vm.confirm(deps)
        advanceUntilIdle()
        assertTrue(fake.writeAttempts.isEmpty())
        assertTrue(activity.log.list().isEmpty())
    }

    @Test
    fun confirmSemConfirmacaoAbertaNaoFazNada() = runTest {
        val vm = vm()
        vm.confirm(deps)
        advanceUntilIdle()
        assertTrue(fake.writeAttempts.isEmpty())
    }

    @Test
    fun redefinirMfaPeloMenu() = runTest {
        val vm = vm()
        vm.onAction(deps, diego, DetailAction.RESET_MFA)
        vm.confirm(deps)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("resetMfa", listOf("id-diego"))), fake.writes)
        assertEquals(ActivityAction.RESET_MFA, activity.log.list().single().action)
    }

    @Test
    fun reativarEReenviarDireto() = runTest {
        val vm = vm()
        vm.onAction(deps, diego, DetailAction.REACTIVATE)
        assertNull(vm.state.value.confirm)
        advanceUntilIdle()
        vm.consumeDone()
        vm.onAction(deps, carla, DetailAction.RESEND_INVITE)
        advanceUntilIdle()
        assertEquals(
            listOf(FakePassboltGateway.Write("reactivateUser", listOf("id-diego")), FakePassboltGateway.Write("resendInvite", listOf("id-carla"))),
            fake.writes,
        )
        assertEquals(listOf(ActivityAction.RESEND_INVITE, ActivityAction.REACTIVATE), activity.log.list().map { it.action })
    }

    @Test
    fun umaAcaoPorVezEmTodasAsLinhas() = runTest {
        val vm = vm()
        fake.gate = CompletableDeferred()
        vm.onAction(deps, diego, DetailAction.REACTIVATE)
        advanceUntilIdle()
        assertTrue(vm.state.value.busy)
        vm.onAction(deps, carla, DetailAction.RESEND_INVITE)
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        assertNull("outra linha não abre confirmação", vm.state.value.confirm)
        assertEquals(diego, vm.state.value.target)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("reactivateUser"), fake.writeAttempts)
        assertEquals(1, activity.log.list().size)
    }

    @Test
    fun erroPeloMenuGuardaAlvoEUmaEntrada() = runTest {
        val vm = vm()
        fake.writeResults.add(error(ErrorKind.LAST_ADMIN))
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        vm.confirm(deps)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.LAST_ADMIN, s.error?.kind)
        assertEquals("nome para a mensagem de F3-09", bruno, s.target)
        assertEquals(ActivityOutcome.BLOCKED, activity.log.list().single().outcome)
        assertEquals(0, reloads)
    }

    @Test
    fun umaEntradaPorAcaoDoMenu() = runTest {
        val vm = vm()
        val plan = listOf(
            Triple(bruno, DetailAction.RESET_MFA, null),
            Triple(bruno, DetailAction.SUSPEND, error(ErrorKind.SELF_ACTION)),
            Triple(diego, DetailAction.REACTIVATE, FakePassboltGateway.raw("dial tcp: i/o timeout")),
            Triple(carla, DetailAction.RESEND_INVITE, error(ErrorKind.NOT_PENDING)),
        )
        for ((u, a, err) in plan) {
            fake.writeResults.add(err)
            vm.onAction(deps, u, a)
            if (a.needsConfirm) vm.confirm(deps)
            advanceUntilIdle()
            vm.consumeDone()
            vm.dismiss()
        }
        assertEquals(plan.size, fake.writeAttempts.size)
        assertEquals(plan.size, activity.log.list().size)
    }
}
