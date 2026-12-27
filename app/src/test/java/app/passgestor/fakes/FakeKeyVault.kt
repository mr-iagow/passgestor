package app.passgestor.fakes

import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyBundle
import app.passgestor.security.Secrets
import app.passgestor.security.StoredAccount
import app.passgestor.security.VaultResult
import app.passgestor.ui.unlock.KeyVault
import kotlinx.coroutines.CompletableDeferred

/**
 * Cofre falso e programável (F2-19). Sem Keystore, sem prompt, sem segredo real.
 *
 * - [account] devolve [storedAccount]; [save] com `Ok` grava a conta (como o real); [wipe] apaga.
 * - [save], [unlock] e [loadKey] tiram o resultado da fila; fila vazia: valor padrão
 *   (`save` → `Ok`; `unlock`/`loadKey` → `Ok` com [key], [passphrase] e [secretFingerprint],
 *   ou `NoAccount` sem conta guardada).
 * - Todo [Secrets] entregue fica em [issuedSecrets] para conferir se a passphrase foi zerada.
 * - Portões ([saveGate], [unlockGate], [loadKeyGate], [accountGate]) seguram a chamada para
 *   verificar o estado "carregando".
 */
class FakeKeyVault(
    var storedAccount: StoredAccount? = null,
) : KeyVault {

    // ---------------------------------------------------------------- respostas

    var status: BiometricStatus = BiometricStatus.AVAILABLE
    var statusError: RuntimeException? = null
    var accountError: RuntimeException? = null

    /** Conteúdo devolvido por `unlock`/`loadKey` no padrão (fictício). */
    var key: String = KEY
    var passphrase: String = PASSPHRASE

    /** Impressão digital autenticada dentro do cofre; null = a de [storedAccount]. */
    var secretFingerprint: String? = null

    val saveResults: ArrayDeque<VaultResult<Unit>> = ArrayDeque()
    val unlockResults: ArrayDeque<VaultResult<Secrets>> = ArrayDeque()
    val loadKeyResults: ArrayDeque<VaultResult<KeyBundle>> = ArrayDeque()

    /** Se definido, [save] lança (o ViewModel deve tratar como `Error`). */
    var saveError: RuntimeException? = null
    var unlockError: RuntimeException? = null

    var saveGate: CompletableDeferred<Unit>? = null
    var unlockGate: CompletableDeferred<Unit>? = null
    var loadKeyGate: CompletableDeferred<Unit>? = null
    var accountGate: CompletableDeferred<Unit>? = null

    // ---------------------------------------------------------------- registro

    var biometricStatusCalls = 0; private set
    var accountCalls = 0; private set
    var saveCalls = 0; private set
    var unlockCalls = 0; private set
    var loadKeyCalls = 0; private set
    var updateProfileCalls = 0; private set
    var wipeCalls = 0; private set

    /**
     * O que [save] recebeu. [passphraseRef] é o próprio array (para ver se foi zerado depois);
     * [passphraseAtCall] é a cópia do momento da chamada.
     */
    class SaveCall(
        val account: StoredAccount,
        val armoredKey: String,
        val passphraseRef: CharArray,
        val passphraseAtCall: String,
    ) {
        override fun toString() = "SaveCall(account=$account, key=${armoredKey.length} chars, passphrase=***)"
    }

    val saves = mutableListOf<SaveCall>()
    val issuedSecrets = mutableListOf<Secrets>()
    val profileUpdates = mutableListOf<Pair<String?, String?>>()

    // ---------------------------------------------------------------- KeyVault

    override suspend fun biometricStatus(): BiometricStatus {
        biometricStatusCalls++
        statusError?.let { throw it }
        return status
    }

    override suspend fun account(): StoredAccount? {
        accountCalls++
        accountGate?.await()
        accountError?.let { throw it }
        return storedAccount
    }

    override suspend fun save(account: StoredAccount, armoredKey: String, passphrase: CharArray): VaultResult<Unit> {
        saveCalls++
        saves += SaveCall(account, armoredKey, passphrase, String(passphrase))
        saveGate?.await()
        saveError?.let { throw it }
        val r = saveResults.removeFirstOrNull() ?: VaultResult.Ok(Unit)
        if (r is VaultResult.Ok) storedAccount = account
        return r
    }

    override suspend fun unlock(): VaultResult<Secrets> {
        unlockCalls++
        unlockGate?.await()
        unlockError?.let { throw it }
        val r = unlockResults.removeFirstOrNull() ?: defaultSecrets()
        if (r is VaultResult.Ok) issuedSecrets += r.value
        return r
    }

    override suspend fun loadKey(): VaultResult<KeyBundle> {
        loadKeyCalls++
        loadKeyGate?.await()
        loadKeyResults.removeFirstOrNull()?.let { return it }
        val acc = storedAccount ?: return VaultResult.NoAccount
        return VaultResult.Ok(KeyBundle(key, secretFingerprint ?: acc.fingerprint))
    }

    override suspend fun updateProfile(displayName: String?, email: String?) {
        updateProfileCalls++
        profileUpdates += displayName to email
        storedAccount = storedAccount?.copy(displayName = displayName, email = email)
    }

    override suspend fun wipe() {
        wipeCalls++
        storedAccount = null
    }

    // ---------------------------------------------------------------- auxiliares

    /** Secrets novo (array próprio), registrado em [issuedSecrets]. */
    fun secrets(fingerprint: String = FakePassboltGateway.FINGERPRINT, pass: String = passphrase) =
        Secrets(key, pass.toCharArray(), fingerprint)

    private fun defaultSecrets(): VaultResult<Secrets> {
        val acc = storedAccount ?: return VaultResult.NoAccount
        return VaultResult.Ok(Secrets(key, passphrase.toCharArray(), secretFingerprint ?: acc.fingerprint))
    }

    companion object {
        const val KEY = "-----BEGIN PGP PRIVATE KEY BLOCK-----\nficticia-cofre\n-----END PGP PRIVATE KEY BLOCK-----"
        const val PASSPHRASE = "frase-ficticia-cofre"

        fun account(
            serverUrl: String = FakePassboltGateway.SERVER,
            fingerprint: String = FakePassboltGateway.FINGERPRINT,
            keyFileName: String? = "chave-ficticia.asc",
            displayName: String? = "Ana Souza",
            email: String? = "ana@example.com",
        ) = StoredAccount(serverUrl, fingerprint, keyFileName, displayName, email)

        /** Passphrase zerada (todos os caracteres `\u0000`). */
        fun CharArray.isZeroed(): Boolean = all { it == '\u0000' }
    }
}
