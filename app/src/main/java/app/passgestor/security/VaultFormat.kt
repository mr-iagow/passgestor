package app.passgestor.security

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.CoderResult

/*
 * Lógica pura do cofre, sem Keystore nem Android: roda na JVM (testes unitários).
 * Nada aqui registra log nem coloca conteúdo em mensagem de exceção.
 */

/** Arquivo cifrado: `versão (1 byte) | tamanho do IV (1 byte) | IV | cifrado+tag`. */
internal object VaultFormat {
    const val VERSION: Byte = 1
    const val IV_LENGTH = 12          // GCM no Android Keystore usa IV de 12 bytes
    const val TAG_LENGTH = 16         // tag GCM de 128 bits
    const val TAG_BITS = TAG_LENGTH * 8
    private const val HEADER = 2

    /** Maior arquivo aceito na leitura (chave de até 64 KiB + folga). */
    const val MAX_FILE_BYTES = KeyFileReader.MAX_BYTES * 4 + 1024

    class Sealed(val iv: ByteArray, val ciphertext: ByteArray) {
        override fun toString() = "Sealed(iv=${iv.size}B, ciphertext=${ciphertext.size}B)"
    }

    fun encode(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == IV_LENGTH) { "iv" }
        require(ciphertext.size >= TAG_LENGTH) { "ciphertext" }
        val out = ByteArray(HEADER + iv.size + ciphertext.size)
        out[0] = VERSION
        out[1] = iv.size.toByte()
        iv.copyInto(out, HEADER)
        ciphertext.copyInto(out, HEADER + iv.size)
        return out
    }

    /** null se a versão, o tamanho do IV ou o tamanho total não conferem. */
    fun decode(bytes: ByteArray, maxBytes: Int = MAX_FILE_BYTES): Sealed? {
        if (bytes.size < HEADER + IV_LENGTH + TAG_LENGTH || bytes.size > maxBytes) return null
        if (bytes[0] != VERSION) return null
        val ivLen = bytes[1].toInt() and 0xFF
        if (ivLen != IV_LENGTH) return null
        val iv = bytes.copyOfRange(HEADER, HEADER + ivLen)
        val ct = bytes.copyOfRange(HEADER + ivLen, bytes.size)
        return Sealed(iv, ct)
    }

    /** Finalidade de cada arquivo; entra no AAD para um arquivo não passar pelo outro. */
    enum class Purpose(val label: String) {
        KEY("key"),
        PASSPHRASE("passphrase"),
        /** F5-17: impressão digital confiada da chave de metadados ([MetadataKeyStore]). */
        METADATA_KEY("metadata-key"),
    }

    /**
     * Dados associados (AAD) do GCM: amarram o conteúdo cifrado à finalidade e à URL do
     * servidor e, quando dado, à impressão digital. A passphrase usa os três (recifrar
     * exige biometria); a chave privada leva a impressão digital dentro do texto cifrado
     * ([KeyPayload]) e passa [fingerprint] = null.
     */
    fun aad(purpose: Purpose, serverUrl: String, fingerprint: String?): ByteArray {
        val text = "passgestor/vault/v$VERSION\u0000${purpose.label}\u0000$serverUrl\u0000${fingerprint ?: ""}"
        return text.toByteArray(Charsets.UTF_8)
    }
}

/**
 * Texto claro do arquivo da chave: `tamanho da impressão digital (2 bytes, big-endian) |
 * impressão digital (UTF-8) | chave armada (UTF-8)`. Cifrado e autenticado pelo GCM, então a
 * impressão digital aqui dentro é a fixada no primeiro acesso, não a das preferências.
 */
internal object KeyPayload {
    const val MAX_FINGERPRINT_BYTES = 1024

    class Unpacked(val fingerprint: String, val keyBytes: ByteArray) {
        override fun toString() = "KeyPayload.Unpacked(***)"
    }

    fun pack(fingerprint: String, keyBytes: ByteArray): ByteArray {
        val fp = fingerprint.toByteArray(Charsets.UTF_8)
        require(fp.isNotEmpty() && fp.size <= MAX_FINGERPRINT_BYTES) { "fingerprint" }
        val out = ByteArray(2 + fp.size + keyBytes.size)
        out[0] = (fp.size ushr 8).toByte()
        out[1] = fp.size.toByte()
        fp.copyInto(out, 2)
        keyBytes.copyInto(out, 2 + fp.size)
        return out
    }

