package app.passgestor.ui.share

import androidx.compose.runtime.Immutable
import app.passgestor.data.Group
import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.ShareChange
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.security.ShareActivityChange
import app.passgestor.security.ShareLevelLabel
import app.passgestor.ui.passwords.normalizeForSearch

// Regras puras de "Compartilhar" (BACKLOG F5-05, decisão 7). Sem Android: testáveis na JVM.
// Tudo é rascunho até "Continuar"; a gravação manda só as mudanças (ShareChange).

/** Identifica uma linha (pessoa ou grupo). */
data class ShareKey(val kind: PermissionKind, val id: String)

/**
 * Uma linha do rascunho. [original] null = acrescentada agora; [level] null = será removida.
 * [self] = a própria conta (acesso direto): não muda nem sai (decisão 7).
 */
@Immutable
data class ShareRow(
    val kind: PermissionKind,
    val id: String,
    val name: String,
    /** Só pessoas. */
    val email: String,
    val original: PermissionLevel?,
    val level: PermissionLevel?,
    val self: Boolean = false,
) {
    val key: ShareKey get() = ShareKey(kind, id)
    val changed: Boolean get() = original != level
    val removed: Boolean get() = level == null
}

/** Níveis que o app oferece, do maior para o menor. */
val SHARE_LEVELS = listOf(PermissionLevel.OWNER, PermissionLevel.UPDATE, PermissionLevel.READ)

/** Nível de quem é acrescentado (F5-05 item 2). */
val NEW_ACCESS_LEVEL = PermissionLevel.READ

/**
 * Linhas a partir de "Quem tem acesso": a própria linha primeiro, depois por nome (sem acento).
 * [selfId] null: nenhuma linha é marcada como própria (a tela não deixa editar, ver [canEditShare]).
 */
fun shareRowsOf(permissions: List<Permission>, selfId: String?): List<ShareRow> =
    permissions
        .distinctBy { ShareKey(it.kind, it.id) }
        .map {
            ShareRow(
                kind = it.kind,
                id = it.id,
                name = it.name,
                email = if (it.kind == PermissionKind.USER) it.email else "",
                original = it.level,
                level = it.level,
                self = selfId != null && it.kind == PermissionKind.USER && it.id == selfId,
            )
        }
        .sortedWith(compareBy<ShareRow>({ !it.self }, { normalizeForSearch(it.name.ifBlank { it.email }) }))

/** Sem saber quem é a conta (me() ainda não veio) não dá para travar a própria linha. */
fun canEditShare(selfId: String?): Boolean = !selfId.isNullOrBlank()

/** O que mudou em relação ao servidor (só isto vai para simular e gravar). */
fun shareChanges(rows: List<ShareRow>): List<ShareChange> =
    rows.filter { it.changed && it.level != PermissionLevel.UNKNOWN }
        .map { ShareChange(it.kind, it.id, it.level) }

/** Sempre pelo menos um dono (pessoa ou grupo) no resultado (F5-05 item 3). */
fun hasOwner(rows: List<ShareRow>): Boolean = rows.any { it.level == PermissionLevel.OWNER }

fun setShareLevel(rows: List<ShareRow>, key: ShareKey, level: PermissionLevel): List<ShareRow> {
    if (level !in SHARE_LEVELS) return rows
    return rows.map { if (it.key == key && !it.self) it.copy(level = level) else it }
}

/** Remover: linha nova some; linha do servidor fica marcada (pode desfazer). A própria nunca. */
fun removeShareRow(rows: List<ShareRow>, key: ShareKey): List<ShareRow> =
    rows.mapNotNull {
        when {
            it.key != key || it.self -> it
            it.original == null -> null
            else -> it.copy(level = null)
        }
    }

/** Desfazer a remoção (volta ao nível do servidor). */
fun restoreShareRow(rows: List<ShareRow>, key: ShareKey): List<ShareRow> =
    rows.map { if (it.key == key && !it.self) it.copy(level = it.original) else it }

