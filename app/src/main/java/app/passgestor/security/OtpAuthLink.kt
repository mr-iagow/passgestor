package app.passgestor.security

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/*
 * Leitor do link `otpauth://` e validação do segredo base32 (BACKLOG F5-08 itens 2 e 3).
 * Lógica pura (JVM). Nunca registra o link nem o segredo; nenhuma exceção sai daqui e nenhum
 * resultado repete o texto lido (o motivo de erro é um enum).
 *
 * API pública (estável; usada por dev-android B em ui/totp e pelo leitor de QR):
 *
 *   OtpAuthParser.parse(text: CharSequence): OtpAuthResult
 *   OtpAuthParser.looksLikeOtpAuth(text): Boolean      começa com "otpauth://" (sem validar)
 *   OtpAuthParser.MAX_LINK_CHARS = 4096
 *
 *   sealed interface OtpAuthResult
 *       class Ok(val link: OtpAuthLink)
 *       data object Hotp                                → "Códigos por contador (HOTP) não são suportados."
 *       data class Invalid(val reason: OtpAuthError)    → "Link TOTP inválido." (sem repetir o link)
 *   enum class OtpAuthError { NOT_OTPAUTH, TOO_LONG, MALFORMED, UNSUPPORTED_TYPE, MISSING_SECRET,
 *                             INVALID_SECRET, UNSUPPORTED_ALGORITHM, INVALID_DIGITS, INVALID_PERIOD }
 *
 *   class OtpAuthLink(secret, issuer, account, label, algorithm, digits, period)
 *       secret: String          normalizado (A-Z2-7, sem espaços nem '=')
 *       issuer: String?         parâmetro `issuer`, senão o prefixo do rótulo ("Emissor:conta")
 *       account: String?        conta do rótulo (parte depois de ':'), ou o rótulo inteiro
 *       label: String?          rótulo decodificado inteiro
 *       algorithm: TotpAlgorithm (SHA1 padrão) · digits: Int (6 padrão; 6..8) · period: Int (30 padrão; 1..86400)
 *       shortSecret: Boolean    menos de 16 caracteres → aviso "Segredo curto. Confira se copiou inteiro."
 *       suggestedName: String?  issuer, senão o rótulo (F5-08 item 2: só se Nome estiver vazio)
 *       suggestedUsername: String?  conta do rótulo (só se Usuário estiver vazio)
 *       toString(): "OtpAuthLink(***, SHA1, 6, 30)"  (nunca segredo, emissor ou conta)
 *   enum class TotpAlgorithm { SHA1, SHA256, SHA512 }   (.wire = nome para o núcleo)
 *
 *   Base32Secret.check(input): SecretCheck             EMPTY, INVALID, SHORT (válido, com aviso), OK
 *   Base32Secret.normalize(input): String?             null se vazio ou inválido
 *   Base32Secret.SHORT_LENGTH = 16
 *
 * Regras: esquema e tipo sem diferenciar maiúsculas; `hotp` tem resultado próprio; parâmetros
 * desconhecidos ignorados; `secret` repetido = MALFORMED; segredo: A-Z e 2-7 sem diferenciar
 * maiúsculas, espaços e '=' ignorados, e tamanho que o base32 sem preenchimento aceita (o
 * núcleo, `core/totp.go`, recusa resto 1, 3 ou 6 em 8). Limites de dígitos e período iguais
 * aos do núcleo.
 */

enum class TotpAlgorithm(val wire: String) { SHA1("SHA1"), SHA256("SHA256"), SHA512("SHA512") }

enum class OtpAuthError {
    NOT_OTPAUTH, TOO_LONG, MALFORMED, UNSUPPORTED_TYPE, MISSING_SECRET,
    INVALID_SECRET, UNSUPPORTED_ALGORITHM, INVALID_DIGITS, INVALID_PERIOD,
}

sealed interface OtpAuthResult {
    class Ok(val link: OtpAuthLink) : OtpAuthResult {
        override fun toString() = "OtpAuthResult.Ok(***)"
    }

    data object Hotp : OtpAuthResult

    data class Invalid(val reason: OtpAuthError) : OtpAuthResult
}

