package app.passgestor.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Chaves AES-256/GCM no Android Keystore. Nunca exportáveis. */
internal object KeystoreKeys {
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    const val ALIAS_PASSPHRASE = "pg.passphrase"
    const val ALIAS_KEY = "pg.key"
    const val ALIAS_CALL_LOG = "pg.calllog"
    const val ALIAS_ACTIVITY = "pg.activity"
    /** F3-08: só autoriza "Permitir alterações" (biometria forte por uso); não cifra dado guardado. */
    const val ALIAS_CONFIRM = "pg.confirm"

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun get(alias: String): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    /** Apaga a entrada; não lança. */
    fun delete(alias: String) {
        try {
            val ks = keyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        } catch (_: Exception) {
            // Sem detalhes: nada a fazer além de seguir apagando o resto.
        }
    }

    /**
     * Gera (substituindo) a chave [alias].
     * - [biometric]: exige biometria forte a cada uso e é invalidada se a biometria mudar.
     * - [strongBox]: tenta o StrongBox; sem ele, cai para o TEE.
     */
    fun generate(alias: String, biometric: Boolean, strongBox: Boolean): SecretKey {
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generate(spec(alias, biometric, strongBox = true))
            } catch (_: StrongBoxUnavailableException) {
                // Aparelho sem StrongBox.
            } catch (_: ProviderException) {
                // Alguns aparelhos recusam a combinação no StrongBox com ProviderException genérica.
            }
            delete(alias)
        }
        return generate(spec(alias, biometric, strongBox = false))
    }

    private fun generate(spec: KeyGenParameterSpec): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(spec)
        return generator.generateKey()
    }

    private fun spec(alias: String, biometric: Boolean, strongBox: Boolean): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
            if (strongBox) builder.setIsStrongBoxBacked(true)
        }
        if (biometric) {
            builder.setUserAuthenticationRequired(true)
            builder.setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 0 = autenticação a cada uso; só biometria forte (sem PIN/padrão).
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(-1)
            }
        }
        return builder.build()
    }

    /** IV gerado pelo Keystore; ler em [Cipher.getIV] depois do doFinal/init. */
    fun encryptCipher(key: SecretKey): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }

    fun decryptCipher(key: SecretKey, iv: ByteArray): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultFormat.TAG_BITS, iv))
        }
}

/** Arquivos pequenos com gravação atômica (temporário + fsync + rename). */
internal object AtomicFiles {
    fun write(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** null se não existe ou passa de [maxBytes]. */
    fun read(file: File, maxBytes: Int): ByteArray? {
        if (!file.isFile) return null
        val length = file.length()
        if (length <= 0 || length > maxBytes) return null
        return file.readBytes()
    }

    /** Apaga o arquivo e um temporário que tenha sobrado; não lança. */
    fun delete(file: File) {
        try {
            file.delete()
            File(file.parentFile, file.name + ".tmp").delete()
        } catch (_: Exception) {
        }
    }
}
