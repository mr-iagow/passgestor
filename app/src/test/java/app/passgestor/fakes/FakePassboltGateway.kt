package app.passgestor.fakes

import app.passgestor.data.CoreException
import app.passgestor.data.Folder
import app.passgestor.data.MetadataKeyInfo
import app.passgestor.data.ResourceInput
import app.passgestor.data.ShareChange
import app.passgestor.data.ShareSimulation
import app.passgestor.data.TotpInfo
import app.passgestor.data.TotpInput
import app.passgestor.data.Permission
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import app.passgestor.data.SecretData
import app.passgestor.data.ServerInfo
import app.passgestor.data.TotpCode
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.Health
import app.passgestor.data.HealthLevel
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
 * e [listUsers], [me], [listGroups] e [healthCheck] sem [login] lançam `SESSION_EXPIRED`.
 *
 * [drainCalls] devolve e esvazia [pendingCalls] (JSON `[CallEntry]`, contrato 5.5).
 */
class FakePassboltGateway : PassboltGateway {

    // ---------------------------------------------------------------- respostas

    /** Impressão digital devolvida por [prepare] (40 hex fictícios). */
    var fingerprint: String = FINGERPRINT

    /** Lista devolvida por [listUsers]. */
    var users: List<User> = emptyList()

    /** Usuário devolvido por [me]. */
    var meUser: User = user("ana@example.com", "Ana", "Souza", role = "admin")

    /** Lista devolvida por [listGroups]. */
    var groups: List<Group> = emptyList()

    /** Saúde devolvida por [healthCheck]. */
    var health: Health = healthOf()

    /**
     * JSON devolvido pelo próximo [drainCalls] (depois volta a "[]", como o núcleo que
     * esvazia o buffer). Ex.: `fake.pendingCalls = callsJson(callJson("GET", "/users.json"))`.
     */
    var pendingCalls: String = "[]"

    /** Erro fixo de cada chamada (null = sucesso). */
    var prepareError: Throwable? = null
    var loginError: Throwable? = null
    var listUsersError: Throwable? = null
    var meError: Throwable? = null
    var listGroupsError: Throwable? = null
    var healthCheckError: Throwable? = null
    var logoutError: Throwable? = null

    /** Se definido, [drainCalls] lança este erro (sem passar por [classify]: não é suspensa). */
    var drainCallsError: RuntimeException? = null

    /**
     * Resultados de [login] em ordem, um por chamada (null = sucesso). Quando a fila
     * esvazia, vale [loginError]. Ex.: `[MFA_REQUIRED, MFA_INVALID, null]`.
     */
    val loginResults: ArrayDeque<Throwable?> = ArrayDeque()

    /** Resultados de [listUsers] em ordem: `Result.success(lista)` ou `Result.failure(erro)`. */
    val listUsersResults: ArrayDeque<Result<List<User>>> = ArrayDeque()

    /** Resultados de [prepare] em ordem: `Result.success(fp)` ou `Result.failure(erro)`. */
    val prepareResults: ArrayDeque<Result<String>> = ArrayDeque()

    /** Resultados de [me] em ordem; esvaziada, vale [meError] ou [meUser]. */
    val meResults: ArrayDeque<Result<User>> = ArrayDeque()

    /** Resultados de [listGroups] em ordem; esvaziada, vale [listGroupsError] ou [groups]. */
    val listGroupsResults: ArrayDeque<Result<List<Group>>> = ArrayDeque()

    /** Resultados de [healthCheck] em ordem; esvaziada, vale [healthCheckError] ou [health]. */
    val healthCheckResults: ArrayDeque<Result<Health>> = ArrayDeque()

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
    var meCalls = 0
        private set
    var listGroupsCalls = 0
        private set
    var healthCheckCalls = 0
        private set
    var drainCallsCalls = 0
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

    /**
     * Chamadas na ordem em que chegaram: "prepare", "login", "listUsers", "me", "listGroups",
     * "healthCheck", "drainCalls", "logout", "clear".
     */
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
        readOnly = true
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

    override suspend fun me(): User {
        meCalls++
        calls += "me"
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val result = meResults.removeFirstOrNull()
        return when {
            result != null -> result.getOrElse { raise(it) }
            meError != null -> raise(meError!!)
            else -> meUser
        }
    }

    override suspend fun listGroups(): List<Group> {
        listGroupsCalls++
        calls += "listGroups"
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val result = listGroupsResults.removeFirstOrNull()
        return when {
            result != null -> result.getOrElse { raise(it) }
            listGroupsError != null -> raise(listGroupsError!!)
            else -> groups
        }
    }

