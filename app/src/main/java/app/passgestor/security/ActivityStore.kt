package app.passgestor.security

import java.io.File
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Chave mestra que cifra a chave de dados de um registro local. Substituível nos testes da
 * JVM (ex.: `SecretKeySpec` em memória); no aparelho é [KeystoreMasterKey].
 */
internal interface LogMasterKey {
    /** Chave existente ou null se não existe. Outras exceções são tratadas como transitórias. */
    fun get(): SecretKey?

    /** Gera (substituindo). */
    fun create(): SecretKey

    /** Apaga; não lança. */
    fun delete()
}

/** AES-256/GCM no Keystore, sem autenticação e sem StrongBox (lento para uso frequente). */
internal class KeystoreMasterKey(private val alias: String) : LogMasterKey {
    override fun get(): SecretKey? = KeystoreKeys.get(alias)
    override fun create(): SecretKey = KeystoreKeys.generate(alias, biometric = false, strongBox = false)
    override fun delete() = KeystoreKeys.delete(alias)
}

/**
 * Armazenamento do [ActivityLog] (mesma técnica do [CallLog]): a [master] cifra uma chave de
 * dados aleatória de 256 bits (`dek.bin`), que cifra o JSON das entradas (`log.bin`) com
 * AES-256/GCM em software. Arquivos `versão|iv|cifrado` em [dir], gravação atômica.
 *
 * Síncrono e **não** thread-safe: o [ActivityLog] serializa com mutex e roda no IO.
 * Arquivo adulterado ou incompleto: descartado em silêncio. Falha transitória (Keystore
 * indisponível, aparelho bloqueado, IO): não grava por cima do que está no disco.
 */
internal class ActivityStore(
    dir: File,
    private val master: LogMasterKey,
    private val clock: () -> Instant,
) {
    private val dekFile = File(dir, FILE_DEK)
    private val logFile = File(dir, FILE_LOG)
    private val random = SecureRandom()

    // Cache em memória: nomes e e-mails, sem segredo. A chave de dados é zerada em clear().
    private var dek: ByteArray? = null
    private var cache: List<ActivityEntry>? = null

    /** true se gravou. Falha transitória ao ler: a entrada é descartada (não apaga o histórico). */
    fun append(entry: ActivityEntry): Boolean {
        val current = load() ?: return false
        return store(ActivityRules.add(current, entry, clock()))
    }

    /** Mais recentes primeiro, já sem as vencidas. Falha de leitura: lista vazia. */
    fun list(): List<ActivityEntry> = ActivityRules.prune(load() ?: emptyList(), clock())

    fun purgeExpired() {
        val current = load() ?: return
        val pruned = ActivityRules.prune(current, clock())
        if (pruned != current) store(pruned)
    }

    /** Apaga registro, chave de dados e chave mestra. Não lança. */
    fun clear() = reset()

    // --- interno ---

    private class Corrupt : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** null = falha transitória. */
    private fun load(): List<ActivityEntry>? {
        cache?.let { return it }
        return try {
            read().also { cache = it }
        } catch (_: Corrupt) {
            reset()
            emptyList()
        } catch (_: AEADBadTagException) {
            reset()
            emptyList()
        } catch (_: Exception) {
            null
        }
    }

    private fun read(): List<ActivityEntry> {
        if (!logFile.exists()) return emptyList()
        val raw = AtomicFiles.read(logFile, MAX_LOG_BYTES) ?: throw Corrupt()
        val sealed = VaultFormat.decode(raw, MAX_LOG_BYTES) ?: throw Corrupt()
        val key = readDek() ?: throw Corrupt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(VaultFormat.TAG_BITS, sealed.iv))
        cipher.updateAAD(LOG_AAD)
        val plain = cipher.doFinal(sealed.ciphertext)
        return ActivityRules.parse(String(plain, Charsets.UTF_8))
    }

    private fun store(entries: List<ActivityEntry>): Boolean = try {
        if (entries.isEmpty()) {
            AtomicFiles.delete(logFile)
        } else {
            // Chave de dados ausente ou inutilizável (o registro já foi descartado no load): recria.
            val key = (try { readDek() } catch (_: Corrupt) { null }) ?: newDek()
            val iv = ByteArray(VaultFormat.IV_LENGTH).also(random::nextBytes)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(VaultFormat.TAG_BITS, iv))
            cipher.updateAAD(LOG_AAD)
            val ct = cipher.doFinal(fitting(entries))
            AtomicFiles.write(logFile, VaultFormat.encode(iv, ct))
        }
        cache = entries
        true
    } catch (_: Exception) {
        // Mantém o que está no disco; o próximo load relê.
        cache = null
        false
    }

    /**
     * JSON que cabe no teto de leitura ([MAX_PLAIN_BYTES], abaixo de [MAX_LOG_BYTES] com folga para
     * IV, tag e cabeçalho). Acima disso descarta as mais antigas (a lista vem da mais recente),
     * em vez de gravar um arquivo que a próxima leitura trataria como corrompido e apagaria todo.
     */
    internal fun fitting(entries: List<ActivityEntry>): ByteArray {
        var keep = entries
        while (true) {
            val bytes = ActivityRules.serialize(keep).toByteArray(Charsets.UTF_8)
            if (bytes.size <= MAX_PLAIN_BYTES || keep.size <= 1) return bytes
            keep = keep.subList(0, keep.size * 9 / 10)
        }
    }

    /** null se ainda não existe; [Corrupt] se existe e não serve; outras exceções: transitórias. */
    private fun readDek(): ByteArray? {
        dek?.let { return it }
        if (!dekFile.exists()) return null
        val raw = AtomicFiles.read(dekFile, VaultFormat.MAX_FILE_BYTES) ?: throw Corrupt()
        val sealed = VaultFormat.decode(raw) ?: throw Corrupt()
        val mk = master.get() ?: throw Corrupt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, mk, GCMParameterSpec(VaultFormat.TAG_BITS, sealed.iv))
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

    /** Chave mestra e chave de dados novas, descartando qualquer registro antigo. */
    private fun newDek(): ByteArray {
        reset()
        val mk = master.create()
        val key = ByteArray(DEK_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, mk)   // IV gerado pelo provedor (Keystore exige)
        cipher.updateAAD(DEK_AAD)
        val ct = cipher.doFinal(key)
        AtomicFiles.write(dekFile, VaultFormat.encode(cipher.iv, ct))
        dek = key
        return key
    }

    private fun reset() {
        AtomicFiles.delete(logFile)
        AtomicFiles.delete(dekFile)
        try {
            master.delete()
        } catch (_: Exception) {
        }
        dek?.fill(0)
        dek = null
        cache = emptyList()
    }

    companion object {
        const val DIR = "activity"
        private const val FILE_DEK = "dek.bin"
        private const val FILE_LOG = "log.bin"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val DEK_BYTES = 32
        // 2000 entradas com todos os campos no limite cabem com folga.
        private const val MAX_LOG_BYTES = 16 * 1024 * 1024
        internal const val MAX_PLAIN_BYTES = MAX_LOG_BYTES - 64 * 1024
        private val DEK_AAD = "passgestor/activity-dek/v1".toByteArray(Charsets.UTF_8)
        private val LOG_AAD = "passgestor/activity/v1".toByteArray(Charsets.UTF_8)
    }
}
