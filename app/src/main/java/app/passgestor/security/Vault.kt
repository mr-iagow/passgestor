package app.passgestor.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.fragment.app.FragmentActivity
import app.passgestor.R
import java.io.File
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Dados não secretos da conta guardada (SharedPreferences, sem backup). */
data class StoredAccount(
    val serverUrl: String,
    val fingerprint: String,      // impressão digital fixada do servidor (TOFU)
    val keyFileName: String?,
    val displayName: String?,     // preenchido após o login (me())
    val email: String?,
)

/**
 * Segredos liberados. toString nunca mostra nada. close() zera a passphrase.
 * A chave armada é String (exigência do núcleo) e não pode ser zerada: descartar a
 * referência logo após o uso.
 * [fingerprint] é a impressão digital do servidor autenticada dentro do cofre: a UI usa
 * sempre esta, nunca a de [StoredAccount] (que é só para exibir).
 */
class Secrets(val armoredKey: String, val passphrase: CharArray, val fingerprint: String) : AutoCloseable {
    override fun close() {
        passphrase.fill('\u0000')
    }

    override fun toString() = "Secrets(***)"
}

/** Chave + impressão digital autenticada, sem passphrase (caminho "usar passphrase"). */
class KeyBundle(val armoredKey: String, val fingerprint: String) {
    override fun toString() = "KeyBundle(***)"
}

enum class BiometricStatus { AVAILABLE, NONE_ENROLLED, UNAVAILABLE }

sealed interface VaultResult<out T> {
    /** toString não mostra o valor (pode ser a chave). */
    data class Ok<T>(val value: T) : VaultResult<T> {
        override fun toString() = "VaultResult.Ok"
    }
    data object Cancelled : VaultResult<Nothing>          // usuário cancelou ou tocou em "Usar passphrase"
    data object TooManyFailures : VaultResult<Nothing>    // 3 falhas de biometria: pedir passphrase
    data object LockedOut : VaultResult<Nothing>          // bloqueio do sistema: pedir passphrase
    data object Invalidated : VaultResult<Nothing>        // biometria mudou: cofre apagado, refazer primeiro acesso
    data object NoAccount : VaultResult<Nothing>
    data object Error : VaultResult<Nothing>              // sem detalhes (nunca com conteúdo)
}

/**
 * Cofre local (seções 8.1 e 18).
 *
 * - `pg.passphrase` (Keystore, AES-256/GCM, StrongBox quando houver): biometria forte a cada
 *   uso, invalidada se a biometria mudar. Cifra só a passphrase.
 * - `pg.key` (Keystore, sem autenticação): cifra o `.asc`.
 * - `pg.confirm` (Keystore, mesma política de `pg.passphrase`): só autoriza "Permitir
 *   alterações" ([confirmWrites]); não protege dado guardado. Criada no [save] ou, em cofre da
 *   Fase 2, na primeira [confirmWrites]. Apagada junto com o cofre.
 * - `metadata-key.bin` (cifrado com `pg.key`): impressão digital confiada da chave de metadados
 *   (F5-17; API em MetadataKeyTrust.kt: [trustedMetadataKey], [trustMetadataKeyFirstUse],
 *   [replaceTrustedMetadataKey]). Apagado por [wipe] e por [save].
 * - Arquivos `versão|iv|cifrado` em `noBackupFilesDir`; AAD amarra cada arquivo à URL e à
 *   impressão digital guardadas (troca nas preferências invalida o cofre).
 * - [StoredAccount] em SharedPreferences privadas (sem segredo); gravadas por último, como
 *   confirmação de que o cofre está completo.
 *
 * Nada é registrado em log; resultados de erro não carregam detalhes.
 */
