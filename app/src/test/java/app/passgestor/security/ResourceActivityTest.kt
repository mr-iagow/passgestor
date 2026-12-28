package app.passgestor.security

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F5-15 · Ações de senha na atividade e no CSV, sem segredo. Todos os segredos aqui são fictícios
 * e servem para provar que nunca aparecem.
 */
class ResourceActivityTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val id = "6a1f2c3d-0000-4000-8000-000000000001"

    // Segredos fictícios que nunca podem aparecer.
    private val password = "Senha-Ficticia-9!xQ"
    private val note = "nota fictícia secreta"
    private val totpSecret = "JBSWY3DPEHPK3PXP"
    private val link = "otpauth://totp/PG%20teste:ana@example.com?secret=$totpSecret&issuer=PG%20teste"

    private fun entry(action: ActivityAction, detail: String = "", name: String = "PG teste 1", outcome: ActivityOutcome = ActivityOutcome.SUCCESS) =
        ResourceActivity.entry(now, "Ana Souza", "ana@example.com", action, id, name, detail, outcome)

    @Test
    fun acoesNovasTemAlvoItem() {
        val item = ActivityAction.entries.filter { it.target == ActivityTarget.ITEM }
        assertEquals(
            listOf("RESOURCE_CREATE", "RESOURCE_UPDATE", "RESOURCE_DELETE", "RESOURCE_SHARE", "RESOURCE_MOVE", "RESOURCE_FAVORITE", "RESOURCE_UNFAVORITE"),
            item.map { it.name },
        )
        // As da Fase 3 continuam com alvo usuário e na mesma ordem.
        assertEquals(
            listOf("INVITE", "UPDATE", "SUSPEND", "REACTIVATE", "RESEND_INVITE", "RESET_MFA", "DELETE"),
            ActivityAction.entries.filter { it.target == ActivityTarget.USER }.map { it.name },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun entryRecusaAcaoDeUsuario() {
        entry(ActivityAction.SUSPEND)
    }

    @Test
    fun alvoEIdENomeSemEmail() {
        val e = entry(ActivityAction.RESOURCE_CREATE, ResourceActivity.createDetail(ItemKindLabel.PASSWORD_TOTP, "Infra"))
        assertEquals(id, e.targetId)
        assertEquals("PG teste 1", e.targetName)
        assertEquals("", e.targetEmail)
        // Mesmo montada à mão com e-mail, o saneamento tira (alvo item).
        val manual = e.copy(targetEmail = "x@example.com")
        assertEquals("", ActivityRules.sanitize(manual).targetEmail)
    }

    @Test
    fun detalhes() {
        assertEquals("tipo Senha + TOTP; pasta Infra", ResourceActivity.createDetail(ItemKindLabel.PASSWORD_TOTP, "Infra"))
        assertEquals("tipo Senha; pasta Raiz", ResourceActivity.createDetail(ItemKindLabel.PASSWORD, null))
        assertEquals("tipo Só TOTP; pasta Raiz", ResourceActivity.createDetail(ItemKindLabel.TOTP, "  "))
        assertEquals(
            "nome, usuário, URLs, senha, notas, TOTP",
            ResourceActivity.updateDetail(ResourceField.entries.reversed().toSet()),
        )
        assertEquals("senha", ResourceActivity.updateDetail(setOf(ResourceField.PASSWORD)))
        assertEquals("Raiz → Infra", ResourceActivity.moveDetail("", "Infra"))
        assertEquals("Infra → Raiz", ResourceActivity.moveDetail("Infra", null))
        assertEquals(
            "+NOC (ler); −Ana Souza; Bruno Lima → dono",
            ResourceActivity.shareDetail(
                listOf(
                    ShareActivityChange.Added("NOC", ShareLevelLabel.READ),
                    ShareActivityChange.Removed(" Ana Souza "),
                    ShareActivityChange.Changed("Bruno Lima", ShareLevelLabel.OWNER),
                ),
            ),
        )
    }

    @Test
    fun excluirEFavoritarSemDetalhe() {
        for (a in listOf(ActivityAction.RESOURCE_DELETE, ActivityAction.RESOURCE_FAVORITE, ActivityAction.RESOURCE_UNFAVORITE)) {
            assertEquals("", ActivityRules.sanitize(entry(a, detail = "qualquer coisa")).detail)
        }
        assertEquals("senha", ActivityRules.sanitize(entry(ActivityAction.RESOURCE_UPDATE, "senha")).detail)
    }

    @Test
    fun linkOtpauthNuncaEntra() {
        val e = ActivityRules.sanitize(
            entry(ActivityAction.RESOURCE_UPDATE, detail = "TOTP $link", name = "colado $link"),
        )
        assertEquals("", e.detail)
        assertEquals("", e.targetName)
        val upper = ActivityRules.sanitize(entry(ActivityAction.RESOURCE_CREATE, detail = "OTPAUTH://TOTP/x?secret=$totpSecret"))
        assertEquals("", upper.detail)
    }

    @Test
    fun nenhumSegredoNasEntradasNoRegistroNemNoCsv() {
        // Fluxo real: o formulário tinha senha, notas e TOTP; a atividade recebe só nomes de campos.
        val entries = listOf(
            entry(ActivityAction.RESOURCE_CREATE, ResourceActivity.createDetail(ItemKindLabel.PASSWORD_TOTP, "PG teste")),
            entry(ActivityAction.RESOURCE_UPDATE, ResourceActivity.updateDetail(setOf(ResourceField.PASSWORD, ResourceField.NOTE, ResourceField.TOTP))),
            entry(ActivityAction.RESOURCE_UPDATE, ResourceActivity.updateDetail(setOf(ResourceField.NAME)), outcome = ActivityOutcome.FAILED).copy(errorCode = "CONFLICT"),
            entry(ActivityAction.RESOURCE_MOVE, ResourceActivity.moveDetail("PG teste", null)),
            entry(ActivityAction.RESOURCE_SHARE, ResourceActivity.shareDetail(listOf(ShareActivityChange.Added("PG teste", ShareLevelLabel.READ)))),
            entry(ActivityAction.RESOURCE_FAVORITE),
            entry(ActivityAction.RESOURCE_UNFAVORITE),
            entry(ActivityAction.RESOURCE_DELETE, outcome = ActivityOutcome.NO_RESPONSE),
        )
        var stored = emptyList<ActivityEntry>()
        for (e in entries) stored = ActivityRules.add(stored, e, now)
        val json = ActivityRules.serialize(stored)
        val csv = String(
            ActivityCsv.encode(ActivityRules.parse(json), ZoneId.of("America/Sao_Paulo"), { it.action.name }, { it.name }),
            Charsets.UTF_8,
        )
        for (text in listOf(json, csv, stored.toString())) {
            for (s in listOf(password, note, totpSecret, "otpauth", "secret=")) {
                assertFalse("vazou '$s'", text.contains(s, ignoreCase = true))
            }
        }
        assertTrue(csv.contains("senha, notas, TOTP"))
        assertEquals("CONFLICT", stored.first { it.errorCode.isNotEmpty() }.errorCode)
    }

    @Test
    fun csvComTipoDoAlvo() {
        val user = ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.SUSPEND, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, "")
        val item = entry(ActivityAction.RESOURCE_FAVORITE)
        val text = String(ActivityCsv.encode(listOf(user, item), ZoneId.of("UTC"), { "acao" }, { "Sucesso" }), Charsets.UTF_8).removePrefix("\uFEFF")
        val lines = text.removeSuffix("\r\n").split("\r\n")
        assertEquals("data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado", lines[0])
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;acao;usuario;Diego Rocha;diego@example.com;;Sucesso", lines[1])
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;acao;item;PG teste 1;;;Sucesso", lines[2])
        assertEquals("usuario", ActivityCsv.targetType(ActivityAction.INVITE))
        assertEquals("item", ActivityCsv.targetType(ActivityAction.RESOURCE_SHARE))
    }

    @Test
    fun entradasDaFase3ContinuamLidas() {
        // JSON gravado pela Fase 3 (mesmo formato): continua sendo lido e exportado.
        val phase3 = """[{"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"SUSPEND","targetId":"u1","targetName":"Diego Rocha","targetEmail":"diego@example.com","detail":"","outcome":"SUCCESS","errorCode":""}]"""
        val parsed = ActivityRules.parse(phase3)
        assertEquals(1, parsed.size)
        assertEquals("diego@example.com", parsed[0].targetEmail)
        val csv = String(ActivityCsv.encode(parsed, ZoneId.of("UTC"), { "x" }, { "y" }), Charsets.UTF_8)
        assertTrue(csv.contains(";usuario;Diego Rocha;diego@example.com;"))
    }
}
