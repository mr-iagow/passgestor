package app.passgestor.ui.passwords

import app.passgestor.data.GroupMember
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.TotpCode
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras das telas de senha (F4-06, F4-07, F4-08, F4-10, F4-12). Dados fictícios. */
class PasswordRulesTest {

    private val now = Instant.parse("2026-12-27T12:00:00Z")

    // ------------------------------------------------------------ API reaproveitada por B

    @Test
    fun formatTotpCodeAgrupaPorDigitos() {
        assertEquals("123 456", formatTotpCode("123456"))
        assertEquals("123 4567", formatTotpCode("1234567"))
        assertEquals("1234 5678", formatTotpCode("12345678"))
        assertEquals("012 345", formatTotpCode("012345"))
        assertEquals("", formatTotpCode(""))
        assertEquals("1234", formatTotpCode("1234"))
    }

    @Test
    fun totpRemainingContaAteTrocar() {
        assertEquals(30, totpRemaining(30, 0L))
        assertEquals(30, totpRemaining(30, 30_000L))
        assertEquals(1, totpRemaining(30, 29_999L))
        assertEquals(1, totpRemaining(30, 29_000L))
        assertEquals(17, totpRemaining(30, 13_000L))
        assertEquals(60, totpRemaining(60, 120_000L))
        assertEquals(31, totpRemaining(60, 29_500L))
        assertEquals(0, totpRemaining(0, 5_000L))
        assertEquals(0, totpRemaining(-30, 5_000L))
    }

    @Test
    fun normalizeForSearchTiraAcentoEMaiuscula() {
        assertEquals("configuracao", normalizeForSearch("CONFIGURAÇÃO"))
        assertEquals("joao", normalizeForSearch("João"))
        assertEquals("aeiou c", normalizeForSearch("ÁÉÍÕÜ Ç"))
    }

    @Test
    fun totpStaleEJanela() {
        val code = TotpCode("1", "123456", 6, 30, 3, null)
        // Calculado com 3 s restantes (t = 27 s); em t = 28 s ainda vale.
        assertFalse(totpIsStale(code, 28_000L))
        // Em t = 31 s já trocou: faltam 29 s, mais do que os 3 do cálculo.
        assertTrue(totpIsStale(code, 31_000L))
        assertEquals(0L, totpWindow(30, 29_999L))
        assertEquals(1L, totpWindow(30, 30_000L))
        assertFalse(TotpCode("1", "", 0, 0, 0, app.passgestor.data.ErrorKind.TOTP_INVALID).showable)
    }

    // ------------------------------------------------------------ ordem e busca

    @Test
    fun ordemAlfabeticaSemAcentoNemCaixaComIlegivelNoFim() {
        val list = listOf(
            res("1", "zabbix"),
            res("2", "", unreadable = true),
            res("3", "Álvaro VPN"),
            res("4", "banco"),
            res("5", "Ábaco"),
        ).sortedWith(resourceOrder)
        assertEquals(listOf("5", "3", "4", "1", "2"), list.map { it.id })
    }

    @Test
    fun buscaSemAcentoEmNomeUsuarioUrlEDescricao() {
        val r = res("1", "Configuração do Roteador", username = "operação", uris = listOf("https://Painel.Example.test"), description = "Rede do NÚCLEO")
        assertTrue(matchesSearch(r, normalizeForSearch("CONFIGURACAO")))
        assertTrue(matchesSearch(r, normalizeForSearch("operacao")))
        assertTrue(matchesSearch(r, normalizeForSearch("painel.example")))
        assertTrue(matchesSearch(r, normalizeForSearch("nucleo")))
        assertFalse(matchesSearch(r, normalizeForSearch("senha123")))
    }

    // ------------------------------------------------------------ pastas e trilha

    private val folders = listOf(
        folder("infra", "Infra"),
        folder("redes", "Redes", "infra"),
        folder("adm", "Administrativo"),
        folder("orfa", "Compartilhada", parent = "pasta-que-nao-vejo"),
    )
    private val resources = listOf(
        res("r1", "Wi-Fi", owned = true, favorite = true),
        res("r2", "Switch core", folder = "redes", owned = false, groupIds = listOf("g-noc")),
        res("r3", "Firewall", folder = "infra", owned = true, groupIds = listOf("g-noc", "g-fin")),
        res("r4", "ERP", folder = "adm", owned = false, favorite = true, groupIds = listOf("g-fin")),
        res("r5", "Item solto", folder = "sumiu", owned = false),
        res("r6", "Roteador filial", folder = "redes", owned = true),
    )
    private val tree = FolderTree(folders, resources)

