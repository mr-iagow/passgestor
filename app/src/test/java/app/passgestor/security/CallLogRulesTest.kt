package app.passgestor.security

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras do registro de chamadas (F2-17 itens 8, 9 e 11; contrato 5.5). */
class CallLogRulesTest {

    private val now: Instant = Instant.parse("2026-12-27T10:00:00Z")

    private fun entry(
        at: Instant = now,
        method: String = "GET",
        path: String = "/users.json",
        status: Int = 200,
        durationMs: Long = 182,
        outcome: String = "ok",
    ) = CallEntry(at, method, path, status, durationMs, outcome)

    private fun json(
        at: Any? = "2026-12-27T10:00:00.123Z",
        method: Any? = "GET",
        path: Any? = "/users.json",
        status: Any? = 200,
        durationMs: Any? = 182,
        outcome: Any? = "ok",
    ): String {
        fun v(x: Any?) = when (x) {
            null -> null
            is String -> "\"" + x.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t") + "\""
            else -> x.toString()
        }
        val fields = listOf("at" to at, "method" to method, "path" to path, "status" to status, "durationMs" to durationMs, "outcome" to outcome)
        return fields.mapNotNull { (k, x) -> v(x)?.let { "\"$k\":$it" } }.joinToString(",", "{", "}")
    }

    private fun arr(vararg items: String) = items.joinToString(",", "[", "]")

    // ------------------------------------------------------------------ parse

    @Test
    fun parseExemploDoContrato() {
        val list = CallLogRules.parse(arr(json()))
        assertEquals(
            listOf(entry(at = Instant.parse("2026-12-27T10:00:00.123Z"))),
            list,
        )
    }

    @Test
    fun parseVazioOuInvalido() {
        assertEquals(emptyList<CallEntry>(), CallLogRules.parse("[]"))
        assertEquals(emptyList<CallEntry>(), CallLogRules.parse(""))
        assertEquals(emptyList<CallEntry>(), CallLogRules.parse("{}"))
        assertEquals(emptyList<CallEntry>(), CallLogRules.parse("[{"))
        assertEquals(emptyList<CallEntry>(), CallLogRules.parse("null"))
    }

    @Test
    fun parseIgnoraInvalidasSemPerderValidas() {
        val valid1 = json(path = "/users.json")
        val valid2 = json(method = "POST", path = "/auth/login.json", status = 0, durationMs = 0, outcome = "network_error")
        val invalid = listOf(
            "1", "\"texto\"", "null", "[]",
            json(at = null), json(at = "ontem"), json(at = 123),
            json(method = null), json(method = "get"), json(method = ""), json(method = "G E T"), json(method = "VERYLONGMETHOD"),
            json(path = null), json(path = "users.json"), json(path = ""), json(path = "/a b"), json(path = "/a\nb"),
            json(path = "https://passbolt.example.com/users.json"), json(path = "/" + "a".repeat(512)),
            json(status = null), json(status = "200"), json(status = -1), json(status = 1000),
            json(durationMs = null), json(durationMs = -1), json(durationMs = 24L * 60 * 60 * 1000 + 1), json(durationMs = "182"),
            json(outcome = null), json(outcome = "OK"), json(outcome = "http-error"), json(outcome = ""), json(outcome = "a".repeat(33)),
        )
        val list = CallLogRules.parse(arr(valid1, *invalid.toTypedArray(), valid2))
        assertEquals(2, list.size)
        assertEquals("/users.json", list[0].path)
        assertEquals(entry(Instant.parse("2026-12-27T10:00:00.123Z"), "POST", "/auth/login.json", 0, 0, "network_error"), list[1])
    }

    @Test
    fun parseLimitesAceitos() {
        val list = CallLogRules.parse(
            arr(
                json(status = 0), json(status = 999),
                json(durationMs = 0), json(durationMs = 24L * 60 * 60 * 1000),
                json(path = "/" + "a".repeat(511)),
                json(method = "DELETE"), json(outcome = "tls_error"), json(outcome = "timeout"), json(outcome = "http_error"),
            ),
        )
        assertEquals(9, list.size)
    }

