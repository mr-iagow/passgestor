package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import app.passgestor.data.Folder
import app.passgestor.data.Group
import app.passgestor.data.Permission
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

// Regras puras das telas de senha (testáveis na JVM): tipo do item, ordem, busca, pastas e
// trilha, filtros e contagens, expiração, datas, URLs e "Quem tem acesso".
// Nenhuma função aqui vê segredo: só metadados de [Resource] e [Folder].

// ================================================================ tipo do item

/** Ícone e seções do Detalhe (F4-06 item 2, F4-08). */
enum class ResourceKind { PASSWORD, PASSWORD_TOTP, TOTP, OTHER, UNSUPPORTED }

/** Tipos com esquema no núcleo (contrato 8.5); fora deles, sem senha e sem TOTP: não suportado. */
internal val KNOWN_TYPES = setOf(
    "password-string", "password-and-description", "password-description-totp", "totp",
    "v5-default", "v5-default-with-totp", "v5-password-string", "v5-totp-standalone",
    "v5-custom-fields", "v5-note", "v5-pin-code",
)

/** Tipos cujo segredo tem notas (descrição cifrada): seção "Notas protegidas" (F4-08 item 6). */
internal val NOTES_TYPES = setOf(
    "password-and-description", "password-description-totp",
    "v5-default", "v5-default-with-totp", "v5-note",
)

/** Tipos com campos extras no segredo (F4-08 item 7). */
internal val FIELDS_TYPES = setOf("v5-custom-fields")

fun kindOf(r: Resource): ResourceKind = when {
    r.hasPassword && r.hasTotp -> ResourceKind.PASSWORD_TOTP
    r.hasPassword -> ResourceKind.PASSWORD
    r.hasTotp -> ResourceKind.TOTP
    r.type in KNOWN_TYPES -> ResourceKind.OTHER
    else -> ResourceKind.UNSUPPORTED
}

/** O Detalhe oferece "Notas protegidas" com "Mostrar" antes de decifrar. */
fun hasProtectedNotes(r: Resource): Boolean = r.type in NOTES_TYPES

/** O Detalhe oferece "Campos extras" com "Mostrar" antes de decifrar. */
fun hasProtectedFields(r: Resource): Boolean = r.type in FIELDS_TYPES

/** Há algo a decifrar por toque (senha, notas, campos extras). O TOTP fica no núcleo. */
fun hasRevealableSecret(r: Resource): Boolean =
    kindOf(r) != ResourceKind.UNSUPPORTED && (r.hasPassword || hasProtectedNotes(r) || hasProtectedFields(r))

/** Segunda linha da lista: usuário ou a primeira URL (F4-06 item 2). */
fun subtitleOf(r: Resource): String = r.username.trim().ifEmpty { r.uris.firstOrNull()?.trim().orEmpty() }

// ================================================================ ordem e busca

/** Ordem alfabética sem acento nem maiúsculas; itens sem nome legível no fim. */
val resourceOrder: Comparator<Resource> =
    compareBy<Resource> { it.unreadable || it.name.isBlank() }
        .thenBy { normalizeForSearch(it.name.trim()) }
        .thenBy { it.name }
        .thenBy { it.id }

val folderOrder: Comparator<Folder> =
    compareBy<Folder> { it.unreadable || it.name.isBlank() }
        .thenBy { normalizeForSearch(it.name.trim()) }
        .thenBy { it.name }
        .thenBy { it.id }

/** Busca por nome, usuário, URLs e descrição dos metadados ([needle] já normalizado). Nunca no segredo. */
fun matchesSearch(r: Resource, needle: String): Boolean {
    if (needle.isEmpty()) return true
    if (needle in normalizeForSearch(r.name)) return true
    if (needle in normalizeForSearch(r.username)) return true
    if (r.uris.any { needle in normalizeForSearch(it) }) return true
    return needle in normalizeForSearch(r.description)
}

// ================================================================ pastas

/**
 * Árvore de pastas da carga atual. Pasta ou item cujo pai não veio (a conta não vê a pasta
 * pai) fica na raiz, para "Todas" bater com a web. Ciclos não travam (cada caminho para no
 * primeiro id repetido).
 */
class FolderTree(folders: List<Folder>, resources: List<Resource>) {
    private val byId: Map<String, Folder> = folders.associateBy { it.id }

