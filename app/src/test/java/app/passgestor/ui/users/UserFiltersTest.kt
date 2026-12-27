package app.passgestor.ui.users

import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway.Companion.group
import app.passgestor.fakes.FakePassboltGateway.Companion.member
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3-12 · Filtro avançado: cada critério, OU dentro e E entre critérios, busca, 30/60/90 dias
 * com relógio fixo, "Nunca entrou", "Sem nenhum grupo", atalhos, contador, vazio, sheet.
 * Dados fictícios (@example.com).
 */
class UserFiltersTest {

    private val now = Instant.parse("2026-12-27T13:00:00Z")

    private val ana = user("ana@example.com", "Ana", "Souza", role = "admin", id = "u-ana", lastLogin = "2026-12-26T10:00:00+00:00")
    private val bruno = user("bruno@example.com", "Bruno", "Lima", id = "u-bruno", lastLogin = "2026-11-27T13:00:00Z") // 30 dias exatos
    private val carla = user("carla@example.com", "Carla", "Dias", status = UserStatus.PENDING, id = "u-carla", lastLogin = "")
    private val diego = user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED, id = "u-diego", lastLogin = "2026-09-01T09:00:00-03:00")
    private val eva = user("eva@example.com", "Eva", "Prado", role = "operador", id = "u-eva", lastLogin = "data estranha")
    private val users = listOf(ana, bruno, carla, diego, eva)

    private val noc = group("NOC", member("u-ana"), member("u-bruno", manager = true), id = "g-noc")
    private val suporte = group("Suporte", member("u-diego"), id = "g-sup")
    private val groups = listOf(noc, suporte)

    private fun ids(f: UserFilters, query: String = "", g: List<app.passgestor.data.Group>? = groups) =
        filterUsers(users, query, f, g, now).map { it.id }

    @Test
    fun semCriterioMostraTodos() {
        assertEquals(users.map { it.id }, ids(UserFilters()))
        assertTrue(UserFilters().isEmpty)
        assertEquals(0, UserFilters().activeCount)
    }

    @Test
    fun statusOuDentroDoCriterio() {
        assertEquals(listOf("u-carla"), ids(UserFilters(statuses = setOf(UserStatus.PENDING))))
        assertEquals(listOf("u-carla", "u-diego"), ids(UserFilters(statuses = setOf(UserStatus.PENDING, UserStatus.SUSPENDED))))
    }

    @Test
    fun papelOuDentroDoCriterio() {
        assertEquals(listOf("u-ana"), ids(UserFilters(roles = setOf("admin"))))
        assertEquals(listOf("u-ana", "u-eva"), ids(UserFilters(roles = setOf("admin", "operador"))))
    }

    @Test
    fun grupoMembroOuGerenteESemNenhum() {
        assertEquals(listOf("u-ana", "u-bruno"), ids(UserFilters(groupIds = setOf("g-noc"))))
        assertEquals(listOf("u-ana", "u-bruno", "u-diego"), ids(UserFilters(groupIds = setOf("g-noc", "g-sup"))))
        assertEquals(listOf("u-carla", "u-eva"), ids(UserFilters(noGroup = true)))
        assertEquals("sem grupo OU NOC", listOf("u-ana", "u-bruno", "u-carla", "u-eva"), ids(UserFilters(groupIds = setOf("g-noc"), noGroup = true)))
        assertEquals("grupos ainda não carregados: critério ignorado", users.map { it.id }, ids(UserFilters(groupIds = setOf("g-noc")), g = null))
    }

    @Test
    fun ultimoAcessoLimitesComRelogioFixo() {
        assertEquals(listOf("u-carla"), ids(UserFilters(lastAccess = LastAccess.NEVER)))
        assertEquals("30 dias exatos não entra", listOf("u-diego"), ids(UserFilters(lastAccess = LastAccess.OVER_30)))
        assertEquals(listOf("u-diego"), ids(UserFilters(lastAccess = LastAccess.OVER_90)))
        assertTrue(matchesLastAccess("2026-11-27T12:59:59.999Z", LastAccess.OVER_30, now))
        assertFalse(matchesLastAccess("2026-11-27T13:00:00Z", LastAccess.OVER_30, now))
        assertTrue(matchesLastAccess("2026-10-28T12:59:59Z", LastAccess.OVER_60, now))
        assertFalse(matchesLastAccess("2026-10-28T13:00:00Z", LastAccess.OVER_60, now))
        assertTrue(matchesLastAccess("2026-09-28T12:59:59Z", LastAccess.OVER_90, now))
        assertFalse(matchesLastAccess("2026-09-28T13:00:00Z", LastAccess.OVER_90, now))
        assertTrue("fuso respeitado", matchesLastAccess("2026-11-27T09:59:59-03:00", LastAccess.OVER_30, now))
        assertFalse("vazio não é 'mais de N dias'", matchesLastAccess("", LastAccess.OVER_30, now))
        assertFalse("formato desconhecido fora dos dois", matchesLastAccess("data estranha", LastAccess.OVER_30, now))
        assertFalse(matchesLastAccess("data estranha", LastAccess.NEVER, now))
        assertTrue(matchesLastAccess("  ", LastAccess.NEVER, now))
        assertTrue(matchesLastAccess("qualquer", LastAccess.ANY, now))
    }

    @Test
    fun eEntreCriteriosEComBusca() {
        val f = UserFilters(statuses = setOf(UserStatus.ACTIVE), groupIds = setOf("g-noc"))
        assertEquals(listOf("u-ana", "u-bruno"), ids(f))
        assertEquals(listOf("u-ana"), ids(f.copy(roles = setOf("admin"))))
        assertEquals(listOf("u-bruno"), ids(f, query = "LIMA"))
        assertTrue(ids(f.copy(lastAccess = LastAccess.OVER_90)).isEmpty())
        assertEquals(listOf("u-diego"), ids(UserFilters(groupIds = setOf("g-sup"), lastAccess = LastAccess.OVER_90)))
    }

    @Test
    fun contadorERemoverCriterio() {
        val f = UserFilters(statuses = setOf(UserStatus.ACTIVE), roles = setOf("admin"), groupIds = setOf("g-noc"), lastAccess = LastAccess.NEVER)
        assertEquals(listOf(FilterCriterion.STATUS, FilterCriterion.ROLE, FilterCriterion.GROUP, FilterCriterion.LAST_ACCESS), f.active)
        assertEquals(4, f.activeCount)
        assertEquals(3, f.without(FilterCriterion.ROLE).activeCount)
        assertEquals(UserFilters(roles = setOf("admin"), groupIds = setOf("g-noc"), lastAccess = LastAccess.NEVER), f.without(FilterCriterion.STATUS))
        assertFalse(UserFilters(noGroup = true).without(FilterCriterion.GROUP).hasGroup)
        assertEquals(1, UserFilters(noGroup = true).activeCount)
    }

    @Test
    fun toggles() {
        val f = UserFilters().toggleStatus(UserStatus.ACTIVE).toggleRole("admin").toggleGroup("g-noc").toggleNoGroup()
        assertEquals(setOf(UserStatus.ACTIVE), f.statuses)
        assertEquals(UserFilters(), f.toggleStatus(UserStatus.ACTIVE).toggleRole("admin").toggleGroup("g-noc").toggleNoGroup())
    }

    @Test
    fun atalhosEquivalentes() {
        assertEquals(UserFilters(), UserFilter.ALL.toFilters())
        assertEquals(UserFilters(statuses = setOf(UserStatus.ACTIVE)), UserFilter.ACTIVE.toFilters())
        assertEquals(UserFilters(roles = setOf("admin")), UserFilter.ADMINS.toFilters())
        for (s in UserFilter.entries) assertEquals(s, s.toFilters().shortcut())
        assertNull("dois status não é atalho", UserFilters(statuses = setOf(UserStatus.ACTIVE, UserStatus.PENDING)).shortcut())
        assertNull(UserFilters(statuses = setOf(UserStatus.ACTIVE), roles = setOf("admin")).shortcut())
        // Mesma lista do filtro rápido da Fase 2.
        for (s in UserFilter.entries) {
            assertEquals("$s", filterUsers(users, "", s).map { it.id }, ids(s.toFilters()))
        }
    }

    @Test
    fun vazio() {
        assertTrue(ids(UserFilters(statuses = setOf(UserStatus.PENDING), roles = setOf("admin"))).isEmpty())
        assertTrue(filterUsers(emptyList(), "", UserFilters(noGroup = true), groups, now).isEmpty())
    }

    @Test
    fun papeisDaListaCarregada() {
        assertEquals(listOf("admin", "operador", "user"), rolesIn(users))
        assertEquals(listOf("user"), rolesIn(listOf(user("x@example.com"), user("y@example.com", role = " ".trim()))))
        assertTrue(rolesIn(emptyList()).isEmpty())
    }

    // ------------------------------------------------------------ UsersViewModel (sheet)

    private val vm = UsersViewModel(clock = { now })

    @Test
    fun sheetRascunhoAplicarEDescartar() {
        vm.openFilters()
        assertEquals(UserFilters(), vm.state.value.draft)
        val draft = UserFilters(statuses = setOf(UserStatus.SUSPENDED))
        vm.onDraftChange(draft)
        assertEquals("lista não muda até aplicar", 5, vm.visible(users, groups).size)
        assertEquals("prévia do Aplicar (N)", 1, vm.previewCount(users, groups))
        vm.applyFilters()
        assertNull(vm.state.value.draft)
        assertEquals(listOf("u-diego"), vm.visible(users, groups).map { it.id })
        assertEquals(UserFilter.SUSPENDED, vm.state.value.shortcut)

        vm.openFilters()
        vm.onDraftChange(UserFilters(roles = setOf("admin")))
        vm.dismissFilters()
        assertNull(vm.state.value.draft)
        assertEquals("descartado", draft, vm.state.value.filters)
    }

    @Test
    fun rascunhoSemSheetIgnorado() {
        vm.onDraftChange(UserFilters(roles = setOf("admin")))
        assertNull(vm.state.value.draft)
        vm.applyFilters()
        assertEquals(UserFilters(), vm.state.value.filters)
    }

    @Test
    fun chipsELimparMantemBusca() {
        vm.onQueryChange("a")
        vm.openFilters()
        vm.onDraftChange(UserFilters(statuses = setOf(UserStatus.ACTIVE), roles = setOf("admin")))
        vm.applyFilters()
        assertNull("não é atalho", vm.state.value.shortcut)
        assertEquals(UserFilter.ALL, vm.state.value.filter)
        vm.clearCriterion(FilterCriterion.ROLE)
        assertEquals(UserFilters(statuses = setOf(UserStatus.ACTIVE)), vm.state.value.filters)
        assertEquals(UserFilter.ACTIVE, vm.state.value.shortcut)
        vm.clearFilters()
        assertEquals(UserFilters(), vm.state.value.filters)
        assertEquals("busca fica", "a", vm.state.value.query)
    }

    @Test
    fun atalhoTrocaFiltroInteiroEFechaSheet() {
        vm.openFilters()
        vm.onDraftChange(UserFilters(roles = setOf("operador"), lastAccess = LastAccess.NEVER))
        vm.onFilterChange(UserFilter.PENDING)
        assertNull(vm.state.value.draft)
        assertEquals(UserFilter.PENDING.toFilters(), vm.state.value.filters)
    }

    @Test
    fun contadorNdeM() {
        vm.onFilterChange(UserFilter.ADMINS)
        assertEquals(1, vm.visible(users, groups).size)
        assertEquals(5, countUsers(users).all)
    }

    @Test
    fun filtroContinuaDepoisDeRecarregarALista() {
        vm.onFilterChange(UserFilter.SUSPENDED)
        val reloaded = users.map { if (it.id == "u-bruno") it.copy(status = UserStatus.SUSPENDED) else it }
        assertEquals(listOf("u-bruno", "u-diego"), vm.visible(reloaded, groups).map { it.id })
    }
}
