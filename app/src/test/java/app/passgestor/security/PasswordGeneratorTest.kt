package app.passgestor.security

import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** F5-04 · Gerador de senhas: tamanho, classes, parecidos, distribuição, força, opções lembradas. */
class PasswordGeneratorTest {

    private val gen = PasswordGenerator()

    private fun all(o: GeneratorOptions) = gen.generate(o)

    @Test
    fun padraoDaDecisao4() {
        val d = GeneratorOptions()
        assertEquals(20, d.length)
        assertEquals(CharClass.entries.toSet(), d.classes)
        assertFalse(d.avoidAmbiguous)
        assertEquals(20, all(d).size)
    }

    @Test
    fun simbolosSaoOs32AsciiSemEspaco() {
        assertEquals(32, PasswordGenerator.SYMBOLS.length)
        assertEquals(32, PasswordGenerator.SYMBOLS.toSet().size)
        val expected = (33..126).map { it.toChar() }.filterNot { it.isLetterOrDigit() }.toSet()
        assertEquals(expected, PasswordGenerator.SYMBOLS.toSet())
        assertFalse(PasswordGenerator.SYMBOLS.contains(' '))
    }

    @Test
    fun limitesDeTamanho8e64() {
        assertEquals(8, all(GeneratorOptions(length = 8)).size)
        assertEquals(64, all(GeneratorOptions(length = 64)).size)
        assertEquals(8, all(GeneratorOptions(length = 3)).size)
        assertEquals(64, all(GeneratorOptions(length = 500)).size)
        assertEquals(8, GeneratorOptions().withLength(-1).length)
        assertEquals(64, GeneratorOptions().withLength(65).length)
    }

    @Test
    fun cadaCombinacaoDeClassesSoUsaOAlfabetoETemCadaClasse() {
        // As 15 combinações não vazias, nos tamanhos mínimo e padrão, com e sem parecidos.
        for (mask in 1 until 16) {
            for (avoid in listOf(false, true)) {
                val o = GeneratorOptions(
                    length = 8,
                    upper = mask and 1 != 0,
                    lower = mask and 2 != 0,
                    digits = mask and 4 != 0,
                    symbols = mask and 8 != 0,
                    avoidAmbiguous = avoid,
                )
                val alphabet = PasswordGenerator.alphabet(o).toSet()
                repeat(300) {
                    val p = all(o)
                    assertTrue(p.all { it in alphabet })
                    for (c in o.classes) {
                        val set = PasswordGenerator.charsOf(c, avoid).toSet()
                        assertTrue("classe $c ausente (mask=$mask)", p.any { it in set })
                    }
                    for (c in CharClass.entries - o.classes) {
                        val set = PasswordGenerator.charsOf(c, false).toSet()
                        assertFalse("classe $c desligada apareceu", p.any { it in set })
                    }
                }
            }
        }
    }

    @Test
    fun amostraGrandeTemSempreTodasAsClasses() {
        val o = GeneratorOptions(length = 8)
        repeat(5000) {
            val p = all(o)
            assertTrue(p.any { it.isUpperCase() })
            assertTrue(p.any { it.isLowerCase() })
            assertTrue(p.any { it.isDigit() })
            assertTrue(p.any { it in PasswordGenerator.SYMBOLS })
        }
    }

    @Test
    fun evitarParecidos() {
        val o = GeneratorOptions(length = 64, avoidAmbiguous = true)
        val alphabet = PasswordGenerator.alphabet(o)
        for (c in "0Oo1lI|\"'`") assertFalse("$c no alfabeto", alphabet.contains(c))
        repeat(500) { assertTrue(all(o).none { it in PasswordGenerator.AMBIGUOUS }) }
        // Desligado, eles podem aparecer.
        assertTrue(PasswordGenerator.alphabet(GeneratorOptions()).contains('0'))
        assertEquals(94, PasswordGenerator.alphabet(GeneratorOptions()).length)
        assertEquals(94 - 10, alphabet.length)
    }

    @Test
    fun distribuicaoProximaDaUniforme() {
        // 94 símbolos, 200 mil caracteres: média ≈ 2128 por símbolo. Tolerância de 15%
        // (desvio-padrão ≈ 46, ou seja ~2%; o sorteio garantido de um por classe põe os números,
        // a menor classe, uns 8% acima da média em senhas de 64).
        val o = GeneratorOptions(length = 64)
        val counts = HashMap<Char, Int>()
        var total = 0
        repeat(3125) {
            for (c in all(o)) {
                counts[c] = (counts[c] ?: 0) + 1
                total++
            }
        }
        val alphabet = PasswordGenerator.alphabet(o)
        assertEquals(alphabet.toSet(), counts.keys)
        // Esperado por símbolo: 1 sorteio garantido na própria classe + (64 - 4) no alfabeto
        // inteiro. Os dígitos ficam ~8% acima da média geral; comparar com a média fixa e
        // tolerância de 15% falhava em ~2% das execuções (visto em 27/12/2026: '1' com 2468).
        // Contra o esperado da classe, 10% é ~5 desvios-padrão (≈ 2%): estável e ainda pega viés.
        val classes = CharClass.entries.filter { o.isOn(it) }
        val rest = o.length - classes.size
        for ((c, n) in counts) {
            val cls = classes.first { c in PasswordGenerator.charsOf(it, o.avoidAmbiguous) }
            val size = PasswordGenerator.charsOf(cls, o.avoidAmbiguous).length
            val expected = 3125 * (1.0 / size + rest.toDouble() / alphabet.length)
            assertTrue("'$c' saiu $n vezes (esperado $expected)", n > expected * 0.90 && n < expected * 1.10)
        }
        assertEquals(3125 * 64, total)
        // Posição: o primeiro caractere não é sempre da mesma classe (embaralhamento final).
        val firsts = (1..2000).map { all(GeneratorOptions(length = 8))[0] }
        assertTrue(firsts.any { it.isUpperCase() } && firsts.any { it.isLowerCase() } &&
            firsts.any { it.isDigit() } && firsts.any { it in PasswordGenerator.SYMBOLS })
    }

