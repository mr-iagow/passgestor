package app.passgestor.ui.unlock

/**
 * Tempo fora do app numa etapa antes do login (MFA no autenticador, F2-05 item 11).
 * Lógica pura: os relógios vêm de quem chama (`SystemClock.elapsedRealtime()`).
 */
class AwayTimer(private val graceMillis: Long = DEFAULT_GRACE_MILLIS) {
    private var stoppedAt: Long? = null

    fun stopped(nowMillis: Long) {
        stoppedAt = nowMillis
    }

    /** @return true se ficou fora por mais de [graceMillis]. */
    fun started(nowMillis: Long): Boolean {
        val at = stoppedAt ?: return false
        stoppedAt = null
        return nowMillis - at > graceMillis
    }

    fun reset() {
        stoppedAt = null
    }

    companion object {
        const val DEFAULT_GRACE_MILLIS = 120_000L
    }
}