    @Test
    fun raizMostraPastasEmOrdemDepoisItensSemPasta() {
        val v = buildListView(resources, tree, "", PasswordFilter.All, "", now)
        assertTrue(v.browsing)
        assertEquals(listOf("adm", "orfa", "infra"), v.folders.map { it.folder.id })
        // Pasta pai invisível e item de pasta que não veio ficam na raiz.
        assertEquals(listOf("r5", "r1"), v.items.map { it.resource.id })
        assertEquals(2, v.count)
        // Quantidade inclui subpastas.
        assertEquals(3, v.folders.first { it.folder.id == "infra" }.count)
    }

    @Test
    fun navegarNaPastaComTrilhaESubir() {
        val v = buildListView(resources, tree, "", PasswordFilter.All, "redes", now)
        assertEquals(listOf("infra", "redes"), v.breadcrumb.map { it.id })
        assertEquals(listOf("r6", "r2"), v.items.map { it.resource.id })
        assertTrue(v.folders.isEmpty())

        val vm = PasswordsViewModel()
        vm.openFolder("redes")
        vm.goUp(tree)
        assertEquals("infra", vm.state.value.folderId)
        vm.goUp(tree)
        assertEquals("", vm.state.value.folderId)
        vm.openCrumb("infra")
        assertEquals("infra", vm.state.value.folderId)
    }

    @Test
    fun pastaQueSumiuVoltaParaRaizEPastaVazia() {
        val v = buildListView(resources, tree, "", PasswordFilter.All, "nao-existe", now)
        assertEquals("", v.folderId)
        val empty = FolderTree(listOf(folder("vazia", "Vazia")), emptyList())
        val ve = buildListView(emptyList(), empty, "", PasswordFilter.All, "vazia", now)
        assertTrue(ve.items.isEmpty() && ve.folders.isEmpty())
        assertEquals("vazia", ve.folderId)
    }

    @Test
    fun ciclosDePastaNaoTravam() {
        val t = FolderTree(listOf(folder("a", "A", "b"), folder("b", "B", "a")), emptyList())
        t.pathTo("a")
        t.totalItems("a")
        t.flatten()
    }

    @Test
    fun buscaProcuraEmTodasAsPastasEMostraCaminho() {
        val v = buildListView(resources, tree, "ROTEADOR", PasswordFilter.All, "adm", now)
        assertFalse(v.browsing)
        assertEquals(listOf("r6"), v.items.map { it.resource.id })
        assertEquals(listOf("infra", "redes"), v.items.single().path!!.map { it.id })
        val none = buildListView(resources, tree, "inexistente", PasswordFilter.All, "", now)
        assertTrue(none.items.isEmpty())
    }

    // ------------------------------------------------------------ filtros e contagens

    @Test
    fun filtrosEContagens() {
        val c = countPasswords(resources, now)
        assertEquals(6, c.all)
        assertEquals(3, c.mine)
        assertEquals(3, c.shared)
        assertEquals(2, c.favorites)
        assertFalse("sem expiração em nenhum item: filtro oculto", c.hasExpiry)

        fun ids(f: PasswordFilter, q: String = "") = buildListView(resources, tree, q, f, "", now).items.map { it.resource.id }
        assertEquals(listOf("r3", "r6", "r1"), ids(PasswordFilter.Mine))
        assertEquals(listOf("r4", "r5", "r2"), ids(PasswordFilter.Shared))
        assertEquals(listOf("r4", "r1"), ids(PasswordFilter.Favorites))
        assertEquals(listOf("r3", "r2"), ids(PasswordFilter.ByGroup("g-noc")))
        // Por pasta: só itens diretos (sem subpastas).
        assertEquals(listOf("r3"), ids(PasswordFilter.ByFolder("infra")))
        // Busca E filtro.
        assertEquals(listOf("r2"), ids(PasswordFilter.Shared, "switch"))
        assertEquals(emptyList<String>(), ids(PasswordFilter.Mine, "switch"))
    }

    @Test
    fun gruposSoOsDaContaEmOrdemComContagem() {
        val groups = listOf(
            group("NOC", member("eu"), id = "g-noc"),
            group("Financeiro", member("eu", manager = true), id = "g-fin"),
            group("Diretoria", member("outro"), id = "g-dir"),
        )
        val choices = groupChoices(groups, "eu", resources)
        assertEquals(listOf("g-fin", "g-noc"), choices.map { it.group.id })
        assertEquals(listOf(2, 2), choices.map { it.count })
        assertTrue(groupChoices(groups, "", resources).isEmpty())
        assertTrue(groupChoices(listOf(group("X", GroupMember("outro", false))), "eu", resources).isEmpty())
    }

