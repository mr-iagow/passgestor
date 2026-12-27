package app.passgestor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Contrato 7.1 · `parseRoles` do GoPassboltGateway: JSON `[String]` de `Session.listRoles()`. */
class RolesParserTest {

    @Test
    fun listaSimples() {
        assertEquals(listOf("admin", "user"), parseRoles("""["admin","user"]"""))
    }

    @Test
    fun tiraGuestVaziosNulosERepetidos() {
        assertEquals(listOf("admin", "user", "operador"), parseRoles("""["admin"," user ",null,"","guest","user","operador"]"""))
    }

    @Test
    fun vazio() {
        assertEquals(emptyList<String>(), parseRoles("[]"))
        assertEquals(emptyList<String>(), parseRoles("""["guest"]"""))
    }

    @Test
    fun jsonInvalidoLanca() {
        assertThrows(Exception::class.java) { parseRoles("não é json") }
        assertThrows(Exception::class.java) { parseRoles("""{"roles":[]}""") }
    }
}
