package app.passgestor.security

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import kotlin.math.ln

/*
 * Gerador de senhas local (BACKLOG F5-04, decisão 4). Sem rede, sem serviço, sem log.
 *
 * API pública (estável; usada pela folha "Gerar senha" de dev-android A):
 *
 *   data class GeneratorOptions(length = 20, upper = true, lower = true, digits = true,
 *                               symbols = true, avoidAmbiguous = false)
 *       .classes: Set<CharClass>          classes ligadas
 *       .normalized(): GeneratorOptions   tamanho em 8..64; sem nenhuma classe → as quatro
 *       .withClass(c, on): GeneratorOptions  nunca desliga a última classe ligada (devolve igual)
 *       .withLength(n): GeneratorOptions  tamanho cortado em 8..64
 *       GeneratorOptions.MIN_LENGTH = 8, MAX_LENGTH = 64, DEFAULT_LENGTH = 20
 *   enum class CharClass { UPPER, LOWER, DIGITS, SYMBOLS }
 *
 *   class PasswordGenerator(random: SecureRandom = SecureRandom())
 *       .generate(options): CharArray     senha nova; quem recebe zera (fill('\u0000')) ao descartar
 *       PasswordGenerator.alphabet(options): String     alfabeto efetivo (união das classes)
 *       PasswordGenerator.charsOf(c, avoidAmbiguous): String
 *       PasswordGenerator.strength(options): PasswordStrength
 *       PasswordGenerator.AMBIGUOUS = "0Oo1lI|\"'`"
 *
 *   data class PasswordStrength(bits: Double, level: StrengthLevel)
 *   enum class StrengthLevel { WEAK, MEDIUM, STRONG }   // "Fraca" <60, "Média" 60–79, "Forte" ≥80 bits
 *       StrengthLevel.of(bits); textos em strings_security.xml (security_strength_*)
 *
 *   class PasswordGeneratorPrefs(context)              opções lembradas no aparelho (nunca a senha)
 *       .load(): GeneratorOptions / .save(options) / .clear()
 *
 * Regras (F5-04 item 3): cada classe ligada aparece ao menos uma vez (um sorteio por classe,
 * o resto da união e embaralhamento Fisher–Yates final com o mesmo SecureRandom); escolha
 * uniforme com SecureRandom.nextInt(bound), que usa rejeição (sem viés de módulo).
 * Força (F5-04 item 4): bits = tamanho × log2(tamanho do alfabeto).
 */

enum class CharClass { UPPER, LOWER, DIGITS, SYMBOLS }

/** Opções do gerador. Não contém segredo; pode ir para as preferências. */
data class GeneratorOptions(
    val length: Int = DEFAULT_LENGTH,
    val upper: Boolean = true,
    val lower: Boolean = true,
    val digits: Boolean = true,
    val symbols: Boolean = true,
    val avoidAmbiguous: Boolean = false,
) {
    val classes: Set<CharClass>
        get() = buildSet {
            if (upper) add(CharClass.UPPER)
            if (lower) add(CharClass.LOWER)
            if (digits) add(CharClass.DIGITS)
            if (symbols) add(CharClass.SYMBOLS)
        }

    fun isOn(c: CharClass): Boolean = c in classes

    /** Tamanho em [MIN_LENGTH]..[MAX_LENGTH]; sem nenhuma classe, liga as quatro. */
    fun normalized(): GeneratorOptions {
        val len = length.coerceIn(MIN_LENGTH, MAX_LENGTH)
        val base = if (classes.isEmpty()) copy(upper = true, lower = true, digits = true, symbols = true) else this
        return if (base.length == len) base else base.copy(length = len)
    }

    /** Liga ou desliga [c]; desligar a última classe ligada não muda nada (F5-04 item 3). */
    fun withClass(c: CharClass, on: Boolean): GeneratorOptions {
        if (!on && classes == setOf(c)) return this
        return when (c) {
            CharClass.UPPER -> copy(upper = on)
            CharClass.LOWER -> copy(lower = on)
            CharClass.DIGITS -> copy(digits = on)
            CharClass.SYMBOLS -> copy(symbols = on)
        }
    }

    fun withLength(n: Int): GeneratorOptions = copy(length = n.coerceIn(MIN_LENGTH, MAX_LENGTH))

    companion object {
        const val MIN_LENGTH = 8
        const val MAX_LENGTH = 64
        const val DEFAULT_LENGTH = 20
    }
}

enum class StrengthLevel {
    WEAK, MEDIUM, STRONG;

    companion object {
        const val MEDIUM_BITS = 60.0
        const val STRONG_BITS = 80.0

        fun of(bits: Double): StrengthLevel = when {
            bits >= STRONG_BITS -> STRONG
            bits >= MEDIUM_BITS -> MEDIUM
            else -> WEAK
        }
    }
}

data class PasswordStrength(val bits: Double, val level: StrengthLevel)

class PasswordGenerator(private val random: SecureRandom = SecureRandom()) {

