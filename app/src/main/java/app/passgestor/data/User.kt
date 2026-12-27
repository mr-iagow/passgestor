package app.passgestor.data

import org.json.JSONArray

enum class UserStatus { ACTIVE, PENDING, SUSPENDED }

data class User(
    val id: String,
    val email: String,
    val firstName: String,
    val lastName: String,
    val role: String,
    val status: UserStatus,
    /** Data do último acesso como veio do servidor; vazio se nunca entrou. */
    val lastLogin: String,
) {
    val fullName: String get() = "$firstName $lastName".trim().ifEmpty { email }
    val isAdmin: Boolean get() = role == "admin"
}

/** Converte o JSON de `Session.listUsers()` (docs/CONTRATO.md). */
fun parseUsers(json: String): List<User> {
    val arr = JSONArray(json)
    return List(arr.length()) { i ->
        val o = arr.getJSONObject(i)
        User(
            id = o.str("id"),
            email = o.str("email"),
            firstName = o.str("firstName"),
            lastName = o.str("lastName"),
            role = o.str("role"),
            status = when (o.str("status")) {
                "suspended" -> UserStatus.SUSPENDED
                "pending" -> UserStatus.PENDING
                else -> UserStatus.ACTIVE
            },
            lastLogin = o.str("lastLogin"),
        )
    }
}