    /** Pai efetivo: "" quando o pai não existe na carga. */
    fun parentOf(folder: Folder): String = folder.folderParentId.takeIf { it in byId && it != folder.id }.orEmpty()

    /** Pasta efetiva do item: "" (raiz) quando a pasta não veio. */
    fun folderOf(r: Resource): String = r.folderParentId.takeIf { it in byId }.orEmpty()

    private val children: Map<String, List<Folder>> =
        folders.groupBy { parentOf(it) }.mapValues { (_, list) -> list.sortedWith(folderOrder) }

    private val directItems: Map<String, List<Resource>> = resources.groupBy { folderOf(it) }

    fun folder(id: String): Folder? = byId[id]

    fun contains(id: String): Boolean = id in byId

    fun childrenOf(folderId: String): List<Folder> = children[folderId].orEmpty()

    fun itemsIn(folderId: String): List<Resource> = directItems[folderId].orEmpty()

    /** Caminho da raiz até [folderId] (sem a raiz); "" → vazio. */
    fun pathTo(folderId: String): List<Folder> {
        val out = ArrayList<Folder>()
        val seen = HashSet<String>()
        var id = folderId
        while (id.isNotEmpty() && seen.add(id)) {
            val f = byId[id] ?: break
            out += f
            id = parentOf(f)
        }
        return out.asReversed()
    }

    /** Itens na pasta e em todas as subpastas (número ao lado da pasta, F4-06 item 4). */
    fun totalItems(folderId: String): Int {
        var total = 0
        val seen = HashSet<String>()
        val stack = ArrayDeque<String>().apply { add(folderId) }
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (!seen.add(id)) continue
            total += itemsIn(id).size
            childrenOf(id).forEach { stack.add(it.id) }
        }
        return total
    }

    /** Árvore inteira em profundidade, para o filtro "Por pasta" (nível para recuo). */
    fun flatten(): List<Pair<Folder, Int>> {
        val out = ArrayList<Pair<Folder, Int>>()
        val seen = HashSet<String>()
        fun walk(parent: String, depth: Int) {
            for (f in childrenOf(parent)) {
                if (!seen.add(f.id)) continue
                out += f to depth
                walk(f.id, depth + 1)
            }
        }
        walk("", 0)
        return out
    }
}

// ================================================================ filtros (F4-07)

/** Um filtro de cada vez, como na web. `toString` sem nome de item ou pasta (C19). */
sealed interface PasswordFilter {
    data object All : PasswordFilter
    data object Mine : PasswordFilter
    data object Shared : PasswordFilter
    data object Favorites : PasswordFilter
    data object Expired : PasswordFilter
    data class ByGroup(val groupId: String) : PasswordFilter
    data class ByFolder(val folderId: String) : PasswordFilter
}

fun PasswordFilter.matches(r: Resource, tree: FolderTree, now: Instant): Boolean = when (this) {
    PasswordFilter.All -> true
    PasswordFilter.Mine -> r.owned
    PasswordFilter.Shared -> !r.owned
    PasswordFilter.Favorites -> r.favorite
    PasswordFilter.Expired -> isExpired(r, now)
    is PasswordFilter.ByGroup -> groupId in r.groupIds
    is PasswordFilter.ByFolder -> tree.folderOf(r) == folderId
}

@Immutable
data class PasswordCounts(
    val all: Int,
    val mine: Int,
    val shared: Int,
    val favorites: Int,
    val expired: Int,
    /** Algum item tem data de expiração: só então o filtro "Expiradas" aparece (F4-12 item 3). */
    val hasExpiry: Boolean,
)

fun countPasswords(resources: List<Resource>, now: Instant) = PasswordCounts(
    all = resources.size,
    mine = resources.count { it.owned },
    shared = resources.count { !it.owned },
    favorites = resources.count { it.favorite },
    expired = resources.count { isExpired(it, now) },
    hasExpiry = resources.any { expiryOf(it) != null },
)

/** Grupo do filtro "Por grupo" com a quantidade de itens. */
@Immutable
data class GroupChoice(val group: Group, val count: Int)

/** Só os grupos de que a conta [meId] é membro, em ordem alfabética (F4-07 item 3). */
fun groupChoices(groups: List<Group>, meId: String, resources: List<Resource>): List<GroupChoice> {
    if (meId.isBlank()) return emptyList()
    return groups
        .filter { g -> g.members.any { it.userId == meId } }
        .sortedWith(compareBy<Group> { normalizeForSearch(it.name) }.thenBy { it.name }.thenBy { it.id })
        .map { g -> GroupChoice(g, resources.count { g.id in it.groupIds }) }
}

