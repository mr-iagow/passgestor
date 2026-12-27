package app.passgestor.ui.passwords

import app.passgestor.data.Folder
import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import app.passgestor.data.SecretData
import app.passgestor.security.RevealedSecretHolder
import app.passgestor.security.SecureClipboard

// Falsos das telas de senha (só dados fictícios). O stub de security/ ainda lança TODO.

class FakeClipboard(override var systemShowsCopyConfirmation: Boolean = false) : SecureClipboard {
    data class Copy(val sensitive: Boolean, val label: String, val text: String) {
        override fun toString() = "Copy(sensitive=$sensitive, label=$label, text=***)"
    }

    val copies = mutableListOf<Copy>()
    var clears = 0

    override fun copySensitive(label: String, text: String) {
        copies += Copy(true, label, text)
    }

    override fun copyPlain(label: String, text: String) {
        copies += Copy(false, label, text)
    }

    override fun clearIfOurs() {
        clears++
    }
}

class FakeHolder : RevealedSecretHolder {
    private var id: String? = null
    private var secret: SecretData? = null
    var clears = 0

    override fun put(resourceId: String, secret: SecretData) {
        id = resourceId
        this.secret = secret
    }

    override fun get(resourceId: String): SecretData? = if (resourceId == id) secret else null

    override fun clear() {
        clears++
        id = null
        secret = null
    }

    val isEmpty: Boolean get() = secret == null
}

fun res(
    id: String,
    name: String,
    username: String = "",
    uris: List<String> = emptyList(),
    description: String = "",
    folder: String = "",
    type: String = "v5-default",
    hasPassword: Boolean = true,
    hasTotp: Boolean = false,
    favorite: Boolean = false,
    owned: Boolean = true,
    groupIds: List<String> = emptyList(),
    modified: String = "2026-12-20T10:00:00+00:00",
    expired: String = "",
    unreadable: Boolean = false,
) = Resource(
    id, name, username, uris, description, folder, type, hasPassword, hasTotp, favorite, owned,
    groupIds, modified, expired, unreadable,
)

fun folder(id: String, name: String, parent: String = "", unreadable: Boolean = false) = Folder(id, name, parent, unreadable)

fun perm(name: String, level: PermissionLevel, kind: PermissionKind = PermissionKind.USER, id: String = "id-$name") =
    Permission(kind, id, name, if (kind == PermissionKind.USER) "${name.lowercase()}@example.com" else "", level)
