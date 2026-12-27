package app.passgestor.fakes

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Resolve textos de `R.string` na JVM lendo os XML de `src/main/res/values` (sem Robolectric).
 * Serve para conferir o texto em pt-BR que a tela mostraria. Só `<string>` simples.
 */
object TestStrings {

    private val values: Map<String, String> by lazy { load() }

    private val idToName: Map<Int, String> by lazy {
        app.passgestor.R.string::class.java.fields.associate { it.getInt(null) to it.name }
    }

    fun get(id: Int, vararg args: Any): String {
        val name = idToName[id] ?: error("id $id não é R.string")
        val raw = values[name] ?: error("string $name não encontrada em res/values")
        return if (args.isEmpty()) raw else String.format(raw, *args)
    }

    private fun load(): Map<String, String> {
        val dir = listOf("src/main/res/values", "app/src/main/res/values").map(::File).firstOrNull { it.isDirectory }
            ?: error("res/values não encontrado (cwd ${File(".").absolutePath})")
        val out = mutableMapOf<String, String>()
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (f in dir.listFiles { x -> x.name.endsWith(".xml") }.orEmpty()) {
            val nodes = builder.parse(f).getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                out[el.getAttribute("name")] = unescape(el.textContent)
            }
        }
        return out
    }

    /** Regras do aapt: aspas sem escape somem (e preservam os espaços dentro delas); `\x` vira `x`. */
    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    val n = s[i + 1]
                    sb.append(if (n == 'n') '\n' else if (n == 't') '\t' else n)
                    i += 2
                    continue
                }
                c == '"' -> Unit
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }
}
