package app.passgestor.ui.main

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.GroupDeleteBlock
import app.passgestor.data.GroupMemberChange
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.UiError
import app.passgestor.ui.main.GroupHarness.Companion.ana
import app.passgestor.ui.main.GroupHarness.Companion.bruno
import app.passgestor.ui.main.GroupHarness.Companion.carla
import app.passgestor.ui.main.GroupHarness.Companion.diego
import app.passgestor.ui.main.GroupHarness.Companion.elisa
import app.passgestor.ui.main.GroupHarness.Companion.users
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras das escritas de grupo (contrato 12.5), sem Android. Só dados fictícios. */
class GroupWritesRulesTest {

    private val noc = group("NOC", member("id-ana", true), member("id-bruno"), id = "g-noc")
    private val suporte = group("Suporte N2", member("id-carla", true), id = "g-sup")
    private val groups = listOf(noc, suporte)

    // ------------------------------------------------------------ nome

    @Test
    fun validacaoDoNomeIgualANucleo() {
        assertEquals(GroupNameIssue.REQUIRED, validateGroupName("   ", groups))
        assertEquals(GroupNameIssue.TOO_LONG, validateGroupName("a".repeat(GROUP_NAME_MAX + 1), groups))
        assertNull("255 runas pode", validateGroupName("a".repeat(GROUP_NAME_MAX), groups))
        // Emoji conta como uma runa (2 chars UTF-16), como no núcleo.
        assertNull(validateGroupName("\uD83D\uDE00".repeat(GROUP_NAME_MAX), groups))
        assertEquals(GroupNameIssue.CONTROL, validateGroupName("Grupo\u0007novo", groups))
        assertEquals(GroupNameIssue.CONTROL, validateGroupName("Grupo\nnovo", groups))
        assertNull(validateGroupName("  PG teste  ", groups))
    }

    @Test
    fun nomeRepetidoSemDiferenciarMaiusculas() {
        assertEquals(GroupNameIssue.DUPLICATE, validateGroupName(" noc ", groups))
        assertEquals(GroupNameIssue.DUPLICATE, validateGroupName("SUPORTE N2", groups))
        assertNull("renomear: o próprio grupo não conta", validateGroupName("noc", groups, selfId = "g-noc"))
        assertEquals(GroupNameIssue.DUPLICATE, validateGroupName("suporte n2", groups, selfId = "g-noc"))
        assertNull("lista ainda não veio: o núcleo confere", validateGroupName("NOC", null))
    }

    @Test
    fun textosDoNomeEmPtBr() {
        assertEquals("Já existe um grupo com esse nome.", TestStrings.get(groupIssueRes(GroupNameIssue.DUPLICATE)))
        assertEquals("Digite o nome do grupo.", TestStrings.get(groupIssueRes(GroupNameIssue.REQUIRED)))
        assertEquals("Use no máximo 255 caracteres.", TestStrings.get(groupIssueRes(GroupNameIssue.TOO_LONG), GROUP_NAME_MAX))
    }

    @Test
    fun confirmacaoDeExclusaoPeloNome() {
        assertTrue(groupDeleteConfirmMatches(" noc ", "NOC"))
        assertTrue(groupDeleteConfirmMatches("NOC", " NOC "))
        assertFalse(groupDeleteConfirmMatches("NO", "NOC"))
        assertFalse(groupDeleteConfirmMatches("", ""))
        assertFalse(groupDeleteConfirmMatches("   ", "NOC"))
    }

    // ------------------------------------------------------------ resultado e textos

    @Test
    fun resultadoNaAtividade() {
        assertEquals(ActivityOutcome.SUCCESS, groupOutcomeOf(null))
        assertEquals(ActivityOutcome.BLOCKED, groupOutcomeOf(ErrorKind.DELETE_BLOCKED))
        assertEquals(ActivityOutcome.BLOCKED, groupOutcomeOf(ErrorKind.NO_MANAGER))
        assertEquals(ActivityOutcome.NO_RESPONSE, groupOutcomeOf(ErrorKind.UNREACHABLE))
        assertEquals(ActivityOutcome.FAILED, groupOutcomeOf(ErrorKind.PERMISSION_DENIED))
        assertEquals(ActivityOutcome.FAILED, groupOutcomeOf(ErrorKind.INVALID_INPUT))
    }

    @Test
    fun textosDeErro() {
        assertEquals(
            "Só um gerente do grupo com acesso às senhas dele pode adicionar membros.",
            TestStrings.get(groupErrorRes(UiError(ErrorKind.PERMISSION_DENIED), withAdditions = true)!!),
        )
        assertEquals(R.string.main_group_permission_denied, groupErrorRes(UiError(ErrorKind.PERMISSION_DENIED)))
        assertTrue(TestStrings.get(groupErrorRes(UiError(ErrorKind.UNREACHABLE))!!).contains("pode ou não ter sido feita"))
        assertEquals(R.string.main_group_gone, groupErrorRes(UiError(ErrorKind.RESOURCE_GONE)))
        assertNull("genérico (texto do servidor)", groupErrorRes(UiError(ErrorKind.INVALID_INPUT, "nome repetido")))
        assertEquals("Grupo criado.", TestStrings.get(groupDoneRes(GroupWrite.CREATE)))
        assertEquals("Grupo excluído.", TestStrings.get(groupDoneRes(GroupWrite.DELETE)))
    }

