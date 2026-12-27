package app.passgestor.ui.main

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.components.PillTone
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * F3-05 itens 8 e 14 · Regras da aba Atividade (`ui/main/ActivityRules.kt`): texto de cada ação
 * e resultado, "Papel de X: admin", Hoje/Ontem/dd/MM com relógio e fuso fixos, nome do arquivo.
 * Textos conferidos contra `strings_main.xml`. Dados fictícios.
 */
class ActivityUiRulesTest {

    private val sp = ZoneId.of("America/Sao_Paulo")
    private val now = Instant.parse("2026-12-27T13:00:00Z") // 10:00 em São Paulo

    private fun e(
        action: ActivityAction = ActivityAction.INVITE,
        name: String = "Diego Rocha",
        email: String = "diego@example.com",
        id: String = "0f3c2a1b-aaaa-bbbb-cccc-000000000001",
        detail: String = "",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        code: String = "",
    ) = ActivityEntry(now, "Ana Souza", "ana@example.com", action, id, name, email, detail, outcome, code)

    private fun text(t: ResText) = TestStrings.get(t.id, *t.args.toTypedArray())

    // ------------------------------------------------------------ texto da ação

    @Test
    fun textoDeCadaAcao() {
        assertEquals("Convite enviado para Diego Rocha", text(activityActionText(e(ActivityAction.INVITE))))
        assertEquals("Acesso de Elisa Prado suspenso", text(activityActionText(e(ActivityAction.SUSPEND, "Elisa Prado"))))
        assertEquals("Acesso de Elisa Prado reativado", text(activityActionText(e(ActivityAction.REACTIVATE, "Elisa Prado"))))
        assertEquals("Dados de Carla Mendes alterados", text(activityActionText(e(ActivityAction.UPDATE, "Carla Mendes", detail = "nome"))))
        assertEquals("MFA de Bruno Lima redefinido", text(activityActionText(e(ActivityAction.RESET_MFA, "Bruno Lima"))))
        assertEquals("Ativação reenviada para Diego Rocha", text(activityActionText(e(ActivityAction.RESEND_INVITE))))
    }

    @Test
    fun idsEArgumentosDaAcao() {
        assertEquals(ResText(R.string.main_activity_action_invite, listOf("Diego Rocha")), activityActionText(e()))
        assertEquals(ResText(R.string.main_activity_action_suspend, listOf("Diego Rocha")), activityActionText(e(ActivityAction.SUSPEND)))
        assertEquals(ResText(R.string.main_activity_action_reactivate, listOf("Diego Rocha")), activityActionText(e(ActivityAction.REACTIVATE)))
        assertEquals(ResText(R.string.main_activity_action_reset_mfa, listOf("Diego Rocha")), activityActionText(e(ActivityAction.RESET_MFA)))
        assertEquals(ResText(R.string.main_activity_action_resend, listOf("Diego Rocha")), activityActionText(e(ActivityAction.RESEND_INVITE)))
        assertEquals(ResText(R.string.main_activity_action_update, listOf("Diego Rocha")), activityActionText(e(ActivityAction.UPDATE)))
    }

    @Test
    fun papelSoComDetalheDeTrocaDePapel() {
        val upd = ActivityAction.UPDATE
        assertEquals("Papel de Carla Mendes: admin", text(activityActionText(e(upd, "Carla Mendes", detail = "papel user → admin"))))
        assertEquals("Papel de Carla Mendes: user", text(activityActionText(e(upd, "Carla Mendes", detail = "papel admin → user"))))
        assertEquals("pontas aparadas", "Papel de Carla Mendes: admin", text(activityActionText(e(upd, "Carla Mendes", detail = "  papel user → admin  "))))
        assertEquals("sem diferenciar maiúsculas", "Papel de Carla Mendes: admin", text(activityActionText(e(upd, "Carla Mendes", detail = "Papel user → admin"))))

        // Qualquer outra coisa: "Dados de X alterados".
        for (d in listOf("", "nome", "nome, papel user → admin", "papel user → admin, nome", "papel user", "papel user -> admin", "papel → admin")) {
            assertEquals("detalhe '$d'", "Dados de Carla Mendes alterados", text(activityActionText(e(upd, "Carla Mendes", detail = d))))
        }
        // Só UPDATE vira "Papel de".
        assertEquals("Convite enviado para Carla Mendes", text(activityActionText(e(ActivityAction.INVITE, "Carla Mendes", detail = "papel user → admin"))))
    }

