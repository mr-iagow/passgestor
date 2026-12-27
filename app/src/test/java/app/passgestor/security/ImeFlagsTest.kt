package app.passgestor.security

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C24 e revisão da Fase 5 (B5) · Flags do teclado do campo secreto, em todos os modos. */
class ImeFlagsTest {

    private val text = InputType.TYPE_CLASS_TEXT
    private val password = text or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val multi = InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val noSuggest = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    @Test
    fun umaLinhaSenhaGanhaSemSugestoes() {
        assertEquals(password or noSuggest, ImeFlags.inputType(password, secret = true))
    }

    @Test
    fun notasMantemQuebraDeLinha() {
        // Notas com tipo senha (padrão) e com KeyboardType.Text: MULTI_LINE continua.
        for (base in listOf(password or multi, text or multi)) {
            val r = ImeFlags.inputType(base, secret = true)
            assertEquals(base or noSuggest, r)
            assertTrue(r and multi != 0)
        }
        // IME_FLAG_NO_ENTER_ACTION (Enter = nova linha) fica junto com a flag de aprendizado.
        val ime = ImeFlags.imeOptions(EditorInfo.IME_FLAG_NO_ENTER_ACTION)
        assertEquals(EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, ime)
    }

    @Test
    fun tiraAutocorrecao() {
        val r = ImeFlags.inputType(text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE, secret = true)
        assertEquals(text or noSuggest, r)
    }

    @Test
    fun outrasClassesECamposComunsIntocados() {
        val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        assertEquals(number, ImeFlags.inputType(number, secret = true))
        assertEquals(text or multi, ImeFlags.inputType(text or multi, secret = false))
        assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, ImeFlags.imeOptions(0))
    }
}