    /** null se o formato não confere. [Unpacked.keyBytes] é cópia nova: quem recebe zera. */
    fun unpack(plain: ByteArray): Unpacked? {
        if (plain.size < 2) return null
        val fpLen = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        if (fpLen == 0 || fpLen > MAX_FINGERPRINT_BYTES || plain.size < 2 + fpLen + 1) return null
        val fp = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(plain, 2, fpLen))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return Unpacked(fp, plain.copyOfRange(2 + fpLen, plain.size))
    }

    /** A impressão digital das preferências tem de ser exatamente a autenticada no arquivo. */
    fun matches(stored: String, authenticated: String): Boolean = stored == authenticated
}

/** Conversão passphrase (CharArray) ↔ UTF-8 sem criar String; zera buffers intermediários. */
internal object SecretText {
    /** UTF-8 estrito. Lança [CharacterCodingException] (sem conteúdo) se houver surrogate solto. */
    fun encodeUtf8(chars: CharArray): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        // UTF-8 usa no máximo 3 bytes por char (par de surrogates: 4 bytes para 2 chars).
        // Buffer do tamanho máximo: o encoder não realoca e não deixa cópias para trás.
        val out = ByteBuffer.allocate(chars.size * 3)
        val input = CharBuffer.wrap(chars)
        try {
            check(encoder.encode(input, out, true))
            check(encoder.flush(out))
            return out.array().copyOf(out.position())
        } finally {
            out.array().fill(0)
        }
    }

    /** UTF-8 estrito. Não altera [bytes]. */
    fun decodeUtf8(bytes: ByteArray): CharArray {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        // Nunca há mais chars que bytes em UTF-8.
        val out = CharBuffer.allocate(bytes.size)
        try {
            check(decoder.decode(ByteBuffer.wrap(bytes), out, true))
            check(decoder.flush(out))
            return out.array().copyOf(out.position())
        } finally {
            out.array().fill('\u0000')
        }
    }

    private fun check(result: CoderResult) {
        if (result.isError) throw CharacterCodingException()
        // Overflow não acontece com os tamanhos escolhidos; se acontecer, falha sem conteúdo.
        if (result.isOverflow) throw CharacterCodingException()
    }
}

/** Conta falhas de biometria (dedo/rosto não reconhecido). Na [max]-ésima, pede passphrase. */
internal class FailureCounter(val max: Int = MAX_BIOMETRIC_FAILURES) {
    init {
        require(max > 0)
    }

    var count: Int = 0
        private set

    /** Registra uma falha; true quando chegou ao limite. */
    fun recordFailure(): Boolean {
        if (count < max) count++
        return count >= max
    }

    companion object {
        const val MAX_BIOMETRIC_FAILURES = 3
    }
}

/** Mapeamentos dos códigos do androidx.biometric (constantes inteiras, sem Android). */
internal object BiometricCodes {
    // Valores de androidx.biometric.BiometricPrompt / BiometricManager (estáveis na API).
    const val SUCCESS = 0
    const val ERROR_HW_UNAVAILABLE = 1
    const val ERROR_TIMEOUT = 3
    const val ERROR_CANCELED = 5
    const val ERROR_LOCKOUT = 7
    const val ERROR_LOCKOUT_PERMANENT = 9
    const val ERROR_USER_CANCELED = 10
    const val ERROR_NO_BIOMETRICS = 11
    const val ERROR_HW_NOT_PRESENT = 12
    const val ERROR_NEGATIVE_BUTTON = 13

    /** Erro do BiometricPrompt → resultado do cofre. */
    fun errorResult(code: Int): VaultResult<Nothing> = when (code) {
        ERROR_NEGATIVE_BUTTON, ERROR_USER_CANCELED, ERROR_CANCELED, ERROR_TIMEOUT -> VaultResult.Cancelled
        ERROR_LOCKOUT, ERROR_LOCKOUT_PERMANENT -> VaultResult.LockedOut
        else -> VaultResult.Error
    }

    /** Retorno de BiometricManager.canAuthenticate(BIOMETRIC_STRONG) → status. */
    fun status(code: Int): BiometricStatus = when (code) {
        SUCCESS -> BiometricStatus.AVAILABLE
        // Bloqueio temporário: existe biometria; o prompt devolve LockedOut.
        ERROR_LOCKOUT -> BiometricStatus.AVAILABLE
        ERROR_NO_BIOMETRICS -> BiometricStatus.NONE_ENROLLED
        else -> BiometricStatus.UNAVAILABLE
    }
}
