package app.passgestor.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * BiometricPrompt (só BIOMETRIC_STRONG) com CryptoObject, em forma de função suspensa.
 * Devolve o [Cipher] autorizado para uma única operação, ou o motivo da falha.
 */
internal object BiometricAuth {

    class Texts(val title: CharSequence, val subtitle: CharSequence, val negative: CharSequence)

    suspend fun authenticate(
        activity: FragmentActivity,
        texts: Texts,
        cipher: Cipher,
    ): VaultResult<Cipher> = withContext(Dispatchers.Main.immediate) {
        if (activity.lifecycle.currentState == Lifecycle.State.DESTROYED || activity.isFinishing) {
            return@withContext VaultResult.Cancelled
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(texts.title)
            .setSubtitle(texts.subtitle)
            .setNegativeButtonText(texts.negative)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        val mainExecutor = ContextCompat.getMainExecutor(activity)

        suspendCancellableCoroutine<VaultResult<Cipher>> { cont ->
            val failures = FailureCounter()
            var prompt: BiometricPrompt? = null
            var lifecycleObserver: LifecycleEventObserver? = null

            // Todos os callbacks rodam na main thread: o teste isActive basta contra resume duplo.
            fun finish(result: VaultResult<Cipher>) {
                lifecycleObserver?.let { activity.lifecycle.removeObserver(it) }
                lifecycleObserver = null
                if (cont.isActive) cont.resume(result)
            }

            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authorized = result.cryptoObject?.cipher
                    finish(if (authorized != null) VaultResult.Ok(authorized) else VaultResult.Error)
                }

                override fun onAuthenticationFailed() {
                    // Dedo/rosto não reconhecido; o prompt continua aberto.
                    if (failures.recordFailure()) {
                        finish(VaultResult.TooManyFailures)
                        prompt?.cancelAuthentication()
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // errString do sistema não é usado nem repassado.
                    finish(BiometricCodes.errorResult(errorCode))
                }
            }

            val created = BiometricPrompt(activity, mainExecutor, callback)
            prompt = created

            // Atividade destruída (rotação, fechamento): o callback se perde; não deixar a
            // corrotina pendurada nem segurar a atividade antiga.
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    finish(VaultResult.Cancelled)
                    created.cancelAuthentication()
                }
            }
            lifecycleObserver = observer
            activity.lifecycle.addObserver(observer)

            cont.invokeOnCancellation {
                mainExecutor.execute {
                    lifecycleObserver?.let { activity.lifecycle.removeObserver(it) }
                    lifecycleObserver = null
                    created.cancelAuthentication()
                }
            }

            try {
                created.authenticate(info, BiometricPrompt.CryptoObject(cipher))
            } catch (_: Exception) {
                finish(VaultResult.Error)
            }
        }
    }
}