// ================================================================ visão da lista

/** Linha de item: [path] = pasta do item (só na busca e nos filtros, F4-06 item 3). */
@Immutable
data class ItemRow(val resource: Resource, val path: List<Folder>?)

@Immutable
data class FolderRow(val folder: Folder, val count: Int)

@Immutable
data class PasswordListView(
    /** true: navegação por pasta (filtro Todas, sem busca); false: lista corrida. */
    val browsing: Boolean,
    /** Pasta atual efetiva ("" = raiz); some se a pasta sumiu na recarga. */
    val folderId: String,
    val breadcrumb: List<Folder>,
    val folders: List<FolderRow>,
    val items: List<ItemRow>,
) {
    /** "N itens" da visão atual (F4-06 item 5): só itens, não pastas. */
    val count: Int get() = items.size
}

/**
 * Visão atual: sem busca e com "Todas", pastas primeiro e depois os itens diretos da pasta;
 * com busca ou outro filtro, itens de todas as pastas que passam nos dois (E), com o caminho.
 */
fun buildListView(
    resources: List<Resource>,
    tree: FolderTree,
    query: String,
    filter: PasswordFilter,
    folderId: String,
    now: Instant,
): PasswordListView {
    val needle = normalizeForSearch(query.trim())
    val current = folderId.takeIf { tree.contains(it) }.orEmpty()
    if (needle.isEmpty() && filter == PasswordFilter.All) {
        return PasswordListView(
            browsing = true,
            folderId = current,
            breadcrumb = tree.pathTo(current),
            folders = tree.childrenOf(current).map { FolderRow(it, tree.totalItems(it.id)) },
            items = tree.itemsIn(current).sortedWith(resourceOrder).map { ItemRow(it, null) },
        )
    }
    val items = resources
        .filter { filter.matches(it, tree, now) && matchesSearch(it, needle) }
        .sortedWith(resourceOrder)
        .map { ItemRow(it, tree.pathTo(tree.folderOf(it))) }
    return PasswordListView(browsing = false, folderId = current, breadcrumb = emptyList(), folders = emptyList(), items = items)
}

// ================================================================ datas e expiração (F4-12)

internal fun parseInstant(text: String): Instant? {
    val t = text.trim()
    if (t.isEmpty() || t == "null") return null
    return try {
        OffsetDateTime.parse(t).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            ZonedDateTime.parse(t).toInstant()
        } catch (_: DateTimeParseException) {
            try {
                Instant.parse(t)
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}

/** Data de expiração do item, ou null (sem data ou formato desconhecido). */
fun expiryOf(r: Resource): Instant? = parseInstant(r.expired)

/** Vencida: a data de expiração já chegou em [now] (vence hoje à hora marcada). */
fun isExpired(r: Resource, now: Instant): Boolean = expiryOf(r)?.let { !it.isAfter(now) } ?: false

/** "dd/MM/aaaa" no fuso do aparelho; vazio ou inválido → null. */
fun formatDate(raw: String, zone: ZoneId = ZoneId.systemDefault()): String? =
    parseInstant(raw)?.let { DATE.format(it.atZone(zone)) }

private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

// ================================================================ URLs

/** Só `http://` e `https://` com host abrem no navegador (F4-08 item 3); outros só copiam. */
fun isOpenableUrl(url: String): Boolean {
    val u = url.trim()
    // B5 da revisão da Fase 4: nada invisível ou de controle numa URL que vai ser aberta.
    if (u.isEmpty() || u.any { it.isWhitespace() || app.passgestor.data.unsafeDisplayChar(it) }) return false
    return try {
        val uri = URI(u)
        val scheme = uri.scheme?.lowercase()
        (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    } catch (_: Exception) {
        false
    }
}

// ================================================================ quem tem acesso

/** Donos primeiro, depois por nome sem acento (F4-08 item 8). */
fun sortPermissions(list: List<Permission>): List<Permission> =
    list.sortedWith(
        compareBy<Permission> { it.level != PermissionLevel.OWNER }
            .thenBy { normalizeForSearch(it.name.trim()) }
            .thenBy { it.name }
            .thenBy { it.id },
    )