/** TOTP lido de um link. toString nunca mostra segredo, emissor, conta ou rótulo. */
class OtpAuthLink(
    val secret: String,
    val issuer: String?,
    val account: String?,
    val label: String?,
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = DEFAULT_DIGITS,
    val period: Int = DEFAULT_PERIOD,
) {
    val shortSecret: Boolean get() = secret.length < Base32Secret.SHORT_LENGTH

    val suggestedName: String? get() = issuer?.takeIf { it.isNotBlank() } ?: label?.takeIf { it.isNotBlank() }

    val suggestedUsername: String? get() = account?.takeIf { it.isNotBlank() }

    override fun toString() = "OtpAuthLink(***, ${algorithm.wire}, $digits, $period)"

    companion object {
        const val DEFAULT_DIGITS = 6
        const val DEFAULT_PERIOD = 30
        const val MIN_DIGITS = 6
        const val MAX_DIGITS = 8
        const val MIN_PERIOD = 1
        const val MAX_PERIOD = 24 * 60 * 60   // igual a core/totp.go
    }
}

enum class SecretCheck { EMPTY, INVALID, SHORT, OK }

object Base32Secret {
    const val SHORT_LENGTH = 16

    /** Restos de tamanho (mod 8) que o base32 sem '=' não aceita. */
    private val BAD_REMAINDERS = setOf(1, 3, 6)

    fun check(input: CharSequence): SecretCheck {
        var count = 0
        for (c in input) {
            when {
                c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '=' -> Unit
                c in 'A'..'Z' || c in 'a'..'z' || c in '2'..'7' -> count++
                else -> return SecretCheck.INVALID
            }
        }
        return when {
            count == 0 -> SecretCheck.EMPTY
            count % 8 in BAD_REMAINDERS -> SecretCheck.INVALID
            count < SHORT_LENGTH -> SecretCheck.SHORT
            else -> SecretCheck.OK
        }
    }

    fun normalize(input: CharSequence): String? {
        val r = check(input)
        if (r == SecretCheck.EMPTY || r == SecretCheck.INVALID) return null
        val sb = StringBuilder(input.length)
        for (c in input) {
            when {
                c in 'a'..'z' -> sb.append(c - 'a'.code + 'A'.code)
                c in 'A'..'Z' || c in '2'..'7' -> sb.append(c)
            }
        }
        return sb.toString()
    }
}

object OtpAuthParser {
    const val MAX_LINK_CHARS = 4096
    private const val SCHEME = "otpauth://"

    fun looksLikeOtpAuth(text: CharSequence): Boolean =
        text.trim().startsWith(SCHEME, ignoreCase = true)

    fun parse(text: CharSequence): OtpAuthResult = try {
        parseInternal(text)
    } catch (_: Exception) {
        // Nunca deixa sair exceção (que poderia carregar parte do link).
        OtpAuthResult.Invalid(OtpAuthError.MALFORMED)
    }

    private fun invalid(e: OtpAuthError) = OtpAuthResult.Invalid(e)

    private fun parseInternal(text: CharSequence): OtpAuthResult {
        if (text.length > MAX_LINK_CHARS * 2) return invalid(OtpAuthError.TOO_LONG)
        val s = text.trim()
        if (s.length > MAX_LINK_CHARS) return invalid(OtpAuthError.TOO_LONG)
        if (!s.startsWith(SCHEME, ignoreCase = true)) return invalid(OtpAuthError.NOT_OTPAUTH)

        var rest = s.substring(SCHEME.length)
        rest.indexOf('#').takeIf { it >= 0 }?.let { rest = rest.substring(0, it) }
        val typeEnd = rest.indexOfAny(charArrayOf('/', '?')).let { if (it < 0) rest.length else it }
        when (rest.substring(0, typeEnd).lowercase()) {
            "totp" -> Unit
            "hotp" -> return OtpAuthResult.Hotp
            "" -> return invalid(OtpAuthError.MALFORMED)
            else -> return invalid(OtpAuthError.UNSUPPORTED_TYPE)
        }
        rest = rest.substring(typeEnd)

        val qIndex = rest.indexOf('?')
        val rawLabel = (if (qIndex < 0) rest else rest.substring(0, qIndex)).removePrefix("/")
        val rawQuery = if (qIndex < 0) "" else rest.substring(qIndex + 1)

        val label = percentDecode(rawLabel, plusIsSpace = false) ?: return invalid(OtpAuthError.MALFORMED)
        val params = HashMap<String, String>()
        var secretSeen = false
        if (rawQuery.isNotEmpty()) {
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val rawKey = if (eq < 0) pair else pair.substring(0, eq)
                val rawValue = if (eq < 0) "" else pair.substring(eq + 1)
                val key = (percentDecode(rawKey, plusIsSpace = true) ?: return invalid(OtpAuthError.MALFORMED)).lowercase()
                val value = percentDecode(rawValue, plusIsSpace = true) ?: return invalid(OtpAuthError.MALFORMED)
                if (key == "secret") {
                    if (secretSeen) return invalid(OtpAuthError.MALFORMED)
                    secretSeen = true
                }
                params.putIfAbsent(key, value)
            }
        }