    @Test
    fun textosDeBloqueioDaExclusaoPorMotivo() {
        assertEquals(GroupBlockedText.BOTH, groupBlockedTextKind(3, 1))
        assertEquals(GroupBlockedText.ONE, groupBlockedTextKind(0, 2))
        assertEquals(GroupBlockedText.GENERIC, groupBlockedTextKind(0, 0))
        assertEquals(
            "O grupo é o único dono de 3 senhas e 1 pasta. Transfira na web antes. Nada foi excluído.",
            TestStrings.get(groupBlockedRes(GroupDeleteBlock.SOLE_OWNER, GroupBlockedText.BOTH), "3 senhas", "1 pasta"),
        )
        assertEquals(
            "O grupo ainda tem acesso a 2 senhas e 1 pasta. Tire o compartilhamento na web antes: " +
                "excluir o grupo apagaria junto as que só ele acessa. Nada foi excluído.",
            TestStrings.get(groupBlockedRes(GroupDeleteBlock.HAS_ACCESS, GroupBlockedText.BOTH), "2 senhas", "1 pasta"),
        )
        assertEquals(
            "sem motivo: o mais cauteloso",
            R.string.main_group_delete_access_one,
            groupBlockedRes(null, GroupBlockedText.ONE),
        )
        assertEquals(R.string.main_group_delete_blocked_generic, groupBlockedRes(GroupDeleteBlock.SOLE_OWNER, GroupBlockedText.GENERIC))
        assertEquals(R.string.main_group_delete_access_generic, groupBlockedRes(GroupDeleteBlock.HAS_ACCESS, GroupBlockedText.GENERIC))
    }

    // ------------------------------------------------------------ membros

    @Test
    fun mudancasSoDasLinhasAlteradas() {
        val rows = memberEdits(noc.members) + MemberEdit("id-diego", null, false)
        val edited = rows.map {
            when (it.userId) {
                "id-bruno" -> it.copy(current = true)
                "id-ana" -> it.copy(current = null)
                else -> it
            }
        }
        assertEquals(
            listOf(
                GroupMemberChange("id-ana", null),
                GroupMemberChange("id-bruno", true),
                GroupMemberChange("id-diego", false),
            ),
            memberChanges(edited),
        )
        assertTrue(memberChanges(memberEdits(noc.members)).isEmpty())
    }

    @Test
    fun semGerenteNoResultado() {
        val rows = memberEdits(noc.members)
        assertTrue(hasManager(rows))
        assertFalse(hasManager(rows.map { if (it.userId == "id-ana") it.copy(current = false) else it }))
        assertFalse(hasManager(rows.map { if (it.userId == "id-ana") it.copy(current = null) else it }))
        assertFalse(hasManager(emptyList()))
    }

    @Test
    fun candidatosSoAtivosForaDoGrupo() {
        val rows = memberEdits(noc.members) // Ana e Bruno
        assertEquals(listOf(carla, diego, elisa), memberCandidates(users, rows, ""))
        // Quem está saindo continua nas linhas (volta por "Desfazer"), não aparece na busca.
        val leaving = rows.map { if (it.userId == "id-bruno") it.copy(current = null) else it }
        assertFalse(memberCandidates(users, leaving, "").contains(bruno))
        // Busca sem acento por nome e por e-mail.
        assertEquals(listOf(elisa), memberCandidates(users, rows, "elisa"))
        assertEquals(listOf(diego), memberCandidates(users, rows, " DIEGO@ "))
        assertTrue("pendente e suspenso não entram", memberCandidates(users, rows, "p").none { it.id == "id-pend" || it.id == "id-susp" })
    }

    @Test
    fun resumoEDetalheDaAtividade() {
        val rows = listOf(
            MemberEdit("id-ana", true, true),
            MemberEdit("id-bruno", false, null),
            MemberEdit("id-carla", false, true),
            MemberEdit("id-diego", null, false),
        )
        val s = membersSummary(rows)
        assertEquals(listOf("id-diego"), s.added.map { it.userId })
        assertEquals(listOf("id-bruno"), s.removed.map { it.userId })
        assertEquals(listOf("id-carla"), s.roleChanged.map { it.userId })
        assertFalse(s.isEmpty)
        val byId = users.associateBy { it.id }
        val detail = membersActivityDetail(rows, byId)
        assertEquals("+Diego Rocha (membro); −Bruno Lima; Carla Dias → gerente", detail)
        assertFalse("nunca e-mail", detail.contains("@"))
        assertEquals("desconhecido: começo do id", "id-desco", memberName("id-desconhecido", byId))
        assertEquals("Ana Souza", memberName(ana.id, byId))
    }

    @Test
    fun ordemDaTela() {
        val rows = listOf(
            MemberEdit("id-diego", null, false),
            MemberEdit("id-bruno", false, false),
            MemberEdit("id-carla", false, true),
            MemberEdit("id-ana", true, true),
        )
        assertEquals(
            listOf("id-ana", "id-carla", "id-bruno", "id-diego"),
            sortedMemberEdits(rows, users.associateBy { it.id }).map { it.userId },
        )
    }
}
