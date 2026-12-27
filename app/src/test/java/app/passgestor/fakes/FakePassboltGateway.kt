package app.passgestor.fakes

import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.data.classify
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.cancellation.CancellationException

/**
 * Núcleo falso e programável para testes de ViewModel. Sem rede, sem chave real.
 *
 * Uso típico:
 * ```
 * val fake = FakePassboltGateway()
 * fake.loginResults.addAll(listOf(FakePassboltGateway.error(ErrorKind.MFA_REQUIRED), null))
 * fake.users = listOf(FakePassboltGateway.user("ana@example.com", role = "admin"))
 * ```
 *
 * Erros configurados são lançados como [CoreException] (passam por [classify]),
 * como o contrato exige do gateway real; [CancellationException] passa direto.
 *
 * Por padrão ([strict] = true) imita a ordem do gateway real: [login] sem [prepare]
 * e [listUsers] sem [login] lançam `SESSION_EXPIRED`.
 */
class FakePassboltGateway : PassboltGateway {

    // ---------------------------------------------------------------- respostas

    /** Impressão digital devolvida por [prepare] (40 hex fictícios). */
    var fingerprint: String = FINGERPRINT

    /** Lista devolvida por [listUsers]. */
    var users: List<User> = emptyList()

    /** Erro fixo de cada chamada (null = sucesso). */
    var prepareError: Throwable? = null
    var loginError: Throwable? = null
    var listUsersError: Throwable? = null
    var logoutError: Throwable? = null

    /**
     * Resultados de [login] em ordem, um por chamada (null = sucesso). Quando a fila
     * esvazia, vale [loginError]. Ex.: `[MFA_REQUIRED, MFA_INVALID, null]`.
     */
    val loginResults: ArrayDeque<Throwable?> = ArrayDeque()

    /** Resultados de [listUsers] em ordem: `Result.success(lista)` ou `Result.failure(erro)`. */
    val listUsersResults: ArrayDeque<Result<List<User>>> = ArrayDeque()

    /** Resultados de [prepare] em ordem: `Result.success(fp)` ou `Result.failure(erro)`. */
    val prepareResults: ArrayDeque<Result<String>> = ArrayDeque()

    /**
     * Se definido, toda chamada suspensa espera este portão antes de responder:
     * permite verificar o estado "carregando" e o botão desabilitado.
     * Libere com `gate.complete(Unit)` (ou troque por um novo a cada fase do teste).
     */
    var gate: CompletableDeferred<Unit>? = null

    /** Imita a ordem prepare → login → listUsers do gateway real. */
    var strict: Boolean = true

    // ---------------------------------------------------------------- registro

    var prepareCalls = 0
        private set
    var loginCalls = 0
        private set
    var listUsersCalls = 0
        private set
    var logoutCalls = 0
        private set
    var clearCalls = 0
        private set

    /** Argumentos de [prepare] (dados fictícios dos testes). */
    val prepareArgs = mutableListOf<PrepareArgs>()

    /** Impressões digitais recebidas por [login], em ordem. */
    val fingerprintsReceived = mutableListOf<String>()

    /** Códigos TOTP recebidos por [login], em ordem ("" na primeira tentativa). */
    val totpsReceived = mutableListOf<String>()

    val lastTotp: String? get() = totpsReceived.lastOrNull()

    /** Estado interno do falso. */
    var prepared = false
        private set
    var loggedIn = false
        private set

    /** Chamadas na ordem em que chegaram: "prepare", "login", "listUsers", "logout", "clear". */
    val calls = mutableListOf<String>()

    data class PrepareArgs(val serverUrl: String, val privateKey: String, val passphrase: String) {
        /** Não expõe a chave nem a passphrase em mensagens de falha. */
        override fun toString() = "PrepareArgs(serverUrl=$serverUrl, key=${privateKey.length} chars, passphrase=${passphrase.length} chars)"
    }

    // ---------------------------------------------------------------- PassboltGateway

    override suspend fun prepare(serverUrl: String, privateKey: String, passphrase: String): String {
        prepareCalls++
        calls += "prepare"
        prepareArgs += PrepareArgs(serverUrl, privateKey, passphrase)
        awaitGate()
        val result = prepareResults.removeFirstOrNull()
        val fp = when {
            result != null -> result.getOrElse { raise(it) }
            prepareError != null -> raise(prepareError!!)
            else -> fingerprint
        }
        prepared = true
        loggedIn = false
        return fp
    }

    override suspend fun login(fingerprint: String, totp: String) {
        loginCalls++
        calls += "login"
        fingerprintsReceived += fingerprint
        totpsReceived += totp
        awaitGate()
        if (strict && !prepared) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val failure = if (loginResults.isNotEmpty()) loginResults.removeFirst() else loginError
        if (failure != null) raise(failure)
        loggedIn = true
    }

    override suspend fun listUsers(): List<User> {
        listUsersCalls++
        calls += "listUsers"
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val result = listUsersResults.removeFirstOrNull()
        return when {
            result != null -> result.getOrElse { raise(it) }
            listUsersError != null -> raise(listUsersError!!)
            else -> users
        }
    }

    override suspend fun logout() {
        logoutCalls++
        calls += "logout"
        awaitGate()
        prepared = false
        loggedIn = false
        logoutError?.let { raise(it) }
    }

    override fun clear() {
        clearCalls++
        calls += "clear"
        prepared = false
        loggedIn = false
    }

    // ---------------------------------------------------------------- auxiliares

    /** Zera contadores e registros; mantém respostas configuradas e o estado prepared/loggedIn. */
    fun resetCounters() {
        prepareCalls = 0; loginCalls = 0; listUsersCalls = 0; logoutCalls = 0; clearCalls = 0
        prepareArgs.clear(); fingerprintsReceived.clear(); totpsReceived.clear(); calls.clear()
    }

    private suspend fun awaitGate() {
        gate?.await()
    }

    private fun raise(t: Throwable): Nothing {
        if (t is CancellationException) throw t
        throw classify(t)
    }

    companion object {
        const val FINGERPRINT = "0123456789abcdef0123456789abcdef01234567"
        const val SERVER = "https://passbolt.example.com"

        /** Erro já classificado, como o gateway real lança. */
        fun error(kind: ErrorKind, detail: String = kind.name.lowercase()) = CoreException(kind, detail)

        /** Erro cru vindo do núcleo, para passar por [classify] (ex.: "dial tcp: ... no such host"). */
        fun raw(message: String) = RuntimeException(message)

        fun user(
            email: String,
            firstName: String = email.substringBefore('@').replaceFirstChar { it.uppercase() },
            lastName: String = "Teste",
            role: String = "user",
            status: UserStatus = UserStatus.ACTIVE,
            lastLogin: String = "",
            id: String = "id-" + email.substringBefore('@'),
        ) = User(id, email, firstName, lastName, role, status, lastLogin)

        /** Conjunto fictício variado: admin, user, pendente, suspenso, sem nome. */
        fun sampleUsers(): List<User> = listOf(
            user("ana@example.com", "Ana", "Souza", role = "admin", lastLogin = "2026-12-26T17:40:00+00:00"),
            user("bruno@example.com", "Bruno", "Lima"),
            user("carla@example.com", "Carla", "Dias", status = UserStatus.PENDING),
            user("diego@example.com", "Diego", "Rocha", status = UserStatus.SUSPENDED),
            user("semnome@example.com", "", ""),
        )
    }
}