    @Test
    fun formatoDoDetalheGravadoPorAVirePapel() {
        // O detalhe de troca de papel vem de strings_users.xml (users_activity_role_change).
        val detail = TestStrings.get(R.string.users_activity_role_change, "user", "admin")
        assertEquals("Papel de Carla Mendes: admin", text(activityActionText(e(ActivityAction.UPDATE, "Carla Mendes", detail = detail))))
    }

    @Test
    fun nomeDoAlvoComFallback() {
        assertEquals("Diego Rocha", activityTargetLabel(e(name = "  Diego Rocha ")))
        assertEquals("diego@example.com", activityTargetLabel(e(name = " ")))
        assertEquals("0f3c2a1b", activityTargetLabel(e(name = "", email = "")))
        assertEquals("", activityTargetLabel(e(name = "", email = "", id = "")))
        assertEquals("Ativação reenviada para diego@example.com", text(activityActionText(e(ActivityAction.RESEND_INVITE, name = ""))))
    }

    @Test
    fun quemFezComFallback() {
        assertEquals("Ana Souza", activityActorLabel(e()))
        assertEquals("ana@example.com", activityActorLabel(e().copy(actorName = " ")))
        assertNull(activityActorLabel(e().copy(actorName = "", actorEmail = " ")))
    }

    // ------------------------------------------------------------ resultado

    @Test
    fun seloDeCadaResultado() {
        assertEquals("Sucesso", TestStrings.get(activityOutcomeText(ActivityOutcome.SUCCESS)))
        assertEquals("Falha", TestStrings.get(activityOutcomeText(ActivityOutcome.FAILED)))
        assertEquals("Bloqueada", TestStrings.get(activityOutcomeText(ActivityOutcome.BLOCKED)))
        assertEquals("Sem resposta", TestStrings.get(activityOutcomeText(ActivityOutcome.NO_RESPONSE)))
        assertEquals(PillTone.POSITIVE, ActivityOutcome.SUCCESS.tone())
        assertEquals(PillTone.NEGATIVE, ActivityOutcome.FAILED.tone())
        assertEquals(PillTone.WARNING, ActivityOutcome.BLOCKED.tone())
        assertEquals(PillTone.NEUTRAL, ActivityOutcome.NO_RESPONSE.tone())
    }

    @Test
    fun motivoPeloCodigo() {
        fun reason(o: ActivityOutcome, code: String) = activityReasonText(e(outcome = o, code = code))?.let { TestStrings.get(it) }
        assertEquals("C13", "sessão expirada", reason(ActivityOutcome.FAILED, "SESSION_EXPIRED"))
        assertEquals("própria conta", reason(ActivityOutcome.BLOCKED, "SELF_ACTION"))
        assertEquals("último administrador", reason(ActivityOutcome.BLOCKED, "LAST_ADMIN"))
        assertEquals("somente leitura", reason(ActivityOutcome.FAILED, "READ_ONLY"))
        assertEquals("papel inexistente", reason(ActivityOutcome.FAILED, "UNKNOWN_ROLE"))
        assertEquals("dados inválidos", reason(ActivityOutcome.FAILED, "INVALID_INPUT"))
        assertEquals("conta já ativada", reason(ActivityOutcome.FAILED, "NOT_PENDING"))
        assertEquals("não permitido pelo servidor", reason(ActivityOutcome.FAILED, "ACTION_UNAVAILABLE"))
        assertEquals("pontas aparadas", "sessão expirada", reason(ActivityOutcome.FAILED, " SESSION_EXPIRED "))

        assertNull("sucesso sem motivo", reason(ActivityOutcome.SUCCESS, "SESSION_EXPIRED"))
        assertNull("sem resposta sem motivo", reason(ActivityOutcome.NO_RESPONSE, "UNREACHABLE"))
        assertNull(reason(ActivityOutcome.FAILED, ""))
        assertNull("código desconhecido", reason(ActivityOutcome.FAILED, "QUALQUER"))
        assertNull("texto do servidor nunca", reason(ActivityOutcome.FAILED, "The user id is not valid."))
        assertNull(reason(ActivityOutcome.FAILED, ErrorKind.UNKNOWN.name))
    }

