package app.passgestor.ui.theme

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ajustes > Aparência (F2-15): Escuro, Claro e Sistema, mantidos ao fechar e abrir. */
class AppearanceStoreTest {

    /** SharedPreferences em memória (só strings, o que o AppearanceStore usa). */
    private class MemoryPrefs : SharedPreferences {
        val data = mutableMapOf<String, Any?>()
        var writes = 0

        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = data[key] as String? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = key in data
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                writes++
                data.putAll(pending)
            }
        }
    }

    @Test
    fun padraoESistema() {
        val store = AppearanceStore(MemoryPrefs())
        assertEquals(AppearanceMode.SYSTEM, store.mode.value)
    }

    @Test
    fun escolhaMudaNaHoraEFicaGravada() {
        val prefs = MemoryPrefs()
        val store = AppearanceStore(prefs)
        store.set(AppearanceMode.DARK)
        assertEquals(AppearanceMode.DARK, store.mode.value)
        assertEquals("DARK", prefs.data[AppearanceStore.KEY])

        // "Fechar e abrir o app": novo store sobre as mesmas preferências.
        assertEquals(AppearanceMode.DARK, AppearanceStore(prefs).mode.value)
        store.set(AppearanceMode.LIGHT)
        assertEquals(AppearanceMode.LIGHT, AppearanceStore(prefs).mode.value)
        store.set(AppearanceMode.SYSTEM)
        assertEquals(AppearanceMode.SYSTEM, AppearanceStore(prefs).mode.value)
    }

    @Test
    fun mesmaEscolhaNaoGravaDeNovo() {
        val prefs = MemoryPrefs()
        val store = AppearanceStore(prefs)
        store.set(AppearanceMode.SYSTEM)
        assertEquals(0, prefs.writes)
        store.set(AppearanceMode.DARK)
        store.set(AppearanceMode.DARK)
        assertEquals(1, prefs.writes)
    }

    @Test
    fun valorDesconhecidoViraSistema() {
        assertEquals(AppearanceMode.SYSTEM, AppearanceStore.parse(null))
        assertEquals(AppearanceMode.SYSTEM, AppearanceStore.parse("dark"))
        assertEquals(AppearanceMode.SYSTEM, AppearanceStore.parse("ROXO"))
        assertEquals(AppearanceMode.LIGHT, AppearanceStore.parse("LIGHT"))
        val prefs = MemoryPrefs().apply { data[AppearanceStore.KEY] = "lixo" }
        assertEquals(AppearanceMode.SYSTEM, AppearanceStore(prefs).mode.value)
    }

    @Test
    fun isDarkSegueEscolhaOuSistema() {
        assertTrue(AppearanceMode.DARK.isDark(systemDark = false))
        assertFalse(AppearanceMode.LIGHT.isDark(systemDark = true))
        assertTrue(AppearanceMode.SYSTEM.isDark(systemDark = true))
        assertFalse(AppearanceMode.SYSTEM.isDark(systemDark = false))
    }
}