    @Test
    fun senhasDiferentesEUsaOGeradorRecebido() {
        val a = String(all(GeneratorOptions()))
        val b = String(all(GeneratorOptions()))
        assertNotEquals(a, b)
        // Mesmo SecureRandom determinístico → mesma senha: prova que só ele é usado.
        fun seeded() = SecureRandom.getInstance("SHA1PRNG").apply { setSeed(byteArrayOf(1, 2, 3)) }
        assertEquals(
            String(PasswordGenerator(seeded()).generate(GeneratorOptions())),
            String(PasswordGenerator(seeded()).generate(GeneratorOptions())),
        )
    }

    @Test
    fun ultimaClasseNaoDesliga() {
        val onlyDigits = GeneratorOptions(upper = false, lower = false, symbols = false)
        assertSame(onlyDigits, onlyDigits.withClass(CharClass.DIGITS, false))
        assertEquals(setOf(CharClass.DIGITS, CharClass.UPPER), onlyDigits.withClass(CharClass.UPPER, true).classes)
        val none = GeneratorOptions(upper = false, lower = false, digits = false, symbols = false)
        assertEquals(CharClass.entries.toSet(), none.normalized().classes)
        assertEquals(20, all(none).size)
    }

    @Test
    fun forcaPorBitsELimites() {
        assertEquals(StrengthLevel.WEAK, StrengthLevel.of(59.99))
        assertEquals(StrengthLevel.MEDIUM, StrengthLevel.of(60.0))
        assertEquals(StrengthLevel.MEDIUM, StrengthLevel.of(79.99))
        assertEquals(StrengthLevel.STRONG, StrengthLevel.of(80.0))

        val d = PasswordGenerator.strength(GeneratorOptions())
        assertEquals(20 * (Math.log(94.0) / Math.log(2.0)), d.bits, 1e-9)
        assertEquals(StrengthLevel.STRONG, d.level)
        // 8 só números: 8 × log2(10) ≈ 26,6 bits.
        val weak = PasswordGenerator.strength(GeneratorOptions(length = 8, upper = false, lower = false, symbols = false))
        assertEquals(26.575, weak.bits, 0.01)
        assertEquals(StrengthLevel.WEAK, weak.level)
        // 12 sem símbolos (passo 3 do aceite): 12 × log2(62) ≈ 71,5 bits → Média.
        val twelve = PasswordGenerator.strength(GeneratorOptions(length = 12, symbols = false))
        assertEquals(StrengthLevel.MEDIUM, twelve.level)
        assertTrue(twelve.bits < d.bits)
    }

    @Test
    fun opcoesLembradasSemSenha() {
        val o = GeneratorOptions(length = 12, symbols = false, avoidAmbiguous = true)
        val m = GeneratorOptionsCodec.toMap(o)
        assertEquals(o, GeneratorOptionsCodec.fromMap(m))
        // Só as chaves das opções; nenhum valor é texto (a senha nunca vai para lá).
        assertEquals(setOf("v", "length", "upper", "lower", "digits", "symbols", "avoidAmbiguous"), m.keys)
        assertTrue(m.values.none { it is String || it is CharArray })
    }

    @Test
    fun opcoesInvalidasVoltamAoPadrao() {
        assertEquals(GeneratorOptions(), GeneratorOptionsCodec.fromMap(emptyMap<String, Any>()))
        assertEquals(GeneratorOptions(), GeneratorOptionsCodec.fromMap(mapOf("v" to 99, "length" to 10)))
        val bad = GeneratorOptionsCodec.fromMap(mapOf("v" to 1, "length" to "x", "upper" to "sim", "lower" to false))
        assertEquals(GeneratorOptions(lower = false), bad)
        assertEquals(64, GeneratorOptionsCodec.fromMap(mapOf("v" to 1, "length" to 1000)).length)
        val noneOn = mapOf("v" to 1, "upper" to false, "lower" to false, "digits" to false, "symbols" to false)
        assertEquals(CharClass.entries.toSet(), GeneratorOptionsCodec.fromMap(noneOn).classes)
    }
}
