package app.passgestor.ui.users

import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityAction
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Fase 6 (contrato 12.3 e 12.4 item 3; aceite item 9) · "Desligar colaborador": a atividade de
 * grupo (GROUP_MEMBERS, "−Nome") nunca leva e-mail, nem quando o usuário não tem nome (o
 * `User.fullName` cairia no e-mail). Regressão do B1 da revisão da Fase 6. Dados fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OffboardActivityPrivacyTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val activity = TestActivityLog { now }
    private val fake = FakePassboltGateway().apply { forceLoggedIn(); readOnly = false }
    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    private val deps = UserActionsDeps(fake, activity.log, ana, {}, {}, {}, writesEnabled = { true }, reloadGroups = {})

    @After
    fun cleanup() = activity.delete()

    @Test
    fun personNameNuncaEEmail() {
        assertEquals("Bruno Lima", personName(user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")))
        assertEquals("só o nome", "Bruno", personName(user("bruno@example.com", "Bruno", "", id = "id-bruno")))
        val semNome = user("semnome@example.com", "", " ", id = "5c1d2e3f-0000-4000-8000-00000000000b")
        assertEquals("sem nome: começo do id", "5c1d2e3f", personName(semNome))
        assertEquals("o fullName cairia no e-mail", "semnome@example.com", semNome.fullName)
    }

    @Test
    fun removerDosGruposSemNomeNaoGravaEmail() = runTest {
        val semNome = user("semnome@example.com", "", "", id = "id-sem-nome")
        val groups = listOf(group("NOC", member("id-sem-nome"), member("id-ana", true), id = "g-noc"))
        val vm = OffboardUserViewModel({ now }, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        vm.start(semNome)
        vm.requestRun(semNome, groups)
        vm.confirm(deps, semNome, groups)
        advanceUntilIdle()
        val g = activity.log.list().single { it.action == ActivityAction.GROUP_MEMBERS }
        assertEquals("−id-sem-n", g.detail)
        assertEquals("", g.targetEmail)
        assertFalse(g.detail.contains("@"))
        assertFalse(g.targetName.contains("@"))
    }
}
