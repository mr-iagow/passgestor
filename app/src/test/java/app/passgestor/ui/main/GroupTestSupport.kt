package app.passgestor.ui.main

import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityEntry
import app.passgestor.ui.passwords.PasswordWriteLock
import java.time.Instant

// Falsos das escritas de grupo (Fase 6, contrato 12.5). Só dados fictícios.

internal class GroupHarness(val now: Instant = Instant.parse("2026-12-27T13:00:00Z")) {
    val fake = FakePassboltGateway().apply {
        forceLoggedIn()
        readOnly = false
        strict = false
    }
    val activity = TestActivityLog { now }
    val actor = FakePassboltGateway.user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
    var enabled = true
    var enabledChecks = 0
    var refreshes = 0
    var expired = 0
    val lock = PasswordWriteLock()

    fun env(actor: User? = this.actor) = GroupWriteEnv(
        gateway = fake,
        enabled = { enabledChecks++; enabled },
        activityLog = activity.log,
        actor = actor,
        refresh = { refreshes++ },
        onSessionExpired = { expired++ },
        lock = lock,
    )

    suspend fun entries(): List<ActivityEntry> = activity.log.list()

    /** Escritas de grupo que chegaram ao gateway (inclusive recusadas). */
    val groupCalls: List<String>
        get() = fake.calls.filter { it in GROUP_OPS }

    companion object {
        val GROUP_OPS = setOf("createGroup", "renameGroup", "deleteGroup", "updateGroupMembers")

        val ana = FakePassboltGateway.user("ana@example.com", "Ana", "Souza", role = "admin", id = "id-ana")
        val bruno = FakePassboltGateway.user("bruno@example.com", "Bruno", "Lima", id = "id-bruno")
        val carla = FakePassboltGateway.user("carla@example.com", "Carla", "Dias", id = "id-carla")
        val diego = FakePassboltGateway.user("diego@example.com", "Diego", "Rocha", id = "id-diego")
        val elisa = FakePassboltGateway.user("elisa@example.com", "Élisa", "Prado", id = "id-elisa")
        val pendente = FakePassboltGateway.user("pend@example.com", "Paulo", "Pendente", status = UserStatus.PENDING, id = "id-pend")
        val suspenso = FakePassboltGateway.user("susp@example.com", "Sara", "Suspensa", status = UserStatus.SUSPENDED, id = "id-susp")
        val users = listOf(ana, bruno, carla, diego, elisa, pendente, suspenso)
    }
}
