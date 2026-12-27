package app.passgestor.security

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.passgestor.R
import app.passgestor.ui.components.EyeIcons
import app.passgestor.ui.components.fieldColors
import java.nio.CharBuffer

/*
 * Campo de texto secreto reaproveitável (BACKLOG C24): senha, notas, segredo TOTP e link
 * `otpauth://` digitados nos formulários da Fase 5.
 *
 * API pública (estável; usada por dev-android A em ui/passwords e B em ui/totp):
 *
 *   @Composable fun SecretTextField(
 *       state: TextFieldState,          // criado e guardado no ViewModel (nunca rememberSaveable)
 *       label: String,
 *       modifier: Modifier = Modifier,
 *       multiLine: Boolean = false,     // notas: várias linhas
 *       enabled: Boolean = true,
 *       isError: Boolean = false,
 *       supportingText: String? = null, // ex.: "Informe a senha." (nunca o valor)
 *       imeAction: ImeAction = ImeAction.Default,
 *       onKeyboardAction: KeyboardActionHandler? = null,
 *       keyboardType: KeyboardType = KeyboardType.Password,
 *       revealed: Boolean? = null,      // null = o campo controla; senão, quem chama controla
 *       onRevealedChange: (Boolean) -> Unit = {},
 *       actions: @Composable RowScope.() -> Unit = {},   // botões extras à direita (ex.: "Gerar")
 *   )
 *   @Composable fun NoPersonalizedLearning(content)     // IME_FLAG_NO_PERSONALIZED_LEARNING em
 *                                                       // todo campo dentro (C24: demais campos)
 *   @Composable fun ExcludeFromAutofill()               // tira a janela atual do preenchimento automático
 *   fun TextFieldState.toCharArray(): CharArray          // cópia sem criar String; quem recebe zera
 *   fun TextFieldState.setSecret(chars: CharArray)       // preenche (ex.: "Usar" do gerador) sem String
 *   fun TextFieldState.wipe()                            // apaga o texto e o histórico de desfazer
 *
 * O que o campo garante:
 * - Teclado sem sugestões nem aprendizado, em todos os modos: `KeyboardType.Password` (padrão),
 *   `autoCorrectEnabled = false`, `TYPE_TEXT_FLAG_NO_SUGGESTIONS` e
 *   `IME_FLAG_NO_PERSONALIZED_LEARNING` (interceptando a sessão de entrada; o Compose não expõe
 *   essas flags em KeyboardOptions). As notas mantêm `TYPE_TEXT_FLAG_MULTI_LINE` (Enter = nova linha).
 * - Fora do preenchimento automático: a janela do campo recebe `importantForAutofill =
 *   NO_EXCLUDE_DESCENDANTS` (inclusive folhas e diálogos, que são janelas próprias; a MainActivity
 *   já faz o mesmo na janela principal). Nada é restaurado ao sair: o app inteiro fica fora.
 * - Máscara com "Mostrar"/"Ocultar" (olho); volta a mascarar quando o app vai para segundo plano.
 * - Sem copiar nem recortar enquanto mascarado: uma linha usa `OutlinedSecureTextField` (bloqueia
 *   copiar/recortar sempre e não deixa o texto ir para o IME como texto ao redor); várias linhas
 *   mascaradas não mostram campo editável nenhum, só "••••••••" (sem texto para copiar); para
 *   escrever ou ler as notas, "Mostrar".
 * - Sem estado salvo: o valor vive no [TextFieldState] do ViewModel; o campo não usa
 *   rememberSaveable. Descarte (salvar, cancelar, sair, bloqueio, sessão expirada, logoff): o
 *   ViewModel chama [wipe]. Nunca colocar o texto em log, toString, erro, atividade ou registro.
 *
 * Teclado das notas: se no aparelho algum teclado não inserir quebra de linha em campo de senha,
 * passar `keyboardType = KeyboardType.Text` (continua sem sugestões, sem autocorreção e sem aprendizado).
 */

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SecretTextField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    multiLine: Boolean = false,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    imeAction: ImeAction = ImeAction.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    keyboardType: KeyboardType = KeyboardType.Password,
    revealed: Boolean? = null,
    onRevealedChange: (Boolean) -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    var ownRevealed by remember { mutableStateOf(false) }
    val visible = revealed ?: ownRevealed
    val setVisible: (Boolean) -> Unit = { v ->
        if (revealed == null) ownRevealed = v
        onRevealedChange(v)
    }
    // Volta a mascarar em segundo plano (o bloqueio do app descarta o formulário de todo jeito).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (visible) setVisible(false) }
    ExcludeFromAutofill()

    val keyboard = KeyboardOptions(
        keyboardType = keyboardType,
        imeAction = imeAction,
        autoCorrectEnabled = false,
    )
    val eye: @Composable () -> Unit = {
        Row {
            actions()
            IconButton(onClick = { setVisible(!visible) }, enabled = enabled) {
                Icon(
                    imageVector = if (visible) EyeIcons.Hide else EyeIcons.Show,
                    contentDescription = stringResource(
                        if (visible) R.string.security_secret_hide else R.string.security_secret_show,
                    ),
                )
            }
        }
    }
    val support: (@Composable () -> Unit)? = supportingText?.let { t -> { Text(t) } }

    InterceptPlatformTextInput(interceptor = SecretFieldInterceptor) {
        when {
            !multiLine -> OutlinedSecureTextField(
                state = state,
                modifier = modifier,
                enabled = enabled,
                label = { Text(label) },
                trailingIcon = eye,
                supportingText = support,
                isError = isError,
                textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                keyboardOptions = keyboard,
                onKeyboardAction = onKeyboardAction,
                shape = MaterialTheme.shapes.medium,
                colors = fieldColors(),
            )
            visible -> OutlinedTextField(
                state = state,
                modifier = modifier,
                enabled = enabled,
                label = { Text(label) },
                trailingIcon = eye,
                supportingText = support,
                isError = isError,
                keyboardOptions = keyboard,
                onKeyboardAction = onKeyboardAction,
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
                shape = MaterialTheme.shapes.medium,
                colors = fieldColors(),
            )
            else -> {
                // Mascarado com várias linhas: nenhum texto real na tela nem na semântica.
                val masked = remember { TextFieldState() }
                val hasText = state.text.isNotEmpty()
                LaunchedEffect(hasText) { masked.setTextAndPlaceCursorAtEnd(if (hasText) MASK else "") }
                OutlinedTextField(
                    state = masked,
                    modifier = modifier,
                    enabled = enabled,
                    readOnly = true,
                    label = { Text(label) },
                    placeholder = { Text(stringResource(R.string.security_secret_masked_empty)) },
                    trailingIcon = eye,
                    supportingText = support,
                    isError = isError,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    shape = MaterialTheme.shapes.medium,
                    colors = fieldColors(),
                )
            }
        }
    }
}

