package app.passgestor.security

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** `AutoLock` com relógio falso (F2-03 item 5; contrato 5.3). */
class AutoLockTest {

    private var now = 1_000_000L
    private val lock = AutoLock(clock = { now })

    private fun advance(ms: Long) {
        now += ms
    }

    private val locked get() = lock.locked.value

    @Test
    fun comecaTravado() {
        assertTrue(locked)
        lock.tick()
        assertTrue(locked)
        lock.onUserInteraction()
        assertTrue(locked) // interação não destrava
    }

    @Test
    fun unlockedDestrava() {
        lock.unlocked()
        assertFalse(locked)
    }

    @Test
    fun inatividadeTravaNoLimiteExato() {
        lock.unlocked()
        advance(119_999)
        lock.tick()
        assertFalse(locked)
        advance(1)
        assertFalse(locked) // só trava no tick
        lock.tick()
        assertTrue(locked)
    }

    @Test
    fun interacaoRenovaPrazo() {
        lock.unlocked()
        advance(100_000)
        lock.onUserInteraction()
        advance(100_000)
        lock.tick()
        assertFalse(locked)
        advance(19_999)
        lock.tick()
        assertFalse(locked)
        advance(1)
        lock.tick()
        assertTrue(locked)
    }

    @Test
    fun unlockedZeraContagem() {
        lock.unlocked()
        advance(119_000)
        lock.lockNow()
        lock.unlocked()
        advance(119_999)
        lock.tick()
        assertFalse(locked)
    }

    @Test
    fun unlockedDepoisDeLongaPausaNaoTravaNaHora() {
        advance(10 * 60_000) // app ficou travado muito tempo
        lock.unlocked()
        lock.tick()
        assertFalse(locked)
    }

    @Test
    fun timeoutPersonalizado() {
        val l = AutoLock(timeoutMillis = 5_000, clock = { now })
        l.unlocked()
        advance(4_999); l.tick(); assertFalse(l.locked.value)
        advance(1); l.tick(); assertTrue(l.locked.value)
    }

    @Test
    fun parametrosInvalidos() {
        assertThrows(IllegalArgumentException::class.java) { AutoLock(timeoutMillis = 0, clock = { now }) }
        assertThrows(IllegalArgumentException::class.java) { lock.expectExternal(0) }
    }

    @Test
    fun lockNowTravaNaHora() {
        lock.unlocked()
        lock.lockNow()
        assertTrue(locked)
    }

    @Test
    fun processStopTrava() {
        lock.unlocked()
        lock.onProcessStop()
        assertTrue(locked)
        lock.onProcessStart()
        assertTrue(locked) // voltar não destrava
    }

    @Test
    fun saidaEsperadaDentroDoPrazoNaoTrava() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.onProcessStop()
        assertFalse(locked)
        advance(60_000) // exatamente no prazo
        lock.onProcessStart()
        assertFalse(locked)
    }

    @Test
    fun saidaEsperadaForaDoPrazoTravaNaVolta() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.onProcessStop()
        advance(60_001)
        lock.onProcessStart()
        assertTrue(locked)
    }

    @Test
    fun saidaEsperadaTickForaDoAppTravaAoPassarDoPrazo() {
        lock.unlocked()
        lock.expectExternal(30_000)
        lock.onProcessStop()
        advance(30_000)
        lock.tick()
        assertFalse(locked)
        advance(1)
        lock.tick()
        assertTrue(locked)
    }

    @Test
    fun saidaEsperadaNaoSuspendeInatividade() {
        // Tolerância maior que o prazo de inatividade: ao voltar, a inatividade ainda vale.
        lock.unlocked()
        lock.expectExternal(300_000)
        lock.onProcessStop()
        advance(120_000)
        lock.onProcessStart()
        assertTrue(locked)
    }

    @Test
    fun toleranciaValeUmaVez() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.onProcessStop()
        advance(1_000)
        lock.onProcessStart()
        assertFalse(locked)
        lock.onProcessStop() // segunda saída sem novo expectExternal
        assertTrue(locked)
    }

    @Test
    fun voltarCancelaToleranciaArmadaSemSaida() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.onProcessStart() // ON_START sem ON_STOP antes
        lock.onProcessStop()
        assertTrue(locked)
    }

    @Test
    fun toleranciaCaducaSemSaida() {
        lock.unlocked()
        lock.expectExternal(60_000)
        advance(60_000)
        lock.onUserInteraction()
        lock.onProcessStop() // no limite ainda vale
        assertFalse(locked)
        lock.onProcessStart()

        lock.expectExternal(60_000)
        advance(60_001)
        lock.onUserInteraction()
        lock.onProcessStop() // caducou
        assertTrue(locked)
    }

    @Test
    fun lockNowCancelaTolerancia() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.lockNow()
        assertTrue(locked)
        lock.onProcessStop()
        assertTrue(locked)
    }

    @Test
    fun lockNowDuranteSaidaEsperadaCancelaPrazo() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.onProcessStop()
        lock.lockNow()
        assertTrue(locked)
        lock.unlocked()
        // Prazo antigo foi descartado: tick após o prazo original não usa awayDeadline.
        advance(61_000)
        lock.tick()
        assertFalse(locked)
    }

    @Test
    fun unlockedCancelaTolerancia() {
        lock.unlocked()
        lock.expectExternal(60_000)
        lock.unlocked()
        lock.onProcessStop()
        assertTrue(locked)
    }

    @Test
    fun saidaEsperadaComAppTravadoContinuaTravado() {
        lock.expectExternal(60_000)
        lock.onProcessStop()
        lock.onProcessStart()
        assertTrue(locked)
    }

    @Test
    fun isExpiredRegraPura() {
        assertFalse(AutoLock.isExpired(0, 119_999, 120_000))
        assertTrue(AutoLock.isExpired(0, 120_000, 120_000))
        assertTrue(AutoLock.isExpired(0, 500_000, 120_000))
        assertFalse(AutoLock.isExpired(100, 100, 120_000))
    }

    // ------------------------------------------------------------------ ciclo de vida

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun startObservaOnStopDoProcesso() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        lock.start(owner.registry)
        lock.start(owner.registry) // repetido não duplica
        lock.unlocked()
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        assertFalse(locked) // pausa (ex.: diálogo do sistema) não trava
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertTrue(locked)
    }

    @Test
    fun startComSaidaEsperadaViaLifecycle() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        lock.start(owner.registry)
        lock.unlocked()
        lock.expectExternal(60_000)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(locked)
        advance(10_000)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertFalse(locked)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertTrue(locked)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun launchTickerChamaTick() = runTest {
        lock.unlocked()
        val job = lock.launchTicker(this, periodMillis = 5_000)
        advance(120_000) // relógio do AutoLock
        advanceTimeBy(4_999); runCurrent()
        assertFalse(locked)
        advanceTimeBy(1); runCurrent()
        assertTrue(locked)
        job.cancel()
    }
}