        val rawSecret = params["secret"] ?: return invalid(OtpAuthError.MISSING_SECRET)
        val secret = when (Base32Secret.check(rawSecret)) {
            SecretCheck.EMPTY -> return invalid(OtpAuthError.MISSING_SECRET)
            SecretCheck.INVALID -> return invalid(OtpAuthError.INVALID_SECRET)
            SecretCheck.SHORT, SecretCheck.OK -> Base32Secret.normalize(rawSecret)
                ?: return invalid(OtpAuthError.INVALID_SECRET)
        }

        val algorithm = params["algorithm"]?.let { a ->
            val n = a.trim().replace("-", "").uppercase()
            if (n.isEmpty()) TotpAlgorithm.SHA1
            else TotpAlgorithm.entries.firstOrNull { it.wire == n } ?: return invalid(OtpAuthError.UNSUPPORTED_ALGORITHM)
        } ?: TotpAlgorithm.SHA1

        val digits = params["digits"]?.let { d ->
            val n = d.trim().toIntOrNull() ?: return invalid(OtpAuthError.INVALID_DIGITS)
            if (n < OtpAuthLink.MIN_DIGITS || n > OtpAuthLink.MAX_DIGITS) return invalid(OtpAuthError.INVALID_DIGITS)
            n
        } ?: OtpAuthLink.DEFAULT_DIGITS

        val period = params["period"]?.let { p ->
            val n = p.trim().toIntOrNull() ?: return invalid(OtpAuthError.INVALID_PERIOD)
            if (n < OtpAuthLink.MIN_PERIOD || n > OtpAuthLink.MAX_PERIOD) return invalid(OtpAuthError.INVALID_PERIOD)
            n
        } ?: OtpAuthLink.DEFAULT_PERIOD

        // Rótulo "Emissor:conta" (ou só "conta"); espaços depois de ':' são opcionais.
        val labelText = label.trim().takeIf { it.isNotEmpty() }
        val colon = labelText?.indexOf(':') ?: -1
        val labelIssuer = if (colon > 0) labelText!!.substring(0, colon).trim().takeIf { it.isNotEmpty() } else null
        val account = if (labelText == null) null
        else (if (colon >= 0) labelText.substring(colon + 1) else labelText).trim().takeIf { it.isNotEmpty() }
        val issuer = params["issuer"]?.trim()?.takeIf { it.isNotEmpty() } ?: labelIssuer

        return OtpAuthResult.Ok(OtpAuthLink(secret, issuer, account, labelText, algorithm, digits, period))
    }

    /** `%XX` em UTF-8 estrito; null se malformado. Nunca lança nem cita o texto. */
    internal fun percentDecode(s: String, plusIsSpace: Boolean): String? {
        if (s.indexOf('%') < 0) return if (plusIsSpace) s.replace('+', ' ') else s
        val bytes = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '%' -> {
                    if (i + 2 >= s.length) return null
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
                c == '+' && plusIsSpace -> {
                    bytes.write(' '.code)
                    i++
                }
                else -> {
                    // Trecho literal inteiro de uma vez (mantém pares de surrogates juntos).
                    var end = i + 1
                    while (end < s.length && s[end] != '%' && !(plusIsSpace && s[end] == '+')) end++
                    val b = s.substring(i, end).toByteArray(Charsets.UTF_8)
                    bytes.write(b, 0, b.size)
                    i = end
                }
            }
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