    @Test
    fun chipXVoltaATodasEEstadoSemBuscaNoToString() {
        val vm = PasswordsViewModel()
        vm.onQueryChange("banco secreto")
        vm.openPicker(FilterPicker.GROUP)
        vm.onFilterChange(PasswordFilter.ByGroup("g-noc"))
        assertEquals(null, vm.state.value.picker)
        assertEquals(PasswordFilter.ByGroup("g-noc"), vm.state.value.filter)
        vm.clearFilter()
        assertEquals(PasswordFilter.All, vm.state.value.filter)
        assertEquals("banco secreto", vm.state.value.query)
        assertFalse(vm.state.value.toString().contains("banco"))
    }

    // ------------------------------------------------------------ expiração (F4-12)

    @Test
    fun expiradasComRelogioFalso() {
        val list = listOf(
            res("ontem", "A", expired = "2026-12-26T12:00:00+00:00"),
            res("agora", "B", expired = "2026-12-27T12:00:00Z"),
            res("amanha", "C", expired = "2026-12-28T12:00:00+00:00"),
            res("sem", "D", expired = ""),
            res("lixo", "E", expired = "não é data"),
        )
        assertTrue(isExpired(list[0], now))
        assertTrue("vence hoje na hora marcada", isExpired(list[1], now))
        assertFalse(isExpired(list[2], now))
        assertFalse(isExpired(list[3], now))
        assertFalse(isExpired(list[4], now))
        val c = countPasswords(list, now)
        assertTrue(c.hasExpiry)
        assertEquals(2, c.expired)
        val t = FolderTree(emptyList(), list)
        val ids = buildListView(list, t, "", PasswordFilter.Expired, "", now).items.map { it.resource.id }
        assertEquals(setOf("ontem", "agora"), ids.toSet())
        // Um dia depois, o de amanhã também vence.
        assertEquals(3, countPasswords(list, now.plusSeconds(86_400)).expired)
    }

    @Test
    fun dataNoFormatoBrasileiroNoFuso() {
        val sp = ZoneId.of("America/Sao_Paulo")
        assertEquals("26/12/2026", formatDate("2026-12-27T01:00:00+00:00", sp))
        assertEquals("27/12/2026", formatDate("2026-12-27T10:00:00+00:00", sp))
        assertEquals(null, formatDate("", sp))
        assertEquals(null, formatDate("xyz", sp))
    }

    // ------------------------------------------------------------ Detalhe: tipo, URLs, acesso

    @Test
    fun tipoDoItem() {
        assertEquals(ResourceKind.PASSWORD, kindOf(res("1", "a")))
        assertEquals(ResourceKind.PASSWORD_TOTP, kindOf(res("1", "a", type = "v5-default-with-totp", hasTotp = true)))
        assertEquals(ResourceKind.TOTP, kindOf(res("1", "a", type = "v5-totp-standalone", hasPassword = false, hasTotp = true)))
        assertEquals(ResourceKind.OTHER, kindOf(res("1", "a", type = "v5-note", hasPassword = false)))
        assertEquals(ResourceKind.UNSUPPORTED, kindOf(res("1", "a", type = "", hasPassword = false)))
        assertEquals(ResourceKind.UNSUPPORTED, kindOf(res("1", "a", type = "tipo-novo", hasPassword = false)))
        assertTrue(hasProtectedNotes(res("1", "a", type = "password-and-description")))
        assertFalse(hasProtectedNotes(res("1", "a", type = "password-string")))
        assertTrue(hasProtectedFields(res("1", "a", type = "v5-custom-fields", hasPassword = false)))
        assertEquals("https://x.test", subtitleOf(res("1", "a", uris = listOf("https://x.test"))))
        assertEquals("ana", subtitleOf(res("1", "a", username = "ana", uris = listOf("https://x.test"))))
    }

    @Test
    fun urlAbreSoHttpEHttps() {
        assertTrue(isOpenableUrl("https://painel.example.test/login"))
        assertTrue(isOpenableUrl("HTTP://intranet.example.test"))
        assertFalse(isOpenableUrl("painel.example.test"))
        assertFalse(isOpenableUrl("ssh://servidor.example.test"))
        assertFalse(isOpenableUrl("javascript:alert(1)"))
        assertFalse(isOpenableUrl("file:///sdcard/x"))
        assertFalse(isOpenableUrl("intent://x#Intent;end"))
        assertFalse(isOpenableUrl("https://"))
        assertFalse(isOpenableUrl("https://a b.test"))
        assertFalse(isOpenableUrl(""))
    }

    @Test
    fun quemTemAcessoDonosPrimeiroDepoisPorNome() {
        val sorted = sortPermissions(
            listOf(
                perm("Zélia", PermissionLevel.READ),
                perm("NOC", PermissionLevel.UPDATE, PermissionKind.GROUP),
                perm("bruno", PermissionLevel.OWNER),
                perm("Ana", PermissionLevel.OWNER),
                perm("Élcio", PermissionLevel.READ),
            ),
        )
        assertEquals(listOf("Ana", "bruno", "Élcio", "NOC", "Zélia"), sorted.map { it.name })
    }
}
