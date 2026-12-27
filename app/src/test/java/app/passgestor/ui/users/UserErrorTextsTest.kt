package app.passgestor.ui.users

import app.passgestor.R
import app.passgestor.fakes.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * C11, C12, F3-06/F3-07 e F3-09 item 5 · Textos usados por `UiError.message()`/`writeMessage()`
 * (o composable não roda na JVM; aqui se confere o texto de cada recurso que ele escolhe).
 */
class UserErrorTextsTest {

    @Test
    fun textosDoBacklog() {
        assertEquals("Modo somente leitura ligado. Ative em Ajustes > Permitir alterações.", TestStrings.get(R.string.users_error_read_only))
        assertEquals("Não é permitido alterar a própria conta pelo app.", TestStrings.get(R.string.users_error_self_action))
        assertEquals(
            "Bruno Lima é o último administrador ativo. Promova outro administrador antes.",
            TestStrings.get(R.string.users_error_last_admin, "Bruno Lima"),
        )
        assertEquals("Papel não existe mais no servidor. Atualize a lista.", TestStrings.get(R.string.users_error_unknown_role))
        assertEquals("Só dá para reenviar o convite a quem ainda não ativou a conta.", TestStrings.get(R.string.users_error_not_pending))
        assertEquals("O servidor não permite esta ação.", TestStrings.get(R.string.users_error_action_unavailable))
        assertEquals("O servidor não permite redefinir o MFA.", TestStrings.get(R.string.users_error_action_unavailable_mfa))
        assertEquals("O servidor não permite reenviar a ativação.", TestStrings.get(R.string.users_error_action_unavailable_resend))
        assertEquals(
            "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista.",
            TestStrings.get(R.string.users_error_no_response),
        )
    }
}
