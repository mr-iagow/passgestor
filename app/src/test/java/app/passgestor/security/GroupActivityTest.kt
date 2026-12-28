package app.passgestor.security

import app.passgestor.fakes.TestActivityLog
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fase 6 (contrato 12.3) · Atividade de grupo: alvo GROUP, `GroupActivity.entry` (recusa ações de
 * outro alvo), `renameDetail`, `membersDetail`, saneamento (sem e-mail de alvo), JSON, CSV com
 * `tipo_alvo` = `grupo` e ida e volta no armazenamento cifrado. Também DELETE (usuário) e
 * FOLDER_DELETE. Dados fictícios.
 */
class GroupActivityTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val groupId = "5c1d2e3f-0000-4000-8000-00000000000a"
    private val groupActions = listOf(
        ActivityAction.GROUP_CREATE,
        ActivityAction.GROUP_RENAME,
        ActivityAction.GROUP_DELETE,
        ActivityAction.GROUP_MEMBERS,
    )
    private val activity = TestActivityLog { now }

    @After
    fun cleanup() = activity.delete()

    private fun group(
        action: ActivityAction = ActivityAction.GROUP_CREATE,
        name: String = "PG teste G6",
        detail: String = "",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        errorCode: String = "",
    ) = GroupActivity.entry(now, "Ana Souza", "ana@example.com", action, groupId, name, detail, outcome, errorCode)

    // ------------------------------------------------------------ ações e alvo

    @Test
    fun acoesDeGrupoComNomesFixos() {
        assertEquals(
            listOf("GROUP_CREATE", "GROUP_RENAME", "GROUP_DELETE", "GROUP_MEMBERS"),
            ActivityAction.entries.filter { it.target == ActivityTarget.GROUP }.map { it.name },
        )
        // Excluir usuário é alvo usuário; excluir pasta é alvo pasta.
        assertEquals(ActivityTarget.USER, ActivityAction.DELETE.target)
        assertEquals(ActivityTarget.FOLDER, ActivityAction.FOLDER_DELETE.target)
    }

    @Test
    fun entryRecusaAcaoQueNaoEDeGrupo() {
        val others = ActivityAction.entries.filter { it.target != ActivityTarget.GROUP }
        assertTrue(ActivityAction.DELETE in others && ActivityAction.FOLDER_DELETE in others)
        for (a in others) {
            try {
                group(action = a)
                throw AssertionError("aceitou $a")
            } catch (_: IllegalArgumentException) {
            }
        }
        for (a in groupActions) group(action = a) // não lança
    }

    @Test
    fun outrosConstrutoresRecusamAcaoDeGrupo() {
        for (a in groupActions) {
            try {
                FolderActivity.entry(now, "Ana Souza", "ana@example.com", a, "f1", "X", outcome = ActivityOutcome.SUCCESS)
                throw AssertionError("FolderActivity aceitou $a")
            } catch (_: IllegalArgumentException) {
            }
            try {
                ResourceActivity.entry(now, "Ana Souza", "ana@example.com", a, "r1", "X", outcome = ActivityOutcome.SUCCESS)
                throw AssertionError("ResourceActivity aceitou $a")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun entryMontaIdNomeSemEmail() {
        val e = group(
            action = ActivityAction.GROUP_RENAME,
            name = "PG teste G6b",
            detail = GroupActivity.renameDetail("PG teste G6", "PG teste G6b"),
            outcome = ActivityOutcome.FAILED,
            errorCode = "PERMISSION_DENIED",
        )
        assertEquals(now, e.at)
        assertEquals("Ana Souza", e.actorName)
        assertEquals("ana@example.com", e.actorEmail)
        assertEquals(ActivityAction.GROUP_RENAME, e.action)
        assertEquals(groupId, e.targetId)
        assertEquals("PG teste G6b", e.targetName)
        assertEquals("", e.targetEmail)
        assertEquals("PG teste G6 → PG teste G6b", e.detail)
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("PERMISSION_DENIED", e.errorCode)
        val d = GroupActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.GROUP_DELETE, groupId, "X", outcome = ActivityOutcome.SUCCESS)
        assertEquals("padrão: sem detalhe", "", d.detail)
        assertEquals("", d.errorCode)
    }

    // ------------------------------------------------------------ detalhes

    @Test
    fun renameDetailAntigoENovo() {
        assertEquals("PG teste G6 → PG teste G6b", GroupActivity.renameDetail("PG teste G6", "PG teste G6b"))
        assertEquals("pontas aparadas", "NOC → NOC 2", GroupActivity.renameDetail("  NOC ", " NOC 2  "))
        assertEquals("só maiúsculas", "noc → NOC", GroupActivity.renameDetail("noc", "NOC"))
    }

    @Test
    fun membersDetailNomesEPapel() {
        assertEquals(
            "+Ana Souza (membro); −Bruno Lima; Carla Dias → gerente",
            GroupActivity.membersDetail(
                listOf(
                    GroupActivity.MemberChange.Added("Ana Souza", manager = false),
                    GroupActivity.MemberChange.Removed("Bruno Lima"),
                    GroupActivity.MemberChange.Role("Carla Dias", manager = true),
                ),
            ),
        )
        assertEquals(
            "+Diego Rocha (gerente); Élisa Prado → membro",
            GroupActivity.membersDetail(
                listOf(
                    GroupActivity.MemberChange.Added(" Diego Rocha ", manager = true),
                    GroupActivity.MemberChange.Role("Élisa Prado  ", manager = false),
                ),
            ),
        )
        assertEquals("só a saída (desligar colaborador)", "−Bruno Lima", GroupActivity.membersDetail(listOf(GroupActivity.MemberChange.Removed("Bruno Lima"))))
        assertEquals("nada", "", GroupActivity.membersDetail(emptyList()))
    }

    @Test
    fun membersDetailNaoTemOutroCampoAlemDoNome() {
        // A API só recebe nome e papel: não há como passar e-mail nem id.
        val fields = listOf(
            GroupActivity.MemberChange.Added::class,
            GroupActivity.MemberChange.Removed::class,
            GroupActivity.MemberChange.Role::class,
        ).flatMap { k -> k.java.declaredFields.filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name } }.toSet()
        assertEquals(setOf("name", "manager"), fields)
    }

    // ------------------------------------------------------------ saneamento

    @Test
    fun sanitizeZeraEmailDeAlvoGrupo() {
        for (a in groupActions) {
            val manual = group(action = a).copy(targetEmail = "diego@example.com")
            assertEquals("$a", "", ActivityRules.sanitize(manual).targetEmail)
        }
        // Excluir pasta também sem e-mail; excluir usuário (alvo usuário) mantém o e-mail do alvo.
        val folder = FolderActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.FOLDER_DELETE, "f1", "PG teste del", "em Raiz", ActivityOutcome.SUCCESS)
        assertEquals("", ActivityRules.sanitize(folder.copy(targetEmail = "x@example.com")).targetEmail)
        val user = ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.DELETE, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, "")
        assertEquals("diego@example.com", ActivityRules.sanitize(user).targetEmail)
    }

    @Test
    fun sanitizeMantemDetalheDeGrupoECortaNome() {
        val members = group(action = ActivityAction.GROUP_MEMBERS, detail = "+Ana Souza (membro); −Bruno Lima")
        assertEquals("+Ana Souza (membro); −Bruno Lima", ActivityRules.sanitize(members).detail)
        val rename = group(action = ActivityAction.GROUP_RENAME, detail = "A → B")
        assertEquals("A → B", ActivityRules.sanitize(rename).detail)
        val s = ActivityRules.sanitize(group(name = "PG\u0000teste\u202EG6" + "x".repeat(1000), detail = "x\u0007"))
        assertEquals(ActivityRules.MAX_NAME_CHARS, s.targetName.length)
        assertTrue(s.targetName.startsWith("PG teste G6"))
        assertEquals("x ", s.detail)
        assertEquals("", ActivityRules.sanitize(group(errorCode = "texto livre do servidor")).errorCode)
        assertEquals("NO_MANAGER", ActivityRules.sanitize(group(errorCode = "NO_MANAGER")).errorCode)
        assertEquals("", ActivityRules.sanitize(group(name = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP")).targetName)
    }

    // ------------------------------------------------------------ JSON

    @Test
    fun serializeEParseIdaEVoltaDasAcoesNovas() {
        val entries = listOf(
            group(),
            group(action = ActivityAction.GROUP_RENAME, name = "PG teste G6b", detail = GroupActivity.renameDetail("PG teste G6", "PG teste G6b")),
            group(action = ActivityAction.GROUP_MEMBERS, detail = "+Bruno Lima (membro)", outcome = ActivityOutcome.BLOCKED, errorCode = "NO_MANAGER"),
            group(action = ActivityAction.GROUP_DELETE, outcome = ActivityOutcome.BLOCKED, errorCode = "DELETE_BLOCKED"),
            ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.DELETE, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, ""),
            FolderActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.FOLDER_DELETE, "f1", "PG teste del", "em Raiz", ActivityOutcome.FAILED, "NOT_EMPTY"),
        )
        val json = ActivityRules.serialize(entries)
        for (n in listOf("GROUP_CREATE", "GROUP_RENAME", "GROUP_MEMBERS", "GROUP_DELETE", "\"DELETE\"", "FOLDER_DELETE")) {
            assertTrue(n, json.contains(n))
        }
        assertEquals(entries, ActivityRules.parse(json))
    }

    @Test
    fun parseDeGrupoComEmailGravadoSaiSemEmail() {
        val json = """[{"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"GROUP_MEMBERS","targetId":"$groupId","targetName":"NOC","targetEmail":"bruno@example.com","detail":"−Bruno Lima","outcome":"SUCCESS","errorCode":""}]"""
        val e = ActivityRules.parse(json).single()
        assertEquals(ActivityAction.GROUP_MEMBERS, e.action)
        assertEquals("", e.targetEmail)
        assertEquals("−Bruno Lima", e.detail)
    }

    // ------------------------------------------------------------ CSV

    private fun csvLines(entries: List<ActivityEntry>): List<String> =
        String(ActivityCsv.encode(entries, ZoneId.of("UTC"), { it.action.name }, { it.name }), Charsets.UTF_8)
            .removePrefix("\uFEFF").removeSuffix("\r\n").split("\r\n")

    @Test
    fun csvComTipoAlvoGrupo() {
        for (a in groupActions) assertEquals("$a", "grupo", ActivityCsv.targetType(a))
        assertEquals("usuario", ActivityCsv.targetType(ActivityAction.DELETE))
        assertEquals("pasta", ActivityCsv.targetType(ActivityAction.FOLDER_DELETE))
        val lines = csvLines(
            listOf(
                group(),
                group(action = ActivityAction.GROUP_MEMBERS, detail = "+Ana Souza (membro); −Bruno Lima").copy(targetEmail = "vaza@example.com"),
            ).map(ActivityRules::sanitize),
        )
        assertEquals(ActivityCsv.HEADER, lines[0])
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;GROUP_CREATE;grupo;PG teste G6;;;SUCCESS", lines[1])
        // Detalhe começa com "+": proteção contra fórmula ("'") e aspas por causa do ";".
        assertEquals(
            "2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;GROUP_MEMBERS;grupo;PG teste G6;;\"'+Ana Souza (membro); −Bruno Lima\";SUCCESS",
            lines[2],
        )
        assertFalse(lines[2].contains("vaza@"))
    }

    @Test
    fun csvProtegeNomeDeGrupoQueComecaComFormula() {
        val lines = csvLines(listOf(ActivityRules.sanitize(group(name = "=1+1"))))
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;GROUP_CREATE;grupo;'=1+1;;;SUCCESS", lines[1])
    }

    // ------------------------------------------------------------ armazenamento cifrado

    @Test
    fun acoesDeGrupoVoltamDoDiscoCifrado() = runTest {
        val create = group(name = "PG teste G6")
        val members = group(action = ActivityAction.GROUP_MEMBERS, detail = "−Bruno Lima").copy(at = now.plusSeconds(1))
        activity.log.append(create)
        activity.log.append(members.copy(targetEmail = "bruno@example.com"))
        assertEquals(listOf(members, create), activity.log.list())
        val raw = activity.dir.walk().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }.joinToString()
        assertFalse("nome do grupo cifrado no disco", raw.contains("PG teste"))
        assertFalse(raw.contains("GROUP_"))
    }
}
