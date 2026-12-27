package app.passgestor.data

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `parseUsers` contra o JSON de `Session.listUsers()` (docs/CONTRATO.md, seção 2). */
class UserParserTest {

    private fun user(
        role: String = "user",
        firstName: String = "Ana",
        lastName: String = "Souza",
        email: String = "ana@example.com",
    ) = User(
        id = "u1", email = email, firstName = firstName, lastName = lastName,
        role = role, status = UserStatus.ACTIVE, lastLogin = "",
    )

    @Test
    fun listaVazia() {
        assertEquals(emptyList<User>(), parseUsers("[]"))
    }

    @Test
    fun objetoCompletoDoContrato() {
        val json = """
            [{"id":"0f1e2d3c-0000-4000-8000-000000000001","email":"ana@example.com",
              "firstName":"Ana","lastName":"Souza","role":"admin","status":"active",
              "lastLogin":"2026-12-26T17:40:00+00:00"}]
        """.trimIndent()
        val expected = User(
            id = "0f1e2d3c-0000-4000-8000-000000000001",
            email = "ana@example.com",
            firstName = "Ana",
            lastName = "Souza",
            role = "admin",
            status = UserStatus.ACTIVE,
            lastLogin = "2026-12-26T17:40:00+00:00",
        )
        assertEquals(listOf(expected), parseUsers(json))
    }

    @Test
    fun statusConhecidos() {
        val json = """
            [{"id":"1","status":"active"},
             {"id":"2","status":"pending"},
             {"id":"3","status":"suspended"}]
        """.trimIndent()
        assertEquals(
            listOf(UserStatus.ACTIVE, UserStatus.PENDING, UserStatus.SUSPENDED),
            parseUsers(json).map { it.status },
        )
    }

    /** Comportamento atual: status desconhecido ou ausente vira ACTIVE. O núcleo só emite os três. */
    @Test
    fun statusDesconhecidoOuAusenteViraAtivo() {
        val json = """
            [{"id":"1","status":"deleted"},
             {"id":"2","status":""},
             {"id":"3"},
             {"id":"4","status":"SUSPENDED"}]
        """.trimIndent()
        assertEquals(List(4) { UserStatus.ACTIVE }, parseUsers(json).map { it.status })
    }

    @Test
    fun camposFaltandoFicamVazios() {
        val u = parseUsers("""[{}]""").single()
        assertEquals("", u.id)
        assertEquals("", u.email)
        assertEquals("", u.firstName)
        assertEquals("", u.lastName)
        assertEquals("", u.role)
        assertEquals("", u.lastLogin)
        assertEquals(UserStatus.ACTIVE, u.status)
        assertFalse(u.isAdmin)
    }

    @Test
    fun camposExtrasSaoIgnorados() {
        val u = parseUsers("""[{"id":"1","email":"x@example.com","gpgkey":{"armored":"..."},"extra":42}]""").single()
        assertEquals("1", u.id)
        assertEquals("x@example.com", u.email)
    }

    @Test
    fun preservaOrdemEQuantidade() {
        val json = (1..50).joinToString(",", "[", "]") { """{"id":"$it","email":"u$it@example.com"}""" }
        val list = parseUsers(json)
        assertEquals(50, list.size)
        assertEquals((1..50).map { "$it" }, list.map { it.id })
    }

    @Test
    fun fullName() {
        assertEquals("Ana Souza", user().fullName)
        assertEquals("Ana", user(lastName = "").fullName)
        assertEquals("Souza", user(firstName = "").fullName)
        assertEquals("ana@example.com", user(firstName = "", lastName = "").fullName)
        assertEquals("ana@example.com", user(firstName = " ", lastName = "  ").fullName)
    }

    @Test
    fun fullNameDoJsonSemNomeCaiNoEmail() {
        val u = parseUsers("""[{"id":"1","email":"semnome@example.com","status":"pending"}]""").single()
        assertEquals("semnome@example.com", u.fullName)
    }

    @Test
    fun isAdmin() {
        assertTrue(user(role = "admin").isAdmin)
        assertFalse(user(role = "user").isAdmin)
        assertFalse(user(role = "").isAdmin)
        assertFalse(user(role = "Admin").isAdmin)
        assertFalse(user(role = "admin-local").isAdmin) // papel personalizado
    }

    @Test(expected = JSONException::class)
    fun jsonInvalidoLanca() {
        parseUsers("não é json")
    }

    @Test(expected = JSONException::class)
    fun objetoEmVezDeListaLanca() {
        parseUsers("""{"id":"1"}""")
    }
}
