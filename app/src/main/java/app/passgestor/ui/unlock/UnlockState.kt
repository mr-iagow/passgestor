package app.passgestor.ui.unlock

import androidx.compose.runtime.Immutable
import app.passgestor.security.StoredAccount
import app.passgestor.ui.UiError

/** Aviso no topo do Desbloqueio. */
enum class UnlockNotice {
    /** Sessão expirada (C5): "Sessão expirada. Desbloqueie de novo." */
    SESSION_EXPIRED,

    /** `TooManyFailures` ou `LockedOut`: pedir a passphrase. */
    TOO_MANY_ATTEMPTS,
}

/** Etapas do Desbloqueio. */
sealed interface UnlockStep {
    /** Tela principal (biometria ou, com `passphraseMode`, o campo de passphrase). */
    data object Idle : UnlockStep

    /** Código de 6 dígitos; [fingerprint] é a guardada no cofre. */
    data class Mfa(val fingerprint: String) : UnlockStep

    /** A impressão digital do servidor não é a guardada. Não existe opção de aceitar. */
    data class ServerChanged(val stored: String, val received: String) : UnlockStep

    /** Servidor inacessível; "Tentar novamente" pede a biometria de novo. */
    data object Unreachable : UnlockStep

    /** Login feito. [sessionId] muda a cada desbloqueio. */
    data class Done(val sessionId: Long) : UnlockStep

    /** Sem cofre: ir a "Configurar este aparelho". [invalidated]: a biometria mudou. */
    data class VaultGone(val invalidated: Boolean) : UnlockStep
}

@Immutable
data class UnlockUiState(
    val account: StoredAccount? = null,
    val biometricAvailable: Boolean = false,
    val step: UnlockStep = UnlockStep.Idle,
    /** Mostra o campo de passphrase ("Usar passphrase" ou falhas de biometria). */
    val passphraseMode: Boolean = false,
    val mfaCode: String = "",
    val loading: Boolean = false,
    val error: UiError? = null,
    /** `VaultResult.Error`: "Não foi possível abrir a chave guardada." */
    val vaultError: Boolean = false,
    val notice: UnlockNotice? = null,
    /** O prompt de biometria ainda vai abrir sozinho (uma vez por chegada à tela). */
    val autoPromptPending: Boolean = false,
    /** A última tentativa foi pela passphrase digitada (BAD_KEY = "Passphrase incorreta."). */
    val viaPassphrase: Boolean = false,
) {
    val canUseBiometric: Boolean get() = biometricAvailable && !loading

    val canConfirmMfa: Boolean get() = mfaCode.length == MFA_LENGTH && !loading

    // Nunca mostra o código MFA.
    override fun toString(): String =
        "UnlockUiState(step=$step, passphraseMode=$passphraseMode, mfaCode=***, loading=$loading, " +
            "error=$error, vaultError=$vaultError, notice=$notice, autoPromptPending=$autoPromptPending)"

    companion object {
        const val MFA_LENGTH = 6
    }
}