    override suspend fun healthCheck(): Health {
        healthCheckCalls++
        calls += "healthCheck"
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val result = healthCheckResults.removeFirstOrNull()
        return when {
            result != null -> result.getOrElse { raise(it) }
            healthCheckError != null -> raise(healthCheckError!!)
            else -> health
        }
    }

    // ---------------------------------------------------------------- Fase 3 (escrita)
    // Esboço do orquestrador; o agente de testes amplia. Imita o núcleo: sem login,
    // SESSION_EXPIRED (strict); em somente leitura, READ_ONLY sem "chegar ao servidor".

    /** Estado do somente leitura da sessão falsa; login novo volta a true. */
    var readOnly: Boolean = true

    /** Papéis devolvidos por [listRoles]. */
    var roles: List<String> = listOf("admin", "user")
    var listRolesError: Throwable? = null

    /** Id devolvido por [inviteUser]. */
    var invitedId: String = "id-convidado"

    /** Resultados das escritas em ordem (null = sucesso); esvaziada, vale [writeError]. */
    val writeResults: ArrayDeque<Throwable?> = ArrayDeque()
    var writeError: Throwable? = null

    /** Escritas que passaram do somente leitura, em ordem (ex.: `Write("suspendUser", listOf(id))`). */
    data class Write(val op: String, val args: List<String>)
    val writes = mutableListOf<Write>()

    /** Valores pedidos a [setReadOnly], em ordem (inclusive os que falharam). */
    val readOnlyRequests = mutableListOf<Boolean>()

    /** Resultados de [setReadOnly] em ordem (null = sucesso); esvaziada, vale [setReadOnlyError]. */
    val setReadOnlyResults: ArrayDeque<Throwable?> = ArrayDeque()
    var setReadOnlyError: Throwable? = null

    /** Escritas que chegaram ao núcleo falso, aceitas ou recusadas com READ_ONLY (nomes de [WRITE_OPS]). */
    val writeAttempts: List<String> get() = calls.filter { it in WRITE_OPS }

    override suspend fun setReadOnly(readOnly: Boolean) {
        calls += "setReadOnly"
        readOnlyRequests += readOnly
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        val failure = if (setReadOnlyResults.isNotEmpty()) setReadOnlyResults.removeFirst() else setReadOnlyError
        if (failure != null) raise(failure)
        this.readOnly = readOnly
    }

    override suspend fun listRoles(): List<String> {
        calls += "listRoles"
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        listRolesError?.let { raise(it) }
        return roles
    }

    override suspend fun inviteUser(email: String, firstName: String, lastName: String, role: String): String {
        write("inviteUser", email, firstName, lastName, role)
        return invitedId
    }

    override suspend fun updateUser(id: String, firstName: String, lastName: String, role: String) =
        write("updateUser", id, firstName, lastName, role)

    override suspend fun suspendUser(id: String) = write("suspendUser", id)

    override suspend fun reactivateUser(id: String) = write("reactivateUser", id)

    override suspend fun resendInvite(id: String) = write("resendInvite", id)

    override suspend fun resetMfa(id: String) = write("resetMfa", id)

    private suspend fun write(op: String, vararg args: String) {
        calls += op
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        if (readOnly) raise(error(ErrorKind.READ_ONLY, "somente leitura"))
        writes += Write(op, args.toList())
        val failure = if (writeResults.isNotEmpty()) writeResults.removeFirst() else writeError
        if (failure != null) raise(failure)
    }

    // ---------------------------------------------------------------- Fase 4 (leitura de senhas)

    var resources: List<Resource> = emptyList()
    var folders: List<Folder> = emptyList()
    /** Permissões por id de item; ausente = lista vazia. */
    var permissions: Map<String, List<Permission>> = emptyMap()
    /** Segredos por id de item; ausente = RESOURCE_GONE. */
    var secrets: Map<String, SecretData> = emptyMap()
    /** Códigos por id de item; ausente = TOTP_INVALID. */
    var totp: Map<String, TotpCode> = emptyMap()
    var server: ServerInfo = ServerInfo("5.10.0", "CE")

    /** Erro fixo por operação de leitura da Fase 4 (chave = nome do método). */
    val readErrors: MutableMap<String, Throwable> = mutableMapOf()
    /** Quantas vezes cada id foi decifrado em [getSecret] (sem cache, F4-08). */
    val secretReads: MutableList<String> = mutableListOf()

