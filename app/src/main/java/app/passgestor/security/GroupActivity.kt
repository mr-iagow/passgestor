package app.passgestor.security

import java.time.Instant

/**
 * Entradas de atividade de grupo (Fase 6, contrato 12.6). Alvo = grupo:
 * [ActivityEntry.targetId]/[ActivityEntry.targetName] = id e nome do grupo, e-mail vazio.
 * Detalhe de membros só com nomes de pessoas e papel, nunca e-mail nem texto do servidor.
 */
object GroupActivity {
    fun entry(
        at: Instant,
        actorName: String,
        actorEmail: String,
        action: ActivityAction,
        groupId: String,
        groupName: String,
        detail: String = "",
        outcome: ActivityOutcome,
        errorCode: String = "",
    ): ActivityEntry {
        require(action.target == ActivityTarget.GROUP) { "ação que não é de grupo" }
        return ActivityEntry(
            at = at,
            actorName = actorName,
            actorEmail = actorEmail,
            action = action,
            targetId = groupId,
            targetName = groupName,
            targetEmail = "",
            detail = detail,
            outcome = outcome,
            errorCode = errorCode,
        )
    }

    /** "<antigo> → <novo>". */
    fun renameDetail(oldName: String, newName: String): String = "${oldName.trim()} → ${newName.trim()}"

    /** Uma mudança de membro para o detalhe. */
    sealed interface MemberChange {
        data class Added(val name: String, val manager: Boolean) : MemberChange
        data class Removed(val name: String) : MemberChange
        data class Role(val name: String, val manager: Boolean) : MemberChange
    }

    /** "+Ana (membro); −Bruno; Carla → gerente". */
    fun membersDetail(changes: List<MemberChange>): String = changes.joinToString("; ") { c ->
        when (c) {
            is MemberChange.Added -> "+${c.name.trim()} (${role(c.manager)})"
            is MemberChange.Removed -> "−${c.name.trim()}"
            is MemberChange.Role -> "${c.name.trim()} → ${role(c.manager)}"
        }
    }

    private fun role(manager: Boolean) = if (manager) "gerente" else "membro"
}
