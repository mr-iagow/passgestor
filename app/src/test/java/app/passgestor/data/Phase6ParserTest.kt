package app.passgestor.data

import app.passgestor.ui.users.DeleteReason
import app.passgestor.ui.users.deleteReasons
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fase 6 (contrato 12.1 e 12.2) · `data/Phase6.kt`: `parseDeleteCheck`, `parseGroupDeleteCheck`,
 * `groupMemberChangesJson`, `parseGroup`, contra o JSON exato que o núcleo devolve/aceita
 * (`core/users.go`, `core/phase6.go`, `core/phase6_test.go`), e os códigos novos em `classify`.
 * Dados fictícios.
 */
class Phase6ParserTest {

    // ------------------------------------------------------------ checkDelete

    @Test
    fun checkDeleteLiberadoNoFormatoDoNucleo() {
        val c = parseDeleteCheck("""{"deletable":true,"reasons":[],"groups":[],"resourceCount":0,"folderCount":0}""")
        assertEquals(DeleteCheck(true, emptySet()), c)
        assertTrue(deleteReasons(c).isEmpty())
    }

    @Test
    fun checkDeleteBloqueadoComTodosOsMotivos() {
        // Mesmo JSON que TestPhase6CheckDelete espera do núcleo.
        val c = parseDeleteCheck(
            """{"deletable":false,"reasons":["group_manager","resource_owner","folder_owner"],""" +
                """"groups":[{"id":"g-noc","name":"NOC"}],"resourceCount":3,"folderCount":1}""",
        )
        assertFalse(c.deletable)
        assertEquals(setOf(DeleteBlock.GROUP_MANAGER, DeleteBlock.RESOURCE_OWNER, DeleteBlock.FOLDER_OWNER), c.reasons)
        assertEquals(listOf(GroupRef("g-noc", "NOC")), c.groups)
        assertEquals(3, c.resourceCount)
        assertEquals(1, c.folderCount)
        assertEquals(
            listOf(DeleteReason.Groups(listOf("NOC")), DeleteReason.Resources(3), DeleteReason.Folders(1)),
            deleteReasons(c),
        )
    }

    @Test
    fun checkDeleteMotivoDesconhecidoEIgnorado() {
        val c = parseDeleteCheck("""{"deletable":false,"reasons":["group_manager","groups_to_delete","x"],"groups":[{"id":"g1","name":"A"}]}""")
        assertEquals(setOf(DeleteBlock.GROUP_MANAGER), c.reasons)
        assertEquals(0, c.resourceCount)
        assertEquals(0, c.folderCount)
    }

    @Test
    fun checkDeleteBloqueadoSemMotivoViraDesconhecido() {
        // Motivo ausente (sem "reasons", lista vazia ou só motivos desconhecidos) e bloqueado:
        // a tela mostra "sem motivo conhecido", nunca libera.
        for (json in listOf(
            """{"deletable":false}""",
            """{"deletable":false,"reasons":[]}""",
            """{"deletable":false,"reasons":null}""",
            """{"deletable":false,"reasons":["novo_motivo"]}""",
        )) {
            val c = parseDeleteCheck(json)
            assertFalse(json, c.deletable)
            assertTrue(json, c.reasons.isEmpty())
            assertEquals(json, listOf(DeleteReason.Unknown), deleteReasons(c))
        }
    }

    @Test
    fun checkDeleteSemDeletableNaoLibera() {
        // Campo ausente ou de outro tipo: o mais cauteloso (bloqueado).
        assertFalse(parseDeleteCheck("""{}""").deletable)
        assertFalse(parseDeleteCheck("""{"deletable":null}""").deletable)
        assertFalse(parseDeleteCheck("""{"deletable":"talvez"}""").deletable)
        assertEquals(listOf(DeleteReason.Unknown), deleteReasons(parseDeleteCheck("{}")))
    }

    @Test
    fun checkDeleteGruposSemIdSaemENomeSemCaracteresInvisiveis() {
        val c = parseDeleteCheck(
            """{"deletable":false,"reasons":["group_manager"],"groups":[""" +
                """{"id":"","name":"sem id"},{"name":"sem id 2"},{"id":null,"name":"nulo"},""" +
                """{"id":"g1","name":"Fin\u202Eanceiro\u0000"},{"id":"g2"}]}""",
        )
        assertEquals(listOf(GroupRef("g1", "Financeiro"), GroupRef("g2", "")), c.groups)
        // Grupo sem nome: o motivo continua (nomes vazios, a tela usa o texto sem nomes).
        assertEquals(DeleteReason.Groups(listOf("Financeiro", "")), deleteReasons(c).first())
    }

    @Test
    fun checkDeleteContagemSemMotivoAindaApareceNaTela() {
        // O núcleo sempre manda os dois juntos; se só a contagem vier, o motivo aparece mesmo assim.
        val c = parseDeleteCheck("""{"deletable":false,"reasons":[],"resourceCount":2}""")
        assertEquals(listOf(DeleteReason.Resources(2)), deleteReasons(c))
    }

    // ------------------------------------------------------------ simulateGroupDelete

    @Test
    fun grupoLiberadoNoFormatoDoNucleo() {
        val c = parseGroupDeleteCheck("""{"deletable":true,"reason":"","resourceCount":0,"folderCount":0}""")
        assertEquals(GroupDeleteCheck(true, 0, 0, null), c)
    }

