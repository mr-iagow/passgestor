package app.passgestor.ui.share

import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.ShareChange
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.security.ResourceActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** F5-05 · regras puras de Compartilhar (decisão 7): própria linha, dono, mudanças, busca, atividade. */
class ShareRulesTest {

    private val perms = listOf(
        Permission(PermissionKind.USER, "id-bruno", "Bruno Lima", "bruno@example.com", PermissionLevel.READ),
        Permission(PermissionKind.GROUP, "grp-noc", "NOC", "", PermissionLevel.UPDATE),
        Permission(PermissionKind.USER, "id-ana", "Ana Souza", "ana@example.com", PermissionLevel.OWNER),
    )
    private val rows = shareRowsOf(perms, selfId = "id-ana")
    private val ana = ShareKey(PermissionKind.USER, "id-ana")
    private val bruno = ShareKey(PermissionKind.USER, "id-bruno")
    private val noc = ShareKey(PermissionKind.GROUP, "grp-noc")

    @Test
    fun propriaLinhaPrimeiroEMarcada() {
        assertEquals(ana, rows.first().key)
        assertTrue(rows.first().self)
        assertEquals(1, rows.count { it.self })
        assertTrue(rows.none { it.changed })
        assertTrue(shareChanges(rows).isEmpty())
    }

    @Test
    fun grupoComMesmoIdDeUsuarioNaoEhAPropriaLinha() {
        val r = shareRowsOf(listOf(Permission(PermissionKind.GROUP, "id-ana", "G", "", PermissionLevel.OWNER)), "id-ana")
        assertFalse(r.single().self)
    }

    @Test
    fun propriaLinhaNaoMudaNemSai() {
        assertEquals(rows, setShareLevel(rows, ana, PermissionLevel.READ))
        assertEquals(rows, removeShareRow(rows, ana))
        assertEquals(rows, restoreShareRow(rows, ana))
    }

    @Test
    fun mudarNivelERemoverGeramAsMudancas() {
        val r = removeShareRow(setShareLevel(rows, bruno, PermissionLevel.OWNER), noc)
        assertEquals(
            setOf(
                ShareChange(PermissionKind.USER, "id-bruno", PermissionLevel.OWNER),
                ShareChange(PermissionKind.GROUP, "grp-noc", null),
            ),
            shareChanges(r).toSet(),
        )
        assertTrue("removida fica marcada", r.first { it.key == noc }.removed)
        val back = restoreShareRow(r, noc)
        assertEquals(listOf(ShareChange(PermissionKind.USER, "id-bruno", PermissionLevel.OWNER)), shareChanges(back))
    }

    @Test
    fun nivelForaDosOferecidosEIgnorado() {
        assertSame(rows, setShareLevel(rows, bruno, PermissionLevel.UNKNOWN))
    }

    @Test
    fun sempreUmDono() {
        assertTrue(hasOwner(rows))
        // Sem a própria linha (conta com acesso só por grupo): tirar o único dono deixa sem dono.
        val other = shareRowsOf(perms, selfId = "id-outro")
        assertFalse(hasOwner(setShareLevel(other, ana, PermissionLevel.READ)))
        assertFalse(hasOwner(removeShareRow(other, ana)))
        assertTrue("grupo dono conta", hasOwner(setShareLevel(removeShareRow(other, ana), noc, PermissionLevel.OWNER)))
    }

    @Test
    fun acrescentarEntraComoPodeLerERemoverNovoSomeDaLista() {
        val carla = ShareCandidate(PermissionKind.USER, "id-carla", "Carla Dias", "carla@example.com", enabled = true)
        val r = addShareRow(rows, carla)
        val added = r.last()
        assertEquals(PermissionLevel.READ, added.level)
        assertEquals(null, added.original)
        assertEquals(listOf(ShareChange(PermissionKind.USER, "id-carla", PermissionLevel.READ)), shareChanges(r))
        assertEquals(rows, removeShareRow(r, added.key))
    }

    @Test
    fun pendenteNaoEntraERemovidoVoltaComoPodeLer() {
        val pend = ShareCandidate(PermissionKind.USER, "id-p", "P", "p@example.com", enabled = false)
        assertSame(rows, addShareRow(rows, pend))
        val removed = removeShareRow(setShareLevel(rows, noc, PermissionLevel.OWNER), noc)
        val again = addShareRow(removed, ShareCandidate(PermissionKind.GROUP, "grp-noc", "NOC", "", enabled = true))
        assertEquals(PermissionLevel.READ, again.first { it.key == noc }.level)
        assertEquals(1, again.count { it.key == noc })
    }

    @Test
    fun buscaPendenteDesabilitadoSuspensoOcultoQuemTemAcessoOculto() {
        val users = listOf(
            user("ana@example.com", "Ana", "Souza", id = "id-ana"),
            user("bruno@example.com", "Bruno", "Lima", id = "id-bruno"),
            user("carla@example.com", "Carla", "Dias", status = UserStatus.PENDING, id = "id-carla"),
            user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED, id = "id-diego"),
            user("elisa@example.com", "Élisa", "Prado", id = "id-elisa"),
        )
        val groups = listOf(group("NOC", member("id-ana"), id = "grp-noc"), group("Suporte", member("id-bruno"), member("id-elisa"), id = "grp-sup"))
        val all = shareCandidates("", users, groups, rows)
        val ids = all.map { it.id }
        assertFalse("já tem acesso", "id-ana" in ids || "id-bruno" in ids || "grp-noc" in ids)
        assertFalse("suspenso não aparece", "id-diego" in ids)
        assertFalse(all.first { it.id == "id-carla" }.enabled)
        assertTrue(all.first { it.id == "id-elisa" }.enabled)
        assertEquals(2, all.first { it.id == "grp-sup" }.members)
        assertEquals("pendentes por último", "id-carla", all.last().id)

        assertEquals(listOf("id-elisa"), shareCandidates("elisa", users, groups, rows).map { it.id })
        assertEquals(listOf("id-elisa"), shareCandidates("ELISA@EXAMPLE", users, groups, rows).map { it.id })
        assertEquals(listOf("grp-sup"), shareCandidates("supor", users, groups, rows).map { it.id })

        val withoutBruno = removeShareRow(rows, bruno)
        assertTrue("removido pode voltar", shareCandidates("bruno", users, groups, withoutBruno).any { it.id == "id-bruno" })
    }

    @Test
    fun atividadeSoComNomesENiveis() {
        val carla = ShareCandidate(PermissionKind.GROUP, "grp-sup", "Suporte", "", enabled = true)
        val r = setShareLevel(removeShareRow(addShareRow(rows, carla), noc), bruno, PermissionLevel.OWNER)
        val detail = ResourceActivity.shareDetail(shareActivityChanges(r))
        assertEquals("Bruno Lima → dono; −NOC; +Suporte (ler)", detail)
        assertFalse(detail.contains("@"))
    }

    @Test
    fun mudancasDeNivelParaOResumo() {
        val r = setShareLevel(rows, bruno, PermissionLevel.OWNER)
        assertEquals(listOf(ShareLevelChange("Bruno Lima", PermissionLevel.READ, PermissionLevel.OWNER)), shareLevelChanges(r))
    }

    @Test
    fun semSaberQuemEAContaNaoEdita() {
        assertFalse(canEditShare(null))
        assertFalse(canEditShare(""))
        assertTrue(canEditShare("id-ana"))
        assertTrue(shareRowsOf(perms, null).none { it.self })
    }
}
