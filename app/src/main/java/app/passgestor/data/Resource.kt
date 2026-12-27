package app.passgestor.data

import org.json.JSONArray
import org.json.JSONObject

// Fase 4 (docs/CONTRATO.md, seções 8.1, 8.5 e 9): modelos de senhas, pastas e TOTP vindos do núcleo.
// Nenhum destes tipos guarda segredo, exceto [SecretData] (toString mascarado).

/** Item do Passbolt como a lista mostra. Nunca contém senha, segredo TOTP nem notas cifradas. */
data class Resource(
    val id: String,
    val name: String,
    val username: String,
    val uris: List<String>,
    /** Descrição dos metadados (em claro para a conta); a cifrada vem em [SecretData]. */
    val description: String,
    /** "" = sem pasta (raiz). */
    val folderParentId: String,
    /** Slug do tipo ("v5-default", "v5-totp-standalone"...); "" = tipo desconhecido no servidor. */
    val type: String,
    val hasPassword: Boolean,
    val hasTotp: Boolean,
    val favorite: Boolean,
    /** A conta é dona (filtro "Minhas", decisão do usuário em 27/12/2026). */
    val owned: Boolean,
    val groupIds: List<String>,
    /** Instante RFC 3339 como veio, ou "". */
    val modified: String,
    /** Data de expiração RFC 3339 ou "" (F4-12). */
    val expired: String,
    /** Metadado que não decifra: [name] vazio; a tela mostra "Item sem nome legível". */
    val unreadable: Boolean,
    /** Fase 5 (contrato 10.1): nível da conta no item; esconde ações sem permissão (F5-12). */
    val permission: PermissionLevel = PermissionLevel.UNKNOWN,
    /** Fase 5: id do favorito ("" se não é favorito). */
    val favoriteId: String = "",
)

data class Folder(
    val id: String,
    val name: String,
    /** "" = raiz. */
    val folderParentId: String,
    val unreadable: Boolean,
    /** Fase 5: nível da conta na pasta (seletor de destino, F5-06). */
    val permission: PermissionLevel = PermissionLevel.UNKNOWN,
)

enum class PermissionKind { USER, GROUP }

enum class PermissionLevel { OWNER, UPDATE, READ, UNKNOWN }

data class Permission(
    val kind: PermissionKind,
    val id: String,
    val name: String,
    /** Só para [PermissionKind.USER]. */
    val email: String,
    val level: PermissionLevel,
)

data class CustomField(val name: String, val value: String) {
    override fun toString() = "CustomField(name=$name, value=***)"
}

/**
 * Segredo decifrado de um item (sem o TOTP, que nunca sai do núcleo). Vive só enquanto o
 * Detalhe está aberto (BACKLOG F4-04 item 6); nunca vai para estado salvo, log ou mensagem.
 */
class SecretData(
    val password: String,
    val description: String,
    val customFields: List<CustomField>,
) {
    override fun toString() = "SecretData(***)"
}

/**
 * Código TOTP calculado no núcleo. [error] (só em `totpCodes`): o erro daquele item
 * (`TOTP_INVALID`, `DECRYPT_FAILED`, `RESOURCE_GONE`); aí [code] vem vazio.
 */
data class TotpCode(
    val id: String,
    val code: String,
    val digits: Int,
    val period: Int,
    /** Segundos até trocar (1..[period]) no momento do cálculo. */
    val remaining: Int,
    val error: ErrorKind?,
) {
    override fun toString() = "TotpCode(id=$id, digits=$digits, period=$period, remaining=$remaining, error=$error)"
}

data class ServerInfo(val version: String, val edition: String)

// ---------------------------------------------------------------- parsers

/**
 * Revisão de segurança da Fase 4, B5: texto que vem de outros usuários (nome, usuário, URL,
 * pasta, quem tem acesso) é mostrado sem caracteres de controle, de formatação (bidi, largura
 * zero: `Character.FORMAT`) nem separadores U+2028/U+2029, que podem disfarçar o que se vê
 * (por exemplo, uma URL invertida com U+202E). Removidos, o texto na tela é o que "Abrir" e
 * "Copiar" usam. [keepNewlines] para descrições. Nunca aplicado a segredos.
 */