    @Test
    fun parseCortaQueryEFragmento() {
        val list = CallLogRules.parse(arr(json(path = "/users.json?api-version=v2&contain[x]=1#frag")))
        assertEquals("/users.json", list.single().path)
    }

    @Test
    fun parseDataComDeslocamento() {
        val e = CallLogRules.parse(arr(json(at = "2026-12-27T07:00:00-03:00"))).single()
        assertEquals(now, e.at)
    }

    @Test
    fun parseCaminhoComIds() {
        val p = "/users/0f1e2d3c-0000-4000-8000-000000000001.json"
        assertEquals(p, CallLogRules.parse(arr(json(path = p))).single().path)
    }

    // ------------------------------------------------------------------ sanitização

    @Test
    fun sanitizePath() {
        assertEquals("/users.json", CallLogRules.sanitizePath("/users.json"))
        assertEquals("/", CallLogRules.sanitizePath("/"))
        assertEquals("/users.json", CallLogRules.sanitizePath("/users.json?token=segredo"))
        assertEquals("/users.json", CallLogRules.sanitizePath("/users.json#x"))
        assertEquals("/a", CallLogRules.sanitizePath("/a#b?c"))
        assertEquals("/", CallLogRules.sanitizePath("/?x=1"))
        assertNull(CallLogRules.sanitizePath(""))
        assertNull(CallLogRules.sanitizePath("users.json"))
        assertNull(CallLogRules.sanitizePath("?x=/a"))
        assertNull(CallLogRules.sanitizePath("https://passbolt.example.com/users.json"))
        assertNull(CallLogRules.sanitizePath("/a b"))
        assertNull(CallLogRules.sanitizePath("/a\tb"))
        assertNull(CallLogRules.sanitizePath("/a\u0000b"))
        assertNull(CallLogRules.sanitizePath("/a\u007fb"))
        assertEquals(512, CallLogRules.sanitizePath("/" + "a".repeat(511))!!.length)
        assertNull(CallLogRules.sanitizePath("/" + "a".repeat(512)))
        // Query longa é cortada antes de medir.
        assertEquals("/x", CallLogRules.sanitizePath("/x?" + "a".repeat(2000)))
    }

    @Test
    fun sanitizeMethod() {
        listOf("GET", "POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH").forEach {
            assertEquals(it, CallLogRules.sanitizeMethod(it))
        }
        listOf("", "get", "Get", "GET ", "G-T", "GÉT", "ABCDEFGHIJK").forEach {
            assertNull(it, CallLogRules.sanitizeMethod(it))
        }
        assertEquals("ABCDEFGHIJ", CallLogRules.sanitizeMethod("ABCDEFGHIJ"))
    }

    @Test
    fun sanitizeOutcome() {
        listOf("ok", "http_error", "network_error", "timeout", "tls_error", "a".repeat(32)).forEach {
            assertEquals(it, CallLogRules.sanitizeOutcome(it))
        }
        listOf("", "OK", "http-error", "erro 1", "ção", "a".repeat(33), "ok\n").forEach {
            assertNull(it, CallLogRules.sanitizeOutcome(it))
        }
    }

    @Test
    fun parseInstant() {
        assertEquals(now, CallLogRules.parseInstant("2026-12-27T10:00:00Z"))
        assertEquals(now, CallLogRules.parseInstant("2026-12-27T10:00:00+00:00"))
        assertNull(CallLogRules.parseInstant("2026-12-27"))
        assertNull(CallLogRules.parseInstant(""))
    }

    // ------------------------------------------------------------------ retenção

    @Test
    fun isExpiredNoLimiteDe90Dias() {
        val limit = now.minus(Duration.ofDays(CallLog.RETENTION_DAYS))
        assertEquals(90L, CallLog.RETENTION_DAYS)
        assertFalse(CallLogRules.isExpired(entry(at = limit), now, 90))              // 90 dias exatos fica
        assertTrue(CallLogRules.isExpired(entry(at = limit.minusMillis(1)), now, 90)) // + 1 ms some
        assertFalse(CallLogRules.isExpired(entry(at = limit.plusMillis(1)), now, 90))
        assertFalse(CallLogRules.isExpired(entry(at = now), now, 90))
        assertFalse(CallLogRules.isExpired(entry(at = now.plusSeconds(60)), now, 90)) // relógio adiantado
    }

