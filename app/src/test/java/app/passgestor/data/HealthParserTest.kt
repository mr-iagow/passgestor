package app.passgestor.data

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `parseHealth` e `Health.worst` (docs/CONTRATO.md 5.1; F2-08 item 4). */
class HealthParserTest {

    private fun json(
        application: String? = "ok",
        database: String? = "ok",
        gpg: String? = "ok",
        ssl: String? = "ok",
        smtp: String? = "ok",
        details: String? = "{}",
    ): String {
        val parts = mutableListOf<String>()
        application?.let { parts += "\"application\":\"$it\"" }
        database?.let { parts += "\"database\":\"$it\"" }
        gpg?.let { parts += "\"gpg\":\"$it\"" }
        ssl?.let { parts += "\"ssl\":\"$it\"" }
        smtp?.let { parts += "\"smtp\":\"$it\"" }
        parts += "\"checkedAt\":\"2026-12-27T10:00:00Z\""
        details?.let { parts += "\"details\":$it" }
        return parts.joinToString(",", "{", "}")
    }

    private fun health(
        application: HealthLevel = HealthLevel.OK,
        database: HealthLevel = HealthLevel.OK,
        gpg: HealthLevel = HealthLevel.OK,
        ssl: HealthLevel = HealthLevel.OK,
        smtp: HealthLevel = HealthLevel.OK,
    ) = Health(application, database, gpg, ssl, smtp, "2026-12-27T10:00:00Z", emptyMap())

    @Test
    fun exemploDoContrato() {
        val h = parseHealth(
            """{"application":"ok","database":"ok","gpg":"ok","ssl":"warn","smtp":"unknown","checkedAt":"2026-12-27T10:00:00Z","details":{"ssl":"warn: notSelfSigned"}}""",
        )
        assertEquals(HealthLevel.OK, h.application)
        assertEquals(HealthLevel.OK, h.database)
        assertEquals(HealthLevel.OK, h.gpg)
        assertEquals(HealthLevel.WARN, h.ssl)
        assertEquals(HealthLevel.UNKNOWN, h.smtp)
        assertEquals("2026-12-27T10:00:00Z", h.checkedAt)
        assertEquals(mapOf("ssl" to "warn: notSelfSigned"), h.details)
        assertEquals(HealthLevel.WARN, h.worst)
    }

    @Test
    fun cadaNivelEmCadaItem() {
        val levels = mapOf(
            "ok" to HealthLevel.OK,
            "warn" to HealthLevel.WARN,
            "fail" to HealthLevel.FAIL,
            "unknown" to HealthLevel.UNKNOWN,
        )
        for ((text, level) in levels) {
            val h = parseHealth(json(text, text, text, text, text))
            assertEquals(text, listOf(level, level, level, level, level), listOf(h.application, h.database, h.gpg, h.ssl, h.smtp))
        }
    }

    @Test
    fun valorDesconhecidoViraUnknown() {
        listOf("OK", "Fail", "error", "", "passed", "1").forEach {
            assertEquals(it, HealthLevel.UNKNOWN, parseHealth(json(application = it)).application)
        }
    }

    @Test
    fun campoAusenteViraUnknown() {
        val h = parseHealth(json(application = null, database = null, gpg = null, ssl = null, smtp = null, details = null))
        assertEquals(HealthLevel.UNKNOWN, h.application)
        assertEquals(HealthLevel.UNKNOWN, h.database)
        assertEquals(HealthLevel.UNKNOWN, h.gpg)
        assertEquals(HealthLevel.UNKNOWN, h.ssl)
        assertEquals(HealthLevel.UNKNOWN, h.smtp)
        assertTrue(h.details.isEmpty())
        assertEquals(HealthLevel.UNKNOWN, h.worst)
    }

    @Test
    fun objetoVazio() {
        val h = parseHealth("{}")
        assertEquals("", h.checkedAt)
        assertTrue(h.details.isEmpty())
        assertEquals(HealthLevel.UNKNOWN, h.worst)
    }

    @Test
    fun details() {
        assertTrue(parseHealth(json(details = "{}")).details.isEmpty())
        val h = parseHealth(json(gpg = "fail", smtp = "warn", details = """{"gpg":"fail: canEncrypt, canSign","smtp":"warn: noTls"}"""))
        assertEquals(mapOf("gpg" to "fail: canEncrypt, canSign", "smtp" to "warn: noTls"), h.details)
    }

    @Test
    fun worstFailVenceTudo() {
        assertEquals(HealthLevel.FAIL, health(smtp = HealthLevel.FAIL).worst)
        assertEquals(HealthLevel.FAIL, health(application = HealthLevel.FAIL, ssl = HealthLevel.WARN).worst)
        assertEquals(
            HealthLevel.FAIL,
            health(HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.FAIL).worst,
        )
    }

    @Test
    fun worstWarnSemFail() {
        assertEquals(HealthLevel.WARN, health(ssl = HealthLevel.WARN).worst)
        assertEquals(HealthLevel.WARN, health(ssl = HealthLevel.WARN, smtp = HealthLevel.UNKNOWN).worst)
    }

    @Test
    fun worstOkComAlgumUnknown() {
        assertEquals(HealthLevel.OK, health().worst)
        // Algum ok e o resto unknown: "Tudo operando" (F2-08 item 4).
        assertEquals(
            HealthLevel.OK,
            health(HealthLevel.OK, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN, HealthLevel.UNKNOWN).worst,
        )
    }

    @Test
    fun worstTudoUnknown() {
        val u = HealthLevel.UNKNOWN
        assertEquals(HealthLevel.UNKNOWN, health(u, u, u, u, u).worst)
    }

    @Test(expected = JSONException::class)
    fun jsonMalformadoLanca() {
        parseHealth("[]")
    }
}