    @Test
    fun grupoUnicoDonoETemAcesso() {
        assertEquals(
            GroupDeleteCheck(false, 3, 1, GroupDeleteBlock.SOLE_OWNER),
            parseGroupDeleteCheck("""{"deletable":false,"reason":"sole_owner","resourceCount":3,"folderCount":1}"""),
        )
        assertEquals(
            GroupDeleteCheck(false, 2, 0, GroupDeleteBlock.HAS_ACCESS),
            parseGroupDeleteCheck("""{"deletable":false,"reason":"has_access","resourceCount":2,"folderCount":0}"""),
        )
    }

    @Test
    fun grupoBloqueadoSemMotivoViraTemAcesso() {
        // Motivo ausente, vazio, nulo ou desconhecido com bloqueio: HAS_ACCESS (o mais cauteloso).
        for (json in listOf(
            """{"deletable":false}""",
            """{"deletable":false,"reason":""}""",
            """{"deletable":false,"reason":null}""",
            """{"deletable":false,"reason":"motivo_novo","resourceCount":4}""",
            """{}""",
            """{"deletable":"sim","reason":""}""",
        )) {
            val c = parseGroupDeleteCheck(json)
            assertFalse(json, c.deletable)
            assertEquals(json, GroupDeleteBlock.HAS_ACCESS, c.reason)
        }
        assertEquals(4, parseGroupDeleteCheck("""{"deletable":false,"reason":"motivo_novo","resourceCount":4}""").resourceCount)
    }

    @Test
    fun grupoLiberadoIgnoraMotivo() {
        // Liberado não tem motivo, mesmo que venha algum.
        assertNull(parseGroupDeleteCheck("""{"deletable":true,"reason":"has_access"}""").reason)
    }

    // ------------------------------------------------------------ updateGroupMembers

    @Test
    fun mudancasDeMembrosNullESair() {
        val json = groupMemberChangesJson(
            listOf(
                GroupMemberChange("u1", true),
                GroupMemberChange("u2", false),
                GroupMemberChange("u3", null),
            ),
        )
        // Formato que `parseMemberChanges` (core/phase6.go) aceita: "manager" sempre presente;
        // null literal = sair (chave ausente seria INVALID_INPUT no núcleo).
        assertTrue(json, json.replace(" ", "").contains(""""manager":null"""))
        val a = JSONArray(json)
        assertEquals(3, a.length())
        val leave = a.getJSONObject(2)
        assertTrue("chave presente", leave.has("manager"))
        assertTrue("valor null JSON", leave.isNull("manager"))
        assertFalse("não é a string \"null\"", json.contains("\"null\""))
        assertEquals(true, a.getJSONObject(0).get("manager"))
        assertEquals(false, a.getJSONObject(1).get("manager"))
    }

    @Test
    fun mudancasVaziaEOrdemPreservada() {
        assertEquals("[]", groupMemberChangesJson(emptyList()))
        val ids = (1..5).map { "u$it" }
        val a = JSONArray(groupMemberChangesJson(ids.map { GroupMemberChange(it, null) }))
        assertEquals(ids, List(a.length()) { a.getJSONObject(it).getString("userId") })
    }

    @Test
    fun mudancasEscapamTexto() {
        // Id nunca deveria ter aspas, mas o JSON continua válido e o valor volta igual.
        val odd = "u\"1\\x"
        val a = JSONArray(groupMemberChangesJson(listOf(GroupMemberChange(odd, false))))
        assertEquals(odd, a.getJSONObject(0).getString("userId"))
        assertEquals(setOf("userId", "manager"), a.getJSONObject(0).keys().asSequence().toSet())
    }

    // ------------------------------------------------------------ parseGroup

    @Test
    fun parseGroupNoFormatoDoNucleo() {
        val g = parseGroup("""{"id":"g-novo","name":"PG teste G6","members":[{"userId":"id-ana","manager":true},{"userId":"id-bruno","manager":false}]}""")
        assertEquals(Group("g-novo", "PG teste G6", listOf(GroupMember("id-ana", true), GroupMember("id-bruno", false))), g)
        assertEquals(1, g.managerCount)
        assertEquals(Group("g1", "", emptyList()), parseGroup("""{"id":"g1","members":[]}"""))
    }

    @Test(expected = org.json.JSONException::class)
    fun parseGroupRecusaLista() {
        // Lista em vez de objeto: erro (nunca "um grupo qualquer").
        parseGroup("""[{"id":"g1"},{"id":"g2"}]""")
    }

    // ------------------------------------------------------------ códigos novos

    @Test
    fun codigosDaFase6NoClassify() {
        for ((code, kind) in mapOf(
            "DELETE_BLOCKED" to ErrorKind.DELETE_BLOCKED,
            "NO_MANAGER" to ErrorKind.NO_MANAGER,
            "NOT_EMPTY" to ErrorKind.NOT_EMPTY,
            "CONFIRMATION_MISMATCH" to ErrorKind.CONFIRMATION_MISMATCH,
            "RESOURCE_GONE" to ErrorKind.RESOURCE_GONE,
            "PERMISSION_DENIED" to ErrorKind.PERMISSION_DENIED,
        )) {
            val e = classify(Exception("$code: texto fixo do núcleo"))
            assertEquals(code, kind, e.kind)
            assertEquals(code, "texto fixo do núcleo", e.detail)
        }
        // Texto de has_access do contrato (12.1) com dois-pontos no meio: só o primeiro separa.
        val e = classify(Exception("DELETE_BLOCKED: o grupo ainda tem acesso a senhas ou pastas; tire o compartilhamento na web antes (senão elas seriam apagadas junto)"))
        assertEquals(ErrorKind.DELETE_BLOCKED, e.kind)
        assertTrue(e.detail.startsWith("o grupo ainda tem acesso"))
    }
}
