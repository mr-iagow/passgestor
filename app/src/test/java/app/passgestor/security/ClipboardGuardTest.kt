package app.passgestor.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F4-04 com área de transferência e agendador falsos (relógio manual). */
class ClipboardGuardTest {

    /** Área de transferência do sistema, sem Android. [readable] false = Android 10+ sem foco. */
    private class FakeClipboard : ClipboardPort {
        var text: String? = null
        var sensitive = false
        var token: String? = null
        var readable = true
        var clears = 0

        override fun setClip(label: String, text: String, sensitive: Boolean, token: String?) {
            this.text = text
            this.sensitive = sensitive
            this.token = token
        }

        override fun read(): ClipRead = if (readable) ClipRead.Readable(token) else ClipRead.Unreadable

        override fun clear() {
            clears++
            text = null
            sensitive = false
            token = null
        }

        /** Outro app (ou o usuário) copiou algo: sem o token do app. */
        fun userCopies(other: String) {
            text = other
            sensitive = false
            token = null
        }
    }

    /** Agendador com relógio manual; um prazo por vez, como o real. */
    private class FakeScheduler : ClearScheduler {
        var now = 0L
        var due: Pair<String, Long>? = null
        lateinit var guard: ClipboardGuard

        override fun schedule(token: String, delayMillis: Long) {
            due = token to now + delayMillis
        }

        override fun cancel() {
            due = null
        }

        fun advance(millis: Long) {
            now += millis
            val d = due ?: return
            if (now >= d.second) {
                due = null
                guard.onDeadline(d.first)
            }
        }
    }

    private val clip = FakeClipboard()
    private val scheduler = FakeScheduler()
    private var counter = 0
    private val guard = ClipboardGuard(clip, scheduler, newToken = { "t${++counter}" }).also { scheduler.guard = it }

    @Test
    fun `copia sensivel leva extra de sensivel e token`() {
        guard.copySensitive("Senha", "fict-123")
        assertEquals("fict-123", clip.text)
        assertTrue(clip.sensitive)
        assertEquals("t1", clip.token)
        assertEquals(SecureClipboard.CLEAR_AFTER_MILLIS, scheduler.due!!.second)
    }

    @Test
    fun `extras da descricao marcam sensivel em qualquer versao`() {
        val antigo = clipExtras(sensitive = true, token = "t1")
        assertEquals(true, antigo["android.content.extra.IS_SENSITIVE"])
        assertEquals("t1", antigo[CLIP_TOKEN_EXTRA])
        // Android 13+: a chave vem de ClipDescription.EXTRA_IS_SENSITIVE (mesmo valor).
        val novo = clipExtras(sensitive = true, token = "t1", isSensitiveKey = "android.content.extra.IS_SENSITIVE")
        assertEquals(true, novo[IS_SENSITIVE_EXTRA])
        // Cópia normal: nem sensível nem token.
        assertTrue(clipExtras(sensitive = false, token = null).isEmpty())
    }

    @Test
    fun `os extras nunca trazem o texto`() {
        guard.copySensitive("Senha", "fict-123")
        val extras = clipExtras(sensitive = true, token = clip.token)
        assertFalse(extras.values.any { it.toString().contains("fict-123") })
    }

    @Test
    fun `limpa aos 30 s e nao antes`() {
        guard.copySensitive("Senha", "fict-123")
        scheduler.advance(29_999)
        assertEquals("fict-123", clip.text)
        assertEquals(0, clip.clears)
        scheduler.advance(1)
        assertNull(clip.text)
        assertEquals(1, clip.clears)
        assertFalse(guard.hasPending())
    }

    @Test
    fun `nao limpa se o usuario copiou outra coisa`() {
        guard.copySensitive("Senha", "fict-123")
        scheduler.advance(10_000)
        clip.userCopies("texto do usuario")
        scheduler.advance(20_000)
        assertEquals("texto do usuario", clip.text)
        assertEquals(0, clip.clears)
    }

