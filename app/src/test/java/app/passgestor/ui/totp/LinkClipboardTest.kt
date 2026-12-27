package app.passgestor.ui.totp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** REVISAO-FASE5 B4 · "Colar link" limpa a área de transferência só depois de um TOTP válido. Segredo fictício. */
class LinkClipboardTest {

    private val secret = "JBSWY3DPEHPK3PXP" // exemplo público

    private class FakeClipboard(var clip: LinkClipboard.ReadClip?) : LinkClipboard {
        val cleared = mutableListOf<LinkClipboard.ReadClip>()
        override fun read() = clip
        override fun clearIfSame(read: LinkClipboard.ReadClip) {
            cleared += read
        }
    }

    private fun state() = TotpEditorState(current = null, canRemove = false, required = true)

    @Test
    fun linkTotpValidoPreencheELimpa() {
        val clip = LinkClipboard.ReadClip("otpauth://totp/Acme:ana@example.com?secret=$secret&issuer=Acme", 7)
        val cb = FakeClipboard(clip)
        val s = state()
        assertTrue(pasteLink(s, cb) is TotpLinkResult.Applied)
        assertEquals(secret, s.secret.text.toString())
        assertEquals(listOf(clip), cb.cleared)
    }

    @Test
    fun hotpInvalidoOuOutroTextoNaoLimpam() {
        for (text in listOf("otpauth://hotp/X?secret=$secret", "otpauth://totp/X?issuer=Y", "texto qualquer")) {
            val cb = FakeClipboard(LinkClipboard.ReadClip(text, 1))
            pasteLink(state(), cb)
            assertTrue(text, cb.cleared.isEmpty())
        }
    }

    @Test
    fun vazioAvisaENaoLimpa() {
        val cb = FakeClipboard(null)
        val s = state()
        assertNull(pasteLink(s, cb))
        assertEquals(TotpMessage.CLIPBOARD_EMPTY, s.message)
        assertTrue(cb.cleared.isEmpty())
    }

    @Test
    fun toStringNaoMostraOLink() {
        assertTrue(!LinkClipboard.ReadClip("otpauth://totp/X?secret=$secret", 1).toString().contains(secret))
    }
}
