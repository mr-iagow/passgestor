package app.passgestor.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.security.VaultResult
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
 * F3-08 · "Permitir alterações" com cofre (confirmação) e gateway falsos: cada resultado da
 * biometria, setReadOnly(false) só com Ok, desligar, sessão expirada, biometria trocada e
 * fim da área logada (bloqueio/logoff). Sem chave, passphrase ou servidor reais.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WritesViewModelTest {

    private val fake = FakePassboltGateway().apply { forceLoggedIn() }

    private fun TestScope.newVm() =
        WritesViewModel(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    /** Confirmação falsa: conta as chamadas e devolve [result]. */
    private class Confirm(var result: VaultResult<Unit>) {
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        var error: RuntimeException? = null
        suspend operator fun invoke(): VaultResult<Unit> {
            calls++
            gate?.await()
            error?.let { throw it }
            return result
        }
    }

    private fun ok() = Confirm(VaultResult.Ok(Unit))

    // ------------------------------------------------------------ ligar

    @Test
    fun comecaDesligado() = runTest {
        val vm = newVm()
        assertEquals(WritesUiState(), vm.state.value)
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun okLigaESoEntaoPedeSetReadOnlyFalse() = runTest {
        val vm = newVm()
        val confirm = ok()
        confirm.gate = CompletableDeferred()
        vm.enable { confirm() }
        assertTrue("prompt aberto: interruptor desabilitado (C1)", vm.state.value.busy)
        advanceUntilIdle()
        assertTrue("nada pedido ao núcleo antes do Ok", fake.readOnlyRequests.isEmpty())
        assertFalse(vm.enabled.value)

        confirm.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(false), fake.readOnlyRequests)
        assertFalse(fake.readOnly)
        assertTrue(vm.enabled.value)
        val s = vm.state.value
        assertTrue(s.enabled)
        assertFalse(s.busy)
        assertNull(s.notice)
        assertEquals(1, confirm.calls)
    }

    @Test
    fun ligadoSoDepoisDoSetReadOnly() = runTest {
        val vm = newVm()
        fake.gate = CompletableDeferred()
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        assertEquals(listOf(false), fake.readOnlyRequests)
        assertFalse("setReadOnly em andamento: ainda desligado", vm.enabled.value)
        assertTrue(vm.state.value.busy)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.enabled.value)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun cancelledContinuaDesligadoSemMensagem() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Cancelled }
        advanceUntilIdle()
        assertEquals(WritesUiState(), vm.state.value)
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun tooManyFailuresELockedOutMostramMuitasTentativas() = runTest {
        for (r in listOf(VaultResult.TooManyFailures, VaultResult.LockedOut)) {
            val vm = newVm()
            vm.enable { r }
            advanceUntilIdle()
            assertEquals("$r", WritesNotice.TOO_MANY_ATTEMPTS, vm.state.value.notice)
            assertFalse(vm.enabled.value)
            assertFalse(vm.state.value.busy)
        }
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun errorMostraFalhaDaBiometria() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Error }
        advanceUntilIdle()
        assertEquals(WritesNotice.BIOMETRIC_ERROR, vm.state.value.notice)
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun excecaoNaConfirmacaoViraErroDaBiometria() = runTest {
        val vm = newVm()
        val confirm = ok().apply { error = IllegalStateException("falha fictícia") }
        vm.enable { confirm() }
        advanceUntilIdle()
        assertEquals(WritesNotice.BIOMETRIC_ERROR, vm.state.value.notice)
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun noAccountMostraBiometriaInativa() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.NoAccount }
        advanceUntilIdle()
        assertEquals(WritesNotice.NO_BIOMETRIC, vm.state.value.notice)
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnlyRequests.isEmpty())
    }

    @Test
    fun invalidatedMarcaCofreApagadoEBloqueiaNovasTentativas() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Invalidated }
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.invalidated)
        assertFalse(s.enabled)
        assertFalse(s.busy)
        assertNull(s.notice)
        assertTrue(fake.readOnlyRequests.isEmpty())

        val again = ok()
        vm.enable { again() }
        advanceUntilIdle()
        assertEquals("sem cofre, não abre o prompt de novo", 0, again.calls)
        assertFalse(vm.enabled.value)
    }

    @Test
    fun consumeNoticeLimpa() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Error }
        advanceUntilIdle()
        vm.consumeNotice()
        assertNull(vm.state.value.notice)
    }

    @Test
    fun umaConfirmacaoPorVez() = runTest {
        val vm = newVm()
        val confirm = ok().apply { gate = CompletableDeferred() }
        vm.enable { confirm() }
        vm.enable { confirm() }
        advanceUntilIdle()
        assertEquals(1, confirm.calls)
        confirm.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.enabled.value)
        vm.enable { confirm() }
        advanceUntilIdle()
        assertEquals("já ligado: não pede biometria de novo (item 8)", 1, confirm.calls)
        assertEquals(listOf(false), fake.readOnlyRequests)
    }

    @Test
    fun falhaNoSetReadOnlyFalseContinuaDesligado() = runTest {
        val vm = newVm()
        fake.setReadOnlyResults.add(FakePassboltGateway.raw("falha fictícia no núcleo"))
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        assertFalse(vm.enabled.value)
        assertTrue(fake.readOnly)
        assertEquals(WritesNotice.ENABLE_FAILED, vm.state.value.notice)
        assertFalse(vm.state.value.sessionExpired)
        assertFalse(vm.state.value.busy)
    }

    // ------------------------------------------------------------ sessão expirada

    @Test
    fun sessaoExpiradaAoLigar() = runTest {
        val vm = newVm()
        fake.setReadOnlyResults.add(FakePassboltGateway.error(ErrorKind.SESSION_EXPIRED))
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue("MainShell vai ao Desbloqueio (C5)", s.sessionExpired)
        assertFalse(s.enabled)
        assertFalse(vm.enabled.value)
        assertNull("sem mensagem extra além do Desbloqueio", s.notice)

        val again = ok()
        vm.enable { again() }
        advanceUntilIdle()
        assertEquals("sessão expirada: não abre o prompt", 0, again.calls)
    }

    @Test
    fun sessaoExpiradaSemLoginNoFalso() = runTest {
        fake.logout() // strict: setReadOnly sem sessão → SESSION_EXPIRED
        val vm = newVm()
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        assertTrue(vm.state.value.sessionExpired)
        assertFalse(vm.enabled.value)
    }

    @Test
    fun sessaoExpiradaAoDesligar() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        fake.setReadOnlyResults.add(FakePassboltGateway.error(ErrorKind.SESSION_EXPIRED))
        vm.disable()
        advanceUntilIdle()
        assertTrue(vm.state.value.sessionExpired)
        assertFalse(vm.enabled.value)
        assertNull(vm.state.value.notice)
    }

    // ------------------------------------------------------------ desligar

    @Test
    fun desligarSemBiometriaEAcoesSomemNaHora() = runTest {
        val vm = newVm()
        val confirm = ok()
        vm.enable { confirm() }
        advanceUntilIdle()
        assertTrue(vm.enabled.value)

        fake.gate = CompletableDeferred()
        vm.disable()
        assertFalse("ações somem antes da resposta do núcleo (item 5)", vm.enabled.value)
        assertTrue(vm.state.value.busy)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(false, true), fake.readOnlyRequests)
        assertTrue(fake.readOnly)
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.notice)
        assertEquals("desligar não pede biometria", 1, confirm.calls)
    }

    @Test
    fun desligarJaDesligadoNaoFazNada() = runTest {
        val vm = newVm()
        vm.disable()
        advanceUntilIdle()
        assertTrue(fake.readOnlyRequests.isEmpty())
        assertEquals(WritesUiState(), vm.state.value)
    }

    @Test
    fun falhaAoDesligarAvisaEContinuaDesligadoNaTela() = runTest {
        val vm = newVm()
        vm.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        fake.setReadOnlyResults.add(FakePassboltGateway.raw("falha fictícia no núcleo"))
        vm.disable()
        advanceUntilIdle()
        assertFalse(vm.enabled.value)
        assertEquals(WritesNotice.DISABLE_FAILED, vm.state.value.notice)
        assertFalse(vm.state.value.sessionExpired)
    }

    @Test
    fun religarPedeBiometriaDeNovo() = runTest {
        val vm = newVm()
        val confirm = ok()
        vm.enable { confirm() }
        advanceUntilIdle()
        vm.disable()
        advanceUntilIdle()
        vm.enable { confirm() }
        advanceUntilIdle()
        assertEquals(2, confirm.calls)
        assertTrue(vm.enabled.value)
        assertEquals(listOf(false, true, false), fake.readOnlyRequests)
    }

    // ------------------------------------------------------------ bloqueio / logoff (item 6)

    @Test
    fun fimDaAreaLogadaVoltaAoSomenteLeitura() = runTest {
        val store = ViewModelStore()
        val vm = newVm()
        val provider = ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
        })
        val held = provider[WritesViewModel::class.java]
        held.enable { VaultResult.Ok(Unit) }
        advanceUntilIdle()
        assertTrue(held.enabled.value)

        store.clear() // bloqueio, sessão expirada ou logoff: o store do MainShell some
        assertFalse(held.enabled.value)
        assertFalse(held.state.value.enabled)

        // Sessão nova do núcleo já começa em somente leitura; o ViewModel novo, desligado.
        fake.forceLoggedIn()
        assertTrue(fake.readOnly)
        val next = newVm()
        assertFalse(next.enabled.value)
    }
}
