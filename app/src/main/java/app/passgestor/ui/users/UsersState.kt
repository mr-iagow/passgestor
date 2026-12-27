package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import java.text.Normalizer

/** Filtros da lista (seção 7.3), na ordem dos chips. */
enum class UserFilter { ALL, ACTIVE, PENDING, SUSPENDED, ADMINS }

@Immutable
data class UserCounts(
    val all: Int,
    val active: Int,
    val pending: Int,
    val suspended: Int,
    val admins: Int,
) {
    fun of(filter: UserFilter): Int = when (filter) {
        UserFilter.ALL -> all
        UserFilter.ACTIVE -> active
        UserFilter.PENDING -> pending
        UserFilter.SUSPENDED -> suspended
        UserFilter.ADMINS -> admins
    }

    companion object {
        val EMPTY = UserCounts(0, 0, 0, 0, 0)
    }
}

/** Estado da aba Usuários que não vem do servidor: busca e filtro (mantidos ao trocar de aba). */
@Immutable
data class UsersUiState(
    val query: String = "",
    val filter: UserFilter = UserFilter.ALL,
)

fun countUsers(users: List<User>) = UserCounts(
    all = users.size,
    active = users.count { it.status == UserStatus.ACTIVE },
    pending = users.count { it.status == UserStatus.PENDING },
    suspended = users.count { it.status == UserStatus.SUSPENDED },
    admins = users.count { it.isAdmin },
)

fun UserFilter.matches(user: User): Boolean = when (this) {
    UserFilter.ALL -> true
    UserFilter.ACTIVE -> user.status == UserStatus.ACTIVE
    UserFilter.PENDING -> user.status == UserStatus.PENDING
    UserFilter.SUSPENDED -> user.status == UserStatus.SUSPENDED
    UserFilter.ADMINS -> user.isAdmin
}

/** Aplica o filtro e a busca (nome ou e-mail, sem diferenciar maiúsculas nem acentos). */
fun filterUsers(users: List<User>, query: String, filter: UserFilter): List<User> {
    val needle = normalizeForSearch(query.trim())
    return users.filter { u ->
        filter.matches(u) &&
            (needle.isEmpty() || needle in normalizeForSearch(u.fullName) || needle in normalizeForSearch(u.email))
    }
}

/** A própria conta (marca "Você", "Esta é a sua conta."). */
fun isSelf(user: User, meId: String?): Boolean = !meId.isNullOrEmpty() && user.id == meId

private val marks = Regex("\\p{Mn}+")

/** Minúsculas e sem acentos: busca e ordenação alfabética. */
fun normalizeForSearch(s: String): String =
    marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
