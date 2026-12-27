package app.passgestor.ui.main

import app.passgestor.security.CallEntry
import java.time.Instant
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** F2-17 · Tela do registro de chamadas com fonte falsa (só caminho e status; nada de dados de usuário). */
@OptIn(ExperimentalCoroutinesApi::class)
class CallLogViewModelTest {

    private class FakeSource(var entries: List<CallEntry>) : CallLogSource {
        var listCalls = 0
        var clearCalls = 0
        var listError: RuntimeException? = null
        var clearError: RuntimeException? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun list(): List<CallEntry> {
            listCalls++
            gate?.await()
            listError?.let { throw it }
            return entries
        }

        override suspend fun clear() {
            clearCalls++
            gate?.await()
            clearError?.let { throw it }
            entries = emptyList()
        }
    }

    private val ok = entry("/users.json", 200, "ok")
    private val http = entry("/groups.json", 500, "http_error")
    private val timeout = entry("/auth/login.json", 0, "timeout")
    private val source = FakeSource(listOf(ok, http, timeout))

    private fun TestScope.newVm() =
        CallLogViewModel(source, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    @Test
    fun openLeORegistro() = runTest {
        val vm = newVm()
        assertFalse(vm.state.value.canClear)
        vm.open()
        assertTrue(vm.state.value.loading)
        assertFalse("sem apagar durante a leitura", vm.state.value.canClear)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf(ok, http, timeout), s.entries)
        assertTrue(s.loaded)
        assertFalse(s.loading)
        assertFalse(s.failed)
        assertEquals(2, s.errorCount)
        assertTrue(s.canClear)
    }

    @Test
    fun abrirDeNovoAtualizaSemIndicadorDePrimeiraCarga() = runTest {
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        source.entries = listOf(ok)
        vm.open()
        assertTrue(vm.state.value.refreshing)
        assertFalse(vm.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf(ok), vm.state.value.entries)
        assertEquals(2, source.listCalls)
    }

    @Test
    fun refreshDuranteLeituraEIgnorado() = runTest {
        source.gate = CompletableDeferred()
        val vm = newVm()
        vm.open()
        vm.refresh()
        vm.open()
        advanceUntilIdle()
        source.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, source.listCalls)
    }

    @Test
    fun soErrosFiltraOQueNaoEOk() = runTest {
        val odd = entry("/x.json", 200, "algo_novo")
        source.entries = listOf(ok, http, timeout, odd)
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        vm.setOnlyErrors(true)
        assertEquals(listOf(http, timeout, odd), vm.state.value.visible)
        vm.setOnlyErrors(false)
        assertEquals(4, vm.state.value.visible.size)
    }

    @Test
    fun falhaAoLerMarcaFalha() = runTest {
        source.listError = IllegalStateException("arquivo")
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertTrue(vm.state.value.loaded)
        assertFalse(vm.state.value.loading)

        source.listError = null
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertEquals(3, vm.state.value.entries.size)
    }

    @Test
    fun apagarPedeConfirmacao() = runTest {
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        vm.confirmClear()
        advanceUntilIdle()
        assertEquals("sem confirmação aberta não apaga", 0, source.clearCalls)

        vm.askClear()
        assertTrue(vm.state.value.confirmingClear)
        vm.dismissClear()
        assertFalse(vm.state.value.confirmingClear)
        assertEquals(0, source.clearCalls)

        vm.askClear()
        vm.confirmClear()
        assertTrue(vm.state.value.clearing)
        assertFalse(vm.state.value.confirmingClear)
        assertFalse(vm.state.value.canClear)
        advanceUntilIdle()
        assertEquals(1, source.clearCalls)
        assertTrue(vm.state.value.entries.isEmpty())
        assertFalse(vm.state.value.clearing)
        assertFalse("lista vazia: Apagar desabilitado", vm.state.value.canClear)
    }

    @Test
    fun listaVaziaNaoAbreConfirmacao() = runTest {
        source.entries = emptyList()
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
        assertFalse(vm.state.value.canClear)
        vm.askClear()
        assertFalse(vm.state.value.confirmingClear)
        assertEquals(0, vm.state.value.errorCount)
    }

    @Test
    fun falhaAoApagarMantemListaEMarcaFalha() = runTest {
        source.clearError = IllegalStateException("disco")
        val vm = newVm()
        vm.open()
        advanceUntilIdle()
        vm.askClear()
        vm.confirmClear()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)
        assertFalse(vm.state.value.clearing)
        assertEquals(3, vm.state.value.entries.size)
    }

    @Test
    fun confirmarDuasVezesApagaUmaVez() = runTest {
        source.gate = CompletableDeferred()
        val vm = newVm()
        source.gate!!.complete(Unit)
        vm.open()
        advanceUntilIdle()
        source.gate = CompletableDeferred()
        vm.askClear()
        vm.confirmClear()
        vm.confirmClear()
        vm.refresh() // leitura durante o apagamento é ignorada
        advanceUntilIdle()
        source.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, source.clearCalls)
        assertEquals(1, source.listCalls)
    }

    private fun entry(path: String, status: Int, outcome: String) =
        CallEntry(Instant.parse("2026-12-27T10:00:00Z"), "GET", path, status, 182, outcome)
}
