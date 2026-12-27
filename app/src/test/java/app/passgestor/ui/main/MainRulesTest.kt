package app.passgestor.ui.main

import app.passgestor.data.HealthLevel
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.healthOf
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.FakePassboltGateway.Companion.sampleUsers
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.security.CallEntry
import app.passgestor.security.StoredAccount
import app.passgestor.ui.users.UserCounts
import app.passgestor.ui.users.countUsers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras da área logada (F2-07, F2-08, F2-11, F2-12, F2-13, F2-17). Dados fictícios. */
class MainRulesTest {

    // ------------------------------------------------------------ servidor (F2-08 item 4)

    @Test
    fun serverSummaryFalhaTemPrioridade() {
        val h = healthOf(gpg = HealthLevel.FAIL, smtp = HealthLevel.WARN, ssl = HealthLevel.FAIL)
        assertEquals(ServerSummary(HealthLevel.FAIL, listOf(HealthItem.GPG, HealthItem.SSL)), serverSummary(h))
    }

    @Test
    fun serverSummaryAtencao() {
        val h = healthOf(smtp = HealthLevel.WARN, database = HealthLevel.WARN, application = HealthLevel.UNKNOWN)
        assertEquals(ServerSummary(HealthLevel.WARN, listOf(HealthItem.DATABASE, HealthItem.SMTP)), serverSummary(h))
    }

    @Test
    fun serverSummaryTudoOkOuAlgumOkComDesconhecidos() {
        assertEquals(ServerSummary(HealthLevel.OK, emptyList()), serverSummary(healthOf()))
        val u = HealthLevel.UNKNOWN
        assertEquals(
            ServerSummary(HealthLevel.OK, emptyList()),
            serverSummary(healthOf(application = u, database = u, gpg = u, ssl = u)),
        )
    }

    @Test
    fun serverSummaryTudoDesconhecidoSemInformacao() {
        val u = HealthLevel.UNKNOWN
        assertEquals(
            ServerSummary(HealthLevel.UNKNOWN, emptyList()),
            serverSummary(healthOf(u, u, u, u, u)),
        )
    }

    @Test
    fun itensDaSaudeNaOrdemDaTelaEDetalhe() {
        assertEquals(listOf("application", "database", "gpg", "ssl", "smtp"), HealthItem.entries.map { it.key })
        val h = healthOf(smtp = HealthLevel.WARN, details = mapOf("smtp" to "  warn: tlsDisabled ", "gpg" to " "))
        assertEquals(HealthLevel.WARN, h.levelOf(HealthItem.SMTP))
        assertEquals("warn: tlsDisabled", h.detailOf(HealthItem.SMTP))
        assertNull("vazio vira null", h.detailOf(HealthItem.GPG))
        assertNull(h.detailOf(HealthItem.SSL))
    }

    // ------------------------------------------------------------ precisa de atenção (F2-08 item 6)

    @Test
    fun atencaoVaziaSemPendentesESaudeOk() {
        assertTrue(attentionItems(UserCounts(5, 5, 0, 0, 1), healthOf()).isEmpty())
        assertTrue("sem dados ainda", attentionItems(null, null).isEmpty())
    }

    @Test
    fun atencaoPendentesESaude() {
        val counts = countUsers(sampleUsers() + user("eva@example.com", status = app.passgestor.data.UserStatus.PENDING))
        val h = healthOf(smtp = HealthLevel.WARN, gpg = HealthLevel.FAIL)
        val items = attentionItems(counts, h)
        assertEquals(
            listOf(
                Attention.PendingInvites(2),
                Attention.Server(ServerSummary(HealthLevel.FAIL, listOf(HealthItem.GPG, HealthItem.SMTP))),
            ),
            items,
        )
    }

    @Test
    fun atencaoSoComAvisoDeSaude() {
        val items = attentionItems(UserCounts.EMPTY, healthOf(ssl = HealthLevel.WARN))
        assertEquals(listOf(Attention.Server(ServerSummary(HealthLevel.WARN, listOf(HealthItem.SSL)))), items)
        assertEquals(
            "saúde desconhecida não é atenção",
            emptyList<Attention>(),
            attentionItems(UserCounts.EMPTY, healthOf(HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN)),
        )
    }