internal fun displaySafe(text: String, keepNewlines: Boolean = false): String {
    if (text.none { unsafeDisplayChar(it, keepNewlines) }) return text
    return buildString(text.length) {
        for (c in text) if (!unsafeDisplayChar(c, keepNewlines)) append(c)
    }
}

internal fun unsafeDisplayChar(c: Char, keepNewlines: Boolean = false): Boolean = when {
    keepNewlines && c == '\n' -> false
    c == '\t' -> false
    Character.isISOControl(c) -> true
    c == '\u2028' || c == '\u2029' -> true
    Character.getType(c) == Character.FORMAT.toInt() -> true
    else -> false
}

private fun JSONObject.safe(key: String, keepNewlines: Boolean = false) = displaySafe(str(key), keepNewlines)

private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList()
    else List(length()) { i -> displaySafe(optString(i)) }.filter { it.isNotBlank() && it != "null" }

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** JSON `[Resource]` de `Session.listResources()`. Itens sem id são ignorados. */
fun parseResources(json: String): List<Resource> = JSONArray(json).objects().mapNotNull { o ->
    val id = o.str("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
    Resource(
        id = id,
        name = o.safe("name"),
        username = o.safe("username"),
        uris = o.optJSONArray("uris").strings(),
        description = o.safe("description", keepNewlines = true),
        folderParentId = o.str("folderParentId"),
        type = o.str("type"),
        hasPassword = o.optBoolean("hasPassword"),
        hasTotp = o.optBoolean("hasTotp"),
        favorite = o.optBoolean("favorite"),
        owned = o.optBoolean("owned"),
        groupIds = o.optJSONArray("groupIds").strings(),
        modified = o.str("modified"),
        expired = o.str("expired"),
        unreadable = o.optBoolean("unreadable"),
        permission = levelOf(o.str("permission")),
        favoriteId = o.str("favoriteId"),
    )
}

internal fun levelOf(s: String): PermissionLevel = when (s) {
    "owner" -> PermissionLevel.OWNER
    "update" -> PermissionLevel.UPDATE
    "read" -> PermissionLevel.READ
    else -> PermissionLevel.UNKNOWN
}

fun parseFolders(json: String): List<Folder> = JSONArray(json).objects().mapNotNull(::folderOf)

/** Uma pasta (createFolder/renameFolder). Sem id: erro de formato. */
fun parseFolder(json: String): Folder =
    folderOf(JSONObject(json)) ?: throw org.json.JSONException("pasta sem id")

private fun folderOf(o: JSONObject): Folder? {
    val id = o.str("id").takeIf { it.isNotBlank() } ?: return null
    return Folder(id, o.safe("name"), o.str("folderParentId"), o.optBoolean("unreadable"), levelOf(o.str("permission")))
}

fun parsePermissions(json: String): List<Permission> = JSONArray(json).objects().mapNotNull { o ->
    val kind = when (o.str("kind")) {
        "user" -> PermissionKind.USER
        "group" -> PermissionKind.GROUP
        else -> return@mapNotNull null
    }
    val level = levelOf(o.str("level"))
    Permission(kind, o.str("id"), o.safe("name"), o.safe("email"), level)
}

fun parseSecret(json: String): SecretData {
    val o = JSONObject(json)
    val fields = o.optJSONArray("customFields").objects().map { CustomField(it.safe("name"), it.str("value")) }
    return SecretData(o.str("password"), o.str("description"), fields)
}

private fun totpOf(o: JSONObject): TotpCode? {
    val id = o.str("id").takeIf { it.isNotBlank() } ?: return null
    val error = o.str("error").takeIf { it.isNotBlank() }?.let { code ->
        runCatching { ErrorKind.valueOf(code) }.getOrDefault(ErrorKind.UNKNOWN)
    }
    return TotpCode(id, o.str("code"), o.optInt("digits"), o.optInt("period"), o.optInt("remaining"), error)
}

fun parseTotpCode(json: String): TotpCode =
    totpOf(JSONObject(json)) ?: throw CoreException(ErrorKind.UNKNOWN, "código TOTP sem id")

fun parseTotpCodes(json: String): List<TotpCode> = JSONArray(json).objects().mapNotNull(::totpOf)

fun parseServerInfo(json: String): ServerInfo = JSONObject(json).let { ServerInfo(it.str("version"), it.str("edition")) }
