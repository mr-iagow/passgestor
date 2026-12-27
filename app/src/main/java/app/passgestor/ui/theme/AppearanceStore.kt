package app.passgestor.ui.theme

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Escolha de tema em Ajustes > Aparência (seção 16). Padrão: seguir o sistema. */
enum class AppearanceMode { SYSTEM, LIGHT, DARK }

/** Tema escuro para [mode], dado o tema do sistema. */
fun AppearanceMode.isDark(systemDark: Boolean): Boolean = when (this) {
    AppearanceMode.SYSTEM -> systemDark
    AppearanceMode.LIGHT -> false
    AppearanceMode.DARK -> true
}

/**
 * Preferência de aparência em SharedPreferences "pg.prefs" (não é segredo, sem backup porque o
 * app inteiro está fora do backup). Fica no logoff: não é dado da conta (F2-16 item 4).
 */
class AppearanceStore internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
    )

    private val state = MutableStateFlow(parse(prefs.getString(KEY, null)))

    /** Escolha atual; muda na hora em todas as telas. */
    val mode: StateFlow<AppearanceMode> = state.asStateFlow()

    fun set(mode: AppearanceMode) {
        if (state.value == mode) return
        prefs.edit().putString(KEY, mode.name).apply()
        state.value = mode
    }

    companion object {
        const val PREFS = "pg.prefs"
        const val KEY = "appearance"

        /** Valor gravado → modo; ausente ou desconhecido vira [AppearanceMode.SYSTEM]. */
        fun parse(value: String?): AppearanceMode =
            AppearanceMode.entries.firstOrNull { it.name == value } ?: AppearanceMode.SYSTEM
    }
}
