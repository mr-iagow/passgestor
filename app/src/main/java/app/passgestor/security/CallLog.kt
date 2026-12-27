package app.passgestor.security

import android.content.Context
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Registro cifrado das chamadas à API (seção 5.5 do contrato), retenção de 90 dias.
 *
 * Cifra em envelope: a chave `pg.calllog` do Keystore (AES-256/GCM, sem autenticação, sem
 * StrongBox, que seria lento) cifra uma chave de dados aleatória de 256 bits; essa chave cifra
 * o registro (AES-256/GCM em software), que pode ter alguns MB e mudar a cada operação.
 * Arquivos `versão|iv|cifrado` em `noBackupFilesDir`, gravação atômica.
 *
 * Não é apagado por [Vault.wipe]: no logoff a UI avisa e chama [clear].
 * Registro corrompido ou ilegível é descartado em silêncio (é só histórico).
 */
class CallLog(
    context: Context,
    private val clock: () -> Instant = { Instant.now() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val dir = File(context.applicationContext.noBackupFilesDir, DIR)
    private val dekFile = File(dir, FILE_DEK)
    private val logFile = File(dir, FILE_LOG)
    private val mutex = Mutex()
    private val random = SecureRandom()

    // Cache em memória (sob o mutex): evita decifrar o arquivo a cada chamada.
    private var dek: ByteArray? = null
    private var cache: List<CallEntry>? = null

    /** JSON de drainCalls(); ignora entradas inválidas; também remove as vencidas. */
    suspend fun append(json: String) {
        val incoming = CallLogRules.parse(json)
        if (incoming.isEmpty()) return
        withContext(io) {
            mutex.withLock {
                // Falha transitória (ex.: Keystore indisponível): descarta só estas entradas.
                val current = loadLocked() ?: return@withLock
                storeLocked(CallLogRules.merge(current, incoming, clock()))
            }
        }
    }

    /** Mais recentes primeiro, já sem as vencidas. */
    suspend fun list(): List<CallEntry> = withContext(io) {
        mutex.withLock { CallLogRules.prune(loadLocked() ?: emptyList(), clock()) }
    }

    /** Remove > 90 dias; chamar ao abrir o app (append também faz). */
    suspend fun purgeExpired() {
        withContext(io) {
            mutex.withLock {
                val current = loadLocked() ?: return@withLock
                val pruned = CallLogRules.prune(current, clock())
                if (pruned.size != current.size) storeLocked(pruned)
            }
        }
    }

    /** Apaga o registro, a chave de dados e a entrada do Keystore. */
    suspend fun clear() {
        withContext(io) {
            mutex.withLock { resetLocked() }
        }
    }

    // --- interno (sempre sob o mutex, no dispatcher de IO) ---

    /** Arquivo/chave adulterados ou incompletos: o registro é descartado. */
    private class Corrupt : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** null = falha transitória (não grava por cima). */
    private fun loadLocked(): List<CallEntry>? {
        cache?.let { return it }
        return try {
            readLog().also { cache = it }
        } catch (_: Corrupt) {
            resetLocked()
            emptyList()
        } catch (_: AEADBadTagException) {
            resetLocked()
            emptyList()
        } catch (_: Exception) {
            null
        }
    }

    private fun readLog(): List<CallEntry> {
        if (!logFile.exists()) return emptyList()
        val raw = AtomicFiles.read(logFile, MAX_LOG_BYTES) ?: throw Corrupt()
        val sealed = VaultFormat.decode(raw, MAX_LOG_BYTES) ?: throw Corrupt()
        val key = readDek() ?: throw Corrupt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(VaultFormat.TAG_BITS, sealed.iv))
        cipher.updateAAD(LOG_AAD)
        val plain = cipher.doFinal(sealed.ciphertext)
        return CallLogRules.parse(String(plain, Charsets.UTF_8))
    }

    private fun storeLocked(entries: List<CallEntry>) {
        try {
            if (entries.isEmpty()) {
                AtomicFiles.delete(logFile)
            } else {
                val key = readDek() ?: newDek()
                val iv = ByteArray(VaultFormat.IV_LENGTH).also(random::nextBytes)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(VaultFormat.TAG_BITS, iv))
                cipher.updateAAD(LOG_AAD)
                val ct = cipher.doFinal(CallLogRules.serialize(entries).toByteArray(Charsets.UTF_8))
                AtomicFiles.write(logFile, VaultFormat.encode(iv, ct))
            }
            cache = entries
        } catch (_: Exception) {
            // Falha ao gravar: mantém o que está no disco; o próximo load relê.
            cache = null
        }
    }

    /**
     * Chave de dados (cache ou arquivo). null se ainda não existe; [Corrupt] se o arquivo
     * existe mas não serve; outras exceções são transitórias.
     */
    private fun readDek(): ByteArray? {
        dek?.let { return it }
        if (!dekFile.exists()) return null
        val raw = AtomicFiles.read(dekFile, VaultFormat.MAX_FILE_BYTES) ?: throw Corrupt()
        val sealed = VaultFormat.decode(raw) ?: throw Corrupt()
        val master = KeystoreKeys.get(KeystoreKeys.ALIAS_CALL_LOG) ?: throw Corrupt()
        val cipher = KeystoreKeys.decryptCipher(master, sealed.iv)
        cipher.updateAAD(DEK_AAD)
        val key = try {
            cipher.doFinal(sealed.ciphertext)
        } catch (_: AEADBadTagException) {
            throw Corrupt()
        }
        if (key.size != DEK_BYTES) {
            key.fill(0)
            throw Corrupt()
        }
        dek = key
        return key
    }

    /** Gera chave do Keystore e chave de dados novas, descartando o registro antigo. */
    private fun newDek(): ByteArray {
        resetLocked()
        val master = KeystoreKeys.generate(KeystoreKeys.ALIAS_CALL_LOG, biometric = false, strongBox = false)
        val key = ByteArray(DEK_BYTES).also(random::nextBytes)
        val cipher = KeystoreKeys.encryptCipher(master)
        cipher.updateAAD(DEK_AAD)
        val ct = cipher.doFinal(key)
        AtomicFiles.write(dekFile, VaultFormat.encode(cipher.iv, ct))
        dek = key
        return key
    }

    private fun resetLocked() {
        AtomicFiles.delete(logFile)
        AtomicFiles.delete(dekFile)
        KeystoreKeys.delete(KeystoreKeys.ALIAS_CALL_LOG)
        dek?.fill(0)
        dek = null
        cache = emptyList()
    }

    companion object {
        const val RETENTION_DAYS = 90L

        private const val DIR = "calllog"
        private const val FILE_DEK = "dek.bin"
        private const val FILE_LOG = "log.bin"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val DEK_BYTES = 32
        private const val MAX_LOG_BYTES = 16 * 1024 * 1024
        private val DEK_AAD = "passgestor/calllog-dek/v1".toByteArray(Charsets.UTF_8)
        private val LOG_AAD = "passgestor/calllog/v1".toByteArray(Charsets.UTF_8)
    }
}
