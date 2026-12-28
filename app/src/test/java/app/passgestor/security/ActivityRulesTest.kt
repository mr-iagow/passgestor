package app.passgestor.security

import java.time.Duration
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F3-05 itens 2-6 · Regras puras do registro de atividade: saneamento, JSON, retenção, limite. Dados fictícios. */
class ActivityRulesTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")

    private fun e(
        at: Instant = now,
        name: String = "Diego Rocha",
        action: ActivityAction = ActivityAction.INVITE,
        detail: String = "",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        code: String = "",
    ) = ActivityEntry(at, "Ana Souza", "ana@example.com", action, "id-diego", name, "diego@example.com", detail, outcome, code)

    // ------------------------------------------------------------ saneamento

    @Test
    fun sanitizeCortaCadaCampoNoLimite() {
        val s = ActivityRules.sanitize(
            e().copy(
                actorName = "a".repeat(1000),
                actorEmail = "b".repeat(1000),
                targetId = "c".repeat(1000),
                targetName = "d".repeat(1000),
                targetEmail = "e".repeat(1000),
                detail = "f".repeat(5000),
            ),
        )
        assertEquals(ActivityRules.MAX_NAME_CHARS, s.actorName.length)
        assertEquals(ActivityRules.MAX_EMAIL_CHARS, s.actorEmail.length)
        assertEquals(ActivityRules.MAX_ID_CHARS, s.targetId.length)
        assertEquals(ActivityRules.MAX_NAME_CHARS, s.targetName.length)
        assertEquals(ActivityRules.MAX_EMAIL_CHARS, s.targetEmail.length)
        assertEquals(ActivityRules.MAX_DETAIL_CHARS, s.detail.length)
    }

    @Test
    fun sanitizeNaoDeixaSurrogateSoltoNoCorte() {
        val name = "a".repeat(ActivityRules.MAX_NAME_CHARS - 1) + "\uD83D\uDE00" // emoji no corte
        val s = ActivityRules.sanitize(e(name = name))
        assertEquals(ActivityRules.MAX_NAME_CHARS - 1, s.targetName.length)
        assertFalse(s.targetName.last().isSurrogate())
    }

    @Test
    fun sanitizeTrocaControlePorEspacoEDetalheMantemQuebra() {
        val s = ActivityRules.sanitize(
            e(name = "Diego\u0000Ro\tcha\r\n\u001b", detail = "nome\npapel\tuser\r→ admin\u007f").copy(actorEmail = "ana\u0085@example.com"),
        )
        assertEquals("Diego Ro cha   ", s.targetName)
        assertEquals("ana @example.com", s.actorEmail)
        assertEquals("nome\npapel user → admin ", s.detail)
    }

    @Test
    fun sanitizeAcentosEEspacoNormalFicam() {
        val s = ActivityRules.sanitize(e(name = "João Conceição"))
        assertEquals("João Conceição", s.targetName)
    }

    @Test
    fun codigoDeErroSoNomeDeErrorKind() {
        assertEquals("SESSION_EXPIRED", ActivityRules.sanitizeErrorCode("SESSION_EXPIRED"))
        assertEquals("LAST_ADMIN", ActivityRules.sanitizeErrorCode("LAST_ADMIN"))
        assertEquals("", ActivityRules.sanitizeErrorCode(""))
        assertEquals("minúsculas", "", ActivityRules.sanitizeErrorCode("session_expired"))
        assertEquals("texto do servidor", "", ActivityRules.sanitizeErrorCode("The user id is not valid."))
        assertEquals("", ActivityRules.sanitizeErrorCode("A;B"))
        assertEquals("", ActivityRules.sanitizeErrorCode("X".repeat(65)))
        assertEquals("X".repeat(64), ActivityRules.sanitizeErrorCode("X".repeat(64)))
        assertEquals("", ActivityRules.sanitize(e(code = "bad code!")).errorCode)
    }

    // ------------------------------------------------------------ retenção e limite

    @Test
    fun noventaDiasExatosFicaEUmMsAMaisSome() {
        val exact = e(at = now.minus(Duration.ofDays(90)))
        val old = e(at = now.minus(Duration.ofDays(90)).minusMillis(1))
        assertFalse(ActivityRules.isExpired(exact, now))
        assertTrue(ActivityRules.isExpired(old, now))
        assertEquals(listOf(exact), ActivityRules.prune(listOf(old, exact), now))
        assertEquals(90L, ActivityLog.RETENTION_DAYS)
    }

    @Test
    fun pruneOrdenaDaMaisRecenteEMantemOrdemNoEmpate() {
        val a = e(at = now.minusSeconds(10), name = "a")
        val b = e(at = now, name = "b")
        val c1 = e(at = now.minusSeconds(5), name = "c1")
        val c2 = e(at = now.minusSeconds(5), name = "c2")
        assertEquals(listOf("b", "c1", "c2", "a"), ActivityRules.prune(listOf(a, c1, b, c2), now).map { it.targetName })
    }

    @Test
    fun limiteDe2000DescartaAsMaisAntigas() {
        assertEquals(2000, ActivityLog.MAX_ENTRIES)
        val many = List(2005) { e(at = now.minusSeconds(it.toLong()), name = "n$it") }
        val pruned = ActivityRules.prune(many, now)
        assertEquals(2000, pruned.size)
        assertEquals("n0", pruned.first().targetName)
        assertEquals("n1999", pruned.last().targetName)
    }

    @Test
    fun addPoeANovaNaFrenteSanitizaECorta() {
        val old = e(at = now, name = "antiga")
        val list = ActivityRules.add(listOf(old), e(at = now, name = "nova\u0000", code = "nada válido"), now)
        assertEquals("empate: a nova primeiro", listOf("nova ", "antiga"), list.map { it.targetName })
        assertEquals("", list.first().errorCode)

        val full = List(2000) { e(at = now.minusSeconds(it.toLong() + 1), name = "n$it") }
        val added = ActivityRules.add(full, e(at = now, name = "nova"), now)
        assertEquals(2000, added.size)
        assertEquals("nova", added.first().targetName)
        assertFalse("a mais antiga saiu", added.any { it.targetName == "n1999" })

        val expired = ActivityRules.add(listOf(e(at = now.minus(Duration.ofDays(91)), name = "velha")), e(name = "nova"), now)
        assertEquals(listOf("nova"), expired.map { it.targetName })
    }

    // ------------------------------------------------------------ JSON

    @Test
    fun serializeEParseIdaEVolta() {
        val entries = ActivityAction.entries.zip(ActivityOutcome.entries + ActivityOutcome.entries) { a, o ->
            e(action = a, outcome = o, detail = "nome, papel user → admin", code = if (o == ActivityOutcome.SUCCESS) "" else "LAST_ADMIN")
        }
        // Fase 5: ações de item saem saneadas (e-mail do alvo vazio); as da Fase 3 voltam iguais.
        assertEquals(entries.map(ActivityRules::sanitize), ActivityRules.parse(ActivityRules.serialize(entries)))
        assertEquals(entries.take(6), ActivityRules.parse(ActivityRules.serialize(entries)).take(6))
        assertEquals(emptyList<ActivityEntry>(), ActivityRules.parse(ActivityRules.serialize(emptyList())))
    }

    @Test
    fun parseJsonInvalidoDevolveVazio() {
        assertTrue(ActivityRules.parse("").isEmpty())
        assertTrue(ActivityRules.parse("não é json").isEmpty())
        assertTrue(ActivityRules.parse("{\"at\":\"2026-12-27T13:00:00Z\"}").isEmpty())
        assertTrue(ActivityRules.parse("[1, \"x\", null]").isEmpty())
    }

    @Test
    fun parseIgnoraEntradaInvalidaEMantemAsBoas() {
        val good = JSONArray(ActivityRules.serialize(listOf(e()))).getJSONObject(0)
        fun variant(f: JSONObject.() -> Unit) = JSONObject(good.toString()).apply(f)
        val array = JSONArray()
            .put(good)
            .put(variant { put("at", "ontem") })
            .put(variant { put("action", "PURGE") }) // ação desconhecida
            .put(variant { put("outcome", "OK") })
            .put(variant { remove("targetEmail") })
            .put(variant { put("actorName", 5) })
            .put(variant { put("errorCode", JSONObject.NULL) })
            .put(variant { put("detail", JSONArray()) })
            .put(5)
        val parsed = ActivityRules.parse(array.toString())
        assertEquals(listOf(e()), parsed)
    }

    @Test
    fun parseAceitaDataComDeslocamentoESaneia() {
        val obj = JSONArray(ActivityRules.serialize(listOf(e()))).getJSONObject(0)
            .put("at", "2026-12-27T10:00:00-03:00")
            .put("targetName", "x".repeat(1000))
            .put("errorCode", "texto livre")
        val parsed = ActivityRules.parse(JSONArray().put(obj).toString()).single()
        assertEquals(now, parsed.at)
        assertEquals(ActivityRules.MAX_NAME_CHARS, parsed.targetName.length)
        assertEquals("", parsed.errorCode)
    }

    @Test
    fun jsonNaoTemCamposAlemDosDoContrato() {
        val keys = JSONArray(ActivityRules.serialize(listOf(e()))).getJSONObject(0).keys().asSequence().toSet()
        assertEquals(
            setOf("at", "actorName", "actorEmail", "action", "targetId", "targetName", "targetEmail", "detail", "outcome", "errorCode"),
            keys,
        )
    }
}
