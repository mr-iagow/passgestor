package app.passgestor.ui.main

import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3-05 itens 8-14 e 18 · Aba Atividade e "Atividade recente" com fonte falsa: recentes = 3,
 * aviso antes do seletor, exportar (sucesso, falha, bytes zerados). Dados fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityViewModelTest {

    private class FakeSource(var entries: List<ActivityEntry>) : ActivitySource {
        var calls = 0
        var error: RuntimeException? = null
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun list(): List<ActivityEntry> {
            calls++
            gate?.await()
            error?.let { throw it }
            return entries
        }
    }

    private val now = Instant.parse("2026-12-27T13:00:00Z")

    private fun e(i: Int) = ActivityEntry(
        now.minusSeconds(i.toLong()), "Ana Souza", "ana@example.com", ActivityAction.SUSPEND,
        "id-$i", "Usuário $i", "u$i@example.com", "", ActivityOutcome.SUCCESS, "",
    )

    private val five = List(5) { e(it) }
    private val source = FakeSource(five)

    private fun TestScope.newVm(): ActivityViewModel {
        val d = StandardTestDispatcher(testScheduler)
        return ActivityViewModel(source, CoroutineScope(SupervisorJob() + d), d)
    }

    private suspend fun TestScope.opened(): ActivityViewModel = newVm().also {
        it.open()
        advanceUntilIdle()
    }

    // ------------------------------------------------------------ leitura

    @Test
    fun openLeERecentesSaoAs3Ultimas() = runTest {
        val vm = newVm()
        assertFalse(vm.state.value.loaded)
        vm.open()
        assertTrue(vm.state.value.loading)
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.loaded)
        assertFalse(s.loading)
        assertEquals(five, s.entries)
        assertEquals(3, ActivityUiState.RECENT_COUNT)
        assertEquals(five.take(3), s.recent)
    }

    @Test
    fun recentesComMenosDe3EVazio() = runTest {
        source.entries = five.take(2)
        val vm = opened()
        assertEquals(five.take(2), vm.state.value.recent)
        source.entries = emptyList()
        vm.open()
        advanceUntilIdle()
        assertTrue(vm.state.value.recent.isEmpty())
        assertTrue(vm.state.value.loaded)
    }

    @Test
    fun abrirDeNovoAtualiza() = runTest {
        val vm = opened()
        source.entries = listOf(e(9))
        vm.open()
        assertTrue(vm.state.value.refreshing)
        assertFalse(vm.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf(e(9)), vm.state.value.entries)
        assertEquals(2, source.calls)
    }

    @Test
    fun umaLeituraPorVez() = runTest {
        val vm = newVm()
        source.gate = CompletableDeferred()
        vm.open()
        vm.open()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, source.calls)
        source.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.loaded)
    }

    @Test
    fun falhaNaLeituraMantemOQueTinha() = runTest {
        val vm = opened()
        source.error = IllegalStateException("falha fictícia")
        vm.refresh()
        advanceUntilIdle()
        assertEquals(five, vm.state.value.entries)
        assertFalse(vm.state.value.refreshing)
    }

    // ------------------------------------------------------------ exportar: aviso

    @Test
    fun exportarComListaVaziaNaoAbreAviso() = runTest {
        source.entries = emptyList()
        val vm = opened()
        assertFalse(vm.state.value.canExport)
        vm.askExport()
        assertFalse(vm.state.value.confirmingExport)
        assertFalse(vm.confirmExport())
    }

    @Test
    fun avisoAntesDoSeletor() = runTest {
        val vm = opened()
        assertTrue(vm.state.value.canExport)
        assertFalse("sem aviso, não abre o seletor", vm.confirmExport())

        vm.askExport()
        assertTrue(vm.state.value.confirmingExport)
        vm.dismissExport()
        assertFalse("Cancelar fecha o aviso", vm.state.value.confirmingExport)
        assertFalse(vm.confirmExport())

        vm.askExport()
        assertTrue("Continuar abre o seletor", vm.confirmExport())
        assertFalse(vm.state.value.confirmingExport)
        assertFalse("uma vez só", vm.confirmExport())
    }

    @Test
    fun semExportarDuranteLeitura() = runTest {
        val vm = opened()
        source.gate = CompletableDeferred()
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.canExport)
        vm.askExport()
        assertFalse(vm.state.value.confirmingExport)
        source.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.canExport)
    }

    // ------------------------------------------------------------ exportar: gravação

    @Test
    fun exportarGravaEZeraOsBytes() = runTest {
        val vm = opened()
        var encoded: List<ActivityEntry>? = null
        val buffer = byteArrayOf(1, 2, 3, 4)
        var written: ByteArray? = null
        var writtenCopy: ByteArray? = null
        vm.export(
            encode = { encoded = it; buffer },
            write = { written = it; writtenCopy = it.copyOf() },
        )
        assertTrue(vm.state.value.exporting)
        assertFalse(vm.state.value.canExport)
        advanceUntilIdle()
        assertEquals(five, encoded)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), writtenCopy)
        assertTrue("mesmo buffer", written === buffer)
        assertArrayEquals("bytes do CSV zerados depois de gravar", ByteArray(4), buffer)
        val s = vm.state.value
        assertFalse(s.exporting)
        assertEquals(ExportResult.Saved(5), s.exportResult)

        vm.consumeExportResult()
        assertNull(vm.state.value.exportResult)
    }

    @Test
    fun falhaAoGravar() = runTest {
        val vm = opened()
        val buffer = byteArrayOf(9, 9)
        vm.export(encode = { buffer }, write = { throw java.io.IOException("disco cheio (fictício)") })
        advanceUntilIdle()
        assertEquals(ExportResult.Failed, vm.state.value.exportResult)
        assertFalse(vm.state.value.exporting)
        assertArrayEquals("zerado mesmo na falha", ByteArray(2), buffer)
    }

    @Test
    fun falhaAoMontar() = runTest {
        val vm = opened()
        var wrote = false
        vm.export(encode = { throw IllegalStateException("falha fictícia") }, write = { wrote = true })
        advanceUntilIdle()
        assertEquals(ExportResult.Failed, vm.state.value.exportResult)
        assertFalse(wrote)
    }

    @Test
    fun exportarSemEntradasOuDuasVezesNaoFazNada() = runTest {
        source.entries = emptyList()
        val empty = opened()
        var calls = 0
        empty.export(encode = { calls++; ByteArray(0) }, write = {})
        advanceUntilIdle()
        assertEquals(0, calls)
        assertNull(empty.state.value.exportResult)

        source.entries = five
        val vm = opened()
        val gate = CompletableDeferred<Unit>()
        vm.export(encode = { calls++; ByteArray(1) }, write = { gate.await() })
        vm.export(encode = { calls++; ByteArray(1) }, write = {})
        advanceUntilIdle()
        assertEquals("um exportar por vez", 1, calls)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(ExportResult.Saved(5), vm.state.value.exportResult)
    }
}
