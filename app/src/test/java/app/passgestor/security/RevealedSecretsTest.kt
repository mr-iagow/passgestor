package app.passgestor.security

import app.passgestor.data.SecretData
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** F4-04 item 6: guardador do segredo revelado, só memória. */
class RevealedSecretsTest {

    private fun secret(p: String) = SecretData(password = p, description = "", customFields = emptyList())

    @After
    fun tearDown() = RevealedSecrets.clearAll()

    @Test
    fun `get devolve o segredo do mesmo id`() {
        val holder = RevealedSecrets.newHolder()
        val s = secret("fict-1")
        holder.put("r1", s)
        assertSame(s, holder.get("r1"))
    }

    @Test
    fun `get com id diferente devolve null`() {
        val holder = RevealedSecrets.newHolder()
        holder.put("r1", secret("fict-1"))
        assertNull(holder.get("r2"))
    }

    @Test
    fun `vazio depois de clear`() {
        val holder = RevealedSecrets.newHolder()
        holder.put("r1", secret("fict-1"))
        holder.clear()
        assertNull(holder.get("r1"))
    }

    @Test
    fun `clearAll esvazia todos os vivos (bloqueio, sessao expirada, logoff)`() {
        val a = RevealedSecrets.newHolder()
        val b = RevealedSecrets.newHolder()
        a.put("r1", secret("fict-1"))
        b.put("r2", secret("fict-2"))
        RevealedSecrets.clearAll()
        assertNull(a.get("r1"))
        assertNull(b.get("r2"))
        assertEquals(0, RevealedSecrets.filledCount())
    }

    @Test
    fun `guardador continua usavel depois de clearAll`() {
        val holder = RevealedSecrets.newHolder()
        holder.put("r1", secret("fict-1"))
        RevealedSecrets.clearAll()
        holder.put("r1", secret("fict-2"))
        assertEquals("fict-2", holder.get("r1")?.password)
    }

    @Test
    fun `toString nao mostra id nem segredo`() {
        val holder = RevealedSecrets.newHolder()
        holder.put("r1", secret("fict-1"))
        val text = holder.toString()
        assertFalse(text.contains("fict-1"))
        assertFalse(text.contains("r1"))
    }

    @Test
    fun `clearAll seguro com varias threads`() {
        val pool = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(200)
        repeat(200) { i ->
            pool.execute {
                val h = RevealedSecrets.newHolder()
                h.put("r$i", secret("fict-$i"))
                if (i % 10 == 0) RevealedSecrets.clearAll()
                done.countDown()
            }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdown()
        RevealedSecrets.clearAll()
        assertEquals(0, RevealedSecrets.filledCount())
    }
}
