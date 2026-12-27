package app.passgestor.ui.totp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

// "Colar link" (F5-08 item 2; REVISAO-FASE5 B4): lê só o texto do clip (sem coerceToText, que
// abriria URI/intent) e, depois de um link otpauth:// válido, tira o link (com o segredo TOTP) da
// área de transferência do sistema, só se o clip ainda for o mesmo que foi lido.

/** Área de transferência vista pela seção TOTP. Falsa nos testes. */
internal interface LinkClipboard {
    /** Texto do primeiro item (`ClipData.Item.text`), ou null. Nunca registra. */
    fun read(): ReadClip?

    /** Apaga a área de transferência se ela ainda tem o clip [read] (o usuário não copiou outra coisa). */
    fun clearIfSame(read: ReadClip)

    /** O que foi lido: o texto e uma marca para reconhecer o mesmo clip depois. */
    class ReadClip(val text: CharSequence, val stamp: Long) {
        override fun toString() = "ReadClip(***)"
    }
}

/** "Colar link": lê, aplica e, se o link era um TOTP válido, limpa a área de transferência. */
internal fun pasteLink(state: TotpEditorState, clipboard: LinkClipboard): TotpLinkResult? {
    val clip = try {
        clipboard.read()
    } catch (_: Exception) {
        null
    }
    val result = state.applyLink(clip?.text)
    if (clip != null && result is TotpLinkResult.Applied) {
        try {
            clipboard.clearIfSame(clip)
        } catch (_: Exception) {
            // Não conseguir limpar não impede usar o link lido.
        }
    }
    return result
}

/** [LinkClipboard] sobre o `ClipboardManager` do sistema. */
internal class SystemLinkClipboard(context: Context) : LinkClipboard {
    private val manager: ClipboardManager? = context.getSystemService(ClipboardManager::class.java)

    override fun read(): LinkClipboard.ReadClip? {
        val clip = manager?.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).text ?: return null
        return LinkClipboard.ReadClip(text, stampOf(clip))
    }

    override fun clearIfSame(read: LinkClipboard.ReadClip) {
        val m = manager ?: return
        val clip = m.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).text ?: return
        if (stampOf(clip) != read.stamp || !text.contentEquals(read.text)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            m.clearPrimaryClip()
        } else {
            m.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    private fun stampOf(clip: ClipData): Long = clip.description?.timestamp ?: 0L
}
