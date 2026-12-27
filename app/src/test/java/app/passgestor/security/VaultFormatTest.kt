package app.passgestor.security

import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lógica pura do cofre (F2-02 item 10): VaultFormat, KeyPayload, SecretText, FailureCounter, BiometricCodes. */
class VaultFormatTest {

    private val iv = ByteArray(VaultFormat.IV_LENGTH) { (it + 1).toByte() }
    private val ct = ByteArray(VaultFormat.TAG_LENGTH + 5) { (100 + it).toByte() }

    // ------------------------------------------------------------------ VaultFormat

    @Test
    fun encodeDecodeIdaEVolta() {
        val bytes = VaultFormat.encode(iv, ct)
        assertEquals(2 + iv.size + ct.size, bytes.size)
        assertEquals(VaultFormat.VERSION, bytes[0])
        assertEquals(VaultFormat.IV_LENGTH.toByte(), bytes[1])
        val sealed = VaultFormat.decode(bytes)
        assertNotNull(sealed)
        assertArrayEquals(iv, sealed!!.iv)
        assertArrayEquals(ct, sealed.ciphertext)
    }

    @Test
    fun decodeTamanhoMinimoSoComTag() {
        val onlyTag = ByteArray(VaultFormat.TAG_LENGTH) { 7 }
        val sealed = VaultFormat.decode(VaultFormat.encode(iv, onlyTag))
        assertNotNull(sealed)
        assertArrayEquals(onlyTag, sealed!!.ciphertext)
    }

    @Test
    fun decodeVersaoErradaDaNull() {
        val bytes = VaultFormat.encode(iv, ct)
        bytes[0] = 2
        assertNull(VaultFormat.decode(bytes))
        bytes[0] = 0
        assertNull(VaultFormat.decode(bytes))
    }

    @Test
    fun decodeIvComTamanhoErradoDaNull() {
        val bytes = VaultFormat.encode(iv, ct)
        bytes[1] = 16
        assertNull(VaultFormat.decode(bytes))
        bytes[1] = 0
        assertNull(VaultFormat.decode(bytes))
        bytes[1] = 0xFF.toByte()
        assertNull(VaultFormat.decode(bytes))
    }

    @Test
    fun decodeCurtoOuGrandeDemaisDaNull() {
        assertNull(VaultFormat.decode(ByteArray(0)))
        val min = VaultFormat.encode(iv, ByteArray(VaultFormat.TAG_LENGTH))
        assertNull(VaultFormat.decode(min.copyOf(min.size - 1))) // falta 1 byte da tag
        val bytes = VaultFormat.encode(iv, ct)
        assertNull(VaultFormat.decode(bytes, maxBytes = bytes.size - 1))
        assertNotNull(VaultFormat.decode(bytes, maxBytes = bytes.size))
    }

    @Test
    fun decodeDevolveCopias() {
        val bytes = VaultFormat.encode(iv, ct)
        val sealed = VaultFormat.decode(bytes)!!
        bytes.fill(0)
        assertArrayEquals(iv, sealed.iv)
        assertArrayEquals(ct, sealed.ciphertext)
    }

    @Test
    fun encodeRejeitaIvOuCifradoInvalidos() {
        assertThrows(IllegalArgumentException::class.java) { VaultFormat.encode(ByteArray(16), ct) }
        assertThrows(IllegalArgumentException::class.java) { VaultFormat.encode(iv, ByteArray(VaultFormat.TAG_LENGTH - 1)) }
    }

    @Test
    fun sealedToStringSemConteudo() {
        val s = VaultFormat.decode(VaultFormat.encode(iv, ct)).toString()
        assertEquals("Sealed(iv=12B, ciphertext=21B)", s)
    }