    private suspend fun read(op: String) {
        calls += op
        awaitGate()
        if (strict && !loggedIn) raise(error(ErrorKind.SESSION_EXPIRED, "faça login"))
        readErrors[op]?.let { raise(it) }
    }

    override suspend fun listResources(): List<Resource> { read("listResources"); return resources }

    override suspend fun listFolders(): List<Folder> { read("listFolders"); return folders }

    override suspend fun resourcePermissions(id: String): List<Permission> {
        read("resourcePermissions"); return permissions[id].orEmpty()
    }

    override suspend fun getSecret(id: String): SecretData {
        read("getSecret")
        secretReads += id
        return secrets[id] ?: raise(error(ErrorKind.RESOURCE_GONE, "item removido"))
    }

    override suspend fun totpCode(id: String): TotpCode {
        read("totpCode"); return totp[id] ?: raise(error(ErrorKind.TOTP_INVALID, "sem TOTP"))
    }

    override suspend fun totpCodes(): List<TotpCode> {
        read("totpCodes"); return resources.filter { it.hasTotp }.mapNotNull { totp[it.id] }
    }

    override suspend fun serverInfo(): ServerInfo { read("serverInfo"); return server }

    // ---------------------------------------------------------------- Fase 5 (escrita de senhas)
    // Passam por write(): SESSION_EXPIRED (strict), READ_ONLY, writeResults/writeError, writes.

    /** Últimas entradas recebidas (para conferir o que a tela mandou; contêm segredo fictício). */
    val resourceInputs: MutableList<ResourceInput> = mutableListOf()
    val shareChanges: MutableList<List<ShareChange>> = mutableListOf()
    /** Devolvido por create/update/setFavorite; null = primeiro de [resources] ou um fictício. */
    var writtenResource: Resource? = null
    var shareSimulation: ShareSimulation = ShareSimulation(emptyList(), emptyList())
    var sharedPermissions: List<Permission> = emptyList()
    var metadataKey: MetadataKeyInfo = MetadataKeyInfo("A".repeat(40), trusted = false)
    var trustedFingerprints: MutableList<String> = mutableListOf()
    var totpInfos: Map<String, TotpInfo> = emptyMap()
    var preview: TotpCode = TotpCode("", "123456", 6, 30, 30, null)

    private fun written(): Resource = writtenResource ?: resources.firstOrNull()
        ?: error("FakePassboltGateway: configure writtenResource ou resources")

    override suspend fun createResource(input: ResourceInput): Resource {
        resourceInputs += input; write("createResource"); return written()
    }

    override suspend fun updateResource(id: String, expectedModified: String, input: ResourceInput): Resource {
        resourceInputs += input; write("updateResource", id, expectedModified); return written()
    }

    override suspend fun deleteResource(id: String) = write("deleteResource", id)

    override suspend fun moveResource(id: String, folderParentId: String) = write("moveResource", id, folderParentId)

    /** Devolvido por createFolder/renameFolder; null = pasta fictícia com o nome pedido. */
    var writtenFolder: Folder? = null

    override suspend fun createFolder(name: String, folderParentId: String): Folder {
        write("createFolder", name, folderParentId)
        return writtenFolder ?: Folder("pasta-nova", name, folderParentId, false, PermissionLevel.OWNER)
    }

    override suspend fun renameFolder(id: String, name: String): Folder {
        write("renameFolder", id, name)
        return writtenFolder ?: folders.firstOrNull { it.id == id }?.copy(name = name)
            ?: Folder(id, name, "", false, PermissionLevel.OWNER)
    }

    // ---------------------------------------------------------------- Fase 6 (contrato 12)

    /** checkDelete: por id de usuário; ausente = pode excluir. */
    val deleteChecks: MutableMap<String, app.passgestor.data.DeleteCheck> = mutableMapOf()
    /** simulateGroupDelete: por id de grupo; ausente = pode excluir. */
    val groupDeleteChecks: MutableMap<String, app.passgestor.data.GroupDeleteCheck> = mutableMapOf()
    /** Últimas mudanças de membros recebidas, em ordem. */
    val memberChanges: MutableList<Pair<String, List<app.passgestor.data.GroupMemberChange>>> = mutableListOf()
    /** Devolvido por createGroup/renameGroup/updateGroupMembers; null = montado a partir de [groups]. */
    var writtenGroup: Group? = null

    override suspend fun checkDelete(userId: String): app.passgestor.data.DeleteCheck {
        read("checkDelete")
        return deleteChecks[userId] ?: app.passgestor.data.DeleteCheck(true, emptySet())
    }

    override suspend fun deleteUser(userId: String, confirmEmail: String) = write("deleteUser", userId, confirmEmail)

