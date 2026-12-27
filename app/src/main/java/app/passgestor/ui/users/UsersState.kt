package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.ui.UiError
import java.text.Normalizer

enum class UserFilter { ALL, PENDING, SUSPENDED, ADMINS }

/** Por que a tela de usuários terminou. */
enum class UsersExit { LOGGED_OUT, SESSION_EXPIRED }

@Immutable
data class UserCounts(val all: Int, val pending: Int, val suspended: Int, val admins: Int) {
    fun of(filter: UserFilter): Int = when (filter) {
        UserFilter.ALL -> all
        UserFilter.PENDING -> pending
        UserFilter.SUSPENDED -> suspended
        UserFilter.ADMINS -> admins
    }
}

@Immutable
data class UsersUiState(
    /** Login a que esta lista pertence (-1: nenhum). */
    val sessionId: Long = NO_SESSION,
    /** Todos os usuários do servidor (sem busca nem filtro). */
    val users: List<User> = emptyList(),
    val query: String = "",
    val filter: UserFilter = UserFilter.ALL,
    /** Primeira carga, sem dados ainda. */
    val loading: Boolean = false,
    /** Puxar para atualizar ou nova tentativa com dados na tela. */
    val refreshing: Boolean = false,
    /** Já recebeu a lista pelo menos uma vez. */
    val loaded: Boolean = false,
    val error: UiError? = null,
    val loggingOut: Boolean = false,
    /** Diferente de null: a tela deve voltar ao Setup. */
    val exit: UsersExit? = null,
) {
    val counts: UserCounts by lazy { countUsers(users) }
    val visibleUsers: List<User> by lazy { filterUsers(users, query, filter) }

    companion object {
        const val NO_SESSION = -1L
    }
}

fun countUsers(users: List<User>) = UserCounts(
    all = users.size,
    pending = users.count { it.status == UserStatus.PENDING },
    suspended = users.count { it.status == UserStatus.SUSPENDED },
    admins = users.count { it.isAdmin },
)

/** Aplica o filtro e a busca (nome ou e-mail, sem diferenciar maiúsculas nem acentos). */
fun filterUsers(users: List<User>, query: String, filter: UserFilter): List<User> {
    val needle = normalize(query.trim())
    return users.filter { u ->
        val byFilter = when (filter) {
            UserFilter.ALL -> true
            UserFilter.PENDING -> u.status == UserStatus.PENDING
            UserFilter.SUSPENDED -> u.status == UserStatus.SUSPENDED
            UserFilter.ADMINS -> u.isAdmin
        }
        byFilter && (needle.isEmpty() || needle in normalize(u.fullName) || needle in normalize(u.email))
    }
}

private val marks = Regex("\\p{Mn}+")

private fun normalize(s: String): String =
    marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