    @Test
    fun `troca vista em foco cancela a limpeza`() {
        guard.copySensitive("Senha", "fict-123")
        clip.userCopies("outra")
        guard.onClipMaybeChanged()
        assertNull(scheduler.due)
        assertFalse(guard.hasPending())
        // Mesmo sem foco depois, nada é apagado.
        clip.readable = false
        guard.onDeadline("t1")
        assertEquals("outra", clip.text)
    }

    @Test
    fun `aviso de troca com o proprio clip nao cancela`() {
        guard.copySensitive("Senha", "fict-123")
        guard.onClipMaybeChanged()
        assertTrue(guard.hasPending())
        scheduler.advance(30_000)
        assertNull(clip.text)
    }

    @Test
    fun `sem foco no prazo limpa sem conferir`() {
        guard.copySensitive("Senha", "fict-123")
        clip.readable = false
        scheduler.advance(30_000)
        assertEquals(1, clip.clears)
        assertNull(clip.text)
    }

    @Test
    fun `sem foco e politica conservadora nao limpa`() {
        val g = ClipboardGuard(clip, scheduler, { "x" }, clearWhenUnverifiable = false)
        scheduler.guard = g
        g.copySensitive("Senha", "fict-123")
        clip.readable = false
        scheduler.advance(30_000)
        assertEquals(0, clip.clears)
    }

    @Test
    fun `copia normal nao agenda e cancela a limpeza do segredo substituido`() {
        guard.copyPlain("Usuário", "fulano")
        assertFalse(clip.sensitive)
        assertNull(clip.token)
        assertNull(scheduler.due)

        guard.copySensitive("Senha", "fict-123")
        guard.copyPlain("Usuário", "fulano")
        assertNull(scheduler.due)
        clip.readable = false
        guard.onDeadline("t1") // alarme atrasado da cópia substituída
        assertEquals("fulano", clip.text)
        assertEquals(0, clip.clears)
    }

    @Test
    fun `segunda copia reinicia o prazo e o alarme antigo e ignorado`() {
        guard.copySensitive("Senha", "fict-1")
        scheduler.advance(20_000)
        guard.copySensitive("Código", "123456")
        guard.onDeadline("t1")
        assertEquals("123456", clip.text)
        scheduler.advance(29_999)
        assertEquals("123456", clip.text)
        scheduler.advance(1)
        assertNull(clip.text)
    }

    @Test
    fun `processo recriado pelo alarme limpa se ainda for o nosso`() {
        guard.copySensitive("Senha", "fict-123")
        // Processo novo: guarda sem estado, só o token do Intent.
        val novo = ClipboardGuard(clip, FakeScheduler(), { "n" })
        novo.onDeadline("t1")
        assertNull(clip.text)
    }

    @Test
    fun `processo recriado nao apaga o que o usuario copiou`() {
        guard.copySensitive("Senha", "fict-123")
        clip.userCopies("outra")
        val novo = ClipboardGuard(clip, FakeScheduler(), { "n" })
        novo.onDeadline("t1")
        assertEquals("outra", clip.text)
    }

    @Test
    fun `clearIfOurs limpa na hora a copia do app`() {
        guard.copySensitive("Senha", "fict-123")
        guard.clearIfOurs()
        assertNull(clip.text)
        assertNull(scheduler.due)
        assertFalse(guard.hasPending())
    }

    @Test
    fun `clearIfOurs nao mexe no que o usuario copiou nem na copia normal`() {
        guard.copySensitive("Senha", "fict-123")
        clip.userCopies("outra")
        guard.clearIfOurs()
        assertEquals("outra", clip.text)

        guard.copyPlain("URL", "https://exemplo.test")
        guard.clearIfOurs()
        assertEquals("https://exemplo.test", clip.text)
        assertEquals(0, clip.clears)
    }

    @Test
    fun `clearIfOurs reconhece copia de antes do processo atual`() {
        guard.copySensitive("Senha", "fict-123")
        val novo = ClipboardGuard(clip, FakeScheduler(), { "n" })
        novo.clearIfOurs()
        assertNull(clip.text)
    }

    @Test
    fun `toString nunca mostra o texto`() {
        guard.copySensitive("Senha", "fict-123")
        assertFalse(guard.toString().contains("fict-123"))
    }
}
