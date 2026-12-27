package app.passgestor.security

import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3-05 itens 1-6 · Armazenamento cifrado da atividade na JVM, com chave mestra falsa
 * (`SecretKeySpec` em memória, sem Keystore). Dados fictícios.
 */
class ActivityStoreTest {

    /** Chave mestra em memória; [failGet] imita Keystore indisponível (falha transitória). */
    private class SoftKey : LogMasterKey {
        var key: SecretKey? = null
        var creates = 0
        var deletes = 0
        var failGet = false
        override fun get(): SecretKey? {
            if (failGet) throw IllegalStateException("keystore indisponível (fictício)")
            return key
        }
        override fun create(): SecretKey {
            creates++
            val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            return SecretKeySpec(bytes, "AES").also { key = it }
        }
        override fun delete() {
            deletes++
            key = null
        }
    }

    private val dir: File = Files.createTempDirectory("pg-activity").toFile()
    private val mk = SoftKey()
    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private var clock = now

    private fun store() = ActivityStore(dir, mk) { clock }
    private val logFile get() = File(dir, "log.bin")
    private val dekFile get() = File(dir, "dek.bin")

    private fun e(at: Instant = now, name: String = "Diego Rocha", code: String = "") = ActivityEntry(
        at, "Ana Souza", "ana@example.com", ActivityAction.INVITE, "id-diego", name, "diego@example.com",
        "papel user", ActivityOutcome.SUCCESS, code,
    )

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    @Test
    fun vazioSemArquivos() {
        assertTrue(store().list().isEmpty())
        assertFalse(logFile.exists())
        assertEquals("ler não cria chave", 0, mk.creates)
    }

    @Test
    fun gravaCifradoERelêDoDisco() {
        val s = store()
        assertTrue(s.append(e(name = "Diego Rocha")))
        assertTrue(s.append(e(at = now.plusSeconds(1), name = "Elisa Prado", code = "bad code!")))
        val list = s.list()
        assertEquals(listOf("Elisa Prado", "Diego Rocha"), list.map { it.targetName })
        assertEquals("código saneado", "", list[0].errorCode)

        assertEquals("instância nova lê o mesmo", list, store().list())
        for (f in listOf(logFile, dekFile)) {
            val raw = f.readBytes().toString(Charsets.ISO_8859_1)
            for (plain in listOf("Diego", "Elisa", "example.com", "Ana Souza", "INVITE", "papel")) {
                assertFalse("$plain em claro em ${f.name}", raw.contains(plain))
            }
        }
        assertEquals(1, mk.creates)
    }

    @Test
    fun retencaoDe90DiasExatos() {
        val s = store()
        assertTrue(s.append(e(at = now.minus(Duration.ofDays(90)), name = "exato")))
        assertTrue(s.append(e(at = now.minus(Duration.ofDays(90)).minusMillis(1), name = "velho")))
        assertTrue(s.append(e(name = "novo")))
        assertEquals(listOf("novo", "exato"), s.list().map { it.targetName })

        clock = now.plusMillis(1)
        assertEquals("list já esconde a vencida", listOf("novo"), s.list().map { it.targetName })
        s.purgeExpired()
        assertEquals(listOf("novo"), store().list().map { it.targetName })
    }

    @Test
    fun limiteDe2000() {
        val s = store()
        repeat(2005) { s.append(e(at = now.plusSeconds(it.toLong()), name = "n$it")) }
        val big = store().list()
        assertEquals(2000, big.size)
        assertEquals("n2004", big.first().targetName)
        assertEquals("n5", big.last().targetName)
    }

    @Test
    fun arquivoCorrompidoDescartadoEmSilencio() {
        val s = store()
        s.append(e())
        logFile.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store().list().isEmpty())
        assertFalse(logFile.exists())

