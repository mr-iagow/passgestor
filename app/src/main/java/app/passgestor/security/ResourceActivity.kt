package app.passgestor.security

import java.time.Instant

/*
 * Entradas de atividade das ações de senha (BACKLOG F5-15), sem segredo por construção: os
 * detalhes só aceitam tipos e nomes (de campos, pastas, pessoas e grupos), nunca valores.
 *
 * API pública (estável; usada por dev-android A e B ao gravar; os textos da aba são de B):
 *
 *   ResourceActivity.entry(at, actorName, actorEmail, action, resourceId, resourceName,
 *                          detail = "", outcome, errorCode = ""): ActivityEntry
 *       só ações com alvo ITEM (senão IllegalArgumentException); e-mail do alvo vazio.
 *   ResourceActivity.createDetail(kind: ItemKindLabel, folderName: String?): String
 *       "tipo Senha + TOTP; pasta Infra" (folderName null ou vazio = "Raiz")
 *   ResourceActivity.updateDetail(fields: Set<ResourceField>): String
 *       "nome, senha, TOTP" (ordem fixa de ResourceField; só nomes de campos)
 *   ResourceActivity.moveDetail(fromFolder: String?, toFolder: String?): String
 *       "Raiz → Infra" (null ou vazio = "Raiz")
 *   ResourceActivity.shareDetail(changes: List<ShareActivityChange>): String
 *       "+NOC (ler); −Ana Souza; Bruno Lima → dono"
 *
 *   enum class ItemKindLabel(label) { PASSWORD "Senha", PASSWORD_TOTP "Senha + TOTP", TOTP "Só TOTP" }
 *   enum class ResourceField(label) { NAME "nome", USERNAME "usuário", URIS "URLs", PASSWORD "senha",
 *                                     NOTE "notas", TOTP "TOTP" }
 *   enum class ShareLevelLabel(label) { OWNER "dono", UPDATE "editar", READ "ler" }
 *   sealed interface ShareActivityChange { Added(name, level), Removed(name), Changed(name, level) }
 *
 * Ações sem detalhe (excluir, favoritar, desfavoritar) gravam detalhe vazio mesmo se passado
 * ([ActivityRules.sanitize]). Quando gravar (C15, C28; F5-15 item 6): uma entrada por ação que
 * chegou ao núcleo, com o resultado; cancelar, validação local, simulação de compartilhamento e
 * confirmação da chave de metadados não gravam.
 */

enum class ItemKindLabel(val label: String) {
    PASSWORD("Senha"),
    PASSWORD_TOTP("Senha + TOTP"),
    TOTP("Só TOTP"),
}

enum class ResourceField(val label: String) {
    NAME("nome"),
    USERNAME("usuário"),
    URIS("URLs"),
    PASSWORD("senha"),
    NOTE("notas"),
    TOTP("TOTP"),
}

enum class ShareLevelLabel(val label: String) {
    OWNER("dono"),
    UPDATE("editar"),
    READ("ler"),
}

/** Uma linha do resumo do compartilhamento: nome de pessoa ou grupo e nível. */
sealed interface ShareActivityChange {
    data class Added(val name: String, val level: ShareLevelLabel) : ShareActivityChange
    data class Removed(val name: String) : ShareActivityChange
    data class Changed(val name: String, val level: ShareLevelLabel) : ShareActivityChange
}

object ResourceActivity {
    private const val ROOT = "Raiz"

    fun entry(
        at: Instant,
        actorName: String,
        actorEmail: String,
        action: ActivityAction,
        resourceId: String,
        resourceName: String,
        detail: String = "",
        outcome: ActivityOutcome,
        errorCode: String = "",
    ): ActivityEntry {
        require(action.target == ActivityTarget.ITEM) { "ação de usuário" }
        return ActivityEntry(
            at = at,
            actorName = actorName,
            actorEmail = actorEmail,
            action = action,
            targetId = resourceId,
            targetName = resourceName,
            targetEmail = "",
            detail = detail,
            outcome = outcome,
            errorCode = errorCode,
        )
    }

    fun createDetail(kind: ItemKindLabel, folderName: String?): String =
        "tipo ${kind.label}; pasta ${folder(folderName)}"

    fun updateDetail(fields: Set<ResourceField>): String =
        ResourceField.entries.filter { it in fields }.joinToString(", ") { it.label }

    fun moveDetail(fromFolder: String?, toFolder: String?): String =
        "${folder(fromFolder)} → ${folder(toFolder)}"

    fun shareDetail(changes: List<ShareActivityChange>): String =
        changes.joinToString("; ") { c ->
            when (c) {
                is ShareActivityChange.Added -> "+${c.name.trim()} (${c.level.label})"
                is ShareActivityChange.Removed -> "−${c.name.trim()}"
                is ShareActivityChange.Changed -> "${c.name.trim()} → ${c.level.label}"
            }
        }

    private fun folder(name: String?): String = name?.trim()?.takeIf { it.isNotEmpty() } ?: ROOT
}
