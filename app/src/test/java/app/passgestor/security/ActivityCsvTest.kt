package app.passgestor.security

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F3-05 itens 16-17 · CSV da atividade: BOM, separador, CRLF, data com fuso, escape, fórmula. Dados fictícios. */
class ActivityCsvTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val sp = ZoneId.of("America/Sao_Paulo")

    private fun e(
        name: String = "Diego Rocha",
        email: String = "diego@example.com",
        detail: String = "",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        at: Instant = now,
    ) = ActivityEntry(at, "Ana Souza", "ana@example.com", ActivityAction.INVITE, "id-diego-0001", name, email, detail, outcome, "")

    private fun encode(entries: List<ActivityEntry>, zone: ZoneId = sp): ByteArray =
        ActivityCsv.encode(entries, zone, { "Convite enviado para ${it.targetName}" }, { if (it == ActivityOutcome.SUCCESS) "Sucesso" else "Falha" })

    private fun text(bytes: ByteArray) = String(bytes, 3, bytes.size - 3, Charsets.UTF_8)

    @Test
    fun bomCabecalhoECrlf() {
        val bytes = encode(listOf(e(), e(name = "Elisa Prado")))
        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOf(3))
        val t = text(bytes)
        assertTrue("termina em CRLF", t.endsWith("\r\n"))
        assertFalse("sem LF solto", t.replace("\r\n", "").contains('\n'))
        val lines = t.removeSuffix("\r\n").split("\r\n")
        assertEquals(3, lines.size)
        assertEquals("data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado", lines[0])
        assertEquals(ActivityCsv.HEADER, lines[0])
        assertEquals(
            "2026-12-27 10:00:00 -03:00;Ana Souza <ana@example.com>;Convite enviado para Diego Rocha;usuario;Diego Rocha;diego@example.com;;Sucesso",
            lines[1],
        )
    }

    @Test
    fun listaVaziaSoCabecalho() {
        assertEquals(ActivityCsv.HEADER + "\r\n", text(encode(emptyList())))
    }

    @Test
    fun dataComFusoEUtcComMaisZero() {
        assertTrue(text(encode(listOf(e()), ZoneOffset.UTC)).contains("\r\n2026-12-27 13:00:00 +00:00;"))
        assertTrue(text(encode(listOf(e()), ZoneId.of("UTC"))).contains("\r\n2026-12-27 13:00:00 +00:00;"))
        assertFalse("UTC não sai como Z", text(encode(listOf(e()), ZoneOffset.UTC)).contains(" Z;"))
        // Virada de dia pelo fuso.
        val late = e(at = Instant.parse("2026-12-27T02:30:15Z"))
        assertTrue(text(encode(listOf(late))).contains("\r\n2026-12-26 23:30:15 -03:00;"))
        assertTrue(text(encode(listOf(late), ZoneId.of("Asia/Kolkata"))).contains("\r\n2026-12-27 08:00:15 +05:30;"))
    }

    @Test
    fun ordemRecebidaMantida() {
        val lines = text(encode(listOf(e(name = "B"), e(name = "A"), e(name = "C")))).split("\r\n")
        assertEquals(listOf("B", "A", "C"), lines.drop(1).filter { it.isNotEmpty() }.map { it.split(';')[4] })
    }

    @Test
    fun administradorNomeEmail() {
        assertEquals("Ana Souza <ana@example.com>", ActivityCsv.administrator("Ana Souza", "ana@example.com"))
        assertEquals("Ana Souza <ana@example.com>", ActivityCsv.administrator("  Ana Souza ", " ana@example.com "))
        assertEquals("Ana Souza", ActivityCsv.administrator("Ana Souza", ""))
        assertEquals("ana@example.com", ActivityCsv.administrator("", "ana@example.com"))
        assertEquals("", ActivityCsv.administrator(" ", ""))
    }

    @Test
    fun escapeDeSeparadorAspasEQuebra() {
        assertEquals("simples", ActivityCsv.cell("simples"))
        assertEquals("", ActivityCsv.cell(""))
        assertEquals("\"a;b\"", ActivityCsv.cell("a;b"))
        assertEquals("\"diz \"\"oi\"\"\"", ActivityCsv.cell("diz \"oi\""))
        assertEquals("\"l1\nl2\"", ActivityCsv.cell("l1\nl2"))
        assertEquals("\"l1\r\nl2\"", ActivityCsv.cell("l1\r\nl2"))
        assertEquals("vírgula, não separa", ActivityCsv.cell("vírgula, não separa"))
    }

    @Test
    fun protecaoContraFormula() {
        assertEquals("'=1+1", ActivityCsv.cell("=1+1"))
        assertEquals("'+1", ActivityCsv.cell("+1"))
        assertEquals("'-1", ActivityCsv.cell("-1"))
        assertEquals("'@SUM(A1)", ActivityCsv.cell("@SUM(A1)"))
        assertEquals("'\tx", ActivityCsv.cell("\tx"))
        assertEquals("\"'\rx\"", ActivityCsv.cell("\rx"))
        // Largura total.
        assertEquals("'\uFF1D1+1", ActivityCsv.cell("\uFF1D1+1"))
        assertEquals("'\uFF0B1", ActivityCsv.cell("\uFF0B1"))
        assertEquals("'\uFF0D1", ActivityCsv.cell("\uFF0D1"))
        assertEquals("'\uFF20x", ActivityCsv.cell("\uFF20x"))
        // Fórmula com separador: protege e depois põe aspas.
        assertEquals("\"'=A1;B1\"", ActivityCsv.cell("=A1;B1"))
        assertEquals("\"'=HYPERLINK(\"\"http://x.example.com\"\")\"", ActivityCsv.cell("=HYPERLINK(\"http://x.example.com\")"))
        // No meio não é fórmula.
        assertEquals("a=b", ActivityCsv.cell("a=b"))
        assertEquals("Ana-Maria", ActivityCsv.cell("Ana-Maria"))
    }

    @Test
    fun formulaEmCadaColunaDeDado() {
        val entry = e(name = "=cmd|' /C calc'!A0", email = "@example.com", detail = "papel \"user\" → admin;\nnome")
            .copy(actorName = "", actorEmail = "+ana@example.com")
        val line = text(encode(listOf(entry))).split("\r\n", limit = 2)[1]
        assertTrue(line, line.startsWith("2026-12-27 10:00:00 -03:00;'+ana@example.com;Convite enviado para =cmd|' /C calc'!A0;usuario;'=cmd|' /C calc'!A0;'@example.com;\"papel \"\"user\"\" → admin;\nnome\";Sucesso"))
    }

    @Test
    fun acentosEmUtf8() {
        val bytes = encode(listOf(e(name = "Élisa Conceição")))
        assertTrue(text(bytes).contains(";Élisa Conceição;"))
        val raw = bytes.toList()
        val enc = "É".toByteArray(Charsets.UTF_8).toList()
        assertTrue("É em UTF-8", raw.windowed(enc.size).any { it == enc })
    }

    @Test
    fun naoLevaIdNemCodigoDeErro() {
        val t = text(encode(listOf(e().copy(errorCode = "SESSION_EXPIRED", outcome = ActivityOutcome.FAILED))))
        assertFalse(t.contains("id-diego-0001"))
        assertFalse(t.contains("SESSION_EXPIRED"))
        assertTrue(t.contains(";Falha\r\n"))
    }
}