private const val MASK = "••••••••"

/**
 * Acrescenta `IME_FLAG_NO_PERSONALIZED_LEARNING` a todo campo de texto dentro de [content]
 * (o teclado não aprende nem sugere depois o que foi digitado). Usar em volta do formulário
 * inteiro para os campos comuns (nome, usuário, URLs) também cumprirem C24.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun NoPersonalizedLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(interceptor = NoLearningInterceptor, content = content)
}

/** Campos comuns: só `IME_FLAG_NO_PERSONALIZED_LEARNING` (mantém as sugestões do teclado). */
@OptIn(ExperimentalComposeUiApi::class)
private object NoLearningInterceptor : FlagsInterceptor(secret = false)

/**
 * Campo secreto, em todos os modos (uma linha, notas visíveis e o campo mascarado): também
 * `TYPE_TEXT_FLAG_NO_SUGGESTIONS` (revisão da Fase 5, B5). A quebra de linha das notas continua:
 * as flags são somadas e `TYPE_TEXT_FLAG_MULTI_LINE`/`IME_FLAG_NO_ENTER_ACTION` do Compose ficam.
 */
@OptIn(ExperimentalComposeUiApi::class)
private object SecretFieldInterceptor : FlagsInterceptor(secret = true)

@OptIn(ExperimentalComposeUiApi::class)
private abstract class FlagsInterceptor(private val secret: Boolean) : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing {
        val modified = object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                val connection = request.createInputConnection(outAttributes)
                outAttributes.inputType = ImeFlags.inputType(outAttributes.inputType, secret)
                outAttributes.imeOptions = ImeFlags.imeOptions(outAttributes.imeOptions)
                return connection
            }
        }
        nextHandler.startInputMethod(modified)
    }
}

/** Contas das flags do teclado (puras: as constantes do Android são de compilação; testável na JVM). */
internal object ImeFlags {
    /** Só soma bits: classe, variação, MULTI_LINE e o resto que o Compose pôs ficam como estavam. */
    fun inputType(current: Int, secret: Boolean): Int {
        if (!secret) return current
        val isText = current and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        // NO_SUGGESTIONS só vale na classe texto; tira AUTO_CORRECT/AUTO_COMPLETE por garantia.
        return if (isText) {
            (current or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) and
                (InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE).inv()
        } else {
            current
        }
    }

    fun imeOptions(current: Int): Int = current or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
}

/** Tira a janela que hospeda este ponto da composição do preenchimento automático do sistema. */
@Composable
fun ExcludeFromAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        try {
            view.rootView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        } catch (_: Exception) {
        }
        onDispose { }
    }
}

/** Cópia do texto sem criar String. Quem recebe zera (`fill('\u0000')`) depois de usar. */
fun TextFieldState.toCharArray(): CharArray {
    val t = text
    return CharArray(t.length) { t[it] }
}

/** Troca o texto por [chars] sem criar String e apaga o histórico de desfazer. Não zera [chars]. */
fun TextFieldState.setSecret(chars: CharArray) {
    edit {
        replace(0, length, CharBuffer.wrap(chars))
        placeCursorAtEnd()
    }
    undoState.clearHistory()
}

/** Apaga o texto e o histórico de desfazer (que guardaria versões anteriores do segredo). */
fun TextFieldState.wipe() {
    clearText()
    undoState.clearHistory()
}