    // ------------------------------------------------------------ quando

    @Test
    fun hojeOntemEDiaNoFusoLocal() {
        assertEquals(ActivityWhen.Today("01:12"), activityWhen(Instant.parse("2026-12-27T04:12:00Z"), now, sp))
        assertEquals("meia-noite local", ActivityWhen.Today("00:00"), activityWhen(Instant.parse("2026-12-27T03:00:00Z"), now, sp))
        assertEquals("ainda 26/12 em SP, já 27 em UTC", ActivityWhen.Yesterday("23:59"), activityWhen(Instant.parse("2026-12-27T02:59:00Z"), now, sp))
        assertEquals(ActivityWhen.Yesterday("00:00"), activityWhen(Instant.parse("2026-12-26T03:00:00Z"), now, sp))
        assertEquals(ActivityWhen.Day("25/12", "23:59"), activityWhen(Instant.parse("2026-12-26T02:59:00Z"), now, sp))
        assertEquals(ActivityWhen.Day("01/10", "09:05"), activityWhen(Instant.parse("2026-10-01T12:05:00Z"), now, sp))
    }

    @Test
    fun mesmoInstanteMudaComOFuso() {
        val at = Instant.parse("2026-12-27T02:30:00Z")
        assertEquals(ActivityWhen.Today("02:30"), activityWhen(at, now, ZoneId.of("UTC")))
        assertEquals(ActivityWhen.Yesterday("23:30"), activityWhen(at, now, sp))
    }

    @Test
    fun viradaDeAno() {
        val newYear = Instant.parse("2027-01-01T12:00:00Z")
        assertEquals(ActivityWhen.Yesterday("12:00"), activityWhen(Instant.parse("2026-12-31T15:00:00Z"), newYear, sp))
        assertEquals(ActivityWhen.Day("30/12", "12:00"), activityWhen(Instant.parse("2026-12-30T15:00:00Z"), newYear, sp))
    }

    @Test
    fun textoDoQuando() {
        assertEquals("Hoje, 01:12", text(activityWhenText(ActivityWhen.Today("01:12"))))
        assertEquals("Ontem, 23:59", text(activityWhenText(ActivityWhen.Yesterday("23:59"))))
        assertEquals("25/12, 08:00", text(activityWhenText(ActivityWhen.Day("25/12", "08:00"))))
        assertEquals("Hoje, 01:12 · Ana Souza", TestStrings.get(R.string.main_activity_meta, "Hoje, 01:12", "Ana Souza"))
    }

    @Test
    fun textosFixosDaAba() {
        assertEquals("Feito neste aparelho", TestStrings.get(R.string.main_activity_section))
        assertEquals(
            "Ações feitas neste aparelho nos últimos 90 dias. Guardadas cifradas, só aqui.",
            TestStrings.get(R.string.main_activity_intro, 90),
        )
        assertEquals("Nada registrado nos últimos 90 dias.", TestStrings.get(R.string.main_activity_empty, 90))
        assertEquals(
            "O arquivo terá nomes e e-mails de usuários e ficará fora da proteção do app. Salve em local seguro, " +
                "não envie por canais abertos e apague quando não precisar mais.",
            TestStrings.get(R.string.main_activity_export_warning),
        )
        assertEquals("Não foi possível salvar o arquivo.", TestStrings.get(R.string.main_activity_export_failed))
    }

    // ------------------------------------------------------------ arquivo

    @Test
    fun nomeDoArquivo() {
        assertEquals("passgestor-atividade-2026-12-27.csv", activityCsvFileName(LocalDate.of(2026, 12, 27)))
        assertEquals("passgestor-atividade-2027-01-05.csv", activityCsvFileName(LocalDate.of(2027, 1, 5)))
    }
}
