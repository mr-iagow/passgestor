package app.passgestor.ui.unlock

import androidx.fragment.app.FragmentActivity
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyBundle
import app.passgestor.security.Secrets
import app.passgestor.security.StoredAccount
import app.passgestor.security.Vault
import app.passgestor.security.VaultResult
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * O que as telas de acesso usam do cofre. Separado do [Vault] para os ViewModels
 * não segurarem a atividade (o prompt de biometria precisa dela) e para testes na JVM
 * com um cofre falso.
 *
 * Todas as funções podem ser chamadas da thread principal: o que faz IO troca de thread.
 */
interface KeyVault {
    suspend fun biometricStatus(): BiometricStatus
    suspend fun account(): StoredAccount?

    /** Mostra o prompt de biometria. Não altera nem zera [passphrase]. */
    suspend fun save(account: StoredAccount, armoredKey: String, passphrase: CharArray): VaultResult<Unit>

    /** Mostra o prompt de biometria. Quem recebe fecha o [Secrets]. */
    suspend fun unlock(): VaultResult<Secrets>

    /** Só a chave, sem biometria (caminho "Usar passphrase"). */
    suspend fun loadKey(): VaultResult<KeyBundle>

    suspend fun updateProfile(displayName: String?, email: String?)
    suspend fun wipe()
}

/** Atividade à frente, para o prompt de biometria. Referência fraca: não segura a tela. */
class ForegroundActivity {
    @Volatile private var ref: WeakReference<FragmentActivity>? = null

    fun set(activity: FragmentActivity) {
        ref = WeakReference(activity)
    }

    fun clear(activity: FragmentActivity) {
        if (ref?.get() === activity) ref = null
    }

    fun get(): FragmentActivity? = ref?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
}

/** [KeyVault] sobre o [Vault] real. Sem atividade à frente, o prompt não abre: `Error`. */
class AndroidKeyVault(
    private val vault: Vault,
    private val foreground: ForegroundActivity,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : KeyVault {

    override suspend fun biometricStatus(): BiometricStatus = withContext(io) { vault.biometricStatus() }

    override suspend fun account(): StoredAccount? = withContext(io) { vault.account() }

    override suspend fun save(
        account: StoredAccount,
        armoredKey: String,
        passphrase: CharArray,
    ): VaultResult<Unit> {
        val activity = foreground.get() ?: return VaultResult.Error
        return vault.save(activity, account, armoredKey, passphrase)
    }

    override suspend fun unlock(): VaultResult<Secrets> {
        val activity = foreground.get() ?: return VaultResult.Error
        return vault.unlock(activity)
    }

    override suspend fun loadKey(): VaultResult<KeyBundle> = withContext(io) { vault.loadKey() }

    override suspend fun updateProfile(displayName: String?, email: String?) =
        withContext(io) { vault.updateProfile(displayName, email) }

    override suspend fun wipe() = withContext(io) { vault.wipe() }
}
