package app.passgestor.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Alarme da limpeza da área de transferência (F4-04). Não exportado: só o PendingIntent do app
 * chega aqui. Funciona com o app em segundo plano e com o processo recriado pelo alarme (o token
 * vem no Intent; é aleatório, não é o texto).
 */
class ClipboardClearReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val token = intent.getStringExtra(EXTRA_TOKEN) ?: return
        AndroidSecureClipboard.get(context).onDeadline(token)
    }

    internal companion object {
        const val ACTION = "app.passgestor.action.CLEAR_CLIPBOARD"
        const val EXTRA_TOKEN = "app.passgestor.extra.CLIP_TOKEN"
    }
}
