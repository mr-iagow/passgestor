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

/** De que é o alvo da entrada: usuário (Fase 3), item do cofre (Fase 5) ou pasta (complemento da Fase 5). */
enum class ActivityTarget { USER, ITEM, FOLDER, GROUP }

/**
 * Ação de escrita registrada (BACKLOG F3-05 item 2; F5-15 item 1).
 *
 * Fase 5 (alvo = item; [ActivityEntry.targetId]/[ActivityEntry.targetName] = id e nome do item,
 * [ActivityEntry.targetEmail] = ""; montar com [ResourceActivity.entry]):
 * RESOURCE_CREATE ("Senha criada: X", detalhe tipo e pasta), RESOURCE_UPDATE ("Senha alterada: X",
 * nomes dos campos), RESOURCE_DELETE ("Senha excluída: X"), RESOURCE_SHARE ("Compartilhamento
 * alterado: X", pessoas e grupos com níveis), RESOURCE_MOVE ("Movida para <pasta>: X", origem →
 * destino), RESOURCE_FAVORITE ("Favorita: X"), RESOURCE_UNFAVORITE ("Favorita removida: X").
 * Os nomes ficam gravados no registro: não renomear.
 */
enum class ActivityAction(val target: ActivityTarget) {
    INVITE(ActivityTarget.USER),
    UPDATE(ActivityTarget.USER),
    SUSPEND(ActivityTarget.USER),
    REACTIVATE(ActivityTarget.USER),
    RESEND_INVITE(ActivityTarget.USER),
    RESET_MFA(ActivityTarget.USER),
    RESOURCE_CREATE(ActivityTarget.ITEM),
    RESOURCE_UPDATE(ActivityTarget.ITEM),
    RESOURCE_DELETE(ActivityTarget.ITEM),
    RESOURCE_SHARE(ActivityTarget.ITEM),
    RESOURCE_MOVE(ActivityTarget.ITEM),
    RESOURCE_FAVORITE(ActivityTarget.ITEM),
    RESOURCE_UNFAVORITE(ActivityTarget.ITEM),
    // Complemento da Fase 5 (contrato 11.8): alvo = pasta (id e nome da pasta).
    FOLDER_CREATE(ActivityTarget.FOLDER),
    FOLDER_RENAME(ActivityTarget.FOLDER),
    // Fase 6 (contrato 12.6): excluir usuário, grupos, membros e excluir pasta.
    DELETE(ActivityTarget.USER),
    GROUP_CREATE(ActivityTarget.GROUP),
    GROUP_RENAME(ActivityTarget.GROUP),
    GROUP_DELETE(ActivityTarget.GROUP),
    GROUP_MEMBERS(ActivityTarget.GROUP),
    FOLDER_DELETE(ActivityTarget.FOLDER),
}

/** Resultado: BLOCKED = SELF_ACTION/LAST_ADMIN; NO_RESPONSE = timeout ou servidor inacessível na escrita. */
enum class ActivityOutcome { SUCCESS, FAILED, BLOCKED, NO_RESPONSE }

/**
 * Uma ação feita neste aparelho. Nunca contém chave, passphrase, código MFA, cookie,
 * token, corpo de requisição ou resposta, texto livre do servidor, impressão digital nem URL.
 * Fase 5: nunca senha, notas, segredo TOTP, link `otpauth://`, código TOTP, campos extras,
 * URLs do item nem chave de metadados (F5-15 item 4).
 *
 * @param detail INVITE e UPDATE: pt-BR, montado pela UI (ex.: "papel user → admin"). Ações de
 *   item: só pelos construtores de [ResourceActivity]. Demais: "".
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
