package app.passgestor.security

import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * Impressão digital confiada da chave de metadados (BACKLOG F5-17, decisão 11; CONTRATO 10.4).
 *
 * API pública (estável; usada por dev-android B em ui/main/MetadataKeyGate.kt e Ajustes):
 *
 *   Em [Vault] (todas suspend, fora da main, serializadas com o resto do cofre):
 *     suspend fun trustedMetadataKey(): VaultResult<String?>
 *         Ok(fp) = confiada (40 ou 64 hex maiúsculas, sem espaços); Ok(null) = "Ainda não
 *         confirmada"; NoAccount; Error (falha momentânea: não tratar como "não confirmada").
 *         Arquivo adulterado ou de outra conta: apagado e Ok(null).
 *     suspend fun trustMetadataKeyFirstUse(fingerprint: String): MetadataTrustWrite
 *         F5-17 item 3 ("Confiar" no diálogo da primeira escrita): grava **sem** pedir a digital
 *         (o modo de alterações já foi ligado com ela), só se ainda não houver outra confiada.
 *         SAVED (gravada, ou já era a mesma), DIFFERENT_ALREADY_TRUSTED (há outra: troca só por
 *         Ajustes), INVALID (não é impressão digital), NO_ACCOUNT, ERROR.
 *     suspend fun replaceTrustedMetadataKey(activity, fingerprint): VaultResult<Unit>
 *         F5-17 item 5 (Ajustes > "Confiar na nova chave"): pede a digital (mesma chave
 *         `pg.confirm` de [Vault.confirmWrites]) e só então troca. Cancelled/TooManyFailures/
 *         LockedOut/Invalidated/NoAccount/Error como em confirmWrites; impressão inválida → Error.
 *     wipe() ("Sair e apagar chave") e save() (novo primeiro acesso) apagam a impressão (item 8).
 *
 *   object MetadataKeyFingerprint
 *     normalize(text): String?   tira espaços e ':' , maiúsculas; aceita 40 (v4) ou 64 (v6) hex
 *     blocks(fp): String         "ABCD EF01 ..." em blocos de 4 (diálogo, fonte monoespaçada)
 *     same(a, b): Boolean        compara normalizadas
 *
 * Guarda: arquivo `noBackupFilesDir/vault/metadata-key.bin` (`versão|iv|cifrado`), AES-256/GCM com
 * a chave `pg.key` do Keystore (a mesma do `.asc`, sem autenticação), AAD amarrado à finalidade,
 * à URL do servidor e à impressão digital do servidor da conta guardada. A impressão digital não
 * é segredo, mas não pode ser trocada sem a digital: o GCM impede edição do arquivo e a troca pela
 * API exige biometria. Confiar não é escrita no servidor: não gera atividade (item 9). Nunca vai
 * para log, atividade, CSV ou registro de chamadas.
 */

object MetadataKeyFingerprint {
    private val LENGTHS = setOf(40, 64)

    fun normalize(text: CharSequence): String? {
        val sb = StringBuilder(64)
        for (c in text) {
            when {
                c == ' ' || c == ':' || c == '\t' || c == '\n' || c == '\r' -> Unit
                c in '0'..'9' || c in 'A'..'F' -> sb.append(c)
                c in 'a'..'f' -> sb.append(c.uppercaseChar())
                else -> return null
            }
            if (sb.length > 64) return null
        }
        return sb.toString().takeIf { it.length in LENGTHS }
    }

    fun blocks(fingerprint: String): String {
        val fp = normalize(fingerprint) ?: fingerprint
        return fp.chunked(4).joinToString(" ")
    }

    fun same(a: String?, b: String?): Boolean {
        val na = a?.let(::normalize) ?: return false
        val nb = b?.let(::normalize) ?: return false
        return na == nb
    }
}

enum class MetadataTrustWrite { SAVED, DIFFERENT_ALREADY_TRUSTED, INVALID, NO_ACCOUNT, ERROR }

/**
 * Arquivo da impressão confiada (lógica pura; o [Vault] fornece a chave do Keystore e o AAD).
 * Síncrono e não thread-safe: o [Vault] serializa. Nunca lança.
 */
internal class MetadataKeyStore(
    private val file: File,
    private val key: () -> SecretKey?,
) {
    sealed interface Read {
        class Ok(val fingerprint: String?) : Read
        data object Failed : Read   // momentâneo (Keystore, IO)
    }

    fun read(aad: ByteArray): Read {
        return try {
            if (!file.exists()) return Read.Ok(null)
            val raw = AtomicFiles.read(file, MAX_BYTES)
            val sealed = raw?.let { VaultFormat.decode(it, MAX_BYTES) }
            if (sealed == null) {
                delete()
                return Read.Ok(null)
            }
            val k = key() ?: run {
                delete()
                return Read.Ok(null)
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(VaultFormat.TAG_BITS, sealed.iv))
            cipher.updateAAD(aad)
            val plain = try {
                cipher.doFinal(sealed.ciphertext)
            } catch (_: AEADBadTagException) {
                // Adulterado ou de outra conta: descarta (o usuário confirma de novo).
                delete()
                return Read.Ok(null)
            }
            val fp = MetadataKeyFingerprint.normalize(String(plain, Charsets.UTF_8))
            if (fp == null) delete()
            Read.Ok(fp)
        } catch (_: Exception) {
            Read.Failed
        }
    }

    /** true se gravou. [fingerprint] já normalizada. */
    fun write(aad: ByteArray, fingerprint: String): Boolean = try {
        val k = key() ?: throw IllegalStateException()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, k)   // IV gerado pelo provedor (Keystore exige)
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(fingerprint.toByteArray(Charsets.UTF_8))
        AtomicFiles.write(file, VaultFormat.encode(cipher.iv, ct))
        true
    } catch (_: Exception) {
        false
    }

    fun delete() = AtomicFiles.delete(file)

    companion object {
        const val FILE = "metadata-key.bin"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val MAX_BYTES = 1024
    }
}
