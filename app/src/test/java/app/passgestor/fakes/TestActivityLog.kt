package app.passgestor.fakes

import app.passgestor.security.ActivityLog
import app.passgestor.security.ActivityStore
import app.passgestor.security.LogMasterKey
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers

/** Chave mestra em memória (sem Keystore). [failGet] imita Keystore indisponível: o registro não grava. */
internal class MemoryMasterKey : LogMasterKey {
    var key: SecretKey? = null
    var failGet = false
    override fun get(): SecretKey? {
        if (failGet) throw IllegalStateException("keystore indisponível (fictício)")
        return key
    }
    override fun create(): SecretKey =
        SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { key = it }
    override fun delete() {
        key = null
    }
}

/** `ActivityLog` real (cifra em software) numa pasta temporária, com relógio controlável. */
internal class TestActivityLog(clock: () -> Instant = { Instant.parse("2026-12-27T13:00:00Z") }) {
    val dir: File = Files.createTempDirectory("pg-activity-test").toFile()
    val master = MemoryMasterKey()
    val log = ActivityLog(ActivityStore(dir, master, clock), Dispatchers.Unconfined)

    fun delete() {
        dir.deleteRecursively()
    }
}
