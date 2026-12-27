package app.passgestor.data

import org.json.JSONObject

enum class HealthLevel { OK, WARN, FAIL, UNKNOWN }

data class Health(
    val application: HealthLevel,
    val database: HealthLevel,
    val gpg: HealthLevel,
    val ssl: HealthLevel,
    val smtp: HealthLevel,
    /** Instante da verificação como veio do núcleo (RFC 3339 UTC). */
    val checkedAt: String,
    /** Por item: nomes das verificações que falharam, ex. "warn: notSelfSigned". */
    val details: Map<String, String>,
) {
    val worst: HealthLevel
        get() = listOf(application, database, gpg, ssl, smtp).let { l ->
            when {
                HealthLevel.FAIL in l -> HealthLevel.FAIL
                HealthLevel.WARN in l -> HealthLevel.WARN
                l.all { it == HealthLevel.UNKNOWN } -> HealthLevel.UNKNOWN
                else -> HealthLevel.OK
            }
        }
}

private fun level(s: String) = when (s) {
    "ok" -> HealthLevel.OK
    "warn" -> HealthLevel.WARN
    "fail" -> HealthLevel.FAIL
    else -> HealthLevel.UNKNOWN
}

/** Converte o JSON de `Session.healthCheck()` (docs/CONTRATO.md 5.1). */
fun parseHealth(json: String): Health {
    val o = JSONObject(json)
    val d = o.optJSONObject("details")
    val details = buildMap { d?.keys()?.forEach { k -> put(k, d.str(k)) } }
    return Health(
        application = level(o.str("application")),
        database = level(o.str("database")),
        gpg = level(o.str("gpg")),
        ssl = level(o.str("ssl")),
        smtp = level(o.str("smtp")),
        checkedAt = o.str("checkedAt"),
        details = details,
    )
}
