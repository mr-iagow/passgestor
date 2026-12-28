package app.passgestor.ui.passwords

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.PermissionLevel
import app.passgestor.ui.UiError
import app.passgestor.ui.message
import app.passgestor.ui.writeMessage

/**
 * Mensagem de erro das telas de senha (F4-09 item 4, F4-10 itens 5 e 6, F4-13): textos
 * próprios para item indisponível (C21), falha ao decifrar, TOTP inválido e servidor
 * inacessível (C3); o resto como nas outras telas (C2). Nunca contém trecho do segredo: o
 * núcleo manda texto fixo para esses códigos e aqui o detalhe deles nem é usado.
 */
@Composable
fun passwordErrorMessage(error: UiError): String = when (error.kind) {
    ErrorKind.RESOURCE_GONE -> stringResource(R.string.passwords_detail_gone)
    ErrorKind.DECRYPT_FAILED -> stringResource(R.string.passwords_error_decrypt)
    ErrorKind.TOTP_INVALID -> stringResource(R.string.passwords_error_totp_invalid)
    ErrorKind.UNREACHABLE ->
        stringResource(R.string.unreachable_title) + ". " + stringResource(R.string.unreachable_text)
    else -> error.message()
}

/** Id da string de cada erro próprio de senha (testes conferem o texto em pt-BR). */
internal fun passwordErrorRes(kind: ErrorKind): Int? = when (kind) {
    ErrorKind.RESOURCE_GONE -> R.string.passwords_detail_gone
    ErrorKind.DECRYPT_FAILED -> R.string.passwords_error_decrypt
    ErrorKind.TOTP_INVALID -> R.string.passwords_error_totp_invalid
    else -> null
}

internal fun levelRes(level: PermissionLevel): Int = when (level) {
    PermissionLevel.OWNER -> R.string.passwords_level_owner
    PermissionLevel.UPDATE -> R.string.passwords_level_update
    PermissionLevel.READ -> R.string.passwords_level_read
    PermissionLevel.UNKNOWN -> R.string.passwords_level_unknown
}

internal fun copyMessageRes(kind: CopyKind): Int = when (kind) {
    CopyKind.PASSWORD -> R.string.passwords_copied_password
    CopyKind.CODE -> R.string.passwords_copied_code
    CopyKind.NOTES -> R.string.passwords_copied_notes
    CopyKind.FIELD -> R.string.passwords_copied_field
    CopyKind.USERNAME -> R.string.passwords_copied_username
    CopyKind.URL -> R.string.passwords_copied_url
    CopyKind.EMPTY -> R.string.passwords_copy_empty
}

/**
 * Texto próprio de um erro de escrita de senha, conforme a ação (F5-01 item 7, F5-02 item 7,
 * F5-03 item 6, F5-06 item 5, C23); null = texto comum ([app.passgestor.ui.writeMessage]).
 */
internal fun passwordWriteErrorRes(kind: ErrorKind, context: PasswordWriteContext?): Int? = when (kind) {
    ErrorKind.PERMISSION_DENIED -> when (context) {
        PasswordWriteContext.CREATE_IN_FOLDER -> R.string.passwords_create_denied
        PasswordWriteContext.MOVE -> R.string.passwords_move_denied
        PasswordWriteContext.FOLDER_CREATE -> R.string.passwords_folder_create_denied
        PasswordWriteContext.FOLDER_RENAME -> R.string.passwords_folder_rename_denied
        PasswordWriteContext.FOLDER_DELETE -> R.string.passwords_folder_delete_denied
        else -> R.string.passwords_error_permission_item
    }
    ErrorKind.RESOURCE_GONE -> when (context) {
        PasswordWriteContext.EDIT -> R.string.passwords_form_gone_while_editing
        PasswordWriteContext.DELETE -> R.string.passwords_delete_already_gone
        PasswordWriteContext.FOLDER_CREATE -> R.string.passwords_folder_parent_gone
        PasswordWriteContext.FOLDER_RENAME, PasswordWriteContext.FOLDER_DELETE -> R.string.passwords_folder_gone
        else -> R.string.passwords_detail_gone
    }
    ErrorKind.NOT_EMPTY -> R.string.error_not_empty
    ErrorKind.UNREACHABLE -> R.string.users_error_no_response
    else -> null
}

/** Mensagem de erro de escrita de senha (C2: texto do servidor quando não há texto próprio). */
@Composable
fun passwordWriteMessage(error: UiError, context: PasswordWriteContext?): String {
    val res = passwordWriteErrorRes(error.kind, context)
    return if (res != null) stringResource(res) else error.writeMessage("")
}
