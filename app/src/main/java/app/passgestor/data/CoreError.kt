package app.passgestor.data

/** Tipos de erro que as telas tratam (docs/CONTRATO.md, seção 3). */
enum class ErrorKind {
    INSECURE_URL,
    BAD_KEY,
    SERVER_MISMATCH,
    AUTH_REFUSED,
    NOT_ADMIN,
    MFA_REQUIRED,
    MFA_INVALID,
    READ_ONLY,
    SELF_ACTION,
    LAST_ADMIN,
    CONFIRMATION_MISMATCH,
    UNKNOWN_ROLE,
    INVALID_INPUT,

    /** resendInvite() em usuário que não está pendente. */
    NOT_PENDING,

    /** O servidor não oferece a ação (ex.: plugin de MFA desligado). Não é sessão expirada. */
    ACTION_UNAVAILABLE,

    /** Fase 4: item excluído ou acesso removido (403/404). Não é sessão expirada (C21). */
    RESOURCE_GONE,

    /** Fase 4: segredo ou metadado não decifra com a chave da conta. */
    DECRYPT_FAILED,

    /** Fase 4: configuração TOTP do item inválida. */
    TOTP_INVALID,

    /** Fase 5: o item mudou desde que o formulário abriu; nada gravado. */
    CONFLICT,

    /** Fase 5: a conta não tem a permissão necessária no item ou na pasta. */
    PERMISSION_DENIED,

    /** Fase 5: o compartilhamento deixaria o item sem dono. */
    NO_OWNER,

    /** Fase 5: chave de metadados diferente da confirmada (ou nenhuma confirmada). Detalhe = impressão atual. */
    METADATA_KEY_UNTRUSTED,

    /** Fase 5: a conta não tem a chave de metadados do servidor. */
    METADATA_KEY_UNAVAILABLE,
    // Fase 6 (contrato 12).
    DELETE_BLOCKED,
    NO_MANAGER,
    NOT_EMPTY,

    /** healthCheck() recusado ou em formato desconhecido: mostrar "indisponível". */
    HEALTH_UNAVAILABLE,

    /** Sem sessão ou sessão expirada: volta ao Login. */
    SESSION_EXPIRED,

    /** Timeout, DNS, conexão recusada: provavelmente a VPN está desligada. */
    UNREACHABLE,

    /** Certificado TLS inválido. Nunca oferecer ignorar. */
    CERTIFICATE,

    UNKNOWN,
}

/**
 * Erro vindo do núcleo, já classificado. [detail] é o texto do servidor ou do
 * núcleo, sem o código; nunca contém chave, passphrase ou código MFA.
 */
class CoreException(val kind: ErrorKind, val detail: String, cause: Throwable? = null) :
    Exception("$kind: $detail", cause)

private val coded = mapOf(
    "INSECURE_URL" to ErrorKind.INSECURE_URL,
    "BAD_KEY" to ErrorKind.BAD_KEY,
    "SERVER_MISMATCH" to ErrorKind.SERVER_MISMATCH,
    "AUTH_REFUSED" to ErrorKind.AUTH_REFUSED,
    "NOT_ADMIN" to ErrorKind.NOT_ADMIN,
    "MFA_REQUIRED" to ErrorKind.MFA_REQUIRED,
    "MFA_INVALID" to ErrorKind.MFA_INVALID,
    "READ_ONLY" to ErrorKind.READ_ONLY,
    "SELF_ACTION" to ErrorKind.SELF_ACTION,
    "LAST_ADMIN" to ErrorKind.LAST_ADMIN,
    "CONFIRMATION_MISMATCH" to ErrorKind.CONFIRMATION_MISMATCH,
    "UNKNOWN_ROLE" to ErrorKind.UNKNOWN_ROLE,
    "INVALID_INPUT" to ErrorKind.INVALID_INPUT,
    "NO_SESSION" to ErrorKind.SESSION_EXPIRED,
    "HEALTH_UNAVAILABLE" to ErrorKind.HEALTH_UNAVAILABLE,
    "NOT_PENDING" to ErrorKind.NOT_PENDING,
    "ACTION_UNAVAILABLE" to ErrorKind.ACTION_UNAVAILABLE,
    "RESOURCE_GONE" to ErrorKind.RESOURCE_GONE,
    "DECRYPT_FAILED" to ErrorKind.DECRYPT_FAILED,
    "TOTP_INVALID" to ErrorKind.TOTP_INVALID,
    "UNREACHABLE" to ErrorKind.UNREACHABLE, // Fase 5: escrita enviada sem resposta confirmada (B8)
    "CONFLICT" to ErrorKind.CONFLICT,
    "PERMISSION_DENIED" to ErrorKind.PERMISSION_DENIED,
    "NO_OWNER" to ErrorKind.NO_OWNER,
    "METADATA_KEY_UNTRUSTED" to ErrorKind.METADATA_KEY_UNTRUSTED,
    "METADATA_KEY_UNAVAILABLE" to ErrorKind.METADATA_KEY_UNAVAILABLE,
    "DELETE_BLOCKED" to ErrorKind.DELETE_BLOCKED,
    "NO_MANAGER" to ErrorKind.NO_MANAGER,
    "NOT_EMPTY" to ErrorKind.NOT_EMPTY,
)

private val unreachableHints = listOf(
    "timeout", "deadline exceeded", "no such host", "connection refused",
    "network is unreachable", "no route to host", "connection reset",
    "unexpected eof", "broken pipe", "dial tcp",
)
private val certificateHints = listOf("x509", "certificate", "tls:")
// 401/403 só como número isolado: "API error (code 401)" sim, UUID "9b401c2e" não.
private val sessionPattern = Regex("""\b(401|403)\b|unauthorized|forbidden""")

/** Classifica uma exceção vinda do `core.aar` (ou já classificada). */
fun classify(t: Throwable): CoreException {
    if (t is CoreException) return t
    val msg = t.message.orEmpty().trim()
    val code = msg.substringBefore(':', "")
    coded[code]?.let { return CoreException(it, msg.substringAfter(':').trim(), t) }

    val lower = msg.lowercase()
    val kind = when {
        certificateHints.any { it in lower } -> ErrorKind.CERTIFICATE
        unreachableHints.any { it in lower } -> ErrorKind.UNREACHABLE
        sessionPattern.containsMatchIn(lower) -> ErrorKind.SESSION_EXPIRED
        else -> ErrorKind.UNKNOWN
    }
    return CoreException(kind, msg, t)
}
