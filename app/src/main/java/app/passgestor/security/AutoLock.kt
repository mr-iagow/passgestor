package app.passgestor.security

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Bloqueio automático (seção 8.2): ao ir para segundo plano e após inatividade.
 *
 * Começa travado. Quando [locked] vira true a UI encerra a sessão (`gateway.logout()`),
 * descarta dados da memória e mostra o Desbloqueio. Só [unlocked] destrava.
 *
 * Saída esperada para outro app (seletor de documentos, autenticador do MFA): chamar
 * [expectExternal] logo antes. O próximo ON_STOP não trava na hora; trava se o app não
 * voltar (ON_START) dentro do prazo ou se a inatividade estourar. Vale para uma saída só.
 *
 * Lógica pura (sem Android) exceto [start]; testável na JVM com [clock] injetado
 * ([onProcessStop]/[onProcessStart] são o que o observer do ciclo de vida chama).
 */
class AutoLock(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    init {
        require(timeoutMillis > 0)
    }

    private val _locked = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val lastInteraction = AtomicLong(clock())
    private var observing: Lifecycle? = null

    // Tolerância para uma saída: armada até [armedUntil]; depois do ON_STOP vira [awayDeadline].
    private var armedGrace: Long? = null
    private var armedUntil: Long = 0
    private var awayDeadline: Long? = null

    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> onProcessStop()
            Lifecycle.Event.ON_START -> onProcessStart()
            else -> Unit
        }
    }

    /** ON_STOP do processo (ProcessLifecycleOwner) → trava. Chamar uma vez, na main thread. */
    fun start(processLifecycle: Lifecycle) {
        if (observing === processLifecycle) return
        observing?.removeObserver(observer)
        observing = processLifecycle
        processLifecycle.addObserver(observer)
    }

    /**
     * O próximo ON_STOP é uma saída esperada (seletor de documentos, app autenticador): só
     * trava se o app não voltar em [graceMillis]. Se nenhuma saída acontecer em [graceMillis],
     * a tolerância caduca. Ao voltar, é cancelada.
     */
    @Synchronized
    fun expectExternal(graceMillis: Long = DEFAULT_GRACE_MILLIS) {
        require(graceMillis > 0)
        armedGrace = graceMillis
        armedUntil = clock() + graceMillis
    }

    /** ON_STOP do processo. */
    @Synchronized
    internal fun onProcessStop() {
        val grace = armedGrace
        val now = clock()
        armedGrace = null
        if (grace != null && now <= armedUntil && !_locked.value) {
            awayDeadline = now + grace
        } else {
            awayDeadline = null
            lockNow()
        }
    }

    /** ON_START do processo: cancela a tolerância e trava se voltou tarde ou se ficou inativo. */
    @Synchronized
    internal fun onProcessStart() {
        val deadline = awayDeadline
        armedGrace = null
        awayDeadline = null
        if (deadline != null && clock() > deadline) lockNow()
        tick()
    }

    /** Chamado por MainActivity.onUserInteraction: renova o prazo. */
    fun onUserInteraction() {
        lastInteraction.set(clock())
    }

    @Synchronized
    fun lockNow() {
        armedGrace = null
        awayDeadline = null
        _locked.value = true
    }

    /** Após desbloqueio bem-sucedido: destrava e reinicia o prazo. */
    @Synchronized
    fun unlocked() {
        armedGrace = null
        awayDeadline = null
        lastInteraction.set(clock())
        _locked.value = false
    }

    /** Trava se passou do prazo sem interação ou, fora do app, se a tolerância acabou. */
    @Synchronized
    fun tick() {
        if (_locked.value) return
        val now = clock()
        val deadline = awayDeadline
        if (isExpired(lastInteraction.get(), now, timeoutMillis) || (deadline != null && now > deadline)) {
            lockNow()
        }
    }

    /**
     * Opcional: chama [tick] a cada [periodMillis] enquanto [scope] viver
     * (ex.: lifecycleScope da atividade). Quem preferir pode chamar [tick] por conta própria.
     */
    fun launchTicker(scope: CoroutineScope, periodMillis: Long = DEFAULT_TICK_MILLIS): Job {
        require(periodMillis > 0)
        return scope.launch {
            while (isActive) {
                delay(periodMillis)
                tick()
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 120_000L
        const val DEFAULT_TICK_MILLIS = 5_000L
        const val DEFAULT_GRACE_MILLIS = 120_000L

        /** Regra pura: expirou quando o tempo sem interação chega ao prazo. */
        internal fun isExpired(lastInteraction: Long, now: Long, timeoutMillis: Long): Boolean =
            now - lastInteraction >= timeoutMillis
    }
}
