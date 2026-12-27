package app.passgestor.ui.users

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.UiError
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * C12, C13, C15, C16 e F3-01/F3-02 (regras puras) · `ui/users/UserWrites.kt` com gateway falso e
 * `ActivityLog` real em pasta temporária (chave em memória). Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserWritesTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false }
    private val actor = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val target = WriteTarget("id-bruno", "Bruno Lima", "bruno@example.com")

    private var reloads = 0
    private var expired = 0
    private val messages = mutableListOf<String>()

    private fun deps(actor: User? = this.actor) = UserActionsDeps(
        gateway = fake,
        activityLog = activity.log,
        actor = actor,
        reloadUsers = { reloads++ },
        onSessionExpired = { expired++ },
        onMessage = { messages += it },
    )

    private suspend fun entries(): List<ActivityEntry> = activity.log.list()

    @After
    fun cleanup() = activity.delete()

    private suspend fun suspendBruno(d: UserActionsDeps = deps()): UiError? =
        runWrite(d, ActivityAction.SUSPEND, { target }, detail = "ignorado", clock = { now }) { fake.suspendUser(target.id) }

    // ------------------------------------------------------------ outcomeOf / activityEntry

    @Test
    fun resultadoPorCodigo() {
        assertEquals(ActivityOutcome.SUCCESS, outcomeOf(null))
        assertEquals(ActivityOutcome.BLOCKED, outcomeOf(ErrorKind.SELF_ACTION))
        assertEquals(ActivityOutcome.BLOCKED, outcomeOf(ErrorKind.LAST_ADMIN))
        assertEquals(ActivityOutcome.NO_RESPONSE, outcomeOf(ErrorKind.UNREACHABLE))
        for (k in listOf(ErrorKind.SESSION_EXPIRED, ErrorKind.READ_ONLY, ErrorKind.INVALID_INPUT, ErrorKind.UNKNOWN_ROLE,
            ErrorKind.NOT_PENDING, ErrorKind.ACTION_UNAVAILABLE, ErrorKind.UNKNOWN, ErrorKind.CERTIFICATE)) {
            assertEquals("$k", ActivityOutcome.FAILED, outcomeOf(k))
        }
    }

    @Test
    fun entradaSoLevaDetalheEmConviteEEdicao() {
        for (a in ActivityAction.entries) {
            val e = activityEntry(now, actor, a, target, "papel user → admin", null)
            val expected = if (a == ActivityAction.INVITE || a == ActivityAction.UPDATE) "papel user → admin" else ""
            assertEquals("$a", expected, e.detail)
        }
        val e = activityEntry(now, null, ActivityAction.SUSPEND, target, "", ErrorKind.LAST_ADMIN)
        assertEquals("", e.actorName)
        assertEquals("", e.actorEmail)
        assertEquals("LAST_ADMIN", e.errorCode)
        assertEquals(ActivityOutcome.BLOCKED, e.outcome)
        assertEquals("id-bruno", e.targetId)
        assertEquals("Bruno Lima", e.targetName)
        assertEquals("bruno@example.com", e.targetEmail)
        val ok = activityEntry(now, actor, ActivityAction.SUSPEND, target, "", null)
        assertEquals("Ana Souza", ok.actorName)
        assertEquals("ana@example.com", ok.actorEmail)
        assertEquals("", ok.errorCode)
    }

    // ------------------------------------------------------------ runWrite

    @Test
    fun sucessoGravaUmaEntradaERecarregaUmaVez() = runTest {
        assertNull(suspendBruno())
        assertEquals(listOf(FakePassboltGateway.Write("suspendUser", listOf("id-bruno"))), fake.writes)
        val list = entries()
        assertEquals(1, list.size)
        val e = list.single()
        assertEquals(ActivityAction.SUSPEND, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals(now, e.at)
        assertEquals("", e.detail)
        assertEquals(1, reloads)
        assertEquals(0, expired)
    }

    @Test
    fun semRespostaGravaNoResponseERecarregaUmaVez() = runTest {
        fake.writeResults.add(FakePassboltGateway.raw("dial tcp: i/o timeout"))
        val err = suspendBruno()
        assertEquals(ErrorKind.UNREACHABLE, err?.kind)
        assertEquals("nunca repete sozinho (C12)", 1, fake.writeAttempts.size)
        assertEquals(1, reloads)
        val e = entries().single()
        assertEquals(ActivityOutcome.NO_RESPONSE, e.outcome)
        assertEquals("UNREACHABLE", e.errorCode)
    }

    @Test
    fun sessaoExpiradaChamaOnSessionExpiredEGravaFalha() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val err = suspendBruno()
        assertEquals(ErrorKind.SESSION_EXPIRED, err?.kind)
        assertEquals(1, expired)
        assertEquals(0, reloads)
        val e = entries().single()
        assertEquals("Falha · sessão expirada (C13)", ActivityOutcome.FAILED, e.outcome)
        assertEquals("SESSION_EXPIRED", e.errorCode)
    }

    @Test
    fun travasViramBloqueadaSemRecarga() = runTest {
        for (k in listOf(ErrorKind.LAST_ADMIN, ErrorKind.SELF_ACTION)) {
            fake.writeResults.add(error(k))
            assertEquals(k, suspendBruno()?.kind)
        }
        assertEquals(0, reloads)
        assertEquals(0, expired)
        assertEquals(listOf("SELF_ACTION", "LAST_ADMIN"), entries().map { it.errorCode })
        assertTrue(entries().all { it.outcome == ActivityOutcome.BLOCKED })
    }

    @Test
    fun erroDoServidorFicaNaTelaMasNaoNaAtividade() = runTest {
        val serverText = "The user id is not valid. token=abc123"
        fake.writeResults.add(error(ErrorKind.INVALID_INPUT, serverText))
        val err = suspendBruno()
        assertEquals(UiError(ErrorKind.INVALID_INPUT, serverText), err)
        val e = entries().single()
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("INVALID_INPUT", e.errorCode)
        assertFalse("C16: texto do servidor fora da atividade", e.toString().contains("abc123"))
        assertFalse(e.toString().contains("not valid"))
        assertEquals(0, reloads)
    }

    @Test
    fun somenteLeituraNoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        assertEquals(ErrorKind.READ_ONLY, suspendBruno()?.kind)
        assertTrue(fake.writes.isEmpty())
        val e = entries().single()
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("READ_ONLY", e.errorCode)
    }

    @Test
    fun falhaAoGravarAtividadeNaoDerrubaAAcao() = runTest {
        activity.master.failGet = true
        activity.log.list() // força a primeira leitura do cofre falso
        assertNull(suspendBruno())
        assertEquals(1, fake.writes.size)
        assertEquals(1, reloads)
    }

    @Test
    fun alvoLidoDepoisDaChamada() = runTest {
        var createdId = ""
        val err = runWrite(deps(), ActivityAction.INVITE, { WriteTarget(createdId, "Novo Teste", "novo@example.com") }, "papel user", { now }) {
            createdId = fake.inviteUser("novo@example.com", "Novo", "Teste", "user")
        }
        assertNull(err)
        val e = entries().single()
        assertEquals(fake.invitedId, e.targetId)
        assertEquals("papel user", e.detail)
    }

    @Test
    fun canceladaNoMeioGravaSemRespostaERepassaOCancelamento() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        fake.gate = CompletableDeferred()
        var result: Result<UiError?>? = null
        val job = scope.launch { result = runCatching { suspendBruno() } }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        assertTrue(result?.exceptionOrNull() is kotlinx.coroutines.CancellationException || result == null)
        val e = entries().single()
        assertEquals(ActivityOutcome.NO_RESPONSE, e.outcome)
        assertEquals(0, reloads)
    }

    /**
     * Passo a passo do bug (aparelho): com alterações ligadas e a VPN caída, tocar "Suspender"
     * (a chamada fica até 30 s no núcleo), ir a Ajustes > "Sair e apagar chave". O logout espera
     * o mutex do gateway e o `onSignOut` apaga a atividade depois de 5 s; a área logada é
     * cancelada, mas a chamada bloqueante do núcleo (`withContext(io)` no GoPassboltGateway) só
     * devolve depois; aí o `runWrite` cancelado grava "Sem resposta" (NonCancellable) **depois**
     * do `clear()`, e uma entrada com nomes e e-mails sobrevive ao "Sair e apagar chave"
     * (F3-05 item 12).
     */

    @Test
    fun escritaCanceladaNoLogoffNaoGravaDepoisDoClear() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val coreReturns = CompletableDeferred<Unit>()
        scope.launch {
            runWrite(deps(), ActivityAction.SUSPEND, { target }, "", { now }) {
                // Como a chamada Go bloqueante dentro de withContext(io): não interrompe no cancelamento.
                withContext(NonCancellable) { coreReturns.await() }
                fake.suspendUser(target.id)
            }
        }
        runCurrent()
        scope.cancel()            // a área logada some (onSignOut → rota Busy)
        runCurrent()
        activity.log.clear()      // onSignOut: clearActivityLog() depois do timeout do logout
        coreReturns.complete(Unit) // a chamada do núcleo termina (timeout de 30 s)
        advanceUntilIdle()
        assertTrue("atividade sobreviveu ao logoff: ${entries()}", entries().isEmpty())
    }

    // ------------------------------------------------------------ validação local (F3-01 item 3)

    @Test
    fun emailValido() {
        for (ok in listOf("ana@example.com", "  ana@example.com  ", "a.b+c@sub.example.com", "x@y.z")) {
            assertTrue(ok, isValidEmail(ok))
        }
        for (bad in listOf("", "   ", "ana", "ana@", "@example.com", "ana@example", "ana@@example.com",
            "ana@exa@mple.com", "ana souza@example.com", "ana@exam ple.com", "ana@example.com\tx")) {
            assertFalse("'$bad'", isValidEmail(bad))
        }
    }

    @Test
    fun emailRepetidoSemDiferenciarMaiusculas() {
        val users = listOf(user("Bruno@Example.com", id = "id-b", status = UserStatus.SUSPENDED))
        assertEquals("id-b", findByEmail(users, "bruno@example.com")?.id)
        assertEquals("id-b", findByEmail(users, "  BRUNO@EXAMPLE.COM ")?.id)
        assertNull(findByEmail(users, "outro@example.com"))
        assertNull(findByEmail(users, ""))
        assertNull(findByEmail(null, "bruno@example.com"))
    }

    @Test
    fun papelPadraoDoConvite() {
        assertEquals("user", defaultInviteRole(listOf("admin", "user")))
        assertNull("sem user: nenhum escolhido", defaultInviteRole(listOf("admin", "operador")))
        assertNull(defaultInviteRole(emptyList()))
    }

    @Test
    fun mudancaEnvolvendoAdmin() {
        assertEquals(AdminChange.PROMOTE, adminChange("user", "admin"))
        assertEquals(AdminChange.DEMOTE, adminChange("admin", "user"))
        assertNull(adminChange("user", "user"))
        assertNull(adminChange("admin", "admin"))
        assertNull(adminChange("user", "operador"))
    }

    // ------------------------------------------------------------ detalhe da atividade (F3-02 item 8)

    private val texts = ActivityTexts(
        inviteRole = { TestStrings.get(R.string.users_activity_invite_role, it) },
        firstName = TestStrings.get(R.string.users_activity_first_name),
        lastName = TestStrings.get(R.string.users_activity_last_name),
        roleChange = { a, b -> TestStrings.get(R.string.users_activity_role_change, a, b) },
        separator = TestStrings.get(R.string.users_activity_separator),
    )

    @Test
    fun detalheDoUpdate() {
        val before = user("carla@example.com", "Carla", "Mendes", role = "user")
        assertEquals("nome, sobrenome, papel user → admin", texts.updateDetail(before, "Karla", "Mendez", "admin"))
        assertEquals("nome", texts.updateDetail(before, "Karla", "Mendes", "user"))
        assertEquals("sobrenome", texts.updateDetail(before, "Carla", "Mendez", "user"))
        assertEquals("papel user → admin", texts.updateDetail(before, "Carla", "Mendes", "admin"))
        assertEquals("nome, papel user → admin", texts.updateDetail(before, "Karla", "Mendes", "admin"))
        assertEquals("", texts.updateDetail(before, "Carla", "Mendes", "user"))
        assertEquals("pontas do original ignoradas", "", texts.updateDetail(before.copy(firstName = " Carla "), "Carla", "Mendes", "user"))
    }

    @Test
    fun detalheDoConvite() {
        assertEquals("papel user", texts.inviteRole("user"))
    }
}
