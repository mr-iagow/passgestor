package app.passgestor.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import app.passgestor.data.SecretData
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * Área de transferência real (F4-04, contrato 9.3). Regras em [ClipboardGuard].
 *
 * Limpeza em 30 s por dois caminhos, o primeiro que chegar resolve (o outro é cancelado):
 * - `Handler` do processo: no horário, enquanto o processo roda (app à frente);
 * - alarme do sistema ([AlarmManager], inexato, sem permissão especial) para o
 *   [ClipboardClearReceiver]: cobre o app em segundo plano (processo congelado pelo sistema) e o
 *   processo encerrado antes dos 30 s (o alarme recria o processo; o token vem no Intent). Por ser
 *   inexato, pode chegar alguns segundos depois dos 30 s. Force-stop cancela o alarme.
 *
 * Só lê a `ClipDescription` (nunca o texto: sem o aviso "colado da área de transferência").
 * Use [get] para a instância do processo (o receiver e o app precisam da mesma).
 */
class AndroidSecureClipboard(context: Context) : SecureClipboard {
    private val app = context.applicationContext
    private val manager = app.getSystemService(ClipboardManager::class.java)

    private val guard = ClipboardGuard(
        port = AndroidClipboardPort(manager),
        scheduler = AndroidClearScheduler(app) { token -> onDeadline(token) },
        newToken = { UUID.randomUUID().toString() },
    )

    init {
        // Só chega com o app em foco (Android 10+): o usuário copiou outra coisa dentro do app.
        manager?.addPrimaryClipChangedListener { guard.onClipMaybeChanged() }
        instance = this
    }

    override fun copySensitive(label: String, text: String): Unit = guard.copySensitive(label, text)

    override fun copyPlain(label: String, text: String): Unit = guard.copyPlain(label, text)

    override fun clearIfOurs(): Unit = guard.clearIfOurs()

    override val systemShowsCopyConfirmation: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /**
     * Janela do app ganhou foco: se o usuário copiou outra coisa fora do app antes dos 30 s, a
     * limpeza é cancelada (chamar de `onWindowFocusChanged(true)`).
     */
    fun onWindowFocused(): Unit = guard.onClipMaybeChanged()

    internal fun onDeadline(token: String): Unit = guard.onDeadline(token)

    override fun toString(): String = "AndroidSecureClipboard"

    companion object {
        @Volatile
        private var instance: AndroidSecureClipboard? = null

        /** Instância única do processo (cria se ainda não existe). */
        fun get(context: Context): AndroidSecureClipboard =
            instance ?: synchronized(this) { instance ?: AndroidSecureClipboard(context) }
    }
}

/** [ClipboardPort] sobre o `ClipboardManager`. Nunca registra nem guarda o texto. */
private class AndroidClipboardPort(private val manager: ClipboardManager?) : ClipboardPort {

    override fun setClip(label: String, text: String, sensitive: Boolean, token: String?) {
        val cm = manager ?: return
        val clip = ClipData.newPlainText(label, text)
        val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ClipDescription.EXTRA_IS_SENSITIVE
        } else {
            IS_SENSITIVE_EXTRA
        }
        val extras = clipExtras(sensitive, token, key)
        if (extras.isNotEmpty()) {
            clip.description.extras = PersistableBundle().apply {
                extras.forEach { (k, v) ->
                    when (v) {
                        is Boolean -> putBoolean(k, v)
                        is String -> putString(k, v)
                    }
                }
            }
        }
        cm.setPrimaryClip(clip)
    }

    override fun read(): ClipRead {
        val cm = manager ?: return ClipRead.Unreadable
        // Android 10+: null sem foco (sem acesso). Vazia também dá null; tratar como "não sei"
        // é inofensivo (limpar uma área vazia não apaga nada).
        val description = try {
            cm.primaryClipDescription
        } catch (_: SecurityException) {
            null
        } ?: return ClipRead.Unreadable
        return ClipRead.Readable(description.extras?.getString(CLIP_TOKEN_EXTRA))
    }

    override fun clear() {
        val cm = manager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Escrita: permitida sem foco (não precisa ler a área).
                cm.clearPrimaryClip()
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: RuntimeException) {
            // Falha do serviço do sistema: nada a fazer, e o texto nunca vai para a exceção.
        }
    }
}

/** [ClearScheduler] com `Handler` (pontual) e alarme inexato (segundo plano / processo encerrado). */
private class AndroidClearScheduler(
    private val context: Context,
    private val onDeadline: (String) -> Unit,
) : ClearScheduler {
    private val handler = Handler(Looper.getMainLooper())
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private var task: Runnable? = null

    @Synchronized
    override fun schedule(token: String, delayMillis: Long) {
        cancel()
        val runnable = Runnable { onDeadline(token) }
        task = runnable
        handler.postDelayed(runnable, delayMillis)
        try {
            alarms?.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMillis,
                pendingIntent(token),
            )
        } catch (_: RuntimeException) {
            // Sem alarme fica só o Handler (vale enquanto o processo roda).
        }
    }

    @Synchronized
    override fun cancel() {
        task?.let { handler.removeCallbacks(it) }
        task = null
        try {
            val pi = pendingIntent(token = null)
            alarms?.cancel(pi)
            pi.cancel()
        } catch (_: RuntimeException) {
        }
    }

    /** Um só PendingIntent (mesma ação e componente): o novo substitui o anterior. */
    private fun pendingIntent(token: String?): PendingIntent {
        val intent = Intent(context, ClipboardClearReceiver::class.java).setAction(ClipboardClearReceiver.ACTION)
        if (token != null) intent.putExtra(ClipboardClearReceiver.EXTRA_TOKEN, token)
        return PendingIntent.getBroadcast(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * Guardador do segredo revelado. Cada Detalhe cria o seu com [RevealedSecrets.newHolder];
 * [RevealedSecrets.clearAll] esvazia todos os vivos (bloqueio, sessão expirada, logoff).
 * Registro fraco: um guardador esquecido pelo Detalhe some com o GC, sem vazar memória.
 */
object RevealedSecrets {
    private val live: MutableSet<Holder> = Collections.newSetFromMap(WeakHashMap())

    fun newHolder(): RevealedSecretHolder {
        val holder = Holder()
        synchronized(live) { live.add(holder) }
        return holder
    }

    fun clearAll() {
        val snapshot = synchronized(live) { live.toList() }
        snapshot.forEach { it.clear() }
    }

    /** Só para testes: quantos guardadores ainda têm segredo. */
    internal fun filledCount(): Int = synchronized(live) { live.toList() }.count { it.isFilled() }

    /** Só memória. `String` não dá para zerar: as referências saem já e o GC recolhe. */
    private class Holder : RevealedSecretHolder {
        private var resourceId: String? = null
        private var secret: SecretData? = null

        @Synchronized
        override fun put(resourceId: String, secret: SecretData) {
            this.resourceId = resourceId
            this.secret = secret
        }

        @Synchronized
        override fun get(resourceId: String): SecretData? =
            if (resourceId == this.resourceId) secret else null

        @Synchronized
        override fun clear() {
            resourceId = null
            secret = null
        }

        @Synchronized
        fun isFilled(): Boolean = secret != null

        override fun toString() = "RevealedSecretHolder(***)"
    }
}
