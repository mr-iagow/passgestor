package app.passgestor.security

import android.content.Context
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Ação de escrita registrada (BACKLOG F3-05 item 2). */
enum class ActivityAction { INVITE, UPDATE, SUSPEND, REACTIVATE, RESEND_INVITE, RESET_MFA }

/** Resultado: BLOCKED = SELF_ACTION/LAST_ADMIN; NO_RESPONSE = timeout ou servidor inacessível na escrita. */
enum class ActivityOutcome { SUCCESS, FAILED, BLOCKED, NO_RESPONSE }

/**
 * Uma ação feita neste aparelho. Nunca contém chave, passphrase, código MFA, cookie,
 * token, corpo de requisição ou resposta, texto livre do servidor, impressão digital nem URL.
 *
 * @param detail só para INVITE e UPDATE, em pt-BR, montado pela UI (ex.: "papel user → admin"); senão "".
 * @param errorCode nome do `ErrorKind` quando não foi SUCCESS; senão "".
 */
data class ActivityEntry(
    val at: Instant,
    val actorName: String,
    val actorEmail: String,
    val action: ActivityAction,
    val targetId: String,
    val targetName: String,
    val targetEmail: String,
    val detail: String,
    val outcome: ActivityOutcome,
    val errorCode: String,
)

/**
 * Registro local cifrado de atividade (como o [CallLog]): 90 dias, no máximo 2000 entradas.
 *
 * - Chave própria `pg.activity` no Keystore (AES-256/GCM, sem autenticação), em envelope com uma
 *   chave de dados; arquivos em `noBackupFilesDir/activity`, gravação atômica ([ActivityStore]).
 *   Chave separada da do [CallLog] porque os ciclos de vida são independentes: o [CallLog]
 *   apaga e recria a sua chave ao limpar ou ao achar o arquivo corrompido, o que levaria a
 *   atividade junto.
 * - Campos saneados e cortados ([ActivityRules.sanitize]) antes de gravar.
 * - Não é apagado por [Vault.wipe]: o logoff chama [clear].
 */
class ActivityLog internal constructor(
    private val store: ActivityStore,
    private val io: CoroutineDispatcher,
) {
    constructor(context: Context, clock: () -> Instant = { Instant.now() }) : this(
        ActivityStore(
            File(context.applicationContext.noBackupFilesDir, ActivityStore.DIR),
            KeystoreMasterKey(KeystoreKeys.ALIAS_ACTIVITY),
            clock,
        ),
        Dispatchers.IO,
    )

    private val mutex = Mutex()

    /**
     * Muda a cada [clear]. Quem começa uma escrita guarda o valor e passa em [append]: se o
     * registro foi apagado no meio (logoff com a chamada do núcleo atrasada), a entrada é
     * descartada em vez de reaparecer depois do "Sair e apagar chave".
     */
    @Volatile
    var generation: Long = 0L
        private set

    /**
     * Grava uma entrada; remove as vencidas e corta acima de [MAX_ENTRIES]. Nunca lança (falha é
     * ignorada). A gravação termina mesmo se quem chamou for cancelado (ex.: saiu da tela logo
     * depois da ação); nesse caso só a [CancellationException] do próprio chamador sobe.
     *
     * @param onlyIfGeneration se informado e diferente de [generation], nada é gravado.
     */
    suspend fun append(entry: ActivityEntry, onlyIfGeneration: Long? = null) {
        try {
            withContext(NonCancellable + io) {
                mutex.withLock {
                    if (onlyIfGeneration == null || onlyIfGeneration == generation) store.append(entry)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Mais recentes primeiro, já sem as vencidas. Falha de leitura: lista vazia. */
    suspend fun list(): List<ActivityEntry> = try {
        withContext(io) { mutex.withLock { store.list() } }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    /** Remove > 90 dias; chamar ao abrir o app (append também faz). Não lança. */
    suspend fun purgeExpired() {
        try {
            withContext(io) { mutex.withLock { store.purgeExpired() } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Apaga tudo (registro, chave de dados e `pg.activity`); termina mesmo com cancelamento. */
    suspend fun clear() {
        try {
            withContext(NonCancellable + io) {
                mutex.withLock {
                    generation++
                    store.clear()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    companion object {
        const val RETENTION_DAYS = 90L
        const val MAX_ENTRIES = 2000
    }
}
