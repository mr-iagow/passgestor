package app.passgestor.security

import java.time.Instant

/**
 * Entradas de atividade de pasta (complemento da Fase 5, contrato 11.8). Alvo = pasta:
 * [ActivityEntry.targetId]/[ActivityEntry.targetName] = id e nome da pasta, e-mail vazio.
 * Nome de pasta não é segredo (vem em claro do servidor 5.10).
 */
object FolderActivity {
    private const val ROOT = "Raiz"

    fun entry(
        at: Instant,
        actorName: String,
        actorEmail: String,
        action: ActivityAction,
        folderId: String,
        folderName: String,
        detail: String = "",
        outcome: ActivityOutcome,
        errorCode: String = "",
    ): ActivityEntry {
        require(action.target == ActivityTarget.FOLDER) { "ação que não é de pasta" }
        return ActivityEntry(
            at = at,
            actorName = actorName,
            actorEmail = actorEmail,
            action = action,
            targetId = folderId,
            targetName = folderName,
            targetEmail = "",
            detail = detail,
            outcome = outcome,
            errorCode = errorCode,
        )
    }

    /** "em Raiz" ou "em <pasta-mãe>". */
    fun createDetail(parentName: String?): String = "em ${folder(parentName)}"

    /** "<antigo> → <novo>". */
    fun renameDetail(oldName: String, newName: String): String = "${oldName.trim()} → ${newName.trim()}"

    private fun folder(name: String?): String = name?.trim()?.takeIf { it.isNotEmpty() } ?: ROOT
}
