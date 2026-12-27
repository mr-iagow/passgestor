package app.passgestor.ui.passwords

import app.passgestor.data.TotpChange
import app.passgestor.data.TotpInfo
import app.passgestor.data.User
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.TestActivityLog
import app.passgestor.security.ActivityEntry
import app.passgestor.ui.main.MetadataKeyCheck
import app.passgestor.ui.main.MetadataKeyGate
import app.passgestor.ui.totp.TotpEditorState
import java.time.Instant

// Falsos das escritas de senha (Fase 5). Só dados fictícios.

/** Seção TOTP falsa (o TotpEditorState de dev-android B não é usado nos testes). */
class FakeTotpPort(
    var current: TotpInfo? = null,
    var canRemove: Boolean = false,
    var required: Boolean = false,
    var itemName: String = "",
) : TotpPort {
    override var change: TotpChange = TotpChange.Keep
    override var valid: Boolean = !required
    override var dirty: Boolean = false
    var clears = 0
    override fun clear() {
        clears++
        change = TotpChange.Keep
        dirty = false
        valid = !required
    }
    override val editorState: TotpEditorState? = null
}

/** Ambiente de escrita com gateway, atividade, chave de metadados e trava próprios. */
internal class WriteHarness(val now: Instant = Instant.parse("2026-12-27T13:00:00Z")) {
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
    var keyCalls = 0
    var keyResult: MetadataKeyCheck = MetadataKeyCheck.Ready
    val lock = PasswordWriteLock()
    val totpPorts = mutableListOf<FakeTotpPort>()

    val totpFactory: TotpPortFactory = { c, r, q, n -> FakeTotpPort(c, r, q, n).also { totpPorts += it } }

    fun env(actor: User? = this.actor) = PasswordWriteEnv(
        gateway = fake,
        enabled = { enabledChecks++; enabled },
        activityLog = activity.log,
        actor = actor,
        metadataKey = MetadataKeyGate { keyCalls++; keyResult },
        refreshPasswords = { refreshes++ },
        onSessionExpired = { expired++ },
        lock = lock,
    )

    suspend fun entries(): List<ActivityEntry> = activity.log.list()

    /** Gravações de recurso que chegaram ao núcleo falso (sem contar READ_ONLY). */
    val resourceWrites: List<FakePassboltGateway.Write>
        get() = fake.writes.filter { it.op in RESOURCE_OPS }

    /** Chamadas de escrita de recurso feitas ao gateway (inclusive recusadas). */
    val resourceCalls: List<String>
        get() = fake.calls.filter { it in RESOURCE_OPS }

    companion object {
        val RESOURCE_OPS = setOf("createResource", "updateResource", "deleteResource", "moveResource", "setFavorite", "shareResource")
    }
}

/** Nenhum campo da entrada contém algum dos [secrets]. */
fun ActivityEntry.containsAny(secrets: List<String>): Boolean {
    val all = listOf(actorName, actorEmail, targetId, targetName, targetEmail, detail, errorCode, toString())
    return secrets.any { s -> all.any { it.contains(s) } }
}