class Vault(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.noBackupFilesDir, DIR)
    private val keyFile = File(dir, FILE_KEY)
    private val passFile = File(dir, FILE_PASSPHRASE)
    /** F5-17: impressão confiada da chave de metadados, cifrada com `pg.key` (MetadataKeyTrust.kt). */
    private val metadataStore = MetadataKeyStore(File(dir, MetadataKeyStore.FILE)) {
        KeystoreKeys.get(KeystoreKeys.ALIAS_KEY)
    }
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Serializa save/unlock/loadKey/wipe; o prompt biométrico fica fora de seções curtas. */
    private val mutex = Mutex()
    private val fileLock = Any()

    fun biometricStatus(): BiometricStatus = try {
        BiometricCodes.status(
            BiometricManager.from(appContext)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG),
        )
    } catch (_: Exception) {
        BiometricStatus.UNAVAILABLE
    }

    /** Conta guardada e completa (preferências + os dois arquivos), ou null. */
    fun account(): StoredAccount? = synchronized(fileLock) {
        if (prefs.getInt(P_VERSION, 0) != PREFS_VERSION) return null
        val url = prefs.getString(P_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        val fp = prefs.getString(P_FINGERPRINT, null)?.takeIf { it.isNotBlank() } ?: return null
        if (!keyFile.isFile || !passFile.isFile) return null
        StoredAccount(
            serverUrl = url,
            fingerprint = fp,
            keyFileName = prefs.getString(P_KEY_NAME, null),
            displayName = prefs.getString(P_NAME, null),
            email = prefs.getString(P_EMAIL, null),
        )
    }

    /**
     * Cifra chave (sem auth) e passphrase (auth biométrica forte por uso). Mostra BiometricPrompt.
     * Substitui qualquer cofre anterior; se não terminar (cancelado, erro), o aparelho fica sem
     * conta guardada. Não altera nem zera [passphrase] (quem chamou é o dono).
     */
    suspend fun save(
        activity: FragmentActivity,
        account: StoredAccount,
        armoredKey: String,
        passphrase: CharArray,
    ): VaultResult<Unit> = mutex.withLock {
        if (account.serverUrl.isBlank() || account.fingerprint.isBlank() ||
            armoredKey.isEmpty() || passphrase.isEmpty()
        ) {
            return@withLock VaultResult.Error
        }
        val keyAad = VaultFormat.aad(VaultFormat.Purpose.KEY, account.serverUrl, null)
        val passAad = VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, account.serverUrl, account.fingerprint)

        // 1. Começa do zero, gera as chaves e grava a chave privada (sem biometria).
        val passCipher: Cipher = try {
            withContext(Dispatchers.IO) {
                wipeLocked()
                val keyKey = KeystoreKeys.generate(KeystoreKeys.ALIAS_KEY, biometric = false, strongBox = true)
                val keyBytes = armoredKey.toByteArray(Charsets.UTF_8)
                // Impressão digital fixada vai dentro do texto cifrado (autenticada pelo GCM).
                val plain = KeyPayload.pack(account.fingerprint, keyBytes)
                try {
                    val c = KeystoreKeys.encryptCipher(keyKey)
                    c.updateAAD(keyAad)
                    val ct = c.doFinal(plain)
                    synchronized(fileLock) { AtomicFiles.write(keyFile, VaultFormat.encode(c.iv, ct)) }
                } finally {
                    keyBytes.fill(0)
                    plain.fill(0)
                }
                val passKey = KeystoreKeys.generate(KeystoreKeys.ALIAS_PASSPHRASE, biometric = true, strongBox = true)
                // F3-08: chave de confirmação junto, com a mesma biometria cadastrada. Se o
                // aparelho recusar, o cofre segue válido e confirmWrites cria depois.
                try {
                    KeystoreKeys.generate(KeystoreKeys.ALIAS_CONFIRM, biometric = true, strongBox = true)
                } catch (_: Exception) {
                    KeystoreKeys.delete(KeystoreKeys.ALIAS_CONFIRM)
                }
                KeystoreKeys.encryptCipher(passKey)
            }
        } catch (e: CancellationException) {
            wipeLocked()
            throw e
        } catch (_: Exception) {
            wipeLocked()
            return@withLock VaultResult.Error
        }

        // 2. Biometria autoriza uma operação de cifra.
        val auth = try {
            BiometricAuth.authenticate(activity, saveTexts(), passCipher)
        } catch (e: CancellationException) {
            wipeLocked()  // não deixa cofre pela metade
            throw e
        }
        val authorized = when (auth) {
            is VaultResult.Ok -> auth.value
            else -> {
                wipeLocked()
                return@withLock auth.failure()
            }
        }

        // 3. Cifra a passphrase e grava; preferências por último.
        try {
            withContext(Dispatchers.IO) {
                val bytes = SecretText.encodeUtf8(passphrase)
                try {
                    authorized.updateAAD(passAad)
                    val ct = authorized.doFinal(bytes)
                    synchronized(fileLock) {
                        AtomicFiles.write(passFile, VaultFormat.encode(authorized.iv, ct))
                        val ok = prefs.edit()
                            .clear()
                            .putInt(P_VERSION, PREFS_VERSION)
                            .putString(P_URL, account.serverUrl)
                            .putString(P_FINGERPRINT, account.fingerprint)
                            .putString(P_KEY_NAME, account.keyFileName)
                            .putString(P_NAME, account.displayName)
                            .putString(P_EMAIL, account.email)
                            .commit()
                        if (!ok) throw IllegalStateException()
                    }
                } finally {
                    bytes.fill(0)
                }
            }
            VaultResult.Ok(Unit)
        } catch (e: CancellationException) {
            wipeLocked()
            throw e
        } catch (_: Exception) {
            wipeLocked()
            VaultResult.Error
        }
    }

    /** BiometricPrompt e devolve chave + passphrase. Quem recebe fecha o [Secrets]. */
    suspend fun unlock(activity: FragmentActivity): VaultResult<Secrets> = mutex.withLock {
        val account = account() ?: return@withLock VaultResult.NoAccount

        // Prepara a decifração da passphrase (detecta biometria alterada antes do prompt).
        val prepared: Pair<Cipher, ByteArray> = when (val r = withContext(Dispatchers.IO) { preparePassphrase() }) {
            is VaultResult.Ok -> r.value
            else -> return@withLock r.failure()
        }
        val (passCipher, passCiphertext) = prepared

        val authorized = when (val auth = BiometricAuth.authenticate(activity, unlockTexts(), passCipher)) {
            is VaultResult.Ok -> auth.value
            else -> return@withLock auth.failure()
        }

        // withContext pode lançar CancellationException depois de o bloco terminar (bloqueio,
        // Voltar): guardar o Secrets criado para zerar a passphrase nesse caso.
        var produced: Secrets? = null
        try {
            withContext(Dispatchers.IO) {
                val passphrase: CharArray = try {
                    authorized.updateAAD(
                        VaultFormat.aad(VaultFormat.Purpose.PASSPHRASE, account.serverUrl, account.fingerprint),
                    )
                    val bytes = authorized.doFinal(passCiphertext)
                    try {
                        SecretText.decodeUtf8(bytes)
                    } finally {
                        bytes.fill(0)
                    }
                } catch (e: Exception) {
                    // Tag GCM falhou (arquivo ou URL/impressão digital adulterados) ou chave
                    // invalidada: apaga. Resto (ex.: falha momentânea do Keystore): Error.
                    if (permanentFailure(e)) {
                        wipeLocked()
                        return@withContext VaultResult.Invalidated
                    }
                    return@withContext VaultResult.Error
                }
                when (val key = decryptKey(account)) {
                    is VaultResult.Ok -> {
                        val secrets = Secrets(key.value.armoredKey, passphrase, key.value.fingerprint)
                        produced = secrets
                        VaultResult.Ok(secrets)
                    }
                    else -> {
                        passphrase.fill('\u0000')
                        key.failure()
                    }
                }
            }
        } catch (e: CancellationException) {
            produced?.close()
            throw e
        }
    }

    /**
     * Só a chave e a impressão digital autenticada, sem biometria (caminho "usar passphrase").
     * Faz IO: chamar fora da main thread.
     */
    fun loadKey(): VaultResult<KeyBundle> {
        val account = account() ?: return VaultResult.NoAccount
        return decryptKey(account)
    }

    fun updateProfile(displayName: String?, email: String?) {
        synchronized(fileLock) {
            if (prefs.getInt(P_VERSION, 0) != PREFS_VERSION) return
            prefs.edit()
                .putString(P_NAME, displayName)
                .putString(P_EMAIL, email)
                .apply()
        }
    }

    /**
     * Fase 3 (F3-08, contrato 7.3): confirma com a digital antes de "Permitir alterações".
     * Operação criptográfica numa chave própria do Keystore (BIOMETRIC_STRONG por uso,
     * invalidada por biometria nova), **sem** decifrar nem manter a passphrase.
     * Sem conta guardada: NoAccount. Biometria trocada: apaga o cofre e devolve Invalidated.
     *
     * O prompt autoriza (CryptoObject) a cifra de um nonce aleatório com `pg.confirm`; o
     * resultado é descartado. Ok só depois de o Keystore executar essa operação, então um
     * callback de sucesso forjado sem a digital não basta.
     * Cofre da Fase 2 (sem `pg.confirm`): cria a chave aqui, depois de conferir que
     * `pg.passphrase` ainda existe e não foi invalidada (sem decifrar nada).
     */
    suspend fun confirmWrites(activity: FragmentActivity): VaultResult<Unit> = mutex.withLock {
        confirmLocked(activity, confirmTexts())
    }

    /**
     * F5-17 (MetadataKeyTrust.kt): impressão digital confiada da chave de metadados.
     * Ok(null) = ainda não confirmada; Error = falha momentânea (não é "não confirmada").
     */
    suspend fun trustedMetadataKey(): VaultResult<String?> = mutex.withLock {
        val account = account() ?: return@withLock VaultResult.NoAccount
        withContext(Dispatchers.IO) {
            when (val r = synchronized(fileLock) { metadataStore.read(metadataAad(account)) }) {
                is MetadataKeyStore.Read.Ok -> VaultResult.Ok(r.fingerprint)
                MetadataKeyStore.Read.Failed -> VaultResult.Error
            }
        }
    }

    /**
     * F5-17 item 3: "Confiar" na primeira escrita. Sem biometria; só grava se não houver outra
     * impressão confiada (a mesma = SAVED sem regravar).
     */
    suspend fun trustMetadataKeyFirstUse(fingerprint: String): MetadataTrustWrite = mutex.withLock {
        val fp = MetadataKeyFingerprint.normalize(fingerprint) ?: return@withLock MetadataTrustWrite.INVALID
        val account = account() ?: return@withLock MetadataTrustWrite.NO_ACCOUNT
        withContext(Dispatchers.IO) {
            synchronized(fileLock) {
                val aad = metadataAad(account)
                when (val r = metadataStore.read(aad)) {
                    MetadataKeyStore.Read.Failed -> MetadataTrustWrite.ERROR
                    is MetadataKeyStore.Read.Ok -> when {
                        r.fingerprint == fp -> MetadataTrustWrite.SAVED
                        r.fingerprint != null -> MetadataTrustWrite.DIFFERENT_ALREADY_TRUSTED
                        metadataStore.write(aad, fp) -> MetadataTrustWrite.SAVED
                        else -> MetadataTrustWrite.ERROR
                    }
                }
            }
        }
    }

    /**
     * F5-17 item 5: Ajustes > "Confiar na nova chave". Pede a digital (mesma operação de
     * [confirmWrites], com textos próprios) e só então grava [fingerprint] no lugar da anterior.
     */
    suspend fun replaceTrustedMetadataKey(activity: FragmentActivity, fingerprint: String): VaultResult<Unit> =
        mutex.withLock {
            val fp = MetadataKeyFingerprint.normalize(fingerprint) ?: return@withLock VaultResult.Error
            val account = account() ?: return@withLock VaultResult.NoAccount
            when (val confirmed = confirmLocked(activity, metadataTexts())) {
                is VaultResult.Ok -> Unit
                else -> return@withLock confirmed
            }
            withContext(NonCancellable + Dispatchers.IO) {
                val ok = synchronized(fileLock) {
                    // A conta pode ter sido trocada durante o prompt: confere de novo.
                    account() == account && metadataStore.write(metadataAad(account), fp)
                }
                if (ok) VaultResult.Ok(Unit) else VaultResult.Error
            }
        }

    private fun metadataAad(account: StoredAccount): ByteArray =
        VaultFormat.aad(VaultFormat.Purpose.METADATA_KEY, account.serverUrl, account.fingerprint)

    /** Corpo de [confirmWrites]; chamar com [mutex] tomado. */
    private suspend fun confirmLocked(activity: FragmentActivity, texts: BiometricAuth.Texts): VaultResult<Unit> {
        account() ?: return VaultResult.NoAccount

        val cipher: Cipher = when (val r = withContext(Dispatchers.IO) { prepareConfirm() }) {
            is VaultResult.Ok -> r.value
            else -> return r.failure()
        }

        val authorized = when (val auth = BiometricAuth.authenticate(activity, texts, cipher)) {
            is VaultResult.Ok -> auth.value
            else -> return auth.failure()
        }

        return withContext(Dispatchers.IO) {
            val nonce = ByteArray(CONFIRM_NONCE_BYTES).also(SecureRandom()::nextBytes)
            try {
                authorized.updateAAD(CONFIRM_AAD)
                authorized.doFinal(nonce).fill(0)
                VaultResult.Ok(Unit)
            } catch (e: Exception) {
                if (permanentFailure(e)) {
                    wipeLocked()
                    VaultResult.Invalidated
                } else {
                    VaultResult.Error
                }
            } finally {
                nonce.fill(0)
            }
        }
    }

    /** Apaga arquivos, preferências e as entradas do Keystore. Não lança. Não mexe no [CallLog]. */
    fun wipe() {
        wipeLocked()
    }

    /**
     * Limpa restos de um [save] interrompido (processo morto no meio): se não há conta
     * completa ([account] nulo), apaga arquivos, preferências e entradas do Keystore.
     * Síncrona, rápida e não lança. Chamar ao iniciar o app (ex.: Application.onCreate ou
     * antes de decidir entre Setup e Desbloqueio). Não faz nada se um save estiver em curso.
     */
    fun sweepIncomplete() {
        if (!mutex.tryLock()) return
        try {
            if (account() == null) wipeLocked()
        } catch (_: Exception) {
        } finally {
            mutex.unlock()
        }
    }

    // --- interno ---

    private fun wipeLocked() {
        synchronized(fileLock) {
            AtomicFiles.delete(keyFile)
            AtomicFiles.delete(passFile)
            metadataStore.delete()   // F5-17 item 8
            try {
                prefs.edit().clear().commit()
            } catch (_: Exception) {
            }
        }
        KeystoreKeys.delete(KeystoreKeys.ALIAS_PASSPHRASE)
        KeystoreKeys.delete(KeystoreKeys.ALIAS_KEY)
        KeystoreKeys.delete(KeystoreKeys.ALIAS_CONFIRM)
    }

    /**
     * Cipher de cifra em `pg.confirm`, pronto para o prompt. Cria a chave se faltar (cofre da
     * Fase 2). Mesma política de [permanentFailure]: chave invalidada ou `pg.passphrase`
     * ausente apaga o cofre e devolve Invalidated; o resto devolve Error sem apagar.
     */
    private fun prepareConfirm(): VaultResult<Cipher> {
        return try {
            val passKey = KeystoreKeys.get(KeystoreKeys.ALIAS_PASSPHRASE)
            if (passKey == null) {
                wipeLocked()
                return VaultResult.Invalidated
            }
            val confirmKey = KeystoreKeys.get(KeystoreKeys.ALIAS_CONFIRM) ?: run {
                // Só inicia uma cifra com pg.passphrase para o Keystore acusar invalidação
                // (biometria trocada) antes de criar pg.confirm com a biometria atual. Nada é
                // decifrado; a operação é abandonada.
                KeystoreKeys.encryptCipher(passKey)
                KeystoreKeys.generate(KeystoreKeys.ALIAS_CONFIRM, biometric = true, strongBox = true)
            }
            VaultResult.Ok(KeystoreKeys.encryptCipher(confirmKey))
        } catch (e: Exception) {
            if (permanentFailure(e)) {
                wipeLocked()
                VaultResult.Invalidated
            } else {
                VaultResult.Error
            }
        }
    }

    /** Leitura de um arquivo do cofre, separando corrompido (apaga) de falha de IO (tenta de novo). */
    private sealed interface FileRead {
        class Ok(val sealed: VaultFormat.Sealed) : FileRead
        data object Corrupt : FileRead   // vazio, grande demais ou formato inválido
        data object Failed : FileRead    // ausente agora ou erro de IO: transitório
    }

    private fun readSealed(file: File): FileRead = try {
        synchronized(fileLock) {
            if (!file.isFile) return FileRead.Failed
            val raw = AtomicFiles.read(file, VaultFormat.MAX_FILE_BYTES) ?: return FileRead.Corrupt
            VaultFormat.decode(raw)?.let { FileRead.Ok(it) } ?: FileRead.Corrupt
        }
    } catch (_: Exception) {
        FileRead.Failed
    }

    /**
     * Política de falhas (revisão Fase 2, B4):
     * - apaga o cofre e devolve Invalidated: [KeyPermanentlyInvalidatedException] (também como
     *   causa de [UnrecoverableKeyException]), falha da tag GCM ([AEADBadTagException]:
     *   arquivo ou preferências adulterados), entrada ausente no Keystore, formato inválido e
     *   impressão digital divergente;
     * - devolve Error sem apagar: [UnrecoverableKeyException] sem essa causa, erro de IO e
     *   qualquer outra falha do Keystore (pode ser momentânea; o usuário tenta de novo ou usa
     *   a passphrase).
     */
    private fun permanentFailure(e: Throwable): Boolean {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is KeyPermanentlyInvalidatedException || cur is AEADBadTagException) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun preparePassphrase(): VaultResult<Pair<Cipher, ByteArray>> {
        val sealed = when (val r = readSealed(passFile)) {
            is FileRead.Ok -> r.sealed
            FileRead.Corrupt -> {
                wipeLocked()
                return VaultResult.Invalidated
            }
            FileRead.Failed -> return VaultResult.Error
        }
        return try {
            val key = KeystoreKeys.get(KeystoreKeys.ALIAS_PASSPHRASE)
            if (key == null) {
                // Entrada sumiu (biometria/bloqueio de tela removidos ou dados do Keystore limpos).
                wipeLocked()
                return VaultResult.Invalidated
            }
            VaultResult.Ok(KeystoreKeys.decryptCipher(key, sealed.iv) to sealed.ciphertext)
        } catch (e: Exception) {
            if (permanentFailure(e)) {
                wipeLocked()
                VaultResult.Invalidated
            } else {
                VaultResult.Error
            }
        }
    }

    /**
     * Decifra a chave e confere a impressão digital autenticada com a das preferências.
     * Divergência = preferências adulteradas: apaga o cofre e devolve Invalidated.
     */
    private fun decryptKey(account: StoredAccount): VaultResult<KeyBundle> {
        val sealed = when (val r = readSealed(keyFile)) {
            is FileRead.Ok -> r.sealed
            FileRead.Corrupt -> {
                wipeLocked()
                return VaultResult.Invalidated
            }
            FileRead.Failed -> return VaultResult.Error
        }
        return try {
            val key = KeystoreKeys.get(KeystoreKeys.ALIAS_KEY)
            if (key == null) {
                wipeLocked()
                return VaultResult.Invalidated
            }
            val c = KeystoreKeys.decryptCipher(key, sealed.iv)
            c.updateAAD(VaultFormat.aad(VaultFormat.Purpose.KEY, account.serverUrl, null))
            val plain = c.doFinal(sealed.ciphertext)
            val unpacked = try {
                KeyPayload.unpack(plain)
            } finally {
                plain.fill(0)
            }
            if (unpacked == null || !KeyPayload.matches(account.fingerprint, unpacked.fingerprint)) {
                unpacked?.keyBytes?.fill(0)
                wipeLocked()
                return VaultResult.Invalidated
            }
            try {
                VaultResult.Ok(KeyBundle(String(unpacked.keyBytes, Charsets.UTF_8), unpacked.fingerprint))
            } finally {
                unpacked.keyBytes.fill(0)
            }
        } catch (e: Exception) {
            if (permanentFailure(e)) {
                wipeLocked()
                VaultResult.Invalidated
            } else {
                // Ex.: aparelho bloqueado (setUnlockedDeviceRequired), UnrecoverableKeyException
                // momentânea, falha transitória do Keystore.
                VaultResult.Error
            }
        }
    }

    private fun unlockTexts() = BiometricAuth.Texts(
        appContext.getString(R.string.security_unlock_title),
        appContext.getString(R.string.security_unlock_subtitle),
        appContext.getString(R.string.security_unlock_negative),
    )

    private fun saveTexts() = BiometricAuth.Texts(
        appContext.getString(R.string.security_save_title),
        appContext.getString(R.string.security_save_subtitle),
        appContext.getString(R.string.security_save_negative),
    )

    private fun confirmTexts() = BiometricAuth.Texts(
        appContext.getString(R.string.security_confirm_title),
        appContext.getString(R.string.security_confirm_subtitle),
        appContext.getString(R.string.security_confirm_negative),
    )

    private fun metadataTexts() = BiometricAuth.Texts(
        appContext.getString(R.string.security_metadata_key_title),
        appContext.getString(R.string.security_metadata_key_subtitle),
        appContext.getString(R.string.security_metadata_key_negative),
    )

    private companion object {
        const val CONFIRM_NONCE_BYTES = 32
        val CONFIRM_AAD = "passgestor/confirm-writes/v1".toByteArray(Charsets.UTF_8)
        const val DIR = "vault"
        const val FILE_KEY = "key.bin"
        const val FILE_PASSPHRASE = "passphrase.bin"
        const val PREFS = "pg.account"
        const val PREFS_VERSION = 1
        const val P_VERSION = "v"
        const val P_URL = "serverUrl"
        const val P_FINGERPRINT = "fingerprint"
        const val P_KEY_NAME = "keyFileName"
        const val P_NAME = "displayName"
        const val P_EMAIL = "email"
    }
}

/** Repassa uma falha (qualquer coisa que não seja Ok) com outro tipo de valor. */
private fun VaultResult<*>.failure(): VaultResult<Nothing> = when (this) {
    is VaultResult.Ok -> VaultResult.Error
    VaultResult.Cancelled -> VaultResult.Cancelled
    VaultResult.TooManyFailures -> VaultResult.TooManyFailures
    VaultResult.LockedOut -> VaultResult.LockedOut
    VaultResult.Invalidated -> VaultResult.Invalidated
    VaultResult.NoAccount -> VaultResult.NoAccount
    VaultResult.Error -> VaultResult.Error
}
