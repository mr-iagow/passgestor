package app.passgestor.ui.users

import app.passgestor.data.User
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val lastLoginFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

/**
 * Último acesso como "dd/MM/yyyy HH:mm" no fuso [zone].
 * Vazio → null (a tela mostra "nunca acessou"). Formato desconhecido → o texto cru.
 */
fun formatLastLogin(raw: String, zone: ZoneId = ZoneId.systemDefault()): String? {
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
    return lastLoginFormat.format(instant.atZone(zone))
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
