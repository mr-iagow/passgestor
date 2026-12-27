package app.passgestor.data

import app.passgestor.core.Core
import app.passgestor.core.Session
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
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
 * - Nada é registrado em log.
 */
class GoPassboltGateway(
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PassboltGateway {

    private val mutex = Mutex()

    /** Fecha em segundo plano as sessões descartadas por [clear], que não pode suspender. */
    private val closer = CoroutineScope(SupervisorJob() + io)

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
        call {
            val current = session ?: throw CoreException(ErrorKind.SESSION_EXPIRED, "faça login")
            parseUsers(current.listUsers())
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
                    }
                }
            }
        }
    }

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
                }
            }
        }
}