    @Test
    fun aadSeparaFinalidadeServidorEImpressaoDigital() {
        val url = "https://passbolt.example.com"
        val fp = "0123456789abcdef0123456789abcdef01234567"
        val base = VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, url, fp)
        assertArrayEquals(base, VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, url, fp)) // determinístico
        assertFalse(base.contentEquals(VaultFormat.aad(VaultFormat.Purpose.KEY, url, fp)))
        assertFalse(base.contentEquals(VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, "https://outro.example.com", fp)))
        assertFalse(base.contentEquals(VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, url, fp.replace('0', 'f'))))
        assertFalse(base.contentEquals(VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, url, null)))
        assertEquals(
            "passgestor/vault/v1\u0000passphrase\u0000$url\u0000$fp",
            String(base, Charsets.UTF_8),
        )
        assertEquals(
            "passgestor/vault/v1\u0000key\u0000$url\u0000",
            String(VaultFormat.aad(VaultFormat.Purpose.KEY, url, null), Charsets.UTF_8),
        )
    }

    @Test
    fun aadSeparadorImpedeAmbiguidade() {
        // "a" + "b\0c" e "a\0b" + "c" não podem dar o mesmo AAD por concatenação simples.
        val a = VaultFormat.aad(VaultFormat.Purpose.KEY, "https://a.example.com", "x")
        val b = VaultFormat.aad(VaultFormat.Purpose.KEY, "https://a.example.comx", "")
        assertFalse(a.contentEquals(b))
    }

    // ------------------------------------------------------------------ KeyPayload

    private val fingerprint = "0123456789ABCDEF0123456789ABCDEF01234567"
    private val armored = "-----BEGIN PGP PRIVATE KEY BLOCK-----\nficticio\n-----END PGP PRIVATE KEY BLOCK-----\n"

    @Test
    fun keyPayloadIdaEVolta() {
        val packed = KeyPayload.pack(fingerprint, armored.toByteArray())
        assertEquals(0, packed[0].toInt())
        assertEquals(40, packed[1].toInt())
        val u = KeyPayload.unpack(packed)
        assertNotNull(u)
        assertEquals(fingerprint, u!!.fingerprint)
        assertEquals(armored, String(u.keyBytes))
    }

    @Test
    fun keyPayloadImpressaoDigitalLongaUsaDoisBytes() {
        val fp = "f".repeat(300)
        val u = KeyPayload.unpack(KeyPayload.pack(fp, byteArrayOf(1, 2, 3)))!!
        assertEquals(fp, u.fingerprint)
        assertArrayEquals(byteArrayOf(1, 2, 3), u.keyBytes)
        val maxFp = "a".repeat(KeyPayload.MAX_FINGERPRINT_BYTES)
        assertEquals(maxFp, KeyPayload.unpack(KeyPayload.pack(maxFp, byteArrayOf(9)))!!.fingerprint)
    }

    @Test
    fun keyPayloadUnpackDevolveCopia() {
        val packed = KeyPayload.pack(fingerprint, byteArrayOf(1, 2, 3))
        val u = KeyPayload.unpack(packed)!!
        packed.fill(0)
        assertArrayEquals(byteArrayOf(1, 2, 3), u.keyBytes)
    }

    @Test
    fun keyPayloadPackRejeitaImpressaoDigitalVaziaOuGrande() {
        assertThrows(IllegalArgumentException::class.java) { KeyPayload.pack("", byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) {
            KeyPayload.pack("a".repeat(KeyPayload.MAX_FINGERPRINT_BYTES + 1), byteArrayOf(1))
        }
    }

    @Test
    fun keyPayloadFormatoInvalidoDaNull() {
        assertNull(KeyPayload.unpack(ByteArray(0)))
        assertNull(KeyPayload.unpack(byteArrayOf(0)))
        assertNull(KeyPayload.unpack(byteArrayOf(0, 0, 65))) // impressão digital vazia
        assertNull(KeyPayload.unpack(byteArrayOf(0, 3, 65, 66, 67))) // sem chave depois
        assertNull(KeyPayload.unpack(byteArrayOf(0, 10, 65, 66))) // tamanho além do fim
        val big = KeyPayload.MAX_FINGERPRINT_BYTES + 1
        val tooLong = ByteArray(2 + big + 1) { 65 }.also { it[0] = (big ushr 8).toByte(); it[1] = big.toByte() }
        assertNull(KeyPayload.unpack(tooLong))
        // UTF-8 inválido na impressão digital
        assertNull(KeyPayload.unpack(byteArrayOf(0, 2, 0xC3.toByte(), 0x28, 1)))
        assertNull(KeyPayload.unpack(byteArrayOf(0, 1, 0xFF.toByte(), 1)))
    }

    @Test
    fun keyPayloadToStringMascarado() {
        val u = KeyPayload.unpack(KeyPayload.pack(fingerprint, armored.toByteArray()))!!
        assertEquals("KeyPayload.Unpacked(***)", u.toString())
    }

    @Test
    fun keyPayloadMatchesExato() {
        assertTrue(KeyPayload.matches(fingerprint, fingerprint))
        assertFalse(KeyPayload.matches(fingerprint, fingerprint.lowercase()))
        assertFalse(KeyPayload.matches(fingerprint, fingerprint.dropLast(1)))
        assertFalse(KeyPayload.matches(fingerprint, "$fingerprint "))
        assertFalse(KeyPayload.matches("", fingerprint))
    }

    // ------------------------------------------------------------------ SecretText

    private fun roundTrip(text: String) {
        val bytes = SecretText.encodeUtf8(text.toCharArray())
        assertArrayEquals(text, text.toByteArray(Charsets.UTF_8), bytes)
        assertArrayEquals(text, text.toCharArray(), SecretText.decodeUtf8(bytes))
    }

    @Test
    fun secretTextIdaEVolta() {
        roundTrip("")
        roundTrip("senha-ficticia-123")
        roundTrip("ação çé ÁÉÍÓÚ ñ ü")
        roundTrip("€ 中文 \u00a0")
        roundTrip("chave 🔑 e 👍🏽") // pares de surrogates
        roundTrip("🔑🔑🔑🔑")
    }

    @Test
    fun secretTextDecodeNaoAlteraEntrada() {
        val bytes = "ação".toByteArray(Charsets.UTF_8)
        val copy = bytes.copyOf()
        SecretText.decodeUtf8(bytes)
        assertArrayEquals(copy, bytes)
    }

    @Test
    fun secretTextSurrogateSoltoLanca() {
        listOf(
            charArrayOf('a', '\uD83D'), // alto no fim
            charArrayOf('\uD83D', 'a'), // alto seguido de normal
            charArrayOf('\uDD11'), // baixo sozinho
            charArrayOf('x', '\uDD11', 'y'),
        ).forEach { chars ->
            val e = assertThrows(CharacterCodingException::class.java) { SecretText.encodeUtf8(chars) }
            // Sem conteúdo na mensagem.
            assertFalse(e.message.orEmpty().contains("a"))
        }
    }

    @Test
    fun secretTextBytesInvalidosLanca() {
        assertThrows(CharacterCodingException::class.java) { SecretText.decodeUtf8(byteArrayOf(0xFF.toByte())) }
        assertThrows(CharacterCodingException::class.java) { SecretText.decodeUtf8(byteArrayOf(0xC3.toByte())) } // truncado
        assertThrows(CharacterCodingException::class.java) { SecretText.decodeUtf8(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())) } // surrogate codificado
    }

    // ------------------------------------------------------------------ FailureCounter

    @Test
    fun failureCounterTresFalhas() {
        val c = FailureCounter()
        assertEquals(3, c.max)
        assertFalse(c.recordFailure())
        assertEquals(1, c.count)
        assertFalse(c.recordFailure())
        assertTrue(c.recordFailure())
        assertEquals(3, c.count)
        // Depois do limite continua no limite.
        assertTrue(c.recordFailure())
        assertEquals(3, c.count)
    }

    @Test
    fun failureCounterLimitePersonalizadoEInvalido() {
        val c = FailureCounter(1)
        assertTrue(c.recordFailure())
        assertThrows(IllegalArgumentException::class.java) { FailureCounter(0) }
        assertThrows(IllegalArgumentException::class.java) { FailureCounter(-1) }
    }

    // ------------------------------------------------------------------ BiometricCodes

    @Test
    fun biometricCodesBatemComAndroidx() {
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_HW_UNAVAILABLE, BiometricCodes.ERROR_HW_UNAVAILABLE)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_TIMEOUT, BiometricCodes.ERROR_TIMEOUT)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_CANCELED, BiometricCodes.ERROR_CANCELED)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_LOCKOUT, BiometricCodes.ERROR_LOCKOUT)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_LOCKOUT_PERMANENT, BiometricCodes.ERROR_LOCKOUT_PERMANENT)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_USER_CANCELED, BiometricCodes.ERROR_USER_CANCELED)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_NO_BIOMETRICS, BiometricCodes.ERROR_NO_BIOMETRICS)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_HW_NOT_PRESENT, BiometricCodes.ERROR_HW_NOT_PRESENT)
        assertEquals(androidx.biometric.BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricCodes.ERROR_NEGATIVE_BUTTON)
        assertEquals(androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS, BiometricCodes.SUCCESS)
        assertEquals(androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED, BiometricCodes.ERROR_NO_BIOMETRICS)
        assertEquals(androidx.biometric.BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE, BiometricCodes.ERROR_HW_UNAVAILABLE)
        assertEquals(androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE, BiometricCodes.ERROR_HW_NOT_PRESENT)
    }

    @Test
    fun biometricErrorResult() {
        listOf(
            BiometricCodes.ERROR_NEGATIVE_BUTTON,
            BiometricCodes.ERROR_USER_CANCELED,
            BiometricCodes.ERROR_CANCELED,
            BiometricCodes.ERROR_TIMEOUT,
        ).forEach { assertEquals("código $it", VaultResult.Cancelled, BiometricCodes.errorResult(it)) }
        assertEquals(VaultResult.LockedOut, BiometricCodes.errorResult(BiometricCodes.ERROR_LOCKOUT))
        assertEquals(VaultResult.LockedOut, BiometricCodes.errorResult(BiometricCodes.ERROR_LOCKOUT_PERMANENT))
        listOf(
            BiometricCodes.ERROR_HW_UNAVAILABLE,
            BiometricCodes.ERROR_NO_BIOMETRICS,
            BiometricCodes.ERROR_HW_NOT_PRESENT,
            2, 4, 8, 14, 15, -1, 999,
        ).forEach { assertEquals("código $it", VaultResult.Error, BiometricCodes.errorResult(it)) }
    }

    @Test
    fun biometricStatus() {
        assertEquals(BiometricStatus.AVAILABLE, BiometricCodes.status(BiometricCodes.SUCCESS))
        assertEquals(BiometricStatus.AVAILABLE, BiometricCodes.status(BiometricCodes.ERROR_LOCKOUT))
        assertEquals(BiometricStatus.NONE_ENROLLED, BiometricCodes.status(BiometricCodes.ERROR_NO_BIOMETRICS))
        listOf(
            BiometricCodes.ERROR_HW_UNAVAILABLE,
            BiometricCodes.ERROR_HW_NOT_PRESENT,
            15, // BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED
            -1, // BIOMETRIC_STATUS_UNKNOWN
            -2, // BIOMETRIC_ERROR_UNSUPPORTED
        ).forEach { assertEquals("código $it", BiometricStatus.UNAVAILABLE, BiometricCodes.status(it)) }
    }

    // ------------------------------------------------------------------ Secrets / KeyBundle (F2-02 item 8)

    @Test
    fun secretsToStringECloseZeraPassphrase() {
        val pass = "senha-ficticia".toCharArray()
        val s = Secrets(armored, pass, fingerprint)
        assertFalse(s.toString().contains("senha"))
        assertFalse(s.toString().contains("PGP"))
        assertFalse(s.toString().contains(fingerprint))
        s.close()
        assertTrue(pass.all { it == '\u0000' })
        s.close() // duas vezes não dá erro
    }

    @Test
    fun keyBundleEResultadosSemConteudo() {
        val k = KeyBundle(armored, fingerprint)
        assertFalse(k.toString().contains("PGP"))
        assertFalse(k.toString().contains(fingerprint))
        assertEquals("VaultResult.Ok", VaultResult.Ok(k).toString())
        assertEquals("Error", VaultResult.Error.toString())
    }
}
