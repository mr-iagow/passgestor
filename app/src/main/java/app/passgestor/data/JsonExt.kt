package app.passgestor.data

import org.json.JSONObject

/**
 * Igual a `optString`, mas `null` explícito vira "" (no Android, `optString` devolve
 * o texto "null" para `null`; na JVM dos testes devolve "").
 */
internal fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)
