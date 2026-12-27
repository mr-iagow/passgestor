package app.passgestor.security

import android.app.Activity
import android.os.Build
import android.view.WindowManager

/**
 * Proteção da janela contra captura (seção 8.3 da especificação).
 *
 * - `FLAG_SECURE`: bloqueia screenshot, gravação de tela, espelhamento não seguro e
 *   deixa a miniatura dos recentes em branco.
 * - API 33+: `setRecentsScreenshotEnabled(false)` impede o sistema de guardar a
 *   miniatura da tarefa.
 *
 * Diálogos e popups do Compose herdam o `FLAG_SECURE` da janela pai porque o padrão
 * é `SecureFlagPolicy.Inherit`; não use `SecureFlagPolicy.SecureOff`.
 */
object SecureWindow {
    /** FLAG_SECURE e sem miniatura nos recentes. Chamar em onCreate antes de setContent. */
    fun apply(activity: Activity) {
        activity.window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(false)
        }
    }
}
