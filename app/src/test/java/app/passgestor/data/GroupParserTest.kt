package app.passgestor.data

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `parseGroups` contra o JSON de `Session.listGroups()` (docs/CONTRATO.md, 5.2). */
class GroupParserTest {

    @Test
    fun listaVazia() {
        assertEquals(emptyList<Group>(), parseGroups("[]"))
    }

    @Test
    fun grupoComMembrosEGerentes() {
        val json = """
            [{"id":"g1","name":"Financeiro","members":[
                {"userId":"u1","manager":true},
                {"userId":"u2","manager":false},
                {"userId":"u3","manager":true}
            ]},
             {"id":"g2","name":"TI","members":[{"userId":"u2","manager":false}]}]
        """.trimIndent()
        val groups = parseGroups(json)
        assertEquals(2, groups.size)
        val fin = groups[0]
        assertEquals("g1", fin.id)
        assertEquals("Financeiro", fin.name)
        assertEquals(
            listOf(GroupMember("u1", true), GroupMember("u2", false), GroupMember("u3", true)),
            fin.members,
        )
        assertEquals(2, fin.managerCount)
        assertEquals(0, groups[1].managerCount)
        assertEquals(listOf("g1", "g2"), groups.map { it.id }) // ordem preservada
    }

    @Test
    fun grupoSemMembros() {
        val g = parseGroups("""[{"id":"g1","name":"Vazio","members":[]}]""").single()
        assertTrue(g.members.isEmpty())
        assertEquals(0, g.managerCount)
    }

    @Test
    fun camposFaltandoViramPadrao() {
        // Sem "members", sem "name", sem "id".
        val groups = parseGroups("""[{"id":"g1"},{"name":"Só nome"},{}]""")
        assertEquals(3, groups.size)
        assertEquals(Group("g1", "", emptyList()), groups[0])
        assertEquals(Group("", "Só nome", emptyList()), groups[1])
        assertEquals(Group("", "", emptyList()), groups[2])
    }

    @Test
    fun membroSemManagerNaoEhGerente() {
        val g = parseGroups("""[{"id":"g1","name":"A","members":[{"userId":"u1"},{"manager":true}]}]""").single()
        assertEquals(GroupMember("u1", false), g.members[0])
        assertEquals(GroupMember("", true), g.members[1])
        assertFalse(g.members[0].manager)
    }

    @Test
    fun membersNuloViraListaVazia() {
        val g = parseGroups("""[{"id":"g1","name":"A","members":null}]""").single()
        assertTrue(g.members.isEmpty())
    }

    @Test
    fun acentosNoNome() {
        val g = parseGroups("""[{"id":"g1","name":"Administração · Jurídico","members":[]}]""").single()
        assertEquals("Administração · Jurídico", g.name)
    }

    @Test(expected = JSONException::class)
    fun jsonMalformadoLanca() {
        parseGroups("{nao é lista")
    }
}
