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
            id = o.optString("id"),
            email = o.optString("email"),
            firstName = o.optString("firstName"),
            lastName = o.optString("lastName"),
            role = o.optString("role"),
            status = when (o.optString("status")) {
                "suspended" -> UserStatus.SUSPENDED
                "pending" -> UserStatus.PENDING
                else -> UserStatus.ACTIVE
            },
            lastLogin = o.optString("lastLogin"),
        )
    }
}