        val s2 = store()
        assertTrue("grava de novo depois", s2.append(e(name = "depois")))
        assertEquals(listOf("depois"), s2.list().map { it.targetName })
    }

    @Test
    fun byteAdulteradoNoCifradoDescarta() {
        store().append(e())
        val raw = logFile.readBytes()
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 1).toByte()
        logFile.writeBytes(raw)
        assertTrue(store().list().isEmpty())
        assertTrue("chave mestra trocada no reset", mk.deletes >= 1)
    }

    @Test
    fun chaveMestraSumiuDescarta() {
        store().append(e())
        mk.key = null // ex.: Keystore limpo
        assertTrue(store().list().isEmpty())
        assertFalse(logFile.exists())
    }

    @Test
    fun falhaTransitoriaNaoApagaNemGravaPorCima() {
        store().append(e(name = "guardada"))
        mk.failGet = true
        val s = store()
        assertTrue(s.list().isEmpty())
        assertFalse("não grava sem conseguir ler", s.append(e(name = "perdida")))
        assertTrue("arquivo continua", logFile.exists())

        mk.failGet = false
        assertEquals(listOf("guardada"), store().list().map { it.targetName })
    }

    @Test
    fun clearApagaArquivosEChave() {
        val s = store()
        s.append(e())
        s.clear()
        assertNull(mk.key)
        assertFalse(logFile.exists())
        assertFalse(dekFile.exists())
        assertTrue(s.list().isEmpty())
        assertTrue(store().list().isEmpty())
    }

    // ------------------------------------------------------------ ActivityLog (construtor internal)

    @Test
    fun activityLogApi() = runTest {
        val log = ActivityLog(store(), Dispatchers.Unconfined)
        log.append(e(name = "a"))
        log.append(e(at = now.plusSeconds(1), name = "b"))
        assertEquals(listOf("b", "a"), log.list().map { it.targetName })
        clock = now.plus(Duration.ofDays(91))
        log.purgeExpired()
        assertTrue(log.list().isEmpty())
        log.append(e(at = clock, name = "c"))
        log.clear()
        assertTrue(log.list().isEmpty())
        assertFalse(logFile.exists())
    }

    @Test
    fun activityLogNuncaLanca() = runTest {
        store().append(e())
        mk.failGet = true
        val log = ActivityLog(store(), Dispatchers.Unconfined)
        log.append(e(name = "x"))
        assertTrue(log.list().isEmpty())
        log.purgeExpired()
        log.clear()
    }

    /**
     * Pior caso de tamanho: 2000 entradas com todos os campos no limite e caracteres que o
     * org.json escapa como `\uXXXX` (faixa U+2000-U+20FF, ex.: travessão). O JSON passaria do teto
     * de leitura; o store corta as mais antigas para caber, em vez de gravar um arquivo que a
     * leitura seguinte trataria como corrompido (e apagaria tudo). U+2028/U+2029 viram espaço.
     */
    @Test
    fun piorCasoDe2000EntradasCabeNoTetoDeLeitura() {
        val dash = "\u2013"
        val big = ActivityEntry(
            now, dash.repeat(ActivityRules.MAX_NAME_CHARS), dash.repeat(ActivityRules.MAX_EMAIL_CHARS), ActivityAction.UPDATE,
            dash.repeat(ActivityRules.MAX_ID_CHARS), dash.repeat(ActivityRules.MAX_NAME_CHARS), dash.repeat(ActivityRules.MAX_EMAIL_CHARS),
            dash.repeat(ActivityRules.MAX_DETAIL_CHARS), ActivityOutcome.SUCCESS, "",
        )
        val all = List(ActivityLog.MAX_ENTRIES) { i -> ActivityRules.sanitize(big.copy(at = now.minusSeconds(i.toLong()))) }
        val raw = ActivityRules.serialize(all).toByteArray(Charsets.UTF_8).size
        assertTrue("o caso precisa passar do teto ($raw bytes)", raw > ActivityStore.MAX_PLAIN_BYTES)

        val bytes = store().fitting(all)
        assertTrue("${bytes.size} bytes cabem no teto", bytes.size <= ActivityStore.MAX_PLAIN_BYTES)
        val kept = ActivityRules.parse(String(bytes, Charsets.UTF_8))
        assertTrue("ficaram entradas", kept.isNotEmpty())
        assertEquals("ficam as mais recentes", all.first().at, kept.first().at)

        val sep = ActivityRules.sanitize(big.copy(actorName = "Ana\u2028Souza\u2029"))
        assertEquals("Ana Souza ", sep.actorName)
    }
}
