package app.passgestor.data

import org.json.JSONArray
import org.json.JSONObject

// Fase 5 (docs/CONTRATO.md seção 10, contrato 11): entradas e saídas da escrita de senhas.
// Tipos com segredo têm toString mascarado; nada daqui vai para log, estado salvo ou atividade.

/** Tipo que o app cria e edita (decisão 9). O núcleo escolhe o tipo do servidor (v5 ou v4). */
enum class ResourceKind(val wire: String) { PASSWORD("password"), PASSWORD_TOTP("password_totp"), TOTP("totp") }

/** TOTP digitado, colado ou lido do QR. [secretKey] em base32. */
class TotpInput(
    val secretKey: String,
    val algorithm: String = "SHA1",
    val digits: Int = 6,
    val period: Int = 30,
) {
    override fun toString() = "TotpInput(***, $algorithm, $digits, $period)"
    internal fun toJson(): JSONObject = JSONObject()
        .put("secretKey", secretKey).put("algorithm", algorithm).put("digits", digits).put("period", period)
}

/** O que muda no TOTP ao editar (contrato 10.3). */
sealed interface TotpChange {
    data object Keep : TotpChange
    data object Remove : TotpChange
    class Replace(val totp: TotpInput) : TotpChange { override fun toString() = "Replace(***)" }
}

/**
 * Criar: todos os campos. Editar: null = manter o valor atual; "" = limpar ([name] obrigatório).
 * [password] e [note] null = manter (o segredo só é recifrado se mudar).
 */
class ResourceInput(
    val kind: ResourceKind,
    val name: String?,
    val username: String? = null,
    val uris: List<String>? = null,
    val folderParentId: String? = null,
    val password: String? = null,
    val note: String? = null,
    val totp: TotpChange = TotpChange.Keep,
) {
    override fun toString() = "ResourceInput(kind=$kind, ***)"

    /** JSON da seção 10.2: campos null ficam fora (mantêm); TotpChange.Remove vira "totp":null. */
    fun toJson(): String {
        val o = JSONObject().put("kind", kind.wire)
        name?.let { o.put("name", it) }
        username?.let { o.put("username", it) }
        uris?.let { o.put("uris", JSONArray(it)) }
        folderParentId?.let { o.put("folderParentId", it) }
        password?.let { o.put("password", it) }
        note?.let { o.put("note", it) }
        when (val t = totp) {
            TotpChange.Keep -> Unit
            TotpChange.Remove -> o.put("totp", JSONObject.NULL)
            is TotpChange.Replace -> o.put("totp", t.totp.toJson())
        }
        return o.toString()
    }
}

/** Mudança de permissão para compartilhar. [level] null = remover o acesso. */
data class ShareChange(val kind: PermissionKind, val id: String, val level: PermissionLevel?) {
    init { require(level != PermissionLevel.UNKNOWN) { "nível inválido" } }
}

fun shareChangesJson(changes: List<ShareChange>): String = JSONArray().apply {
    changes.forEach { c ->
        put(JSONObject()
            .put("kind", if (c.kind == PermissionKind.USER) "user" else "group")
            .put("id", c.id)
            .put("level", when (c.level) {
                PermissionLevel.OWNER -> "owner"
                PermissionLevel.UPDATE -> "update"
                PermissionLevel.READ -> "read"
                else -> "none"
            }))
    }
}.toString()

data class SharePerson(val id: String, val name: String, val email: String, val missingMetadataKey: Boolean = false)

/** Resultado de `simulateShare`: quem ganha e quem perde acesso (membros de grupo expandidos). */
data class ShareSimulation(val added: List<SharePerson>, val removed: List<SharePerson>)

data class MetadataKeyInfo(val fingerprint: String, val trusted: Boolean)

/** Parâmetros não secretos do TOTP de um item (F5-08 item 6). */
data class TotpInfo(val algorithm: String, val digits: Int, val period: Int)

// ---------------------------------------------------------------- parsers

fun parseResource(json: String): Resource =
    parseResources("[$json]").singleOrNull() ?: throw CoreException(ErrorKind.UNKNOWN, "item sem id")

fun parseShareSimulation(json: String): ShareSimulation {
    val o = JSONObject(json)
    fun people(key: String): List<SharePerson> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            SharePerson(it.str("id"), displaySafe(it.str("name")), displaySafe(it.str("email")), it.optBoolean("missingMetadataKey"))
        }
    }
    return ShareSimulation(people("added"), people("removed"))
}

fun parseMetadataKeyInfo(json: String): MetadataKeyInfo =
    JSONObject(json).let { MetadataKeyInfo(it.str("fingerprint"), it.optBoolean("trusted")) }

fun parseTotpInfo(json: String): TotpInfo =
    JSONObject(json).let { TotpInfo(it.str("algorithm").ifBlank { "SHA1" }, it.optInt("digits", 6), it.optInt("period", 30)) }

/** Prévia do formulário (contrato 10.1): `TotpCode` sem `id`. */
fun parseTotpPreview(json: String): TotpCode = JSONObject(json).let {
    TotpCode("", it.str("code"), it.optInt("digits"), it.optInt("period"), it.optInt("remaining"), null)
}
