package app.passgestor.data

import org.json.JSONArray
import org.json.JSONObject

// Fase 6 (docs/CONTRATO.md 12): exclusão de usuário, grupos e membros.

/** Por que o servidor recusa excluir o usuário (dry-run). */
enum class DeleteBlock { GROUP_MANAGER, RESOURCE_OWNER, FOLDER_OWNER }

data class GroupRef(val id: String, val name: String)

/**
 * Resultado de `checkDelete(userId)`. [groups] = grupos de que ele é o único gerente;
 * [resourceCount]/[folderCount] = itens e pastas de que ele é o único dono.
 */
data class DeleteCheck(
    val deletable: Boolean,
    val reasons: Set<DeleteBlock>,
    val groups: List<GroupRef> = emptyList(),
    val resourceCount: Int = 0,
    val folderCount: Int = 0,
)

/**
 * Por que o grupo não pode ser excluído: [SOLE_OWNER] = único dono de itens/pastas (o servidor
 * recusa); [HAS_ACCESS] = ainda tem acesso a itens/pastas (o Passbolt apagaria junto os que só o
 * grupo acessa, validado no Docker; o app só exclui grupo sem acesso a nada).
 */
enum class GroupDeleteBlock { SOLE_OWNER, HAS_ACCESS }

/** Resultado de `simulateGroupDelete(groupId)`; contagens do motivo em [reason]. */
data class GroupDeleteCheck(
    val deletable: Boolean,
    val resourceCount: Int = 0,
    val folderCount: Int = 0,
    val reason: GroupDeleteBlock? = null,
)

/** Mudança de membro: [manager] true/false = entra ou fica como gerente/membro; null = sai do grupo. */
data class GroupMemberChange(val userId: String, val manager: Boolean?)

fun groupMemberChangesJson(changes: List<GroupMemberChange>): String = JSONArray().apply {
    changes.forEach { c ->
        put(JSONObject().put("userId", c.userId).put("manager", c.manager ?: JSONObject.NULL))
    }
}.toString()

fun parseDeleteCheck(json: String): DeleteCheck {
    val o = JSONObject(json)
    val reasons = o.optJSONArray("reasons")?.let { a ->
        List(a.length()) { a.optString(it) }.mapNotNull { r ->
            when (r) {
                "group_manager" -> DeleteBlock.GROUP_MANAGER
                "resource_owner" -> DeleteBlock.RESOURCE_OWNER
                "folder_owner" -> DeleteBlock.FOLDER_OWNER
                else -> null
            }
        }.toSet()
    }.orEmpty()
    val groups = o.optJSONArray("groups")?.let { a ->
        List(a.length()) { a.optJSONObject(it) }.filterNotNull().mapNotNull { g ->
            g.str("id").takeIf { it.isNotBlank() }?.let { GroupRef(it, displaySafe(g.str("name"))) }
        }
    }.orEmpty()
    return DeleteCheck(
        deletable = o.optBoolean("deletable"),
        reasons = reasons,
        groups = groups,
        resourceCount = o.optInt("resourceCount"),
        folderCount = o.optInt("folderCount"),
    )
}

fun parseGroupDeleteCheck(json: String): GroupDeleteCheck {
    val o = JSONObject(json)
    val reason = when (o.str("reason")) {
        "sole_owner" -> GroupDeleteBlock.SOLE_OWNER
        "has_access" -> GroupDeleteBlock.HAS_ACCESS
        else -> null
    }
    val deletable = o.optBoolean("deletable")
    return GroupDeleteCheck(
        deletable = deletable,
        resourceCount = o.optInt("resourceCount"),
        folderCount = o.optInt("folderCount"),
        // Bloqueado sem motivo conhecido: trata como "tem acesso" (o mais cauteloso).
        reason = if (deletable) null else reason ?: GroupDeleteBlock.HAS_ACCESS,
    )
}

/** Um grupo (createGroup/renameGroup/updateGroupMembers), mesmo formato de `listGroups()`. */
fun parseGroup(json: String): Group = parseGroups("[$json]").single()
