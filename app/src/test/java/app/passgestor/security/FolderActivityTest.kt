package app.passgestor.security

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Complemento da Fase 5 (contrato 11.8; BACKLOG F5-18 item 6) · Atividade de pastas: alvo FOLDER,
 * `FolderActivity`, saneamento (e-mail vazio), JSON, CSV com `tipo_alvo` = `pasta`, registros
 * antigos sem mudança e ida e volta no armazenamento cifrado. Dados fictícios.
 */
class FolderActivityTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")
    private val folderId = "7b2e4f10-0000-4000-8000-000000000009"

    private fun folder(
        action: ActivityAction = ActivityAction.FOLDER_CREATE,
        name: String = "PG teste pasta",
        detail: String = FolderActivity.createDetail(null),
        outcome: ActivityOutcome = ActivityOutcome.SUCCESS,
        errorCode: String = "",
    ) = FolderActivity.entry(now, "Ana Souza", "ana@example.com", action, folderId, name, detail, outcome, errorCode)

    // ------------------------------------------------------------ ações e alvo

    @Test
    fun acoesDePastaTemAlvoPastaENomesFixos() {
        assertEquals(
            listOf("FOLDER_CREATE", "FOLDER_RENAME", "FOLDER_DELETE"),
            ActivityAction.entries.filter { it.target == ActivityTarget.FOLDER }.map { it.name },
        )
        assertEquals(listOf("USER", "ITEM", "FOLDER", "GROUP"), ActivityTarget.entries.map { it.name })
        // Os nomes ficam gravados no registro: as ações antigas continuam com os mesmos nomes e alvos.
        assertEquals(7, ActivityAction.entries.count { it.target == ActivityTarget.USER }) // + DELETE (Fase 6)
        assertEquals(7, ActivityAction.entries.count { it.target == ActivityTarget.ITEM })
        assertEquals(4, ActivityAction.entries.count { it.target == ActivityTarget.GROUP })
        assertEquals(21, ActivityAction.entries.size)
    }

    @Test
    fun entryRecusaAcaoQueNaoEDePasta() {
        for (a in ActivityAction.entries.filter { it.target != ActivityTarget.FOLDER }) {
            try {
                folder(action = a)
                throw AssertionError("aceitou $a")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun resourceActivityRecusaAcaoDePasta() {
        for (a in listOf(ActivityAction.FOLDER_CREATE, ActivityAction.FOLDER_RENAME, ActivityAction.FOLDER_DELETE)) {
            try {
                ResourceActivity.entry(now, "Ana Souza", "ana@example.com", a, "r1", "PG teste 1", outcome = ActivityOutcome.SUCCESS)
                throw AssertionError("ResourceActivity aceitou $a")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun entryMontaIdNomeSemEmail() {
        val e = folder(
            action = ActivityAction.FOLDER_RENAME,
            name = "PG teste sub 2",
            detail = FolderActivity.renameDetail("PG teste sub", "PG teste sub 2"),
            outcome = ActivityOutcome.FAILED,
            errorCode = "PERMISSION_DENIED",
        )
        assertEquals(now, e.at)
        assertEquals("Ana Souza", e.actorName)
        assertEquals("ana@example.com", e.actorEmail)
        assertEquals(ActivityAction.FOLDER_RENAME, e.action)
        assertEquals(folderId, e.targetId)
        assertEquals("PG teste sub 2", e.targetName)
        assertEquals("", e.targetEmail)
        assertEquals("PG teste sub → PG teste sub 2", e.detail)
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("PERMISSION_DENIED", e.errorCode)
        // Padrões: detalhe e código vazios.
        val d = FolderActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.FOLDER_CREATE, folderId, "X", outcome = ActivityOutcome.SUCCESS)
        assertEquals("", d.detail)
        assertEquals("", d.errorCode)
    }

    // ------------------------------------------------------------ detalhes

    @Test
    fun createDetailRaizOuPastaMae() {
        assertEquals("em Raiz", FolderActivity.createDetail(null))
        assertEquals("em Raiz", FolderActivity.createDetail(""))
        assertEquals("em Raiz", FolderActivity.createDetail("   "))
        assertEquals("em PG teste pasta", FolderActivity.createDetail("PG teste pasta"))
        assertEquals("pontas aparadas", "em Infra", FolderActivity.createDetail("  Infra  "))
    }

    @Test
    fun renameDetailAntigoENovo() {
        assertEquals("PG teste sub → PG teste sub 2", FolderActivity.renameDetail("PG teste sub", "PG teste sub 2"))
        assertEquals("pontas aparadas", "Infra → Infra 2", FolderActivity.renameDetail("  Infra ", " Infra 2  "))
        assertEquals("só maiúsculas", "infra → Infra", FolderActivity.renameDetail("infra", "Infra"))
    }

    // ------------------------------------------------------------ saneamento

    @Test
    fun sanitizeZeraEmailDeAlvoPasta() {
        for (a in listOf(ActivityAction.FOLDER_CREATE, ActivityAction.FOLDER_RENAME, ActivityAction.FOLDER_DELETE)) {
            val manual = folder(action = a).copy(targetEmail = "diego@example.com")
            assertEquals("$a", "", ActivityRules.sanitize(manual).targetEmail)
        }
        // Alvo usuário continua com e-mail.
        val user = ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.SUSPEND, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, "")
        assertEquals("diego@example.com", ActivityRules.sanitize(user).targetEmail)
    }

    @Test
    fun sanitizeCortaNomeETrocaControleNaPasta() {
        val s = ActivityRules.sanitize(
            folder(
                name = "PG\u0000teste\tpasta\u202E" + "x".repeat(1000),
                detail = "em Raiz\u0007",
            ).copy(targetId = "i".repeat(1000)),
        )
        assertEquals(ActivityRules.MAX_NAME_CHARS, s.targetName.length)
        assertTrue(s.targetName.startsWith("PG teste pasta "))
        assertEquals(ActivityRules.MAX_ID_CHARS, s.targetId.length)
        assertEquals("em Raiz ", s.detail)
        // Pasta tem detalhe (não entra na lista de ações sem detalhe).
        assertEquals("em PG teste pasta", ActivityRules.sanitize(folder(detail = "em PG teste pasta")).detail)
        assertEquals(
            "Infra → Infra 2",
            ActivityRules.sanitize(folder(action = ActivityAction.FOLDER_RENAME, detail = "Infra → Infra 2")).detail,
        )
        // Código de erro: só nome de ErrorKind.
        assertEquals("", ActivityRules.sanitize(folder(errorCode = "texto livre do servidor")).errorCode)
        assertEquals("RESOURCE_GONE", ActivityRules.sanitize(folder(errorCode = "RESOURCE_GONE")).errorCode)
    }

    @Test
    fun sanitizeDescartaLinkOtpauthNoNomeDaPasta() {
        val s = ActivityRules.sanitize(folder(name = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP", detail = "em otpauth://x"))
        assertEquals("", s.targetName)
        assertEquals("", s.detail)
    }

    // ------------------------------------------------------------ JSON

    @Test
    fun serializeEParseIdaEVoltaDasAcoesDePasta() {
        val entries = listOf(
            folder(),
            folder(action = ActivityAction.FOLDER_RENAME, name = "PG teste sub 2", detail = FolderActivity.renameDetail("PG teste sub", "PG teste sub 2")),
            folder(name = "PG teste sub", detail = FolderActivity.createDetail("PG teste pasta"), outcome = ActivityOutcome.NO_RESPONSE, errorCode = "UNREACHABLE"),
            folder(action = ActivityAction.FOLDER_RENAME, outcome = ActivityOutcome.FAILED, errorCode = "PERMISSION_DENIED"),
        )
        val json = ActivityRules.serialize(entries)
        assertTrue(json.contains("\"FOLDER_CREATE\""))
        assertTrue(json.contains("\"FOLDER_RENAME\""))
        assertEquals(entries, ActivityRules.parse(json))
    }

    @Test
    fun parseDeEntradaDePastaComEmailGravadoSaiSemEmail() {
        val json = """[{"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"FOLDER_CREATE","targetId":"$folderId","targetName":"PG teste pasta","targetEmail":"x@example.com","detail":"em Raiz","outcome":"SUCCESS","errorCode":""}]"""
        val e = ActivityRules.parse(json).single()
        assertEquals(ActivityAction.FOLDER_CREATE, e.action)
        assertEquals("", e.targetEmail)
        assertEquals("em Raiz", e.detail)
    }

    @Test
    fun registrosAntigosContinuamIguais() {
        // Fase 3 (usuário) e Fase 5 (item), gravados antes das pastas: mesma leitura e mesmo CSV.
        val old = """[
            {"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"SUSPEND","targetId":"u1","targetName":"Diego Rocha","targetEmail":"diego@example.com","detail":"","outcome":"SUCCESS","errorCode":""},
            {"at":"2026-12-27T12:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"RESOURCE_MOVE","targetId":"r1","targetName":"PG teste 1","targetEmail":"","detail":"Raiz → Infra","outcome":"FAILED","errorCode":"CONFLICT"}
        ]"""
        val parsed = ActivityRules.parse(old)
        assertEquals(
            listOf(
                ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.SUSPEND, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, ""),
                ActivityEntry(now.minusSeconds(3600), "Ana Souza", "ana@example.com", ActivityAction.RESOURCE_MOVE, "r1", "PG teste 1", "", "Raiz → Infra", ActivityOutcome.FAILED, "CONFLICT"),
            ),
            parsed,
        )
        val lines = csvLines(parsed)
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;SUSPEND;usuario;Diego Rocha;diego@example.com;;SUCCESS", lines[1])
        assertEquals("2026-12-27 12:00:00 +00:00;Ana Souza <ana@example.com>;RESOURCE_MOVE;item;PG teste 1;;Raiz → Infra;FAILED", lines[2])
    }

    @Test
    fun acaoDesconhecidaContinuaIgnoradaSemDerrubarAsOutras() {
        // Registro gravado por versão mais nova (ação que esta não conhece) não apaga as de pasta.
        val json = """[
            {"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"FOLDER_ARCHIVE","targetId":"f9","targetName":"X","targetEmail":"","detail":"","outcome":"SUCCESS","errorCode":""},
            {"at":"2026-12-27T13:00:00Z","actorName":"Ana Souza","actorEmail":"ana@example.com","action":"FOLDER_RENAME","targetId":"$folderId","targetName":"Y","targetEmail":"","detail":"X → Y","outcome":"SUCCESS","errorCode":""}
        ]"""
        assertEquals(listOf(ActivityAction.FOLDER_RENAME), ActivityRules.parse(json).map { it.action })
    }

    // ------------------------------------------------------------ CSV

    private fun csvLines(entries: List<ActivityEntry>): List<String> =
        String(ActivityCsv.encode(entries, ZoneId.of("UTC"), { it.action.name }, { it.name }), Charsets.UTF_8)
            .removePrefix("\uFEFF").removeSuffix("\r\n").split("\r\n")

    @Test
    fun csvComTipoAlvoPasta() {
        assertEquals("pasta", ActivityCsv.targetType(ActivityAction.FOLDER_CREATE))
        assertEquals("pasta", ActivityCsv.targetType(ActivityAction.FOLDER_RENAME))
        assertEquals("usuario", ActivityCsv.targetType(ActivityAction.RESET_MFA))
        assertEquals("item", ActivityCsv.targetType(ActivityAction.RESOURCE_UNFAVORITE))
        for (a in ActivityAction.entries) {
            assertTrue("$a", ActivityCsv.targetType(a) in setOf("usuario", "item", "pasta", "grupo"))
        }

        val lines = csvLines(
            listOf(
                folder(),
                folder(action = ActivityAction.FOLDER_RENAME, name = "PG teste sub 2", detail = FolderActivity.renameDetail("PG teste sub", "PG teste sub 2")),
            ),
        )
        assertEquals(ActivityCsv.HEADER, lines[0])
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;FOLDER_CREATE;pasta;PG teste pasta;;em Raiz;SUCCESS", lines[1])
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;FOLDER_RENAME;pasta;PG teste sub 2;;PG teste sub → PG teste sub 2;SUCCESS", lines[2])
    }

    @Test
    fun csvProtegeNomeDePastaQueComecaComFormula() {
        val lines = csvLines(listOf(ActivityRules.sanitize(folder(name = "=HYPERLINK(\"x\";\"y\")"))))
        assertEquals("2026-12-27 13:00:00 +00:00;Ana Souza <ana@example.com>;FOLDER_CREATE;pasta;\"'=HYPERLINK(\"\"x\"\";\"\"y\"\")\";;em Raiz;SUCCESS", lines[1])
    }

    @Test
    fun csvMisturaOsTresTipos() {
        val user = ActivityEntry(now, "Ana Souza", "ana@example.com", ActivityAction.INVITE, "u1", "Diego Rocha", "diego@example.com", "", ActivityOutcome.SUCCESS, "")
        val item = ResourceActivity.entry(now, "Ana Souza", "ana@example.com", ActivityAction.RESOURCE_FAVORITE, "r1", "PG teste 1", outcome = ActivityOutcome.SUCCESS)
        val types = csvLines(listOf(user, item, folder())).drop(1).map { it.split(';')[3] }
        assertEquals(listOf("usuario", "item", "pasta"), types)
    }

    // ------------------------------------------------------------ armazenamento cifrado

    private class MemKey : LogMasterKey {
        var key: SecretKey? = null
        override fun get(): SecretKey? = key
        override fun create(): SecretKey =
            SecretKeySpec(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }, "AES").also { key = it }
        override fun delete() {
            key = null
        }
    }

    private val dir: File = Files.createTempDirectory("pg-activity-folder").toFile()
    private val mk = MemKey()

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    @Test
    fun acoesDePastaVoltamDoDiscoCifrado() = runTest {
        val log = ActivityLog(ActivityStore(dir, mk) { now }, Dispatchers.Unconfined)
        val create = folder(name = "PG teste pasta")
        val rename = folder(
            action = ActivityAction.FOLDER_RENAME,
            name = "PG teste sub 2",
            detail = FolderActivity.renameDetail("PG teste sub", "PG teste sub 2"),
        ).copy(at = now.plusSeconds(1))
        log.append(create)
        log.append(rename.copy(targetEmail = "x@example.com"))
        // Outro objeto, mesmo diretório e chave: lê do disco.
        val again = ActivityLog(ActivityStore(dir, mk) { now.plusSeconds(2) }, Dispatchers.Unconfined)
        assertEquals(listOf(rename, create), again.list())
        val raw = dir.walk().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }.joinToString()
        assertFalse("nome da pasta cifrado no disco", raw.contains("PG teste"))
        assertFalse(raw.contains("FOLDER_"))
    }
}
