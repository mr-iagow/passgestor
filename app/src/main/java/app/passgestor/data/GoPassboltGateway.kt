package app.passgestor.data

import app.passgestor.core.Core
import app.passgestor.core.Session
import app.passgestor.security.CallLog
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [PassboltGateway] sobre o núcleo Go (`core.aar`).
 *
 * - Toda chamada roda em [io] e uma por vez ([Mutex]), como exige o núcleo.
 * - URL, chave e passphrase ficam só em memória, até o login dar certo, [clear] ou [logout].
 * - Cada tentativa de login usa uma [Session] nova (exigência do MFA no núcleo).
 * - Toda [Session] descartada (sonda, tentativa que falhou ou foi cancelada, sessão
 *   encerrada) recebe `close()`, que solta a chave sem rede; sempre sob o [Mutex],
 *   porque o núcleo não aceita `close()` junto com outra chamada da mesma sessão.
 * - Depois de toda operação (sucesso ou erro) esvazia o registro de chamadas do núcleo
 *   ([Core.drainCalls]) e grava no [callLog] em segundo plano; falha do registro nunca
 *   chega a quem chamou (docs/CONTRATO.md 5.5).
 * - Nada é registrado em log do Android.
 */
class GoPassboltGateway(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val callLog: CallLog? = null,
) : PassboltGateway {

    private val mutex = Mutex()

    /** Fecha em segundo plano as sessões descartadas por [clear], que não pode suspender. */
    private val closer = CoroutineScope(SupervisorJob() + io)

    /** Grava o registro de chamadas sem segurar a resposta; uma gravação por vez, em ordem. */
    private val recorder = CoroutineScope(SupervisorJob() + io)
    private val recordMutex = Mutex()

    /**
     * Protege os campos abaixo e a [generation] juntos: "conferir geração + gravar"
     * e [clear] são atômicos entre si. Nunca segura chamada ao núcleo (só atribuições).
     */
    private val lock = Any()

    /** Muda a cada [clear]: resultado de chamada iniciada antes é descartado. */
    private val generation = AtomicLong()

    @Volatile private var serverUrl: String? = null
    @Volatile private var privateKey: String? = null
    @Volatile private var passphrase: String? = null
    @Volatile private var session: Session? = null

    override suspend fun prepare(serverUrl: String, privateKey: String, passphrase: String): String {
        // Geração lida na entrada: um clear() enquanto espera o mutex também descarta esta chamada.
        val gen = generation.get()
        return call {
            // Já está sob o mutex: a sessão antiga (se houver) pode ser fechada aqui mesmo.
            synchronized(lock) { dropAll() }?.let(::closeQuietly)
            // Sessão só para ler a impressão digital; nunca entra, o login abre outra.
            val probe = Core.newSession(serverUrl, privateKey, passphrase)
            val fingerprint = try {
                probe.serverFingerprint()
            } finally {
                closeQuietly(probe)
            }
            synchronized(lock) {
                if (gen == generation.get()) {
                    this.serverUrl = serverUrl
                    this.privateKey = privateKey
                    this.passphrase = passphrase
                }
            }
            fingerprint
        }
    }

    override suspend fun login(fingerprint: String, totp: String) {
        val gen = generation.get()
        call {
            val (url, key, pass) = synchronized(lock) {
                if (gen != generation.get()) throw cancelled()
                Triple(serverUrl, privateKey, passphrase)
            }
            if (url == null || key == null || pass == null) {
                throw CoreException(ErrorKind.SESSION_EXPIRED, "chave não carregada")
            }
            val fresh = Core.newSession(url, key, pass)
            try {
                fresh.setReadOnly(true)
                fresh.login(fingerprint, totp)
            } catch (e: Throwable) {
                // MFA_REQUIRED, MFA_INVALID ou qualquer erro: a próxima tentativa abre outra sessão.
                closeQuietly(fresh)
                throw e
            }
            val stored = synchronized(lock) {
                if (gen == generation.get()) {
                    session = fresh
                    // Login concluído: chave e passphrase saem da memória do gateway.
                    privateKey = null
                    passphrase = null
                    true
                } else {
                    false
                }
            }
            if (!stored) {
                // Cancelado enquanto entrava: não guarda a sessão.
                runCatching { fresh.logout() }
                closeQuietly(fresh)
                throw cancelled()
            }
        }
    }

    override suspend fun listUsers(): List<User> =
        call { parseUsers(current().listUsers()) }

    override suspend fun me(): User =
        call {
            // me() devolve um objeto User; o parser lê listas.
            parseUsers("[${current().me()}]").firstOrNull()
                ?: throw CoreException(ErrorKind.UNKNOWN, "resposta vazia")
        }

    override suspend fun listGroups(): List<Group> =
        call { parseGroups(current().listGroups()) }

    override suspend fun healthCheck(): Health =
        call { parseHealth(current().healthCheck()) }

    /** Esvazia o buffer do núcleo. Nunca lança: em falha devolve lista vazia. */
    override fun drainCalls(): String =
        runCatching { Core.drainCalls() }.getOrNull()?.takeIf { it.isNotBlank() } ?: "[]"

    /**
     * Espera as gravações do registro já iniciadas (antes de apagar o registro no logoff,
     * para a chamada de logout não reaparecer depois do `clear()`).
     */
    suspend fun awaitCallLog() {
        recorder.coroutineContext.job.children.toList().joinAll()
    }

    /** Descarta tudo da memória e encerra a sessão no servidor. Nunca lança: falha de rede é ignorada. */
    override suspend fun logout() {
        val current = synchronized(lock) {
            val s = session
            discardLocked()
            s
        }
        if (current == null) return
        withContext(NonCancellable) {
            mutex.withLock {
                withContext(io) {
                    try {
                        current.logout()
                    } catch (_: Exception) {
                        // A sessão expira sozinha no servidor; localmente já foi descartada.
                    } finally {
                        closeQuietly(current)
                        record()
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- Fase 3 (escrita)
    // Mesmas regras de [call]: uma por vez (mutex), em [io], registro de chamadas depois de
    // cada operação, inclusive em erro. Nenhuma é repetida aqui (BACKLOG C12): quem chama
    // decide, e só por novo toque do usuário.

    override suspend fun setReadOnly(readOnly: Boolean) {
        call { current().setReadOnly(readOnly) }
    }

    override suspend fun listRoles(): List<String> =
        call { parseRoles(current().listRoles()) }

    override suspend fun inviteUser(email: String, firstName: String, lastName: String, role: String): String =
        call {
            current().inviteUser(email, firstName, lastName, role)
                .takeIf { it.isNotBlank() }
                ?: throw CoreException(ErrorKind.UNKNOWN, "resposta vazia")
        }

    override suspend fun updateUser(id: String, firstName: String, lastName: String, role: String) {
        call { current().updateUser(id, firstName, lastName, role) }
    }

    override suspend fun suspendUser(id: String) {
        call { current().suspend(id) }
    }

    override suspend fun reactivateUser(id: String) {
        call { current().reactivate(id) }
    }

    override suspend fun resendInvite(id: String) {
        call { current().resendInvite(id) }
    }

    override suspend fun resetMfa(id: String) {
        call { current().resetMFA(id) }
    }

    // ---- Fase 4 (senhas, só leitura; contrato 8 e 9) ----

    override suspend fun listResources(): List<Resource> =
        call { parseResources(current().listResources()) }

    override suspend fun listFolders(): List<Folder> =
        call { parseFolders(current().listFolders()) }

    override suspend fun resourcePermissions(id: String): List<Permission> =
        call { parsePermissions(current().resourcePermissions(id)) }

    override suspend fun getSecret(id: String): SecretData =
        call { parseSecret(current().getSecret(id)) }

    override suspend fun totpCode(id: String): TotpCode =
        call { parseTotpCode(current().totpCode(id)) }

    override suspend fun totpCodes(): List<TotpCode> =
        call { parseTotpCodes(current().totpCodes()) }

    override suspend fun serverInfo(): ServerInfo =
        call { parseServerInfo(current().serverInfo()) }

    // ---- Fase 5 (escrita de senhas; contrato 10 e 11) ----

    override suspend fun createResource(input: ResourceInput): Resource =
        call { parseResource(current().createResource(input.toJson())) }

    override suspend fun updateResource(id: String, expectedModified: String, input: ResourceInput): Resource =
        call { parseResource(current().updateResource(id, expectedModified, input.toJson())) }

    override suspend fun deleteResource(id: String) {
        call { current().deleteResource(id) }
    }

    override suspend fun moveResource(id: String, folderParentId: String) {
        call { current().moveResource(id, folderParentId) }
    }

    override suspend fun createFolder(name: String, folderParentId: String): Folder =
        call { parseFolder(current().createFolder(name, folderParentId)) }

    override suspend fun renameFolder(id: String, name: String): Folder =
        call { parseFolder(current().renameFolder(id, name)) }

    override suspend fun checkDelete(userId: String): DeleteCheck =
        call { parseDeleteCheck(current().checkDelete(userId)) }

    override suspend fun deleteUser(userId: String, confirmEmail: String) {
        call { current().deleteUser(userId, confirmEmail) }
    }

    override suspend fun createGroup(name: String): Group =
        call { parseGroup(current().createGroup(name)) }

    override suspend fun renameGroup(id: String, name: String): Group =
        call { parseGroup(current().renameGroup(id, name)) }

    override suspend fun simulateGroupDelete(id: String): GroupDeleteCheck =
        call { parseGroupDeleteCheck(current().simulateGroupDelete(id)) }

    override suspend fun deleteGroup(id: String) {
        call { current().deleteGroup(id) }
    }

    override suspend fun updateGroupMembers(id: String, changes: List<GroupMemberChange>): Group =
        call { parseGroup(current().updateGroupMembers(id, groupMemberChangesJson(changes))) }

    override suspend fun deleteFolder(id: String) {
        call { current().deleteFolder(id) }
    }

    override suspend fun setFavorite(id: String, on: Boolean): Resource =
        call { parseResource(current().setFavorite(id, on)) }

    override suspend fun simulateShare(id: String, changes: List<ShareChange>): ShareSimulation =
        call { parseShareSimulation(current().simulateShare(id, shareChangesJson(changes))) }

    override suspend fun shareResource(id: String, changes: List<ShareChange>): List<Permission> =
        call { parsePermissions(current().shareResource(id, shareChangesJson(changes))) }

    override suspend fun metadataKeyInfo(): MetadataKeyInfo =
        call { parseMetadataKeyInfo(current().metadataKeyInfo()) }

    override suspend fun trustMetadataKey(fingerprint: String) {
        call { current().trustMetadataKey(fingerprint) }
    }

    override suspend fun totpInfo(id: String): TotpInfo =
        call { parseTotpInfo(current().totpInfo(id)) }

    override suspend fun totpPreview(totp: TotpInput): TotpCode =
        call { parseTotpPreview(current().totpPreview(totp.toJson().toString())) }

    /**
     * Descarta tudo na hora, sem bloquear (é chamado da thread principal). A sessão
     * antiga é fechada depois, sob o [Mutex], para não correr junto com uma chamada
     * dela que ainda esteja em andamento.
     */
    override fun clear() {
        val old = synchronized(lock) { discardLocked() } ?: return
        closer.launch { mutex.withLock { closeQuietly(old) } }
    }

    /** Chamar com [lock]. Devolve a sessão que estava guardada. */
    private fun discardLocked(): Session? {
        generation.incrementAndGet()
        return dropAll()
    }

    /** Solta a chave da sessão no núcleo, sem rede. Chamar sob o [mutex] e fora do [lock]. */
    private fun closeQuietly(s: Session) {
        runCatching { s.close() }
    }

    private fun current(): Session =
        session ?: throw CoreException(ErrorKind.SESSION_EXPIRED, "faça login")

    /** Esvazia o buffer do núcleo e grava no [callLog] em segundo plano. Nunca lança. */
    private fun record() {
        val log = callLog ?: return
        recorder.launch {
            runCatching {
                recordMutex.withLock {
                    val json = drainCalls()
                    if (json != "[]") log.append(json)
                }
            }
        }
    }

    private fun cancelled() = CoreException(ErrorKind.SESSION_EXPIRED, "login cancelado")

    /** Chamar com [lock]. Devolve a sessão que estava guardada (quem chama fecha). */
    private fun dropAll(): Session? {
        val old = session
        serverUrl = null
        privateKey = null
        passphrase = null
        session = null
        return old
    }

    private suspend fun <T> call(block: () -> T): T =
        mutex.withLock {
            withContext(io) {
                try {
                    block()
                } catch (e: CoreException) {
                    throw e
                } catch (e: Exception) {
                    throw classify(e)
                } finally {
                    record()
                }
            }
        }
}

/**
 * JSON `[String]` de `Session.listRoles()` (docs/CONTRATO.md 7.1). Itens vazios, nulos e
 * "guest" saem (o núcleo já tira "guest"; aqui é só defesa).
 */
internal fun parseRoles(json: String): List<String> {
    val arr = JSONArray(json)
    return List(arr.length()) { i -> if (arr.isNull(i)) "" else arr.optString(i).trim() }
        .filter { it.isNotEmpty() && it != "guest" }
        .distinct()
}
