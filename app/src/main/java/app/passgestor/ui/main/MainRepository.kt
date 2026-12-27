package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.Folder
import app.passgestor.data.Group
import app.passgestor.data.Health
import app.passgestor.data.PassboltGateway
import app.passgestor.data.Resource
import app.passgestor.data.ServerInfo
import app.passgestor.data.User
import app.passgestor.data.classify
import app.passgestor.ui.UiError
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Dado vindo do servidor e o estado da carga.
 * - [data] null e [loading]: primeira carga (indicador no lugar da tela).
 * - [data] e [loading]: atualizando (puxar para atualizar, "Tentar novamente").
 * - [error] com [data]: a atualização falhou, os dados antigos continuam na tela.
 */
@Immutable
data class Loadable<out T>(
    val data: T? = null,
    val loading: Boolean = false,
    val error: UiError? = null,
) {
    val refreshing: Boolean get() = loading && data != null
    val initialLoading: Boolean get() = loading && data == null
}

/**
 * Fase 4 (C17): itens e pastas da mesma carga, compartilhados por Senhas e Códigos.
 * Só memória; nunca contém segredo (senha e TOTP ficam no núcleo até um toque).
 */
@Immutable
data class PasswordData(
    val resources: List<Resource>,
    val folders: List<Folder>,
)

/**
 * Repositório em memória da área logada: usuários, grupos, `me()` e saúde, compartilhados entre
 * as abas (o Painel e a aba Usuários mostram os mesmos números da mesma carga).
 *
 * - Vive no escopo do MainShell e some com ele (bloqueio, logoff): nada vai para o disco.
 * - Cada dado carrega na primeira vez que alguma tela pede ([ensureUsers] etc.) e de novo
 *   só por pedido explícito (puxar para atualizar, "Tentar novamente", "Verificar de novo").
 * - Pedido com a mesma carga em andamento é ignorado (C1).
 * - `SESSION_EXPIRED` em usuários, grupos ou `me()` apaga tudo e liga [sessionExpired] (C5).
 *   No `healthCheck()` nenhum erro é sessão expirada: vira "indisponível" ou erro na tela.
 *
 * @param scope teste: passe um escopo com o dispatcher de teste. O gateway já roda fora da
 *   thread principal.
 */
class MainRepository(
    private val gateway: PassboltGateway,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _users = MutableStateFlow(Loadable<List<User>>())
    private val _groups = MutableStateFlow(Loadable<List<Group>>())
    private val _me = MutableStateFlow(Loadable<User>())
    private val _health = MutableStateFlow(Loadable<Health>())
    private val _passwords = MutableStateFlow(Loadable<PasswordData>())
    private val _serverInfo = MutableStateFlow(Loadable<ServerInfo>())
    private val _sessionExpired = MutableStateFlow(false)

    val users: StateFlow<Loadable<List<User>>> = _users.asStateFlow()
    val groups: StateFlow<Loadable<List<Group>>> = _groups.asStateFlow()
    val me: StateFlow<Loadable<User>> = _me.asStateFlow()
    val health: StateFlow<Loadable<Health>> = _health.asStateFlow()

    /** Fase 4: itens e pastas (C17). Carregado ao abrir Senhas ou Códigos pela primeira vez. */
    val passwords: StateFlow<Loadable<PasswordData>> = _passwords.asStateFlow()

    /** Fase 4: versão do servidor (Ajustes > Sobre). Erro aqui nunca é sessão expirada. */
    val serverInfo: StateFlow<Loadable<ServerInfo>> = _serverInfo.asStateFlow()

    /** Vira true uma vez; o MainShell chama `onSessionExpired()`. */
    val sessionExpired: StateFlow<Boolean> = _sessionExpired.asStateFlow()

    private val jobs = mutableListOf<Job>()

    /** Carga inicial ao abrir o Painel: `me()`, usuários e saúde (o que ainda não veio). */
    fun start() {
        ensureMe()
        ensureUsers()
        ensureHealth()
    }

    fun ensureUsers() = load(_users, force = false) { gateway.listUsers() }
    fun ensureGroups() = load(_groups, force = false) { gateway.listGroups() }
    fun ensureMe() = load(_me, force = false) { gateway.me() }
    fun ensureHealth() = load(_health, force = false, health = true) { gateway.healthCheck() }

    fun ensurePasswords() = load(_passwords, force = false) { fetchPasswords() }
    fun ensureServerInfo() = load(_serverInfo, force = false, health = true) { gateway.serverInfo() }

    fun refreshUsers() = load(_users, force = true) { gateway.listUsers() }
    fun refreshGroups() = load(_groups, force = true) { gateway.listGroups() }
    fun refreshMe() = load(_me, force = true) { gateway.me() }
    fun refreshHealth() = load(_health, force = true, health = true) { gateway.healthCheck() }
    fun refreshPasswords() = load(_passwords, force = true) { fetchPasswords() }

    /**
     * Uma tela de senha recebeu `RESOURCE_GONE` (C21): recarrega a lista para o item sumir.
     * Igual a [refreshPasswords]; nome próprio para deixar a intenção clara.
     */
    fun onResourceGone() = refreshPasswords()

    /**
     * Uma tela fora deste repositório (Detalhe da senha, Códigos) recebeu `SESSION_EXPIRED`:
     * apaga tudo e liga [sessionExpired] (C20), como as cargas daqui.
     */
    fun reportSessionExpired() {
        if (!_sessionExpired.value) expire()
    }

    private suspend fun fetchPasswords(): PasswordData {
        val resources = gateway.listResources()
        val folders = gateway.listFolders()
        return PasswordData(resources, folders)
    }

    /** Puxar para atualizar no Painel: usuários e saúde (F2-08 item 9); `me()` se faltou. */
    fun refreshDashboard() {
        refreshUsers()
        refreshHealth()
        if (_me.value.data == null) refreshMe()
    }

    /** Puxar para atualizar em Grupos e no Grupo: grupos e usuários (nomes dos membros). */
    fun refreshGroupsAndUsers() {
        refreshGroups()
        refreshUsers()
    }

    /** Apaga tudo da memória e cancela as cargas. */
    fun wipe() {
        jobs.toList().forEach { it.cancel() }
        jobs.clear()
        _users.value = Loadable()
        _groups.value = Loadable()
        _me.value = Loadable()
        _health.value = Loadable()
        _passwords.value = Loadable()
        _serverInfo.value = Loadable()
    }

    override fun onCleared() {
        wipe()
    }

    private fun <T> load(
        target: MutableStateFlow<Loadable<T>>,
        force: Boolean,
        health: Boolean = false,
        fetch: suspend () -> T,
    ) {
        if (_sessionExpired.value) return
        val current = target.value
        if (current.loading) return
        if (!force && (current.data != null || current.error != null)) return
        target.update { it.copy(loading = true, error = null) }
        val job = viewModelScope.launch {
            try {
                val value = fetch()
                if (_sessionExpired.value) return@launch
                target.value = Loadable(data = value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_sessionExpired.value) return@launch
                val error = UiError.from(classify(e))
                if (error.kind == ErrorKind.SESSION_EXPIRED && !health) {
                    expire()
                } else {
                    target.update { it.copy(loading = false, error = error) }
                }
            }
        }
        jobs += job
        job.invokeOnCompletion { jobs.remove(job) }
    }

    private fun expire() {
        _sessionExpired.value = true
        wipe()
    }
}
