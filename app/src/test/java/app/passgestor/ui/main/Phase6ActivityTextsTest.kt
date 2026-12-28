package app.passgestor.ui.main

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityCsv
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.FolderActivity
import app.passgestor.security.GroupActivity
import app.passgestor.ui.users.outcomeOf
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Fase 6 (contrato 12.3; aceite item 9) · Textos da aba Atividade e do CSV para as ações novas
 * ("Usuário excluído", "Grupo criado/renomeado/excluído", "Membros alterados", "Pasta excluída") e
 * os motivos por código, com o contexto de grupo e de pasta. Conferidos contra `strings_main.xml`.
 * Dados fictícios.
 */
class Phase6ActivityTextsTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")

    private fun group(
        action: ActivityAction,
        name: String = "PG teste G6",
        detail: String = "",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        code: String = "",
    ) = GroupActivity.entry(now, "Ana Souza", "ana@example.com", action, "g-1", name, detail, outcome, code)

    private fun userDelete(outcome: ActivityOutcome = ActivityOutcome.SUCCESS, code: String = "") =
        ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.DELETE, "u-1", "Diego Rocha", "diego@example.com", "", outcome, code)

    private fun folderDelete(outcome: ActivityOutcome = ActivityOutcome.SUCCESS, code: String = "") =
        FolderActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.FOLDER_DELETE, "f-1", "PG teste del", "em Raiz", outcome, code)

    private fun text(e: ActivityEntry): String = activityActionText(e).let { TestStrings.get(it.id, *it.args.toTypedArray()) }
    private fun reason(e: ActivityEntry): String? = activityReasonText(e)?.let { TestStrings.get(it) }

    // ------------------------------------------------------------ texto da ação

    @Test
    fun textosDasAcoesNovas() {
        assertEquals("Usuário excluído: Diego Rocha", text(userDelete()))
        assertEquals("Grupo criado: PG teste G6", text(group(ActivityAction.GROUP_CREATE)))
        assertEquals(
            "Grupo renomeado: PG teste G6b",
            text(group(ActivityAction.GROUP_RENAME, "PG teste G6b", GroupActivity.renameDetail("PG teste G6", "PG teste G6b"))),
        )
        assertEquals("Grupo excluído: PG teste G6b", text(group(ActivityAction.GROUP_DELETE, "PG teste G6b")))
        assertEquals("Membros alterados: NOC", text(group(ActivityAction.GROUP_MEMBERS, "NOC", "−Bruno Lima")))
        assertEquals("Pasta excluída: PG teste del", text(folderDelete()))
    }

    @Test
    fun renomearGrupoComSetaNaoViraMovida() {
        assertEquals("Grupo renomeado: NOC 2", text(group(ActivityAction.GROUP_RENAME, "NOC 2", "NOC → NOC 2")))
    }

    @Test
    fun grupoSemNomeCaiNoIdENuncaNoEmail() {
        // Falha ao criar: id vazio, nome digitado; sem nada, início do id. Nunca o e-mail de quem fez.
        assertEquals("Grupo criado: g-1", text(group(ActivityAction.GROUP_CREATE, " ")))
        assertFalse(text(group(ActivityAction.GROUP_MEMBERS, "")).contains("@"))
    }

    // ------------------------------------------------------------ resultado

    @Test
    fun resultadoDasTravasNovas() {
        // Usuário (excluir, desligar) e grupo: exclusão bloqueada e grupo sem gerente são "Bloqueada".
        for (k in listOf(ErrorKind.DELETE_BLOCKED, ErrorKind.NO_MANAGER, ErrorKind.SELF_ACTION)) {
            assertEquals("$k", ActivityOutcome.BLOCKED, outcomeOf(k))
            assertEquals("$k", ActivityOutcome.BLOCKED, groupOutcomeOf(k))
        }
        assertEquals(ActivityOutcome.FAILED, outcomeOf(ErrorKind.CONFIRMATION_MISMATCH))
        assertEquals(ActivityOutcome.FAILED, outcomeOf(ErrorKind.NOT_EMPTY))
        assertEquals(ActivityOutcome.NO_RESPONSE, outcomeOf(ErrorKind.UNREACHABLE))
        assertEquals("Bloqueada", TestStrings.get(activityOutcomeText(ActivityOutcome.BLOCKED)))
    }

    // ------------------------------------------------------------ motivo

    @Test
    fun motivosDeGrupo() {
        fun r(code: String, o: ActivityOutcome = ActivityOutcome.FAILED, a: ActivityAction = ActivityAction.GROUP_MEMBERS) =
            reason(group(a, outcome = o, code = code))
        assertEquals("sem permissão no grupo", r("PERMISSION_DENIED"))
        assertEquals("grupo excluído ou sem acesso", r("RESOURCE_GONE"))
        assertEquals("grupo ficaria sem gerente", r("NO_MANAGER", ActivityOutcome.BLOCKED))
        assertEquals("exclusão bloqueada pelo servidor", r("DELETE_BLOCKED", ActivityOutcome.BLOCKED, ActivityAction.GROUP_DELETE))
        assertEquals("dados inválidos", r("INVALID_INPUT", a = ActivityAction.GROUP_CREATE))
        assertEquals("sessão expirada", r("SESSION_EXPIRED", a = ActivityAction.GROUP_RENAME))
        assertEquals("somente leitura", r("READ_ONLY"))
        for (a in listOf(ActivityAction.GROUP_CREATE, ActivityAction.GROUP_RENAME, ActivityAction.GROUP_DELETE, ActivityAction.GROUP_MEMBERS)) {
            assertEquals("$a", "sem permissão no grupo", r("PERMISSION_DENIED", a = a))
            assertEquals("$a", "grupo excluído ou sem acesso", r("RESOURCE_GONE", a = a))
        }
        assertNull("sem resposta não tem motivo", r("UNREACHABLE", ActivityOutcome.NO_RESPONSE))
        assertNull("sucesso não tem motivo", r("NO_MANAGER", ActivityOutcome.SUCCESS))
        assertNull("código desconhecido", r("TEXTO_LIVRE"))
    }

    @Test
    fun motivosDeExcluirPasta() {
        assertEquals("pasta não está vazia", reason(folderDelete(ActivityOutcome.FAILED, "NOT_EMPTY")))
        assertEquals("sem permissão na pasta", reason(folderDelete(ActivityOutcome.FAILED, "PERMISSION_DENIED")))
        assertEquals("pasta excluída ou sem acesso", reason(folderDelete(ActivityOutcome.FAILED, "RESOURCE_GONE")))
        assertNull(reason(folderDelete(ActivityOutcome.NO_RESPONSE, "UNREACHABLE")))
    }

    @Test
    fun motivosDeExcluirUsuario() {
        assertEquals("exclusão bloqueada pelo servidor", reason(userDelete(ActivityOutcome.BLOCKED, "DELETE_BLOCKED")))
        assertEquals("e-mail de confirmação não confere", reason(userDelete(ActivityOutcome.FAILED, "CONFIRMATION_MISMATCH")))
        assertEquals("própria conta", reason(userDelete(ActivityOutcome.BLOCKED, "SELF_ACTION")))
        assertEquals("último administrador", reason(userDelete(ActivityOutcome.BLOCKED, "LAST_ADMIN")))
        assertEquals("sessão expirada", reason(userDelete(ActivityOutcome.FAILED, "SESSION_EXPIRED")))
    }

    // ------------------------------------------------------------ CSV

    @Test
    fun csvUsaOMesmoTextoDaTela() {
        val entries = listOf(
            group(ActivityAction.GROUP_CREATE),
            group(ActivityAction.GROUP_MEMBERS, "NOC", "−Bruno Lima", ActivityOutcome.BLOCKED, "NO_MANAGER"),
            userDelete(),
            folderDelete(ActivityOutcome.FAILED, "NOT_EMPTY"),
        )
        val csv = String(
            ActivityCsv.encode(entries, ZoneId.of("America/Sao_Paulo"), { text(it) }, { TestStrings.get(activityOutcomeText(it)) }),
            Charsets.UTF_8,
        ).removePrefix("\uFEFF")
        val lines = csv.removeSuffix("\r\n").split("\r\n")
        val admin = "2026-12-27 10:00:00 -03:00;Ana Souza <ana@example.com>"
        assertEquals("$admin;Grupo criado: PG teste G6;grupo;PG teste G6;;;Sucesso", lines[1])
        assertEquals("$admin;Membros alterados: NOC;grupo;NOC;;−Bruno Lima;Bloqueada", lines[2])
        assertEquals("$admin;Usuário excluído: Diego Rocha;usuario;Diego Rocha;diego@example.com;;Sucesso", lines[3])
        assertEquals("$admin;Pasta excluída: PG teste del;pasta;PG teste del;;em Raiz;Falha", lines[4])
    }
}