    @Test
    fun contadoresDoPainelBatemComAbaUsuarios() {
        val c = countUsers(sampleUsers())
        assertEquals(UserCounts(all = 5, active = 3, pending = 1, suspended = 1, admins = 1), c)
    }

    // ------------------------------------------------------------ grupos (F2-11, F2-12)

    private val groups = listOf(
        group("Suporte", member("id-ana"), member("id-bruno", manager = true), id = "g-sup"),
        group("Ágil", member("id-ana", manager = true), id = "g-agil"),
        group("banco", member("id-bruno"), id = "g-banco"),
    )

    @Test
    fun gruposDoUsuarioEmOrdemAlfabeticaComPapel() {
        val rows = userGroups("id-ana", groups)
        assertEquals(listOf("Ágil", "Suporte"), rows.map { it.group.name })
        assertEquals(listOf(true, false), rows.map { it.manager })
        assertEquals(listOf("banco", "Suporte"), userGroups("id-bruno", groups).map { it.group.name })
        assertTrue("sem grupos", userGroups("id-carla", groups).isEmpty())
        assertTrue(userGroups("id-ana", emptyList()).isEmpty())
    }

    @Test
    fun sortedGroupsIgnoraAcentoEMaiuscula() {
        assertEquals(listOf("Ágil", "banco", "Suporte"), sortedGroups(groups).map { it.name })
    }

    @Test
    fun membrosGerentesPrimeiroDepoisNomeEDesconhecidosNoFim() {
        val users = sampleUsers()
        val g = group(
            "Time",
            member("id-diego"),
            member("id-ana"),
            member("desconhecido-123456789", manager = true),
            member("id-bruno", manager = true),
            member("zz-fantasma"),
        )
        val rows = groupMembers(g, users)
        assertEquals(
            listOf("id-bruno", "desconhecido-123456789", "id-ana", "id-diego", "zz-fantasma"),
            rows.map { it.userId },
        )
        assertEquals("Bruno", rows[0].user?.firstName)
        assertNull(rows[1].user)
        assertEquals("desconhe", rows[1].shortId)
        assertEquals(2, g.managerCount)
    }

    // ------------------------------------------------------------ registro de chamadas (F2-17)

    private fun call(outcome: String) = CallEntry(Instant.EPOCH, "GET", "/users.json", 200, 1, outcome)

    @Test
    fun isErrorCallTudoQueNaoEOk() {
        assertFalse(isErrorCall(call("ok")))
        for (o in listOf("http_error", "timeout", "tls_error", "network_error", "novo_valor", "", "OK")) {
            assertTrue(o, isErrorCall(call(o)))
        }
    }

    @Test
    fun callOutcomeOf() {
        assertEquals(CallOutcome.OK, CallOutcome.of("ok"))
        assertEquals(CallOutcome.TLS_ERROR, CallOutcome.of("tls_error"))
        assertEquals(CallOutcome.OTHER, CallOutcome.of(""))
        assertEquals(CallOutcome.OTHER, CallOutcome.of("xyz"))
    }

    @Test
    fun filterCallsMantemOrdem() {
        val list = listOf(call("ok"), call("timeout"), call("ok"), call("http_error"))
        assertEquals(list, filterCalls(list, onlyErrors = false))
        assertEquals(listOf("timeout", "http_error"), filterCalls(list, onlyErrors = true).map { it.outcome })
        assertTrue(filterCalls(emptyList(), true).isEmpty())
    }

    @Test
    fun durationTextMsOuSegundos() {
        assertEquals(DurationText("182", seconds = false), durationText(182))
        assertEquals(DurationText("0", seconds = false), durationText(0))
        assertEquals(DurationText("0", seconds = false), durationText(-5))
        assertEquals(DurationText("999", seconds = false), durationText(999))
        assertEquals(DurationText("1,0", seconds = true), durationText(1000))
        assertEquals(DurationText("1,2", seconds = true), durationText(1234))
        assertEquals(DurationText("30,0", seconds = true), durationText(30_000))
    }

