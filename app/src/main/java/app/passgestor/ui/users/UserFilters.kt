package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import app.passgestor.data.Group
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException

// Filtro avançado da aba Usuários (BACKLOG F3-12). Lógica pura, sem Android: testável na JVM
// com o relógio injetado ([filterUsers] recebe `now`).

/** Último acesso (um só): "Nunca entrou" e "mais de N dias" são opções separadas (item 2). */
enum class LastAccess(val days: Long?) {
    ANY(null),
    NEVER(null),
    OVER_30(30),
    OVER_60(60),
    OVER_90(90),
}

/** Um critério do filtro (chip com "x" na tela tira o critério inteiro). */
enum class FilterCriterion { STATUS, ROLE, GROUP, LAST_ACCESS }

/**
 * Critérios do filtro avançado. Dentro de um critério vale OU; entre critérios, E (item 3).
 * Conjunto vazio = critério desligado.
 *
 * @param groupIds ids de `listGroups()`.
 * @param noGroup "Sem nenhum grupo" (OU com [groupIds]).
 */
@Immutable
data class UserFilters(
    val statuses: Set<UserStatus> = emptySet(),
    val roles: Set<String> = emptySet(),
    val groupIds: Set<String> = emptySet(),
    val noGroup: Boolean = false,
    val lastAccess: LastAccess = LastAccess.ANY,
) {
    val hasStatus: Boolean get() = statuses.isNotEmpty()
    val hasRole: Boolean get() = roles.isNotEmpty()
    val hasGroup: Boolean get() = groupIds.isNotEmpty() || noGroup
    val hasLastAccess: Boolean get() = lastAccess != LastAccess.ANY

    /** Critérios ligados, na ordem dos chips. */
    val active: List<FilterCriterion>
        get() = buildList {
            if (hasStatus) add(FilterCriterion.STATUS)
            if (hasRole) add(FilterCriterion.ROLE)
            if (hasGroup) add(FilterCriterion.GROUP)
            if (hasLastAccess) add(FilterCriterion.LAST_ACCESS)
        }

    /** Número do botão "Filtros · N". */
    val activeCount: Int get() = active.size

    val isEmpty: Boolean get() = activeCount == 0

    fun without(criterion: FilterCriterion): UserFilters = when (criterion) {
        FilterCriterion.STATUS -> copy(statuses = emptySet())
        FilterCriterion.ROLE -> copy(roles = emptySet())
        FilterCriterion.GROUP -> copy(groupIds = emptySet(), noGroup = false)
        FilterCriterion.LAST_ACCESS -> copy(lastAccess = LastAccess.ANY)
    }

    fun toggleStatus(status: UserStatus) = copy(statuses = statuses.toggle(status))
    fun toggleRole(role: String) = copy(roles = roles.toggle(role))
    fun toggleGroup(id: String) = copy(groupIds = groupIds.toggle(id))
    fun toggleNoGroup() = copy(noGroup = !noGroup)
}

private fun <T> Set<T>.toggle(value: T): Set<T> = if (value in this) this - value else this + value

/** Papel do atalho "Admins". */
const val ADMIN_ROLE = "admin"

/** Atalho → filtro avançado equivalente (Todos = vazio). */
fun UserFilter.toFilters(): UserFilters = when (this) {
    UserFilter.ALL -> UserFilters()
    UserFilter.ACTIVE -> UserFilters(statuses = setOf(UserStatus.ACTIVE))
    UserFilter.PENDING -> UserFilters(statuses = setOf(UserStatus.PENDING))
    UserFilter.SUSPENDED -> UserFilters(statuses = setOf(UserStatus.SUSPENDED))
    UserFilter.ADMINS -> UserFilters(roles = setOf(ADMIN_ROLE))
}

/** O atalho que é exatamente este filtro, ou null (nenhum chip rápido marcado). */
fun UserFilters.shortcut(): UserFilter? = UserFilter.entries.firstOrNull { it.toFilters() == this }

/**
 * Lista visível: busca (nome ou e-mail, sem maiúsculas nem acentos) E cada critério ligado.
 *
 * @param groups `listGroups()` já em memória. null (ainda não carregou): o critério Grupo é
 *   ignorado até carregar (o sheet só oferece grupos depois da carga).
 * @param now relógio para "mais de N dias" (injetável nos testes).
 */
fun filterUsers(
    users: List<User>,
    query: String,
    filters: UserFilters,
    groups: List<Group>?,
    now: Instant,
): List<User> {
    val needle = normalizeForSearch(query.trim())
    val membership: Map<String, Set<String>>? =
        if (filters.hasGroup && groups != null) groupsByUser(groups) else null
    return users.filter { u ->
        matchesQuery(u, needle) &&
            (!filters.hasStatus || u.status in filters.statuses) &&
            (!filters.hasRole || u.role in filters.roles) &&
            (membership == null || matchesGroup(membership[u.id].orEmpty(), filters)) &&
            matchesLastAccess(u.lastLogin, filters.lastAccess, now)
    }
}

/** userId → ids dos grupos de que participa (membro ou gerente). */
internal fun groupsByUser(groups: List<Group>): Map<String, Set<String>> {
    val out = HashMap<String, MutableSet<String>>()
    groups.forEach { g -> g.members.forEach { m -> out.getOrPut(m.userId) { HashSet() }.add(g.id) } }
    return out
}

private fun matchesGroup(userGroups: Set<String>, filters: UserFilters): Boolean =
    (filters.noGroup && userGroups.isEmpty()) || userGroups.any { it in filters.groupIds }

/**
 * "Nunca entrou" = último acesso vazio. "Mais de N dias" = preenchido e anterior a
 * `now − N dias` (exatamente N dias não entra). Data em formato desconhecido não entra em
 * nenhuma das duas.
 */
fun matchesLastAccess(raw: String, option: LastAccess, now: Instant): Boolean {
    val text = raw.trim()
    return when (option) {
        LastAccess.ANY -> true
        LastAccess.NEVER -> text.isEmpty()
        else -> {
            val at = parseInstant(text) ?: return false
            at.isBefore(now.minus(Duration.ofDays(option.days!!)))
        }
    }
}

/** Data do servidor (ISO 8601 com fuso) → [Instant]; vazio ou desconhecido → null. */
internal fun parseInstant(text: String): Instant? {
    if (text.isEmpty()) return null
    return try {
        OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            ZonedDateTime.parse(text).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

/** Papéis presentes na lista carregada, em ordem alfabética (sem chamada nova, item 2). */
fun rolesIn(users: List<User>): List<String> =
    users.map { it.role }.filter { it.isNotBlank() }.distinct().sortedBy { normalizeForSearch(it) }
