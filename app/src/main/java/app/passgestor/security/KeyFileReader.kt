package app.passgestor.security

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

sealed interface KeyFileResult {
    /** toString nunca mostra a chave. Não transformar em data class. */
    class Ok(val armoredKey: String, val fileName: String?) : KeyFileResult {
        override fun toString() = "KeyFileResult.Ok(fileName=$fileName)"
    }
    data object TooLarge : KeyFileResult
    data object NotPrivateKey : KeyFileResult
    data object Unreadable : KeyFileResult
}

/**
 * Importação do `.asc` (kit de recuperação do Passbolt) escolhido pelo seletor de
 * documentos. Nada é registrado em log e nenhuma exceção carrega conteúdo do arquivo.
 */
object KeyFileReader {
    const val MAX_BYTES = 64 * 1024

    private const val BEGIN = "-----BEGIN PGP PRIVATE KEY BLOCK-----"
    private const val END = "-----END PGP PRIVATE KEY BLOCK-----"
    private const val MAX_NAME_CHARS = 255

    /**
     * Lê o arquivo escolhido no seletor de documentos (SAF), sem permissão de armazenamento.
     * Faz IO: chamar fora da main thread.
     */
    fun read(resolver: ContentResolver, uri: Uri): KeyFileResult {
        val fileName = displayName(resolver, uri)
        // Lê no máximo MAX_BYTES + 1: basta para saber que é grande sem carregar tudo.
        val buffer = ByteArray(MAX_BYTES + 1)
        var total = 0
        try {
            val input = resolver.openInputStream(uri) ?: return KeyFileResult.Unreadable
            input.use { stream ->
                while (total < buffer.size) {
                    val n = stream.read(buffer, total, buffer.size - total)
                    if (n < 0) break
                    total += n
                }
            }
        } catch (_: Exception) {
            // IOException, SecurityException, FileNotFoundException, URI inválido etc.
            // Sem mensagem: pode conter caminho ou trecho do arquivo.
            buffer.fill(0)
            return KeyFileResult.Unreadable
        }
        val bytes = buffer.copyOf(total)
        buffer.fill(0)
        return try {
            validate(bytes, fileName)
        } finally {
            bytes.fill(0)
        }
    }

    /** Validação pura, testável na JVM. Não altera [bytes]. */
    fun validate(bytes: ByteArray, fileName: String?): KeyFileResult {
        if (bytes.isEmpty()) return KeyFileResult.Unreadable
        if (bytes.size > MAX_BYTES) return KeyFileResult.TooLarge

        // Decodificação estrita: binário (ex.: .gpg) ou texto que não é UTF-8 não é um .asc.
        val chars: CharBuffer = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
        } catch (_: CharacterCodingException) {
            return KeyFileResult.NotPrivateKey
        }

        val text = chars.array()
        val length = chars.limit()
        try {
            val begin = indexOf(text, length, BEGIN, 0)
            if (begin < 0) return KeyFileResult.NotPrivateKey
            val end = indexOf(text, length, END, begin + BEGIN.length)
            if (end < 0) return KeyFileResult.NotPrivateKey
            val stop = end + END.length

            // Copia só o bloco armado, trocando \r\n (e \r solto) por \n.
            val out = CharArray(stop - begin)
            var o = 0
            var i = begin
            while (i < stop) {
                val c = text[i]
                if (c == '\r') {
                    out[o++] = '\n'
                    if (i + 1 < stop && text[i + 1] == '\n') i++
                } else {
                    out[o++] = c
                }
                i++
            }
            val armored = String(out, 0, o)
            out.fill('\u0000')
            return KeyFileResult.Ok(armored, fileName)
        } finally {
            text.fill('\u0000')
        }
    }

    private fun indexOf(text: CharArray, length: Int, marker: String, from: Int): Int {
        val last = length - marker.length
        var i = from
        while (i <= last) {
            var j = 0
            while (j < marker.length && text[i + j] == marker[j]) j++
            if (j == marker.length) return i
            i++
        }
        return -1
    }

    /** Nome de exibição pelo provedor; falha aqui não impede a leitura. */
    private fun displayName(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (col >= 0 && c.moveToFirst() && !c.isNull(col)) {
                c.getString(col)?.take(MAX_NAME_CHARS)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }
}
