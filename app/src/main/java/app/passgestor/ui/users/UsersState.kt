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

/**
 * Estado da aba Usuários que não vem do servidor (mantido ao trocar de aba, só em memória):
 * busca, filtro avançado aplicado ([filters]) e o rascunho do sheet "Filtros" ([draft]; null:
 * sheet fechado). Os filtros rápidos são atalhos de [filters] (F3-12 item 4).
 */
@Immutable
data class UsersUiState(
    val query: String = "",
    val filters: UserFilters = UserFilters(),
    val draft: UserFilters? = null,
) {
    /** Compatível com a Fase 2: um atalho vira o filtro avançado equivalente. */
    constructor(query: String = "", filter: UserFilter) : this(query, filter.toFilters())

    /** Atalho marcado: só quando [filters] é exatamente um atalho; senão null. */
    val shortcut: UserFilter? get() = filters.shortcut()

    /**
     * Compatível com a Fase 2: o atalho marcado, ou [UserFilter.ALL] quando o filtro avançado
     * não é um atalho. Para a lista, use [filters]; para marcar o chip, use [shortcut].
     */
    val filter: UserFilter get() = shortcut ?: UserFilter.ALL
}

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

/** Aplica o atalho e a busca (nome ou e-mail, sem diferenciar maiúsculas nem acentos). */
fun filterUsers(users: List<User>, query: String, filter: UserFilter): List<User> {
    val needle = normalizeForSearch(query.trim())
    return users.filter { u -> filter.matches(u) && matchesQuery(u, needle) }
}

/** [needle] já normalizado ([normalizeForSearch]); vazio casa com todos. */
internal fun matchesQuery(user: User, needle: String): Boolean =
    needle.isEmpty() || needle in normalizeForSearch(user.fullName) || needle in normalizeForSearch(user.email)

/** A própria conta (marca "Você", "Esta é a sua conta."). */
fun isSelf(user: User, meId: String?): Boolean = !meId.isNullOrEmpty() && user.id == meId

private val marks = Regex("\\p{Mn}+")

/** Minúsculas e sem acentos: busca e ordenação alfabética. */
fun normalizeForSearch(s: String): String =
    marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