    override suspend fun createGroup(name: String): Group {
        write("createGroup", name)
        return writtenGroup ?: Group("grupo-novo", name, emptyList())
    }

    override suspend fun renameGroup(id: String, name: String): Group {
        write("renameGroup", id, name)
        return writtenGroup ?: groups.firstOrNull { it.id == id }?.copy(name = name) ?: Group(id, name, emptyList())
    }

    override suspend fun simulateGroupDelete(id: String): app.passgestor.data.GroupDeleteCheck {
        read("simulateGroupDelete")
        return groupDeleteChecks[id] ?: app.passgestor.data.GroupDeleteCheck(true)
    }

    override suspend fun deleteGroup(id: String) = write("deleteGroup", id)

    override suspend fun updateGroupMembers(id: String, changes: List<app.passgestor.data.GroupMemberChange>): Group {
        memberChanges += id to changes
        write("updateGroupMembers", id)
        return writtenGroup ?: groups.firstOrNull { it.id == id } ?: Group(id, "", emptyList())
    }

    override suspend fun deleteFolder(id: String) = write("deleteFolder", id)

    override suspend fun setFavorite(id: String, on: Boolean): Resource {
        write("setFavorite", id, on.toString()); return written()
    }

    override suspend fun simulateShare(id: String, changes: List<ShareChange>): ShareSimulation {
        read("simulateShare"); shareChanges += changes; return shareSimulation
    }

    override suspend fun shareResource(id: String, changes: List<ShareChange>): List<Permission> {
        shareChanges += changes; write("shareResource", id); return sharedPermissions
    }

    override suspend fun metadataKeyInfo(): MetadataKeyInfo { read("metadataKeyInfo"); return metadataKey }

    override suspend fun trustMetadataKey(fingerprint: String) {
        calls += "trustMetadataKey"; trustedFingerprints += fingerprint
        metadataKey = metadataKey.copy(trusted = fingerprint.isNotEmpty() && fingerprint == metadataKey.fingerprint)
    }

    override suspend fun totpInfo(id: String): TotpInfo {
        read("totpInfo"); return totpInfos[id] ?: raise(error(ErrorKind.TOTP_INVALID, "sem TOTP"))
    }

    override suspend fun totpPreview(totp: TotpInput): TotpCode { read("totpPreview"); return preview }

    override fun drainCalls(): String {
        drainCallsCalls++
        calls += "drainCalls"
        drainCallsError?.let { throw it }
        return pendingCalls.also { pendingCalls = "[]" }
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
        meCalls = 0; listGroupsCalls = 0; healthCheckCalls = 0; drainCallsCalls = 0
        prepareArgs.clear(); fingerprintsReceived.clear(); totpsReceived.clear(); calls.clear()
        writes.clear(); readOnlyRequests.clear()
    }

    /** Loga a sessão falsa sem passar por prepare/login (somente leitura ligado, como sessão nova). */
    fun forceLoggedIn() {
        prepared = true
        loggedIn = true
        readOnly = true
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

        /** Funções de escrita do gateway (contrato 7.1), como aparecem em [calls]. */
        val WRITE_OPS = setOf("inviteUser", "updateUser", "suspendUser", "reactivateUser", "resendInvite", "resetMfa")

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

        fun group(name: String, vararg members: GroupMember, id: String = "grp-" + name.lowercase().replace(' ', '-')) =
            Group(id, name, members.toList())

        fun member(userId: String, manager: Boolean = false) = GroupMember(userId, manager)

        fun healthOf(
            application: HealthLevel = HealthLevel.OK,
            database: HealthLevel = HealthLevel.OK,
            gpg: HealthLevel = HealthLevel.OK,
            ssl: HealthLevel = HealthLevel.OK,
            smtp: HealthLevel = HealthLevel.OK,
            checkedAt: String = "2026-12-27T10:00:00Z",
            details: Map<String, String> = emptyMap(),
        ) = Health(application, database, gpg, ssl, smtp, checkedAt, details)

        /** Uma entrada `CallEntry` em JSON (contrato 5.5). */
        fun callJson(
            method: String = "GET",
            path: String = "/users.json",
            status: Int = 200,
            durationMs: Long = 182,
            outcome: String = "ok",
            at: String = "2026-12-27T10:00:00.123Z",
        ) = """{"at":"$at","method":"$method","path":"$path","status":$status,"durationMs":$durationMs,"outcome":"$outcome"}"""

        fun callsJson(vararg entries: String) = entries.joinToString(",", "[", "]")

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