    @Test
    fun formatCallTimeHoraLocal() {
        val at = Instant.parse("2026-12-27T10:05:09.123Z")
        assertEquals("27/12 10:05:09", formatCallTime(at, ZoneOffset.UTC))
        assertEquals("27/12 07:05:09", formatCallTime(at, ZoneId.of("America/Sao_Paulo")))
        assertEquals("virada do dia", "26/12 23:30:00", formatCallTime(Instant.parse("2026-12-27T02:30:00Z"), ZoneId.of("America/Sao_Paulo")))
    }

    // ------------------------------------------------------------ conta e servidor (F2-07)

    @Test
    fun groupFingerprintEmGruposDeQuatro() {
        val fp = "0123456789abcdef0123456789abcdef01234567"
        val expected = "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567"
        assertEquals(expected, groupFingerprint(fp))
        assertEquals(expected, groupFingerprint("01:23:45:67:89:ab:cd:ef 0123456789abcdef01234567"))
        assertEquals("", groupFingerprint(""))
    }

    @Test
    fun hostOfUrl() {
        assertEquals("passbolt.example.com", hostOf("https://passbolt.example.com"))
        assertEquals("passbolt.example.com", hostOf("  https://passbolt.example.com:8443/app  "))
        assertNull(hostOf(""))
        assertNull(hostOf(null))
        assertNull(hostOf("não é url"))
    }

    private fun account(name: String?, email: String?) =
        StoredAccount("https://passbolt.example.com", "0".repeat(40), null, name, email)

    @Test
    fun accountInitialsPrefereMeDepoisNomeGuardadoDepoisEmail() {
        val me = user("ana@example.com", "Ana", "Souza")
        assertEquals("AS", accountInitials(me, account("Outro Nome", "x@example.com")))
        assertEquals("AS", accountInitials(null, account("Ana Maria Souza", "ana@example.com")))
        assertEquals("AN", accountInitials(null, account("ana", "ana@example.com")))
        assertEquals("AS", accountInitials(null, account("  ana   souza  ", null)))
        assertEquals("B", accountInitials(null, account(null, "bruno@example.com")))
        assertEquals("B", accountInitials(null, account("   ", "bruno@example.com")))
        assertEquals("", accountInitials(null, account(null, null)))
        assertEquals("", accountInitials(null, null))
        assertEquals("sem nome em me(): e-mail", "SE", accountInitials(user("semnome@example.com", "", ""), null))
    }

    @Test
    fun greetingNamePrimeiroNome() {
        assertEquals("Ana", greetingName(user("ana@example.com", "Ana", "Souza"), null))
        assertEquals("Bruno", greetingName(user("x@example.com", " ", ""), account("Bruno Lima", null)))
        assertEquals("Carla", greetingName(null, account("  Carla Dias", null)))
        assertNull(greetingName(null, account(null, "x@example.com")))
        assertNull(greetingName(null, null))
        assertNull(greetingName(user("x@example.com", "", ""), null))
    }

    // ------------------------------------------------------------ datas (F2-08 item 1, F2-13)

    @Test
    fun dataDoPainelPorExtenso() {
        assertEquals("Domingo, 27 de dezembro", formatDashboardDate(LocalDate.of(2026, 12, 27)))
        assertEquals("Segunda-feira, 4 de janeiro", formatDashboardDate(LocalDate.of(2027, 1, 4)))
    }

    @Test
    fun formatClockEParseInstant() {
        assertEquals("10:00", formatClock("2026-12-27T10:00:00Z", ZoneOffset.UTC))
        assertEquals("07:00", formatClock("2026-12-27T10:00:00Z", ZoneId.of("America/Sao_Paulo")))
        assertEquals("10:00", formatClock("2026-12-27T07:00:00-03:00", ZoneOffset.UTC))
        assertNull(formatClock("", ZoneOffset.UTC))
        assertNull(formatClock(null, ZoneOffset.UTC))
        assertNull(formatClock("ontem", ZoneOffset.UTC))
        assertNull(parseInstantOrNull("  "))
    }
}
