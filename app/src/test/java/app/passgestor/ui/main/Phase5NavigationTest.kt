package app.passgestor.ui.main

import app.passgestor.R
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.ResourceActivity
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 5 · rotas de senha (C11), "Nova senha" → Detalhe (F5-01 item 6) e textos da Atividade (F5-15). */
class Phase5NavigationTest {

    @Test
    fun rotasDeSenhaSaoDeEscrita() {
        assertTrue(MainScreen.NewPassword("").isWrite)
        assertTrue(MainScreen.NewPassword("f1").isWrite)
        assertTrue(MainScreen.EditPassword("r1").isWrite)
        assertTrue(MainScreen.SharePassword("r1").isWrite)
    }

    @Test
    fun chaveDeMetadadosEDetalheNaoSaoDeEscrita() {
        // F5-17 item 7: consulta também com o modo desligado.
        assertFalse(MainScreen.MetadataKey.isWrite)
        assertFalse(MainScreen.PasswordDetail("r1").isWrite)
        assertTrue(NavState().push(MainScreen.Settings).push(MainScreen.MetadataKey).showsBottomBar)
    }

    @Test
    fun desligarOModoTiraAsTelasDeSenhaDeTodasAsPilhas() {
        val s = NavState()
            .select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1")).push(MainScreen.EditPassword("r1"))
            .select(MainTab.ACTIONS).push(MainScreen.NewPassword(""))
            .select(MainTab.CODES).push(MainScreen.PasswordDetail("r2")).push(MainScreen.SharePassword("r2"))
            .select(MainTab.DASHBOARD).push(MainScreen.Settings).push(MainScreen.MetadataKey)
        val r = s.dropWriteScreens()
        assertFalse(r.stacks.values.flatten().any { it.isWrite })
        assertEquals(MainScreen.PasswordDetail("r1"), r.select(MainTab.PASSWORDS).top)
        assertEquals(MainScreen.PasswordDetail("r2"), r.select(MainTab.CODES).top)
        assertTrue(r.select(MainTab.ACTIONS).stack.isEmpty())
        assertEquals("Ajustes > Chave de metadados fica", MainScreen.MetadataKey, r.top)
    }

    @Test
    fun novaSenhaSalvaTrocaOFormularioPeloDetalhe() {
        val s = NavState().select(MainTab.PASSWORDS).push(MainScreen.NewPassword("f1"))
        val r = s.replaceTop(MainScreen.PasswordDetail("novo"))
        assertEquals(listOf<MainScreen>(MainScreen.PasswordDetail("novo")), r.stack)
        assertNull("Voltar do Detalhe vai à lista, não ao formulário", r.back()!!.top)
    }

    @Test
    fun replaceTopSemTelaInternaEmpilhaENaoDuplica() {
        val root = NavState().select(MainTab.PASSWORDS)
        assertEquals(MainScreen.PasswordDetail("r1"), root.replaceTop(MainScreen.PasswordDetail("r1")).top)
        val s = root.push(MainScreen.PasswordDetail("r1")).push(MainScreen.NewPassword(""))
        val r = s.replaceTop(MainScreen.PasswordDetail("r1"))
        assertEquals(listOf<MainScreen>(MainScreen.PasswordDetail("r1")), r.stack)
    }

    @Test
    fun navigatorReplaceTop() {
        val nav = MainNavigator()
        nav.openRoot(MainTab.PASSWORDS)
        nav.push(MainScreen.NewPassword(""))
        nav.replaceTop(MainScreen.PasswordDetail("r9"))
        assertEquals(MainScreen.PasswordDetail("r9"), nav.state.value.top)
    }

    // ------------------------------------------------------------ Atividade (F5-15)

    private fun entry(action: ActivityAction, detail: String = "", outcome: ActivityOutcome = ActivityOutcome.SUCCESS, code: String = "") =
        ResourceActivity.entry(
            at = Instant.parse("2026-12-27T13:00:00Z"),
            actorName = "Ana Souza",
            actorEmail = "ana@example.com",
            action = action,
            resourceId = "r1",
            resourceName = "PG teste 1",
            detail = detail,
            outcome = outcome,
            errorCode = code,
        )

    private fun text(e: ActivityEntry): String = activityActionText(e).let { TestStrings.get(it.id, *it.args.toTypedArray()) }

    @Test
    fun textosDasAcoesDeSenha() {
        assertEquals("Senha criada: PG teste 1", text(entry(ActivityAction.RESOURCE_CREATE, "tipo Senha; pasta Raiz")))
        assertEquals("Senha alterada: PG teste 1", text(entry(ActivityAction.RESOURCE_UPDATE, "senha")))
        assertEquals("Senha excluída: PG teste 1", text(entry(ActivityAction.RESOURCE_DELETE)))
        assertEquals("Compartilhamento alterado: PG teste 1", text(entry(ActivityAction.RESOURCE_SHARE, "+NOC (ler)")))
        assertEquals("Favorita: PG teste 1", text(entry(ActivityAction.RESOURCE_FAVORITE)))
        assertEquals("Favorita removida: PG teste 1", text(entry(ActivityAction.RESOURCE_UNFAVORITE)))
    }

    @Test
    fun moverMostraAPastaDeDestino() {
        val detail = ResourceActivity.moveDetail("Raiz", "Infra")
        assertEquals("Movida para Infra: PG teste 1", text(entry(ActivityAction.RESOURCE_MOVE, detail)))
        assertEquals("Movida para Raiz: PG teste 1", text(entry(ActivityAction.RESOURCE_MOVE, ResourceActivity.moveDetail("Infra", null))))
        assertEquals("Senha movida: PG teste 1", text(entry(ActivityAction.RESOURCE_MOVE, "")))
        assertEquals("Infra / Redes", moveDestination("Raiz → Infra / Redes"))
        assertNull(moveDestination("Raiz →"))
    }

    @Test
    fun motivosDasFalhasDeSenha() {
        fun reason(code: String) = activityReasonText(entry(ActivityAction.RESOURCE_UPDATE, outcome = ActivityOutcome.FAILED, code = code))
        assertEquals(R.string.main_activity_reason_conflict, reason("CONFLICT"))
        assertEquals(R.string.main_activity_reason_permission, reason("PERMISSION_DENIED"))
        assertEquals(R.string.main_activity_reason_gone, reason("RESOURCE_GONE"))
        assertEquals(R.string.main_activity_reason_metadata_key, reason("METADATA_KEY_UNTRUSTED"))
        assertEquals(R.string.main_activity_reason_metadata_key, reason("METADATA_KEY_UNAVAILABLE"))
        val blocked = entry(ActivityAction.RESOURCE_SHARE, outcome = ActivityOutcome.BLOCKED, code = "NO_OWNER")
        assertEquals(R.string.main_activity_reason_no_owner, activityReasonText(blocked))
    }

    @Test
    fun rodapeDaCentralCitaSenhas() {
        assertEquals(
            "Modo somente leitura. Para convidar, editar, suspender, reativar e alterar senhas, ligue Permitir alterações.",
            TestStrings.get(R.string.main_actions_footer_off),
        )
    }
}
