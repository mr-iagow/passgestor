package app.passgestor.ui.codes

import app.passgestor.data.ErrorKind
import app.passgestor.data.Resource
import app.passgestor.data.TotpCode
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import java.text.Normalizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F4-11 · Aba Códigos (e F4-13 na aba): só itens com TOTP, ordem, busca, períodos diferentes,
 * erro por linha, erro geral, sessão expirada, vazio. Dados e códigos fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CodesViewModelTest {

    /** Mesma regra de `normalizeForSearch` (A); os testes não dependem do stub. */
    private val norm: (String) -> String = { text ->
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
    }

    private val wifi = resource("r1", "Wi-Fi escritório", username = "admin", totp = false)
    private val vpn = resource("r2", "VPN Ágil", username = "", uris = listOf("https://vpn.exemplo.test"))
    private val erp = resource("r3", "erp", username = "ana@example.com")
    private val avo = resource("r4", "Álvaro conta", username = "alvaro")
    private val unreadable = resource("r5", "", unreadable = true)

    private val fake = FakePassboltGateway().apply {
        strict = false
        resources = listOf(wifi, vpn, erp, avo, unreadable)
        totp = mapOf(
            "r2" to code("r2", "123456", period = 30),
            "r3" to code("r3", "12345678", digits = 8, period = 60),
            "r4" to code("r4", "", period = 0, error = ErrorKind.TOTP_INVALID),
            "r5" to code("r5", "654321", period = 30),
        )
    }

    private var expiredCalls = 0
    private var goneCalls = 0
    private var now = 10_000L

    private fun TestScope.newVm(clock: () -> Long = { now }) = CodesViewModel(
        gateway = fake,
        onSessionExpired = { expiredCalls++ },
        onResourceGone = { goneCalls++ },
        clock = clock,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    )

    private val totpCalls get() = fake.calls.count { it == "totpCodes" }

    // ------------------------------------------------------------ linhas (regras puras)

    @Test
    fun soItensComTotpEmOrdemAlfabeticaSemAcento() {
        val rows = codeRows(fake.resources, emptyMap(), "", norm)
        assertEquals(
            "Álvaro antes de erp e VPN; ilegível no fim; Wi-Fi sem TOTP fora",
            listOf("r4", "r3", "r2", "r5"),
            rows.map { it.resource.id },
        )
        assertTrue(rows.all { it.code == null })
    }

    @Test
    fun buscaPorNomeUsuarioEUrlSemAcentoNemMaiusculas() {
        fun ids(q: String) = codeRows(fake.resources, emptyMap(), q, norm).map { it.resource.id }
        assertEquals(listOf("r2"), ids("AGIL"))
        assertEquals(listOf("r4"), ids("alvaro"))
        assertEquals("usuário", listOf("r3"), ids("ANA@EXAMPLE"))
        assertEquals("URL", listOf("r2"), ids("vpn.exemplo"))
        assertEquals("sem TOTP não aparece na busca", emptyList<String>(), ids("wi-fi"))
        assertEquals("só espaços = sem busca", 4, ids("   ").size)
        assertEquals(emptyList<String>(), ids("nada disso"))
    }

    @Test
    fun segundaLinhaUsuarioOuPrimeiraUrl() {
        assertEquals("ana@example.com", codeSubtitle(erp))
        assertEquals("https://vpn.exemplo.test", codeSubtitle(vpn))
        assertNull(codeSubtitle(unreadable))
    }

    @Test
    fun trocaDePeriodoPorItem() {
        val c30 = code("a", "111111", period = 30)
        val c60 = code("b", "222222", period = 60)
        // 29,9 s → 30,1 s: só o de 30 s trocou de período.
        assertTrue(crossedPeriod(listOf(c30, c60), 29_900, 30_100))
        assertFalse(crossedPeriod(listOf(c60), 29_900, 30_100))
        // 59,9 s → 60,1 s: os dois.
        assertTrue(crossedPeriod(listOf(c60), 59_900, 60_100))
        assertFalse(crossedPeriod(listOf(c30, c60), 31_000, 32_000))
        assertFalse("linha com erro não conta", crossedPeriod(listOf(code("c", "", period = 0, error = ErrorKind.TOTP_INVALID)), 0, 90_000))
    }

    // ------------------------------------------------------------ ViewModel

    @Test
    fun abrirBuscaOsCodigosUmaVezComPeriodosDiferentes() = runTest {
        val vm = newVm()
        vm.open(fake.resources)
        assertTrue("carregando (C1)", vm.state.value.loading)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.loading)
        assertNull(s.error)
        assertEquals(1, totpCalls)
        assertEquals(30, s.codes.getValue("r2").period)
        assertEquals(60, s.codes.getValue("r3").period)
        val rows = codeRows(fake.resources, s.codes, "", norm)
        assertEquals("123456", rows.first { it.resource.id == "r2" }.code?.code)
        assertEquals("12345678", rows.first { it.resource.id == "r3" }.code?.code)
    }

    @Test
    fun listaAindaNaoVeioNaoChamaONucleo() = runTest {
        val vm = newVm()
        vm.open(null)
        vm.onRollover()
        advanceUntilIdle()
        assertEquals(0, totpCalls)
    }

    @Test
    fun vazioSemItensComTotpNaoChamaONucleo() = runTest {
        val vm = newVm()
        vm.open(listOf(wifi))
        vm.onRollover()
        vm.retry()
        advanceUntilIdle()
        assertEquals(0, totpCalls)
        assertTrue(vm.state.value.codes.isEmpty())
        assertTrue(codeRows(listOf(wifi), vm.state.value.codes, "", norm).isEmpty())
    }

    @Test
    fun erroSoNaLinhaDoItem() = runTest {
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        val rows = codeRows(fake.resources, vm.state.value.codes, "", norm)
        assertEquals(ErrorKind.TOTP_INVALID, rows.first { it.resource.id == "r4" }.code?.error)
        assertNull("os outros continuam", rows.first { it.resource.id == "r2" }.code?.error)
        assertNull("erro de linha não é erro geral", vm.state.value.error)
        assertEquals(0, goneCalls)
    }

    @Test
    fun itemIndisponivelRecarregaAListaUmaVez() = runTest {
        fake.totp = fake.totp + ("r2" to code("r2", "", period = 0, error = ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        assertEquals(1, goneCalls)
        vm.onRollover()
        advanceUntilIdle()
        assertEquals("não recarrega de novo a cada período", 1, goneCalls)
        assertEquals(0, expiredCalls)
    }

    @Test
    fun trocaDePeriodoBuscaDeNovo() = runTest {
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        fake.totp = fake.totp + ("r2" to code("r2", "999999", period = 30))
        vm.onRollover()
        advanceUntilIdle()
        assertEquals(2, totpCalls)
        assertEquals("999999", vm.state.value.codes.getValue("r2").code)
    }

    @Test
    fun trocaDePeriodoDuranteABuscaFicaPendenteERodaUmaVez() = runTest {
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        vm.onRollover()
        vm.onRollover()
        assertEquals("só uma em andamento", 1, totpCalls)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("o pedido pendente roda uma vez", 2, totpCalls)
    }

    @Test
    fun respostaQueAtravessouAPeriodoBuscaDeNovoUmaVez() = runTest {
        val times = ArrayDeque(listOf(29_900L, 30_100L, 30_200L, 30_300L))
        val vm = newVm(clock = { times.removeFirstOrNull() ?: 30_400L })
        vm.open(fake.resources)
        advanceUntilIdle()
        assertEquals(2, totpCalls)
    }

    @Test
    fun servidorInacessivelMostraErroGeralSemCodigosVelhos() = runTest {
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        assertTrue(vm.state.value.codes.isNotEmpty())

        fake.readErrors["totpCodes"] = error(ErrorKind.UNREACHABLE, "timeout")
        vm.onRollover()
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.error?.kind)
        assertTrue("dados de antes não ficam como atuais", vm.state.value.codes.isEmpty())
        assertEquals(0, expiredCalls)

        fake.readErrors.remove("totpCodes")
        vm.retry()
        assertTrue(vm.state.value.loading)
        assertNull(vm.state.value.error)
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertEquals(4, vm.state.value.codes.size)
    }

    @Test
    fun erroDoServidorECertificadoSaoErroGeral() = runTest {
        for (kind in listOf(ErrorKind.UNKNOWN, ErrorKind.CERTIFICATE)) {
            fake.readErrors["totpCodes"] = error(kind, "falha fictícia")
            val vm = newVm()
            vm.open(fake.resources)
            advanceUntilIdle()
            assertEquals(kind, vm.state.value.error?.kind)
        }
        assertEquals(0, expiredCalls)
    }

    @Test
    fun sessaoExpiradaAvisaORepositorio() = runTest {
        val vm = newVm()
        vm.open(fake.resources)
        advanceUntilIdle()
        fake.readErrors["totpCodes"] = error(ErrorKind.SESSION_EXPIRED, "401")
        vm.onRollover()
        advanceUntilIdle()
        assertEquals(1, expiredCalls)
        assertTrue("código some da tela (C20)", vm.state.value.codes.isEmpty())
        assertNull(vm.state.value.error)
    }

    @Test
    fun buscaFicaNoViewModelEEstadoNaoMostraCodigo() = runTest {
        val vm = newVm()
        vm.onQueryChange("vpn")
        vm.open(fake.resources)
        advanceUntilIdle()
        assertEquals("vpn", vm.state.value.query)
        val text = vm.state.value.toString()
        assertFalse(text.contains("123456"))
        assertFalse(text.contains("vpn"))
    }

    // ------------------------------------------------------------ auxiliares

    private fun resource(
        id: String,
        name: String,
        username: String = "",
        uris: List<String> = emptyList(),
        totp: Boolean = true,
        unreadable: Boolean = false,
    ) = Resource(
        id = id, name = name, username = username, uris = uris, description = "", folderParentId = "",
        type = if (totp) "v5-default-with-totp" else "v5-default", hasPassword = true, hasTotp = totp,
        favorite = false, owned = true, groupIds = emptyList(), modified = "", expired = "", unreadable = unreadable,
    )

    private fun code(id: String, value: String, digits: Int = 6, period: Int = 30, error: ErrorKind? = null) =
        TotpCode(id = id, code = value, digits = digits, period = period, remaining = period, error = error)
}
