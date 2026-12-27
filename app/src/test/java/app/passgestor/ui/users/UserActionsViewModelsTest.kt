package app.passgestor.ui.users

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.fakes.TestStrings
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3-01 a F3-04, F3-06, F3-07 (itens "Testável na JVM") e C12-C15 · ViewModels de Convidar,
 * Editar e Detalhe com gateway falso, `ActivityLog` em pasta temporária e relógio fixo.
 * Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserActionsViewModelsTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false; roles = listOf("admin", "user") }
    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val bruno = user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")
    private val carla = user("carla@example.com", "Carla", "Mendes", status = UserStatus.PENDING, id = "id-carla")
    private val diego = user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED, id = "id-diego")
    private val users = listOf(ana, bruno, carla, diego)

    private var reloads = 0
    private var expired = 0
    private val deps = UserActionsDeps(fake, activity.log, ana, { reloads++ }, { expired++ }, {})

    private val texts = ActivityTexts(
        inviteRole = { TestStrings.get(R.string.users_activity_invite_role, it) },
        firstName = TestStrings.get(R.string.users_activity_first_name),
        lastName = TestStrings.get(R.string.users_activity_last_name),
        roleChange = { a, b -> TestStrings.get(R.string.users_activity_role_change, a, b) },
        separator = TestStrings.get(R.string.users_activity_separator),
    )

    @After
    fun cleanup() = activity.delete()

    private fun TestScope.scope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    private suspend fun entries(): List<ActivityEntry> = activity.log.list()

    // ================================================================ Convidar (F3-01)

    private fun TestScope.invite(): InviteUserViewModel = InviteUserViewModel({ now }, scope()).also {
        it.loadRoles(deps)
        advanceUntilIdle()
    }

    private fun InviteUserViewModel.fill(email: String = "novo@example.com", first: String = "Novo", last: String = "Teste") {
        onEmailChange(email)
        onFirstNameChange(first)
        onLastNameChange(last)
    }

    @Test
    fun conviteValidacaoDeCadaCampo() = runTest {
        val vm = invite()
        assertEquals("papel padrão", "user", vm.state.value.role)
        assertFalse(vm.state.value.canSubmit(null))
        assertFalse(vm.state.value.touchedFirstName)

        vm.fill(email = "invalido")
        assertFalse(vm.state.value.emailValid)
        assertFalse(vm.state.value.canSubmit(null))
        vm.onEmailChange("  novo@example.com  ")
        assertTrue(vm.state.value.emailValid)
        assertTrue(vm.state.value.canSubmit(null))

        vm.onFirstNameChange("   ")
        assertTrue(vm.state.value.touchedFirstName)
        assertFalse(vm.state.value.firstNameValid)
        assertFalse(vm.state.value.canSubmit(null))
        vm.onFirstNameChange("Novo")
        vm.onLastNameChange("")
        assertFalse(vm.state.value.lastNameValid)
        assertFalse(vm.state.value.canSubmit(null))
        vm.onLastNameChange("Teste")
        assertTrue(vm.state.value.canSubmit(null))
    }

    @Test
    fun conviteEmailRepetidoDesabilita() = runTest {
        val vm = invite()
        vm.fill(email = "BRUNO@example.COM")
        val existing = findByEmail(users, vm.state.value.email)
        assertEquals("id-bruno", existing?.id)
        assertFalse(vm.state.value.canSubmit(existing))
        vm.submit(deps, users, texts)
        advanceUntilIdle()
        assertTrue("nada chega ao núcleo", fake.writeAttempts.isEmpty())
        assertTrue("validação local não gera entrada (C15)", entries().isEmpty())
    }

    @Test
    fun conviteSemPapelUserObrigaEscolher() = runTest {
        fake.roles = listOf("admin", "operador")
        val vm = invite()
        assertNull(vm.state.value.role)
        vm.fill()
        assertFalse(vm.state.value.canSubmit(null))
        vm.onRoleChange("inexistente")
        assertNull("papel fora da lista ignorado", vm.state.value.role)
        vm.onRoleChange("operador")
        assertEquals("operador", vm.state.value.role)
        assertTrue(vm.state.value.canSubmit(null))
    }

    @Test
    fun conviteFalhaAoCarregarPapeisETentarDeNovo() = runTest {
        fake.listRolesError = FakePassboltGateway.raw("dial tcp: i/o timeout")
        val vm = invite()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.roles.error?.kind)
        vm.fill()
        assertFalse("sem papéis, Enviar desabilitado", vm.state.value.canSubmit(null))

        fake.listRolesError = null
        vm.loadRoles(deps, force = true)
        advanceUntilIdle()
        assertEquals(listOf("admin", "user"), vm.state.value.roles.data)
        assertEquals("user", vm.state.value.role)
        assertTrue(vm.state.value.canSubmit(null))
        assertEquals(0, expired)
    }

    @Test
    fun papeisComSessaoExpiradaVaiAoDesbloqueio() = runTest {
        fake.listRolesError = error(ErrorKind.SESSION_EXPIRED)
        invite()
        assertEquals(1, expired)
    }

    @Test
    fun conviteSucesso() = runTest {
        val vm = invite()
        vm.fill(email = " novo@example.com ", first = " Novo ", last = " Teste ")
        vm.submit(deps, users, texts)
        assertTrue(vm.state.value.submitting)
        vm.onEmailChange("outro@example.com")
        assertEquals("campos travados durante a chamada (C12)", " novo@example.com ", vm.state.value.email)
        vm.submit(deps, users, texts)
        advanceUntilIdle()

        assertEquals(listOf(FakePassboltGateway.Write("inviteUser", listOf("novo@example.com", "Novo", "Teste", "user"))), fake.writes)
        assertEquals("novo@example.com", vm.state.value.doneEmail)
        assertFalse(vm.state.value.submitting)
        assertEquals(1, reloads)
        val e = entries().single()
        assertEquals(ActivityAction.INVITE, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals(fake.invitedId, e.targetId)
        assertEquals("Novo Teste", e.targetName)
        assertEquals("novo@example.com", e.targetEmail)
        assertEquals("papel user", e.detail)
        assertEquals("Ana Souza", e.actorName)

        vm.consumeDone()
        assertEquals("formulário recomeça vazio", InviteFormState(), vm.state.value)
    }

    @Test
    fun conviteErroPreservaODigitado() = runTest {
        val vm = invite()
        vm.fill()
        fake.writeResults.add(error(ErrorKind.UNKNOWN_ROLE))
        vm.submit(deps, users, texts)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.UNKNOWN_ROLE, s.error?.kind)
        assertEquals("novo@example.com", s.email)
        assertEquals("Novo", s.firstName)
        assertNull(s.doneEmail)
        assertEquals(1, entries().size)
        vm.onFirstNameChange("Nova")
        assertNull("editar limpa o erro", vm.state.value.error)
    }

    @Test
    fun conviteSemRespostaNaoRepete() = runTest {
        val vm = invite()
        vm.fill()
        fake.writeResults.add(FakePassboltGateway.raw("context deadline exceeded (Client.Timeout exceeded)"))
        vm.submit(deps, users, texts)
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.error?.kind)
        assertEquals(1, fake.writeAttempts.size)
        assertEquals("recarga única", 1, reloads)
        assertEquals(ActivityOutcome.NO_RESPONSE, entries().single().outcome)
    }

    @Test
    fun conviteSessaoExpirada() = runTest {
        val vm = invite()
        vm.fill()
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        vm.submit(deps, users, texts)
        advanceUntilIdle()
        assertEquals(1, expired)
        assertEquals("SESSION_EXPIRED", entries().single().errorCode)
    }

    @Test
    fun conviteDiscard() = runTest {
        val vm = invite()
        vm.fill()
        vm.discard()
        assertEquals("", vm.state.value.email)
    }

    // ================================================================ Editar (F3-02)

    private fun TestScope.edit(u: app.passgestor.data.User = bruno): EditUserViewModel = EditUserViewModel({ now }, scope()).also {
        it.start(u)
        it.loadRoles(deps)
        advanceUntilIdle()
    }

    @Test
    fun editarBotaoSoComMudanca() = runTest {
        val vm = edit()
        assertEquals("Bruno", vm.state.value.firstName)
        assertFalse(vm.state.value.canSave)
        vm.onFirstNameChange(" Bruno ")
        assertFalse("só espaços não é mudança", vm.state.value.canSave)
        vm.onFirstNameChange("Bruna")
        assertTrue(vm.state.value.canSave)
        vm.onLastNameChange(" ")
        assertFalse("sobrenome vazio", vm.state.value.canSave)
        vm.onLastNameChange("Lima")
        vm.onFirstNameChange("Bruno")
        assertFalse("voltou ao original", vm.state.value.canSave)
    }

    @Test
    fun editarStartNaoApagaODigitado() = runTest {
        val vm = edit()
        vm.onFirstNameChange("Bruna")
        vm.start(bruno)
        assertEquals("Bruna", vm.state.value.firstName)
        vm.start(carla)
        assertEquals("outro usuário: recomeça", "Carla", vm.state.value.firstName)
    }

    @Test
    fun editarPapelAtualForaDaLista() = runTest {
        val op = bruno.copy(role = "operador")
        val vm = edit(op)
        assertEquals(listOf("admin", "user", "operador"), vm.state.value.roleOptions)
        vm.onRoleChange("user")
        assertTrue(vm.state.value.canSave)
        vm.onRoleChange("inexistente")
        assertEquals("user", vm.state.value.role)
    }

    @Test
    fun editarSemAdminSalvaDireto() = runTest {
        val vm = edit()
        vm.onFirstNameChange("Bruna")
        vm.onLastNameChange("Lins")
        vm.save(deps, texts)
        assertNull(vm.state.value.confirm)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("updateUser", listOf("id-bruno", "Bruna", "Lins", "user"))), fake.writes)
        assertTrue(vm.state.value.done)
        assertEquals(1, reloads)
        val e = entries().single()
        assertEquals(ActivityAction.UPDATE, e.action)
        assertEquals("nome, sobrenome", e.detail)
        assertEquals("Bruno Lima", e.targetName)
    }

    @Test
    fun editarPromoverPedeConfirmacaoECancelarNaoChama() = runTest {
        val vm = edit()
        vm.onRoleChange("admin")
        vm.save(deps, texts)
        assertEquals(AdminChange.PROMOTE, vm.state.value.confirm)
        vm.onFirstNameChange("Outro")
        assertEquals("campos travados com a confirmação aberta", "Bruno", vm.state.value.firstName)
        vm.dismissConfirm()
        advanceUntilIdle()
        assertNull(vm.state.value.confirm)
        assertTrue(fake.writeAttempts.isEmpty())
        assertTrue("cancelar não gera entrada (C15)", entries().isEmpty())

        vm.save(deps, texts)
        vm.confirm(deps, texts)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("updateUser", listOf("id-bruno", "Bruno", "Lima", "admin"))), fake.writes)
        assertEquals("papel user → admin", entries().single().detail)
    }

    @Test
    fun editarFormatoCompletoDoDetalhe() = runTest {
        val vm = edit()
        vm.onFirstNameChange("Bruna")
        vm.onLastNameChange("Lins")
        vm.onRoleChange("admin")
        vm.save(deps, texts)
        vm.confirm(deps, texts)
        advanceUntilIdle()
        assertEquals("nome, sobrenome, papel user → admin", entries().single().detail)
    }

    @Test
    fun editarRebaixarAdminPedeConfirmacaoELastAdmin() = runTest {
        val other = user("eva@example.com", "Eva", "Prado", role = "admin", id = "id-eva")
        val vm = edit(other)
        vm.onRoleChange("user")
        vm.save(deps, texts)
        assertEquals(AdminChange.DEMOTE, vm.state.value.confirm)
        fake.writeResults.add(error(ErrorKind.LAST_ADMIN))
        vm.confirm(deps, texts)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.LAST_ADMIN, s.error?.kind)
        assertEquals("continua com o digitado", "user", s.role)
        assertFalse(s.done)
        assertEquals(ActivityOutcome.BLOCKED, entries().single().outcome)
        assertEquals(0, reloads)
    }

    @Test
    fun editarSessaoExpirada() = runTest {
        val vm = edit()
        vm.onFirstNameChange("Bruna")
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        vm.save(deps, texts)
        advanceUntilIdle()
        assertEquals(1, expired)
        assertEquals(ActivityOutcome.FAILED, entries().single().outcome)
    }

    @Test
    fun editarNuncaEnviaEmail() = runTest {
        val vm = edit()
        vm.onFirstNameChange("Bruna")
        vm.save(deps, texts)
        advanceUntilIdle()
        assertFalse(fake.writes.single().args.contains("bruno@example.com"))
    }

    // ================================================================ Detalhe (F3-03, F3-04, F3-06, F3-07)

    private fun TestScope.detail() = UserDetailActionsViewModel({ now }, scope())

    @Test
    fun acoesPorStatus() {
        assertEquals(listOf(DetailAction.RESEND_INVITE), detailActions(UserStatus.PENDING, self = false))
        assertEquals(listOf(DetailAction.RESET_MFA, DetailAction.SUSPEND), detailActions(UserStatus.ACTIVE, self = false))
        assertEquals(listOf(DetailAction.REACTIVATE, DetailAction.RESET_MFA), detailActions(UserStatus.SUSPENDED, self = false))
        for (s in UserStatus.entries) assertTrue("própria conta: nada (C14) $s", detailActions(s, self = true).isEmpty())
        assertFalse("MFA não em Pendente", DetailAction.RESET_MFA in detailActions(UserStatus.PENDING, false))
        assertFalse("Reenviar só em Pendente", DetailAction.RESEND_INVITE in detailActions(UserStatus.ACTIVE, false))
        assertTrue(DetailAction.SUSPEND.needsConfirm)
        assertTrue(DetailAction.RESET_MFA.needsConfirm)
        assertFalse(DetailAction.REACTIVATE.needsConfirm)
        assertFalse(DetailAction.RESEND_INVITE.needsConfirm)
        assertTrue(DetailAction.SUSPEND.backToUsers)
        assertTrue(DetailAction.REACTIVATE.backToUsers)
        assertFalse(DetailAction.RESEND_INVITE.backToUsers)
        assertFalse(DetailAction.RESET_MFA.backToUsers)
    }

    @Test
    fun suspenderCancelarNaoChama() = runTest {
        val vm = detail()
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        assertEquals(DetailAction.SUSPEND, vm.state.value.confirm)
        vm.dismiss()
        advanceUntilIdle()
        assertNull(vm.state.value.confirm)
        assertTrue(fake.writeAttempts.isEmpty())
        assertTrue(entries().isEmpty())
    }

    @Test
    fun suspenderSucesso() = runTest {
        val vm = detail()
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        fake.gate = CompletableDeferred()
        vm.confirm(deps, bruno)
        advanceUntilIdle()
        assertTrue("carregando (C12)", vm.state.value.busy)
        vm.dismiss()
        assertEquals("Cancelar ignorado durante a chamada", DetailAction.SUSPEND, vm.state.value.confirm)
        vm.onAction(deps, bruno, DetailAction.RESET_MFA)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("suspendUser", listOf("id-bruno"))), fake.writes)
        val done = vm.state.value.done
        assertNotNull(done)
        assertEquals(DetailAction.SUSPEND, done!!.action)
        assertEquals("Bruno Lima", done.target.name)
        assertFalse(vm.state.value.busy)
        assertEquals(1, reloads)
        val e = entries().single()
        assertEquals(ActivityAction.SUSPEND, e.action)
        assertEquals("", e.detail)
        vm.consumeDone()
        assertNull(vm.state.value.done)
    }

    @Test
    fun suspenderTravaNaConfirmacao() = runTest {
        val vm = detail()
        vm.onAction(deps, bruno, DetailAction.SUSPEND)
        fake.writeResults.add(error(ErrorKind.LAST_ADMIN))
        vm.confirm(deps, bruno)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ErrorKind.LAST_ADMIN, s.error?.kind)
        assertEquals(DetailAction.SUSPEND, s.errorAction)
        assertEquals("erro mostrado na confirmação", DetailAction.SUSPEND, s.confirm)
        assertNull(s.done)
        assertEquals(ActivityOutcome.BLOCKED, entries().single().outcome)
    }

    @Test
    fun reativarSemConfirmacao() = runTest {
        val vm = detail()
        vm.onAction(deps, diego, DetailAction.REACTIVATE)
        assertNull(vm.state.value.confirm)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("reactivateUser", listOf("id-diego"))), fake.writes)
        assertEquals(DetailAction.REACTIVATE, vm.state.value.done?.action)
        assertEquals(ActivityAction.REACTIVATE, entries().single().action)
    }

    @Test
    fun reativarErro() = runTest {
        val vm = detail()
        fake.writeResults.add(error(ErrorKind.UNKNOWN, "erro fictício"))
        vm.onAction(deps, diego, DetailAction.REACTIVATE)
        advanceUntilIdle()
        assertEquals(ErrorKind.UNKNOWN, vm.state.value.error?.kind)
        assertEquals("erro fictício", vm.state.value.error?.detail)
        assertNull(vm.state.value.done)
    }

    @Test
    fun reenviarConviteENotPending() = runTest {
        val vm = detail()
        vm.onAction(deps, carla, DetailAction.RESEND_INVITE)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("resendInvite", listOf("id-carla"))), fake.writes)
        assertEquals(DetailAction.RESEND_INVITE, vm.state.value.done?.action)
        vm.consumeDone()

        fake.writeResults.add(error(ErrorKind.NOT_PENDING))
        vm.onAction(deps, carla, DetailAction.RESEND_INVITE)
        advanceUntilIdle()
        assertEquals(ErrorKind.NOT_PENDING, vm.state.value.error?.kind)
        fake.writeResults.add(error(ErrorKind.ACTION_UNAVAILABLE))
        vm.onAction(deps, carla, DetailAction.RESEND_INVITE)
        advanceUntilIdle()
        assertEquals(ErrorKind.ACTION_UNAVAILABLE, vm.state.value.error?.kind)
        assertEquals(0, expired)
        assertEquals(listOf(ActivityOutcome.FAILED, ActivityOutcome.FAILED, ActivityOutcome.SUCCESS), entries().map { it.outcome })
    }

    @Test
    fun redefinirMfaCancelarNaoChamaEConfirmarChama() = runTest {
        val vm = detail()
        vm.onAction(deps, bruno, DetailAction.RESET_MFA)
        assertEquals(DetailAction.RESET_MFA, vm.state.value.confirm)
        vm.dismiss()
        advanceUntilIdle()
        assertTrue(fake.writeAttempts.isEmpty())

        vm.onAction(deps, bruno, DetailAction.RESET_MFA)
        vm.confirm(deps, bruno)
        advanceUntilIdle()
        assertEquals(listOf(FakePassboltGateway.Write("resetMfa", listOf("id-bruno"))), fake.writes)
        assertEquals(DetailAction.RESET_MFA, vm.state.value.done?.action)
        assertEquals(ActivityAction.RESET_MFA, entries().single().action)
    }

    @Test
    fun cadaEscritaGeraExatamenteUmaEntrada() = runTest {
        val vm = detail()
        val outcomes = listOf(null, error(ErrorKind.LAST_ADMIN), FakePassboltGateway.raw("dial tcp: i/o timeout"), error(ErrorKind.UNKNOWN))
        for (o in outcomes) {
            fake.writeResults.add(o)
            vm.onAction(deps, diego, DetailAction.REACTIVATE)
            advanceUntilIdle()
            vm.consumeDone()
        }
        assertEquals(outcomes.size, fake.writeAttempts.size)
        assertEquals(outcomes.size, entries().size)
    }
}
