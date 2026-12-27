package app.passgestor.ui.users

import app.passgestor.data.User
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Lista de usuários: "dd/MM/yyyy HH:mm". */
const val LAST_LOGIN_LONG = "dd/MM/yyyy HH:mm"

/** Detalhe do usuário (F2-11): "dd/MM HH:mm". */
const val LAST_LOGIN_SHORT = "dd/MM HH:mm"

/**
 * Último acesso no formato [pattern] e no fuso [zone].
 * Vazio → null (a tela mostra "nunca acessou"). Formato desconhecido → o texto cru.
 */
fun formatLastLogin(
    raw: String,
    zone: ZoneId = ZoneId.systemDefault(),
    pattern: String = LAST_LOGIN_LONG,
): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val instant = try {
        OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            ZonedDateTime.parse(text).toInstant()
        } catch (_: DateTimeParseException) {
            return text
        }
    }
    return DateTimeFormatter.ofPattern(pattern).format(instant.atZone(zone))
}

/** Iniciais do avatar: nome + sobrenome; sem nome, as duas primeiras letras do e-mail. */
fun initialsOf(user: User): String {
    val first = user.firstName.trim().firstOrNull()
    val last = user.lastName.trim().firstOrNull()
    val letters = when {
        first != null && last != null -> "$first$last"
        first != null -> user.firstName.trim().take(2)
        else -> user.email.trim().take(2)
    }
    return letters.uppercase()
}