/** Acrescentar pessoa ou grupo como "Pode ler"; se estava marcada para sair, volta como "Pode ler". */
fun addShareRow(rows: List<ShareRow>, candidate: ShareCandidate): List<ShareRow> {
    if (!candidate.enabled) return rows
    val key = ShareKey(candidate.kind, candidate.id)
    val existing = rows.firstOrNull { it.key == key }
    return when {
        existing == null -> rows + ShareRow(
            kind = candidate.kind,
            id = candidate.id,
            name = candidate.name,
            email = candidate.email,
            original = null,
            level = NEW_ACCESS_LEVEL,
        )
        existing.removed && !existing.self -> rows.map { if (it.key == key) it.copy(level = NEW_ACCESS_LEVEL) else it }
        else -> rows
    }
}

/** Pessoa ou grupo que pode ser acrescentado. [enabled] false = pendente ("Ainda não ativou a conta"). */
@Immutable
data class ShareCandidate(
    val kind: PermissionKind,
    val id: String,
    val name: String,
    val email: String,
    val enabled: Boolean,
    /** Só grupos: quantos membros. */
    val members: Int = 0,
)

/**
 * Busca de "Adicionar pessoa ou grupo" (F5-05 item 2): por nome, e-mail ou nome do grupo, sem
 * acento nem maiúsculas. Ativos podem ser escolhidos; pendentes aparecem desabilitados; suspensos
 * não aparecem; quem já tem acesso no rascunho não aparece.
 */
fun shareCandidates(
    query: String,
    users: List<User>,
    groups: List<Group>,
    rows: List<ShareRow>,
): List<ShareCandidate> {
    val present = rows.filter { !it.removed }.map { it.key }.toSet()
    val q = normalizeForSearch(query.trim())
    val people = users
        .filter { it.status != UserStatus.SUSPENDED }
        .filter { ShareKey(PermissionKind.USER, it.id) !in present }
        .map {
            ShareCandidate(PermissionKind.USER, it.id, it.fullName, it.email, enabled = it.status == UserStatus.ACTIVE)
        }
    val teams = groups
        .filter { ShareKey(PermissionKind.GROUP, it.id) !in present }
        .map { ShareCandidate(PermissionKind.GROUP, it.id, it.name, "", enabled = true, members = it.members.size) }
    return (people + teams)
        .filter { q.isEmpty() || normalizeForSearch(it.name).contains(q) || normalizeForSearch(it.email).contains(q) }
        .sortedWith(compareBy<ShareCandidate>({ !it.enabled }, { normalizeForSearch(it.name) }))
}

/** Rótulo do nível na atividade ("dono", "editar", "ler"). */
fun shareLevelLabel(level: PermissionLevel): ShareLevelLabel? = when (level) {
    PermissionLevel.OWNER -> ShareLevelLabel.OWNER
    PermissionLevel.UPDATE -> ShareLevelLabel.UPDATE
    PermissionLevel.READ -> ShareLevelLabel.READ
    PermissionLevel.UNKNOWN -> null
}

/**
 * Linhas da atividade (F5-05 item 9): "+NOC (ler); −Ana Souza; Bruno Lima → dono". Só nomes e
 * níveis; nunca segredo.
 */
fun shareActivityChanges(rows: List<ShareRow>): List<ShareActivityChange> =
    rows.filter { it.changed }.mapNotNull { r ->
        val name = r.name.ifBlank { r.email }
        val level = r.level
        when {
            level == null -> ShareActivityChange.Removed(name)
            r.original == null -> shareLevelLabel(level)?.let { ShareActivityChange.Added(name, it) }
            else -> shareLevelLabel(level)?.let { ShareActivityChange.Changed(name, it) }
        }
    }

/** Mudança de nível de quem já tinha acesso ("Bruno Lima: pode ler → dono"). */
@Immutable
data class ShareLevelChange(val name: String, val from: PermissionLevel, val to: PermissionLevel)

fun shareLevelChanges(rows: List<ShareRow>): List<ShareLevelChange> =
    rows.mapNotNull { r ->
        val from = r.original ?: return@mapNotNull null
        val to = r.level ?: return@mapNotNull null
        if (from == to) null else ShareLevelChange(r.name.ifBlank { r.email }, from, to)
    }
