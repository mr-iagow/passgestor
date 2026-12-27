package app.passgestor.ui.main

import app.passgestor.data.Group
import app.passgestor.data.Health
import app.passgestor.data.HealthLevel
import app.passgestor.data.User
import app.passgestor.security.CallEntry
import app.passgestor.security.StoredAccount
import app.passgestor.ui.users.UserCounts
import app.passgestor.ui.users.initialsOf
import app.passgestor.ui.users.normalizeForSearch
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Regras puras da área logada (testáveis na JVM, sem Android).

val PT_BR: Locale = Locale.forLanguageTag("pt-BR")

// ---------------------------------------------------------------- conta e servidor

/** Host de uma URL `https://host[:porta]/...`; null se não der para ler. */
fun hostOf(url: String?): String? {
    val text = url?.trim().orEmpty()
    if (text.isEmpty()) return null
    return try {
        URI(text).host?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

/** Impressão digital em grupos de 4, maiúsculas: "ABCD EF01 ...". Ignora espaços e ":" de entrada. */
fun groupFingerprint(fingerprint: String): String =
    fingerprint.filter { it.isLetterOrDigit() }.uppercase().chunked(4).joinToString(" ")

/**
 * Iniciais do avatar da barra (F2-07 item 3): as de `me()`; sem `me()`, as do nome guardado;
 * sem nome, a primeira letra do e-mail. Sem nada: string vazia.
 */
fun accountInitials(me: User?, account: StoredAccount?): String {
    if (me != null) return initialsOf(me)
    val name = account?.displayName?.trim().orEmpty()
    if (name.isNotEmpty()) {
        val parts = name.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val letters = if (parts.size >= 2) "${parts.first().first()}${parts.last().first()}" else parts.first().take(2)
        return letters.uppercase()
    }
    return account?.email?.trim()?.firstOrNull()?.uppercase().orEmpty()
}

/** Primeiro nome para "Olá, Ana"; null se não houver nome. */
fun greetingName(me: User?, account: StoredAccount?): String? {
    me?.firstName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return account?.displayName?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.takeIf { it.isNotEmpty() }
}

// ---------------------------------------------------------------- datas

/** "Domingo, 27 de dezembro" (F2-08 item 1). */
fun formatDashboardDate(date: LocalDate, locale: Locale = PT_BR): String {
    val text = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", locale).format(date)
    return text.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}

/** Instante RFC 3339 (`Z` ou deslocamento); null se inválido. */
fun parseInstantOrNull(text: String?): Instant? {
    val t = text?.trim().orEmpty()
    if (t.isEmpty()) return null
    return try {
        Instant.parse(t)
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(t).toInstant()
        } catch (_: Exception) {
            null
        }
    }
}

/** "HH:mm" na hora local ("Verificado às 10:00"); null se [checkedAt] for inválido. */
fun formatClock(checkedAt: String?, zone: ZoneId = ZoneId.systemDefault()): String? =
    parseInstantOrNull(checkedAt)?.let { DateTimeFormatter.ofPattern("HH:mm").format(it.atZone(zone)) }

// ---------------------------------------------------------------- saúde

/** Itens da saúde do servidor, na ordem da tela (F2-13). [key] é o nome no JSON. */
enum class HealthItem(val key: String) {
    APPLICATION("application"),
    DATABASE("database"),
    GPG("gpg"),
    SSL("ssl"),
    SMTP("smtp"),
}

fun Health.levelOf(item: HealthItem): HealthLevel = when (item) {
    HealthItem.APPLICATION -> application
    HealthItem.DATABASE -> database
    HealthItem.GPG -> gpg
    HealthItem.SSL -> ssl
    HealthItem.SMTP -> smtp
}

/** Detalhe do servidor para o item, como veio; null se vazio. */
fun Health.detailOf(item: HealthItem): String? = details[item.key]?.trim()?.takeIf { it.isNotEmpty() }

/** Resumo do bloco "Servidor" do Painel (F2-08 item 4). */
data class ServerSummary(val level: HealthLevel, val items: List<HealthItem>)

/**
 * Algum `fail` → FAIL com os itens em falha; senão algum `warn` → WARN com os itens em atenção;
 * senão algum `ok` → OK; tudo `unknown` → UNKNOWN.
 */
fun serverSummary(health: Health): ServerSummary {
    val all = HealthItem.entries
    val fails = all.filter { health.levelOf(it) == HealthLevel.FAIL }
    if (fails.isNotEmpty()) return ServerSummary(HealthLevel.FAIL, fails)
    val warns = all.filter { health.levelOf(it) == HealthLevel.WARN }
    if (warns.isNotEmpty()) return ServerSummary(HealthLevel.WARN, warns)
    if (all.any { health.levelOf(it) == HealthLevel.OK }) return ServerSummary(HealthLevel.OK, emptyList())
    return ServerSummary(HealthLevel.UNKNOWN, emptyList())
}

// ---------------------------------------------------------------- Painel: precisa de atenção

sealed interface Attention {
    /** "N convite(s) sem ativação" → Usuários, filtro Pendentes. */
    data class PendingInvites(val count: Int) : Attention

    /** "Servidor: <itens>" → Saúde do servidor. Só `warn` e `fail`. */
    data class Server(val summary: ServerSummary) : Attention
}

/** Itens de "Precisa de atenção" com o que o app já tem (F2-08 item 6). Vazio: "Nada precisa de atenção." */
fun attentionItems(counts: UserCounts?, health: Health?): List<Attention> = buildList {
    if (counts != null && counts.pending > 0) add(Attention.PendingInvites(counts.pending))
    if (health != null) {
        val s = serverSummary(health)
        if (s.level == HealthLevel.FAIL || s.level == HealthLevel.WARN) {
            // Lista todos os itens com problema (falhas e atenções), falhas primeiro.
            val items = HealthItem.entries.filter { health.levelOf(it) == HealthLevel.FAIL } +
                HealthItem.entries.filter { health.levelOf(it) == HealthLevel.WARN }
            add(Attention.Server(ServerSummary(s.level, items)))
        }
    }
}

// ---------------------------------------------------------------- grupos

/** Grupos em ordem alfabética (sem diferenciar maiúsculas nem acentos). */
fun sortedGroups(groups: List<Group>): List<Group> =
    groups.sortedWith(compareBy<Group> { normalizeForSearch(it.name) }.thenBy { it.name })

/** Um grupo do usuário no Detalhe (F2-11 item 3). */
data class UserGroupRow(val group: Group, val manager: Boolean)

/** Grupos em que [userId] é membro, em ordem alfabética, com o papel dele em cada um. */
fun userGroups(userId: String, groups: List<Group>): List<UserGroupRow> =
    sortedGroups(groups).mapNotNull { g ->
        val m = g.members.firstOrNull { it.userId == userId } ?: return@mapNotNull null
        UserGroupRow(g, m.manager)
    }

/** Um membro na tela do Grupo. [user] null: "Usuário não encontrado" ([shortId]). */
data class MemberRow(val userId: String, val user: User?, val manager: Boolean) {
    val shortId: String get() = userId.take(8)
}

/** Membros com o usuário resolvido; gerentes primeiro, depois por nome (F2-12 item 2). */
fun groupMembers(group: Group, users: List<User>): List<MemberRow> {
    val byId = users.associateBy { it.id }
    return group.members
        .map { MemberRow(it.userId, byId[it.userId], it.manager) }
        .sortedWith(
            compareByDescending<MemberRow> { it.manager }
                .thenBy { it.user == null }
                .thenBy { normalizeForSearch(it.user?.fullName ?: it.userId) },
        )
}

// ---------------------------------------------------------------- registro de chamadas

/** Resultado de uma chamada (contrato 5.5). [OTHER]: valor novo que o app ainda não conhece. */
enum class CallOutcome(val key: String) {
    OK("ok"),
    HTTP_ERROR("http_error"),
    TIMEOUT("timeout"),
    TLS_ERROR("tls_error"),
    NETWORK_ERROR("network_error"),
    OTHER(""),
    ;

    companion object {
        fun of(outcome: String): CallOutcome = entries.firstOrNull { it != OTHER && it.key == outcome } ?: OTHER
    }
}

/** Tudo que não é `ok` conta como erro (filtro "Só erros"). */
fun isErrorCall(entry: CallEntry): Boolean = CallOutcome.of(entry.outcome) != CallOutcome.OK

fun filterCalls(entries: List<CallEntry>, onlyErrors: Boolean): List<CallEntry> =
    if (onlyErrors) entries.filter(::isErrorCall) else entries

/** "dd/MM HH:mm:ss" na hora local (F2-17 item 13). */
fun formatCallTime(at: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofPattern("dd/MM HH:mm:ss").format(at.atZone(zone))

/** Duração para a tela: "182" em ms ou "1,2" em segundos ([seconds] = true) a partir de 1000 ms. */
data class DurationText(val value: String, val seconds: Boolean)

fun durationText(ms: Long, locale: Locale = PT_BR): DurationText =
    if (ms < 1000) DurationText(ms.coerceAtLeast(0).toString(), seconds = false)
    else DurationText(String.format(locale, "%.1f", ms / 1000.0), seconds = true)

/**
 * Título do Detalhe da senha (contrato 9.5): o nome do item na carga de C17; null quando o item
 * não está na carga, não tem nome ou o metadado é ilegível (a tela mostra "Item sem nome legível").
 */
fun passwordTitle(data: PasswordData?, resourceId: String): String? =
    data?.resources?.firstOrNull { it.id == resourceId }
        ?.takeIf { !it.unreadable && it.name.isNotBlank() }
        ?.name
