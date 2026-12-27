package app.passgestor.data

import app.passgestor.ui.passwords.isOpenableUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Revisão da Fase 4, B5: texto de outros usuários sem caracteres que disfarçam o que se vê. */
class ResourceParseTest {

    private val rlo = "\u202E"
    private val zwsp = "\u200B"

    @Test
    fun nomeUsuarioUrlEPastaSemBidiNemLarguraZero() {
        val json = """[{"id":"r1","name":"Ban${zwsp}co$rlo","username":"ana\u2028x",
            "uris":["https://exemplo.test/${rlo}gpj.exe"],"description":"linha 1\nlinha$zwsp 2"}]"""
        val r = parseResources(json).single()
        assertEquals("Banco", r.name)
        assertEquals("anax", r.username)
        assertEquals(listOf("https://exemplo.test/gpj.exe"), r.uris)
        assertEquals("linha 1\nlinha 2", r.description)

        val f = parseFolders("""[{"id":"f1","name":"Pa${rlo}sta"}]""").single()
        assertEquals("Pasta", f.name)

        val p = parsePermissions("""[{"kind":"user","id":"u1","name":"Jo${zwsp}ão","email":"j@x.test$rlo","level":"read"}]""").single()
        assertEquals("João", p.name)
        assertEquals("j@x.test", p.email)
    }

    @Test
    fun segredoNaoESaneado() {
        val s = parseSecret("""{"password":"a${zwsp}b","description":"","customFields":[{"name":"PI${zwsp}N","value":"1${rlo}2"}]}""")
        assertEquals("a${zwsp}b", s.password)
        assertEquals("PIN", s.customFields.single().name)
        assertEquals("1${rlo}2", s.customFields.single().value)
    }

    @Test
    fun textoNormalPassaIntacto() {
        assertEquals("Conta 👍🏽 São Paulo\tok", displaySafe("Conta 👍🏽 São Paulo\tok"))
    }

    @Test
    fun urlComCaractereInvisivelNaoAbre() {
        assertTrue(isOpenableUrl("https://exemplo.test/a"))
        assertFalse(isOpenableUrl("https://exemplo.test/${rlo}a"))
        assertFalse(isOpenableUrl("https://exem${zwsp}plo.test"))
        assertFalse(isOpenableUrl("javascript:alert(1)"))
    }
}
