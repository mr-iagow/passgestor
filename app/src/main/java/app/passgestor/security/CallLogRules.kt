package app.passgestor.security

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

/** Uma chamada à API registrada pelo núcleo. Sem corpo, cabeçalho, cookie nem query. */
data class CallEntry(
    val at: Instant,
    val method: String,
    val path: String,
    val status: Int,
    val durationMs: Long,
    val outcome: String,
)

/**
 * Regras puras do registro de chamadas (parse, saneamento, retenção, limite).
 * Rodam na JVM; usam org.json (no Android vem do sistema; nos testes, dependência de teste).
 */
internal object CallLogRules {
    const val MAX_ENTRIES = 20_000
    const val MAX_PATH_CHARS = 512
    private const val MAX_METHOD_CHARS = 10
    private const val MAX_OUTCOME_CHARS = 32
    private const val MAX_DURATION_MS = 24L * 60 * 60 * 1000

    /** Lista JSON `[CallEntry]` (de `drainCalls()` ou do arquivo). Entradas inválidas são ignoradas. */
    fun parse(json: String): List<CallEntry> {
        val array = try {
            JSONArray(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<CallEntry>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            entryOf(obj)?.let(out::add)
        }
        return out
    }

    private fun entryOf(obj: JSONObject): CallEntry? {
        val at = parseInstant(obj.opt("at") as? String ?: return null) ?: return null
        val method = (obj.opt("method") as? String)?.let(::sanitizeMethod) ?: return null
        val path = (obj.opt("path") as? String)?.let(::sanitizePath) ?: return null
        val status = (obj.opt("status") as? Number)?.toInt() ?: return null
        if (status !in 0..999) return null
        val duration = (obj.opt("durationMs") as? Number)?.toLong() ?: return null
        if (duration !in 0..MAX_DURATION_MS) return null
        val outcome = (obj.opt("outcome") as? String)?.let(::sanitizeOutcome) ?: return null
        return CallEntry(at, method, path, status, duration, outcome)
    }

    /** ISO-8601 com `Z` ou com deslocamento (`+00:00`). */
    fun parseInstant(text: String): Instant? = try {
        Instant.parse(text)
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(text).toInstant()
        } catch (_: Exception) {
            null
        }
    }

    /** Só letras maiúsculas (GET, POST...). */
    fun sanitizeMethod(method: String): String? =
        method.takeIf { it.length in 1..MAX_METHOD_CHARS && it.all { c -> c in 'A'..'Z' } }

    /**
     * Começa com "/", sem query nem fragmento (cortados por garantia), sem caractere de
     * controle nem espaço, até [MAX_PATH_CHARS].
     */
    fun sanitizePath(path: String): String? {
        val cut = path.indexOfAny(charArrayOf('?', '#')).let { if (it >= 0) path.substring(0, it) else path }
        if (!cut.startsWith("/") || cut.length > MAX_PATH_CHARS) return null
        if (cut.any { it.isISOControl() || it.isWhitespace() }) return null
        return cut
    }

    /** Palavra curta em minúsculas com `_` (ok, http_error, network_error, timeout, tls_error...). */
    fun sanitizeOutcome(outcome: String): String? =
        outcome.takeIf { it.length in 1..MAX_OUTCOME_CHARS && it.all { c -> c in 'a'..'z' || c == '_' } }

    fun isExpired(entry: CallEntry, now: Instant, retentionDays: Long): Boolean =
        entry.at.isBefore(now.minus(Duration.ofDays(retentionDays)))

    /** Remove vencidas, ordena das mais recentes para as mais antigas e corta em [max]. */
    fun prune(
        entries: List<CallEntry>,
        now: Instant,
        retentionDays: Long = CallLog.RETENTION_DAYS,
        max: Int = MAX_ENTRIES,
    ): List<CallEntry> =
        entries.asSequence()
            .filterNot { isExpired(it, now, retentionDays) }
            .sortedByDescending { it.at }
            .take(max)
            .toList()

    /** Junta [incoming] a [current] e aplica [prune]. */
    fun merge(
        current: List<CallEntry>,
        incoming: List<CallEntry>,
        now: Instant,
        retentionDays: Long = CallLog.RETENTION_DAYS,
        max: Int = MAX_ENTRIES,
    ): List<CallEntry> = prune(current + incoming, now, retentionDays, max)

    /** Mesmo formato do núcleo, para [parse] ler de volta. */
    fun serialize(entries: List<CallEntry>): String {
        val array = JSONArray()
        for (e in entries) {
            array.put(
                JSONObject()
                    .put("at", e.at.toString())
                    .put("method", e.method)
                    .put("path", e.path)
                    .put("status", e.status)
                    .put("durationMs", e.durationMs)
                    .put("outcome", e.outcome),
            )
        }
        return array.toString()
    }
}
