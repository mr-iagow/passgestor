package app.passgestor.security

import java.io.File
import java.nio.file.Files
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F5-17 · Impressão digital confiada da chave de metadados no cofre, com chave falsa em memória
 * (sem Keystore). Impressões digitais fictícias.
 */
class MetadataKeyStoreTest {

    private val dir: File = Files.createTempDirectory("pg-metadata").toFile()
    private val file = File(dir, MetadataKeyStore.FILE)
    private var key: SecretKey? = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private var keyFails = false
    private val store = MetadataKeyStore(file) {
        if (keyFails) throw IllegalStateException("keystore indisponível (fictício)")
        key
    }

    private val fpA = "0123456789ABCDEF0123456789ABCDEF01234567"
    private val fpB = "FEDCBA9876543210FEDCBA9876543210FEDCBA98"
    private val aad = VaultFormat.aad(VaultFormat.Purpose.METADATA_KEY, "https://passbolt.example.com", "AA:BB")

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun read(a: ByteArray = aad): String? =
        (store.read(a) as MetadataKeyStore.Read.Ok).fingerprint

    @Test
    fun semArquivoNaoConfirmada() {
        assertNull(read())
    }

    @Test
    fun gravaLeEApaga() {
        assertTrue(store.write(aad, fpA))
        assertEquals(fpA, read())
        assertTrue(store.write(aad, fpB))
        assertEquals(fpB, read())
        store.delete()
        assertFalse(file.exists())
        assertNull(read())
    }

    @Test
    fun arquivoCifradoSemAImpressaoEmClaro() {
        store.write(aad, fpA)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains(fpA))
        assertFalse(raw.contains("0123456789ABCDEF"))
    }

    @Test
    fun outraContaOuAdulteradoDescartaEApaga() {
        store.write(aad, fpA)
        val other = VaultFormat.aad(VaultFormat.Purpose.METADATA_KEY, "https://outro.example.com", "AA:BB")
        assertNull(read(other))
        assertFalse("descartado", file.exists())

        store.write(aad, fpA)
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertNull(read())
        assertFalse(file.exists())

        file.writeBytes(byteArrayOf(9, 9, 9))
        assertNull(read())
        assertFalse(file.exists())
    }

    @Test
    fun outraFinalidadeNaoAbre() {
        store.write(aad, fpA)
        val keyAad = VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, "https://passbolt.example.com", "AA:BB")
        assertNull(read(keyAad))
    }

    @Test
    fun chaveDoCofreSumiu() {
        store.write(aad, fpA)
        key = null
        assertNull(read())
        assertFalse(store.write(aad, fpA))
    }

    @Test
    fun falhaMomentaneaNaoViraNaoConfirmada() {
        store.write(aad, fpA)
        keyFails = true
        assertEquals(MetadataKeyStore.Read.Failed, store.read(aad))
        assertTrue("arquivo mantido", file.exists())
        assertFalse(store.write(aad, fpB))
        keyFails = false
        assertEquals(fpA, read())
    }

    @Test
    fun normalizacaoDaImpressao() {
        assertEquals(fpA, MetadataKeyFingerprint.normalize("0123 4567 89ab cdef 0123 4567 89AB CDEF 0123 4567"))
        assertEquals(fpA, MetadataKeyFingerprint.normalize("01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67"))
        assertEquals(64, MetadataKeyFingerprint.normalize("ab".repeat(32))!!.length)
        assertNull(MetadataKeyFingerprint.normalize(""))
        assertNull(MetadataKeyFingerprint.normalize("0123"))
        assertNull(MetadataKeyFingerprint.normalize(fpA + "0"))
        assertNull(MetadataKeyFingerprint.normalize(fpA.dropLast(1) + "G"))
        assertNull(MetadataKeyFingerprint.normalize("ab".repeat(40)))
        assertEquals(
            "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567",
            MetadataKeyFingerprint.blocks(fpA.lowercase()),
        )
        assertTrue(MetadataKeyFingerprint.same(fpA, fpA.lowercase().chunked(4).joinToString(" ")))
        assertFalse(MetadataKeyFingerprint.same(fpA, fpB))
        assertFalse(MetadataKeyFingerprint.same(fpA, null))
        assertFalse(MetadataKeyFingerprint.same("x", "x"))
    }

    @Test
    fun conteudoInvalidoDentroDoArquivoDescartado() {
        // Texto cifrado corretamente mas que não é impressão digital (ex.: versão futura).
        store.write(aad, "não é impressão")
        assertNull(read())
        assertFalse(file.exists())
    }
}