    /**
     * Senha nova conforme [options] (normalizadas antes). Devolve CharArray para quem recebe
     * poder zerar. Buffers intermediários são zerados aqui.
     */
    fun generate(options: GeneratorOptions): CharArray {
        val o = options.normalized()
        val all = alphabet(o)
        val out = CharArray(o.length)
        var i = 0
        // Um de cada classe ligada (ordem fixa; o embaralhamento final desfaz a posição).
        for (c in CharClass.entries) {
            if (!o.isOn(c)) continue
            val set = charsOf(c, o.avoidAmbiguous)
            out[i++] = set[random.nextInt(set.length)]
        }
        while (i < out.size) out[i++] = all[random.nextInt(all.length)]
        // Fisher–Yates com o mesmo gerador.
        for (j in out.size - 1 downTo 1) {
            val k = random.nextInt(j + 1)
            val t = out[j]
            out[j] = out[k]
            out[k] = t
        }
        return out
    }

    companion object {
        const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        const val LOWER = "abcdefghijklmnopqrstuvwxyz"
        const val DIGITS = "0123456789"

        /** Os 32 sinais ASCII imprimíveis, sem espaço (F5-04 item 2). */
        const val SYMBOLS = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

        /** "Evitar caracteres parecidos": 0 O o 1 l I | e aspas (", ', `). */
        const val AMBIGUOUS = "0Oo1lI|\"'`"

        fun charsOf(c: CharClass, avoidAmbiguous: Boolean): String {
            val base = when (c) {
                CharClass.UPPER -> UPPER
                CharClass.LOWER -> LOWER
                CharClass.DIGITS -> DIGITS
                CharClass.SYMBOLS -> SYMBOLS
            }
            return if (avoidAmbiguous) base.filterNot { it in AMBIGUOUS } else base
        }

        /** União das classes ligadas (normalizadas), sem repetição. */
        fun alphabet(options: GeneratorOptions): String {
            val o = options.normalized()
            return CharClass.entries.filter { o.isOn(it) }.joinToString("") { charsOf(it, o.avoidAmbiguous) }
        }

        /** bits = tamanho × log2(tamanho do alfabeto), e o nível (F5-04 item 4). */
        fun strength(options: GeneratorOptions): PasswordStrength {
            val o = options.normalized()
            val bits = o.length * (ln(alphabet(o).length.toDouble()) / ln(2.0))
            return PasswordStrength(bits, StrengthLevel.of(bits))
        }
    }
}

/** Conversão das opções ↔ mapa das preferências (pura, testável na JVM). */
internal object GeneratorOptionsCodec {
    const val VERSION = 1
    const val K_VERSION = "v"
    const val K_LENGTH = "length"
    const val K_UPPER = "upper"
    const val K_LOWER = "lower"
    const val K_DIGITS = "digits"
    const val K_SYMBOLS = "symbols"
    const val K_AVOID = "avoidAmbiguous"

    fun toMap(o: GeneratorOptions): Map<String, Any> {
        val n = o.normalized()
        return mapOf(
            K_VERSION to VERSION,
            K_LENGTH to n.length,
            K_UPPER to n.upper,
            K_LOWER to n.lower,
            K_DIGITS to n.digits,
            K_SYMBOLS to n.symbols,
            K_AVOID to n.avoidAmbiguous,
        )
    }

    /** Valor ausente, de tipo errado ou de outra versão: padrão daquele campo / padrão geral. */
    fun fromMap(m: Map<String, *>): GeneratorOptions {
        if (m[K_VERSION] != VERSION) return GeneratorOptions()
        val d = GeneratorOptions()
        fun bool(k: String, def: Boolean) = m[k] as? Boolean ?: def
        return GeneratorOptions(
            length = m[K_LENGTH] as? Int ?: d.length,
            upper = bool(K_UPPER, d.upper),
            lower = bool(K_LOWER, d.lower),
            digits = bool(K_DIGITS, d.digits),
            symbols = bool(K_SYMBOLS, d.symbols),
            avoidAmbiguous = bool(K_AVOID, d.avoidAmbiguous),
        ).normalized()
    }
}

/**
 * Opções do gerador lembradas no aparelho (F5-04 item 6). SharedPreferences privadas, fora do
 * backup (o manifesto desliga backup e extração). **Nunca** guarda a senha gerada.
 */
class PasswordGeneratorPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): GeneratorOptions = try {
        GeneratorOptionsCodec.fromMap(prefs.all)
    } catch (_: Exception) {
        GeneratorOptions()
    }

    fun save(options: GeneratorOptions) {
        val m = GeneratorOptionsCodec.toMap(options)
        prefs.edit()
            .clear()
            .putInt(GeneratorOptionsCodec.K_VERSION, m[GeneratorOptionsCodec.K_VERSION] as Int)
            .putInt(GeneratorOptionsCodec.K_LENGTH, m[GeneratorOptionsCodec.K_LENGTH] as Int)
            .putBoolean(GeneratorOptionsCodec.K_UPPER, m[GeneratorOptionsCodec.K_UPPER] as Boolean)
            .putBoolean(GeneratorOptionsCodec.K_LOWER, m[GeneratorOptionsCodec.K_LOWER] as Boolean)
            .putBoolean(GeneratorOptionsCodec.K_DIGITS, m[GeneratorOptionsCodec.K_DIGITS] as Boolean)
            .putBoolean(GeneratorOptionsCodec.K_SYMBOLS, m[GeneratorOptionsCodec.K_SYMBOLS] as Boolean)
            .putBoolean(GeneratorOptionsCodec.K_AVOID, m[GeneratorOptionsCodec.K_AVOID] as Boolean)
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS = "pg.generator"
    }
}
