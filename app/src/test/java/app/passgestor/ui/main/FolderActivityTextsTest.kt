package app.passgestor.ui.main

import app.passgestor.R
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityCsv
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.FolderActivity
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Complemento da Fase 5 (contrato 11.8; BACKLOG F5-18 item 6) · Textos da aba Atividade para
 * pastas ("Pasta criada: X", "Pasta renomeada: X"), conferidos contra `strings_main.xml`, e o
 * mesmo texto no CSV. Dados fictícios.
 */
class FolderActivityTextsTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")

    private fun folder(
        action: ActivityAction,
        name: String,
        detail: String = "",
        id: String = "7b2e4f10-0000-4000-8000-000000000009",
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        code: String = "",
    ): ActivityEntry = FolderActivity.entry(now, "Ana Souza", "ana@example.com", action, id, name, detail, outcome, code)

    private fun text(t: ResText) = TestStrings.get(t.id, *t.args.toTypedArray())

    @Test
    fun pastaCriadaERenomeada() {
        val create = folder(ActivityAction.FOLDER_CREATE, "PG teste pasta", FolderActivity.createDetail(null))
        assertEquals(ResText(R.string.main_activity_action_folder_create, listOf("PG teste pasta")), activityActionText(create))
        assertEquals("Pasta criada: PG teste pasta", text(activityActionText(create)))

        val rename = folder(ActivityAction.FOLDER_RENAME, "PG teste sub 2", FolderActivity.renameDetail("PG teste sub", "PG teste sub 2"))
        assertEquals(ResText(R.string.main_activity_action_folder_rename, listOf("PG teste sub 2")), activityActionText(rename))
        assertEquals("Pasta renomeada: PG teste sub 2", text(activityActionText(rename)))
    }

    @Test
    fun detalheComSetaNaoViraMovida() {
        // O detalhe do renomear tem " → " como o do mover; só RESOURCE_MOVE vira "Movida para".
        val rename = folder(ActivityAction.FOLDER_RENAME, "Infra 2", "Infra → Infra 2")
        assertEquals("Pasta renomeada: Infra 2", text(activityActionText(rename)))
    }

    @Test
    fun nomeVazioCaiNoInicioDoId() {
        // Falha ao criar: o id ainda não existe e o nome digitado vai como alvo; sem nada, início do id.
        assertEquals("Pasta criada: 7b2e4f10", text(activityActionText(folder(ActivityAction.FOLDER_CREATE, " "))))
        assertEquals("Pasta criada: ", text(activityActionText(folder(ActivityAction.FOLDER_CREATE, "", id = ""))))
        assertEquals("pontas aparadas", "Pasta renomeada: Infra", text(activityActionText(folder(ActivityAction.FOLDER_RENAME, "  Infra "))))
    }

    @Test
    fun motivoDaFalhaPeloCodigo() {
        fun reason(code: String, o: ActivityOutcome = ActivityOutcome.FAILED) =
            activityReasonText(folder(ActivityAction.FOLDER_CREATE, "X", outcome = o, code = code))?.let { TestStrings.get(it) }
        assertEquals("sessão expirada", reason("SESSION_EXPIRED"))
        assertEquals("somente leitura", reason("READ_ONLY"))
        assertEquals("dados inválidos", reason("INVALID_INPUT"))
        assertEquals("sem permissão na pasta", reason("PERMISSION_DENIED"))
        assertEquals("pasta excluída ou sem acesso", reason("RESOURCE_GONE"))
        assertNull("sem resposta não tem motivo", reason("UNREACHABLE", ActivityOutcome.NO_RESPONSE))
        assertNull(reason("SESSION_EXPIRED", ActivityOutcome.SUCCESS))
    }

    @Test
    fun csvUsaOMesmoTextoDaTela() {
        val entries = listOf(
            folder(ActivityAction.FOLDER_CREATE, "PG teste sub", FolderActivity.createDetail("PG teste pasta")),
            folder(ActivityAction.FOLDER_RENAME, "PG teste sub 2", FolderActivity.renameDetail("PG teste sub", "PG teste sub 2"), outcome = ActivityOutcome.FAILED, code = "PERMISSION_DENIED"),
        )
        val csv = String(
            ActivityCsv.encode(
                entries,
                ZoneId.of("America/Sao_Paulo"),
                { text(activityActionText(it)) },
                { TestStrings.get(activityOutcomeText(it)) },
            ),
            Charsets.UTF_8,
        ).removePrefix("\uFEFF")
        val lines = csv.removeSuffix("\r\n").split("\r\n")
        assertEquals(
            "2026-12-27 10:00:00 -03:00;Ana Souza <ana@example.com>;Pasta criada: PG teste sub;pasta;PG teste sub;;em PG teste pasta;Sucesso",
            lines[1],
        )
        assertEquals(
            "2026-12-27 10:00:00 -03:00;Ana Souza <ana@example.com>;Pasta renomeada: PG teste sub 2;pasta;PG teste sub 2;;PG teste sub → PG teste sub 2;Falha",
            lines[2],
        )
    }

    @Test
    fun todaAcaoTemTexto() {
        // Nenhuma ação (inclusive as de pasta) fica sem texto na aba.
        for (a in ActivityAction.entries) {
            val e = ActivityEntry(now, "Ana Souza", "ana@example.com", a, "id-0001", "Alvo", "", "", ActivityOutcome.SUCCESS, "")
            assertTrue("$a", text(activityActionText(e)).contains("Alvo"))
        }
    }
}
