package app.passgestor.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `KeyFileReader.validate` (docs/CONTRATO.md, seção 4). Conteúdo fictício no formato
 * armado: não é uma chave válida, só testa o recorte do bloco.
 */
class KeyFileReaderTest {

    private val begin = "-----BEGIN PGP PRIVATE KEY BLOCK-----"
    private val end = "-----END PGP PRIVATE KEY BLOCK-----"
    private val body = listOf(
        "Comment: chave ficticia de teste",
        "",
        "AAAAFICTICIOFICTICIOFICTICIOFICTICIOFICTICIOFICTICIOFICTICIO0001",
        "BBBBFICTICIOFICTICIOFICTICIOFICTICIOFICTICIOFICTICIOFICTICIO0002",
        "=ABCD",
    )
    private val block = (listOf(begin) + body + end).joinToString("\n")

    private fun ok(result: KeyFileResult): KeyFileResult.Ok {
        assertTrue("esperava Ok, veio $result", result is KeyFileResult.Ok)
        return result as KeyFileResult.Ok
    }

    @Test
    fun vazioEhIlegivel() {
        assertSame(KeyFileResult.Unreadable, KeyFileReader.validate(ByteArray(0), "chave.asc"))
    }

    @Test
    fun maiorQueOLimiteEhGrandeDemais() {
        val big = ByteArray(KeyFileReader.MAX_BYTES + 1) { 'A'.code.toByte() }
        assertSame(KeyFileResult.TooLarge, KeyFileReader.validate(big, "grande.asc"))
    }

    @Test
    fun grandeDemaisMesmoComBlocoValido() {
        val padding = "x".repeat(KeyFileReader.MAX_BYTES)
        val bytes = (block + "\n" + padding).toByteArray()
        assertSame(KeyFileResult.TooLarge, KeyFileReader.validate(bytes, null))
    }

    @Test
    fun exatamenteNoLimiteAceita() {
        val prefix = "x".repeat(KeyFileReader.MAX_BYTES - block.length - 1) + "\n"
        val bytes = (prefix + block).toByteArray()
        assertEquals(KeyFileReader.MAX_BYTES, bytes.size)
        assertEquals(block, ok(KeyFileReader.validate(bytes, "limite.asc")).armoredKey)
    }

    @Test
    fun chavePublicaNaoEhPrivada() {
        val pub = """
            -----BEGIN PGP PUBLIC KEY BLOCK-----

            AAAAFICTICIOPUBLICA0001
            =ABCD
            -----END PGP PUBLIC KEY BLOCK-----
        """.trimIndent()
        assertSame(KeyFileResult.NotPrivateKey, KeyFileReader.validate(pub.toByteArray(), "publica.asc"))
    }

    @Test
    fun textoQualquerNaoEhPrivada() {
        assertSame(
            KeyFileResult.NotPrivateKey,
            KeyFileReader.validate("isto não é uma chave".toByteArray(), "nota.txt"),
        )
    }

    @Test
    fun beginSemEndNaoEhPrivada() {
        val bytes = (listOf(begin) + body).joinToString("\n").toByteArray()
        assertSame(KeyFileResult.NotPrivateKey, KeyFileReader.validate(bytes, "truncada.asc"))
    }

    @Test
    fun endAntesDeBeginNaoEhPrivada() {
        val bytes = (listOf(end) + body + begin).joinToString("\n").toByteArray()
        assertSame(KeyFileResult.NotPrivateKey, KeyFileReader.validate(bytes, "invertida.asc"))
    }

    @Test
    fun binarioNaoEhPrivada() {
        // Bytes inválidos em UTF-8 (ex.: .gpg binário) mesmo com os marcadores no meio.
        val bytes = byteArrayOf(0x99.toByte(), 0x01, 0xFF.toByte(), 0xFE.toByte()) + block.toByteArray()
        assertSame(KeyFileResult.NotPrivateKey, KeyFileReader.validate(bytes, "chave.gpg"))
    }

    @Test
    fun recortaSoOBlocoETrocaCrlf() {
        val crlf = "Kit de recuperação do Passbolt\r\nGuarde em local seguro.\r\n\r\n" +
            block.replace("\n", "\r\n") +
            "\r\n\r\nTexto depois do bloco\r\n"
        val result = ok(KeyFileReader.validate(crlf.toByteArray(), "passbolt-recovery-kit.asc"))
        assertEquals(block, result.armoredKey)
        assertFalse(result.armoredKey.contains('\r'))
        assertTrue(result.armoredKey.startsWith(begin))
        assertTrue(result.armoredKey.endsWith(end))
        assertEquals("passbolt-recovery-kit.asc", result.fileName)
    }

    @Test
    fun crSoltoViraLf() {
        val cr = block.replace("\n", "\r")
        assertEquals(block, ok(KeyFileReader.validate(cr.toByteArray(), "mac.asc")).armoredKey)
    }

    @Test
    fun blocoLimpoFicaIgual() {
        assertEquals(block, ok(KeyFileReader.validate(block.toByteArray(), "chave.asc")).armoredKey)
    }

    @Test
    fun comBomUtf8() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + block.toByteArray()
        assertEquals(block, ok(KeyFileReader.validate(bytes, "bom.asc")).armoredKey)
    }

    @Test
    fun publicaAntesDaPrivadaPegaSoAPrivada() {
        val pub = "-----BEGIN PGP PUBLIC KEY BLOCK-----\n\nPUB0001\n-----END PGP PUBLIC KEY BLOCK-----\n"
        val result = ok(KeyFileReader.validate((pub + block + "\n").toByteArray(), "par.asc"))
        assertEquals(block, result.armoredKey)
    }

    @Test
    fun nomeDoArquivoPodeSerNulo() {
        assertNull(ok(KeyFileReader.validate(block.toByteArray(), null)).fileName)
    }

    @Test
    fun toStringNaoMostraAChave() {
        val result = ok(KeyFileReader.validate(block.toByteArray(), "chave.asc"))
        val text = result.toString()
        assertFalse(text, text.contains("PGP"))
        assertFalse(text, text.contains("FICTICIO"))
        assertFalse(text, text.contains("BEGIN"))
        assertTrue(text, text.contains("chave.asc"))
    }

    @Test
    fun naoAlteraOsBytesDeEntrada() {
        val bytes = ("antes\r\n" + block.replace("\n", "\r\n")).toByteArray()
        val copy = bytes.copyOf()
        KeyFileReader.validate(bytes, "chave.asc")
        assertArrayEquals(copy, bytes)
    }
}