    @Test
    fun pruneRemoveVencidasEOrdenaMaisRecentesPrimeiro() {
        val limit = now.minus(Duration.ofDays(90))
        val a = entry(at = now.minusSeconds(10), path = "/a")
        val b = entry(at = now.minusSeconds(5), path = "/b")
        val c = entry(at = limit, path = "/c")
        val d = entry(at = limit.minusMillis(1), path = "/d")
        val e = entry(at = now.minus(Duration.ofDays(365)), path = "/e")
        val out = CallLogRules.prune(listOf(a, d, c, e, b), now)
        assertEquals(listOf("/b", "/a", "/c"), out.map { it.path })
    }

    @Test
    fun pruneLimite20000MantemMaisRecentes() {
        assertEquals(20_000, CallLogRules.MAX_ENTRIES)
        val total = 20_005
        // Ordem embaralhada de propósito.
        val entries = (0 until total).map { i -> entry(at = now.minusMillis(i.toLong()), path = "/u/$i") }.shuffled(java.util.Random(1))
        val out = CallLogRules.prune(entries, now)
        assertEquals(20_000, out.size)
        assertEquals("/u/0", out.first().path)
        assertEquals("/u/19999", out.last().path)
        assertTrue(out.zipWithNext().all { (x, y) -> !x.at.isBefore(y.at) })
        assertFalse(out.any { it.path == "/u/20000" })
    }

    @Test
    fun pruneComLimitePersonalizado() {
        val out = CallLogRules.prune(
            listOf(entry(at = now.minusSeconds(3), path = "/3"), entry(at = now.minusSeconds(1), path = "/1"), entry(at = now.minusSeconds(2), path = "/2")),
            now, retentionDays = 90, max = 2,
        )
        assertEquals(listOf("/1", "/2"), out.map { it.path })
        assertEquals(emptyList<CallEntry>(), CallLogRules.prune(emptyList(), now))
    }

    @Test
    fun mergeJuntaRemoveVencidasEOrdena() {
        val old = entry(at = now.minus(Duration.ofDays(91)), path = "/velha")
        val current = listOf(entry(at = now.minusSeconds(30), path = "/c1"), old)
        val incoming = listOf(entry(at = now.minusSeconds(10), path = "/n1"), entry(at = now.minusSeconds(40), path = "/n2"))
        val out = CallLogRules.merge(current, incoming, now)
        assertEquals(listOf("/n1", "/c1", "/n2"), out.map { it.path })
    }

    @Test
    fun mergeRespeitaLimite() {
        val current = (1..5).map { entry(at = now.minusSeconds(100L + it), path = "/c$it") }
        val incoming = (1..3).map { entry(at = now.minusSeconds(it.toLong()), path = "/n$it") }
        val out = CallLogRules.merge(current, incoming, now, max = 4)
        assertEquals(listOf("/n1", "/n2", "/n3", "/c1"), out.map { it.path })
    }

    // ------------------------------------------------------------------ serialize

    @Test
    fun serializeParseIdaEVolta() {
        val entries = listOf(
            entry(at = Instant.parse("2026-12-27T10:00:00.123Z")),
            entry(at = Instant.parse("2026-12-27T09:59:59Z"), method = "POST", path = "/auth/jwt/login.json", status = 0, durationMs = 30_000, outcome = "timeout"),
            entry(at = Instant.parse("2026-12-26T00:00:00.000000001Z"), method = "DELETE", path = "/groups/abc-123.json", status = 404, durationMs = 1, outcome = "http_error"),
            entry(path = "/caminho/ção"),
        )
        assertEquals(entries, CallLogRules.parse(CallLogRules.serialize(entries)))
        assertEquals("[]", CallLogRules.serialize(emptyList()))
    }

    @Test
    fun serializeSoCamposDoContrato() {
        val s = CallLogRules.serialize(listOf(entry()))
        val o = org.json.JSONArray(s).getJSONObject(0)
        assertEquals(setOf("at", "method", "path", "status", "durationMs", "outcome"), o.keys().asSequence().toSet())
    }
}
