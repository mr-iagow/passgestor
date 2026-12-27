package app.passgestor.ui.login

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyFileReader
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CreditsFooter
import app.passgestor.ui.components.EyeIcons
import app.passgestor.ui.components.FieldLabel
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.ScreenTitle
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.StatusBarIcons
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.components.UnreachableContent
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.title

private val KeyMimeTypes = arrayOf("application/pgp-keys", "application/octet-stream", "text/plain", "*/*")

/**
 * Telas do primeiro acesso, ligadas ao [LoginViewModel].
 *
 * @param onExpectExternal chamado antes de sair do app de propósito (seletor de arquivos,
 *   autenticador do MFA): `AutoLock.expectExternal()`.
 */
@Composable
fun LoginFlow(
    viewModel: LoginViewModel,
    modifier: Modifier = Modifier,
    onExpectExternal: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.onKeyFileChosen { KeyFileReader.read(resolver, uri) }
    }

    // Campo seguro (sem copiar, sem revelar), guardado no ViewModel para ser apagado mesmo
    // com a tela em segundo plano. Nada vai para o Bundle.
    val passphraseField = remember(viewModel) { viewModel.passphraseField() }
    LaunchedEffect(passphraseField) {
        snapshotFlow { passphraseField.text.toString() }.collect(viewModel::onPassphraseChange)
    }
    // O ViewModel apagou a passphrase (login feito, sessão encerrada): o campo também.
    val passphraseCleared = state.passphrase.isEmpty()
    LaunchedEffect(passphraseCleared) {
        if (passphraseCleared && passphraseField.text.isNotEmpty()) passphraseField.clearText()
    }

    val step = state.step
    val onMfa = step is LoginStep.Mfa
    LaunchedEffect(onMfa) { if (onMfa) onExpectExternal() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onAppStopped(SystemClock.elapsedRealtime()) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onAppStarted(SystemClock.elapsedRealtime()) }

    BackHandler(enabled = step !is LoginStep.Setup) {
        when (step) {
            is LoginStep.EnableBiometric -> viewModel.onBackFromBiometric()
            is LoginStep.KeySaved -> viewModel.onKeySavedAck()
            else -> viewModel.onBackToSetup()
        }
    }
    StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)

    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        when (step) {
            LoginStep.Setup, is LoginStep.LoggedIn -> SetupScreen(
                state = state,
                onServerUrlChange = viewModel::onServerUrlChange,
                passphrase = passphraseField,
                onPickKey = {
                    onExpectExternal()
                    picker.launch(KeyMimeTypes)
                },
                onVerify = viewModel::onVerify,
            )
            is LoginStep.ConfirmServer -> ConfirmServerScreen(
                host = LoginViewModel.hostOf(state.serverUrl),
                fingerprint = step.fingerprint,
                loading = state.loading,
                onConfirm = viewModel::onConfirmServer,
                onCancel = viewModel::onBackToSetup,
            )
            is LoginStep.Mfa -> MfaScreen(
                code = state.mfaCode,
                error = state.error,
                loading = state.loading,
                canConfirm = state.canConfirmMfa,
                onCodeChange = viewModel::onMfaCodeChange,
                onConfirm = viewModel::onConfirmMfa,
                onCancel = viewModel::onBackToSetup,
            )
            is LoginStep.Unreachable -> UnreachableScreen(
                loading = state.loading,
                onRetry = viewModel::onRetry,
                onBack = viewModel::onBackToSetup,
            )
            is LoginStep.EnableBiometric -> EnableBiometricScreen(
                status = step.status,
                message = step.message,
                loading = state.loading,
                onEnable = viewModel::onEnableBiometric,
                onSkip = viewModel::onSkipBiometric,
            )
            is LoginStep.KeySaved -> KeySavedScreen(
                keyFileName = step.keyFileName,
                onAck = viewModel::onKeySavedAck,
            )
        }
    }
}

@Composable
private fun Modifier.screenPadding(): Modifier = this
    .windowInsetsPadding(WindowInsets.safeDrawing)
    .padding(horizontal = 16.dp, vertical = 24.dp)

/** Configurar este aparelho: servidor, arquivo da chave e passphrase. */
@Composable
fun SetupScreen(
    state: LoginUiState,
    passphrase: TextFieldState,
    onServerUrlChange: (String) -> Unit,
    onPickKey: () -> Unit,
    onVerify: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val urlError = state.error?.takeIf { it.kind == ErrorKind.INSECURE_URL }
    val otherError = state.error?.takeIf { it.kind != ErrorKind.INSECURE_URL }
    // Mostrar a passphrase: só enquanto a tela está na composição (sem rememberSaveable);
    // volta a oculta ao verificar e quando o app vai para segundo plano.
    var passphraseVisible by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { passphraseVisible = false }
    val verify = {
        passphraseVisible = false
        onVerify()
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenPadding(),
    ) {
        ScreenTitle(stringResource(R.string.setup_title), stringResource(R.string.setup_subtitle))
        Spacer(Modifier.height(20.dp))

        state.notice?.let { notice ->
            MessageCard(
                text = stringResource(
                    when (notice) {
                        LoginNotice.SESSION_EXPIRED -> R.string.notice_session_expired
                        LoginNotice.LOGGED_OUT -> R.string.notice_logged_out
                        LoginNotice.LOCKED -> R.string.notice_locked
                        LoginNotice.BIOMETRIC_CHANGED -> R.string.notice_biometric_changed
                    },
                ),
                tone = when (notice) {
                    LoginNotice.SESSION_EXPIRED, LoginNotice.BIOMETRIC_CHANGED -> MessageTone.ERROR
                    LoginNotice.LOGGED_OUT, LoginNotice.LOCKED -> MessageTone.INFO
                },
            )
            Spacer(Modifier.height(16.dp))
        }

        FieldLabel(stringResource(R.string.setup_server_label))
        OutlinedTextField(
            value = state.serverUrl,
            onValueChange = onServerUrlChange,
            placeholder = { Text(stringResource(R.string.setup_server_placeholder)) },
            singleLine = true,
            enabled = !state.loading,
            isError = urlError != null,
            supportingText = urlError?.let { { Text(it.message()) } },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false,
            ),
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        FieldLabel(stringResource(R.string.setup_key_label))
        SecondaryButton(
            text = stringResource(if (state.hasKey) R.string.setup_change_key else R.string.setup_choose_key),
            onClick = onPickKey,
            enabled = !state.loading,
        )
        if (state.hasKey) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = state.keyFileName?.let { stringResource(R.string.setup_key_chosen, it) }
                        ?: stringResource(R.string.setup_key_chosen_unnamed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        state.keyFileError?.let { keyError ->
            Spacer(Modifier.height(8.dp))
            MessageCard(
                text = stringResource(
                    when (keyError) {
                        KeyFileError.TOO_LARGE -> R.string.key_error_too_large
                        KeyFileError.NOT_PRIVATE_KEY -> R.string.key_error_not_private
                        KeyFileError.UNREADABLE -> R.string.key_error_unreadable
                    },
                ),
            )
        }
        Spacer(Modifier.height(16.dp))

        FieldLabel(stringResource(R.string.setup_passphrase_label))
        OutlinedSecureTextField(
            state = passphrase,
            enabled = !state.loading,
            textObfuscationMode = if (passphraseVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailingIcon = {
                IconButton(onClick = { passphraseVisible = !passphraseVisible }) {
                    Icon(
                        imageVector = if (passphraseVisible) EyeIcons.Hide else EyeIcons.Show,
                        contentDescription = stringResource(
                            if (passphraseVisible) R.string.setup_passphrase_hide else R.string.setup_passphrase_show,
                        ),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            onKeyboardAction = { if (state.canVerify) verify() },
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        otherError?.let { error ->
            MessageCard(text = error.message(), title = error.title())
            Spacer(Modifier.height(16.dp))
        }

        PrimaryButton(
            text = stringResource(R.string.setup_verify),
            onClick = verify,
            enabled = state.canVerify,
            loading = state.loading,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.setup_delete_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(40.dp))
        CreditsFooter()
    }
}

/** Conferir a impressão digital da chave do servidor antes do login. */
@Composable
fun ConfirmServerScreen(
    host: String,
    fingerprint: String,
    loading: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lines = remember(fingerprint) {
        formatFingerprint(fingerprint).split(' ').chunked(5).joinToString("\n") { it.joinToString(" ") }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenPadding(),
    ) {
        ScreenTitle(stringResource(R.string.confirm_title), stringResource(R.string.confirm_subtitle, host))
        Spacer(Modifier.height(16.dp))
        Surface(
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = MaterialTheme.shapes.medium,
            border = androidx.compose.foundation.BorderStroke(1.dp, PassGestorTheme.colors.line),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = lines,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp,
                    lineHeight = 28.sp,
                    letterSpacing = 0.5.sp,
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp, horizontal = 8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.confirm_question),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(20.dp))
        PrimaryButton(stringResource(R.string.confirm_ok), onConfirm, loading = loading)
        Spacer(Modifier.height(12.dp))
        SecondaryButton(stringResource(R.string.action_cancel), onCancel, enabled = !loading)
    }
}

/** Código de 6 dígitos do autenticador. */
@Composable
fun MfaScreen(
    code: String,
    error: UiError?,
    loading: Boolean,
    canConfirm: Boolean,
    onCodeChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val focus = remember { FocusRequester() }
    if (autoFocus) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenPadding(),
    ) {
        Spacer(Modifier.height(32.dp))
        ScreenTitle(stringResource(R.string.mfa_title), stringResource(R.string.mfa_subtitle))
        Spacer(Modifier.height(20.dp))
        FieldLabel(stringResource(R.string.mfa_label))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            singleLine = true,
            enabled = !loading,
            isError = error != null,
            placeholder = {
                Text(
                    stringResource(R.string.mfa_placeholder),
                    textAlign = TextAlign.Center,
                    letterSpacing = 8.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            supportingText = error?.let { { Text(it.message()) } },
            textStyle = MaterialTheme.typography.headlineSmall.copy(
                textAlign = TextAlign.Center,
                letterSpacing = 8.sp,
            ),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onDone = { if (canConfirm) onConfirm() }),
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus),
        )
        Spacer(Modifier.height(12.dp))
        PrimaryButton(stringResource(R.string.mfa_confirm), onConfirm, enabled = canConfirm, loading = loading)
        Spacer(Modifier.height(12.dp))
        SecondaryButton(stringResource(R.string.action_cancel), onCancel, enabled = !loading)
    }
}

/** Servidor inacessível durante a entrada. */
@Composable
fun UnreachableScreen(
    loading: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .screenPadding(),
        verticalArrangement = Arrangement.Center,
    ) {
        UnreachableContent(onRetry = onRetry, loading = loading, onBack = onBack, modifier = Modifier.fillMaxWidth())
    }
}

/** "Ativar biometria" depois do primeiro login (F2-04). */
@Composable
fun EnableBiometricScreen(
    status: BiometricStatus,
    message: BiometricMessage?,
    loading: Boolean,
    onEnable: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenPadding(),
    ) {
        Spacer(Modifier.height(32.dp))
        ScreenTitle(stringResource(R.string.bio_title), stringResource(R.string.bio_text))
        Spacer(Modifier.height(20.dp))
        if (status != BiometricStatus.AVAILABLE) {
            MessageCard(
                text = stringResource(
                    if (status == BiometricStatus.NONE_ENROLLED) R.string.bio_none_enrolled else R.string.bio_unavailable,
                ),
                tone = MessageTone.INFO,
            )
            Spacer(Modifier.height(20.dp))
            PrimaryButton(stringResource(R.string.bio_continue), onSkip)
            return@Column
        }
        message?.let {
            MessageCard(
                text = stringResource(
                    when (it) {
                        BiometricMessage.CANCELLED -> R.string.bio_cancelled
                        BiometricMessage.FAILED -> R.string.bio_failed
                        BiometricMessage.ERROR -> R.string.bio_error
                    },
                ),
                tone = if (it == BiometricMessage.CANCELLED) MessageTone.INFO else MessageTone.ERROR,
            )
            Spacer(Modifier.height(16.dp))
        }
        PrimaryButton(stringResource(R.string.bio_enable), onEnable, loading = loading)
        Spacer(Modifier.height(12.dp))
        SecondaryButton(stringResource(R.string.bio_not_now), onSkip, enabled = !loading)
    }
}

/** Lembrete de apagar o arquivo da chave depois de guardá-la. */
@Composable
fun KeySavedScreen(
    keyFileName: String?,
    onAck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenPadding(),
    ) {
        Spacer(Modifier.height(32.dp))
        ScreenTitle(stringResource(R.string.bio_saved_title), null)
        Spacer(Modifier.height(16.dp))
        MessageCard(
            text = keyFileName?.let { stringResource(R.string.bio_saved_text, it) }
                ?: stringResource(R.string.bio_saved_text_unnamed),
            tone = MessageTone.INFO,
        )
        Spacer(Modifier.height(20.dp))
        PrimaryButton(stringResource(R.string.bio_saved_ok), onAck)
    }
}

// ---- Previews (dados falsos) ----

@Composable
private fun PreviewSurface(content: @Composable () -> Unit) {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}

@ThemePreviews
@Composable
private fun SetupPreview() = PreviewSurface {
    SetupScreen(
        state = LoginUiState(
            serverUrl = "https://pass.example.com",
            keyFileName = "ana.souza-private.asc",
            hasKey = true,
            passphrase = "xxxxxxxxxx",
        ),
        passphrase = TextFieldState("xxxxxxxxxx"),
        onServerUrlChange = {}, onPickKey = {}, onVerify = {},
    )
}

@ThemePreviews
@Composable
private fun SetupErrorPreview() = PreviewSurface {
    SetupScreen(
        state = LoginUiState(
            serverUrl = "https://pass.example.com",
            notice = LoginNotice.SESSION_EXPIRED,
            keyFileError = KeyFileError.NOT_PRIVATE_KEY,
            error = UiError(ErrorKind.SERVER_MISMATCH),
        ),
        passphrase = TextFieldState(),
        onServerUrlChange = {}, onPickKey = {}, onVerify = {},
    )
}

@ThemePreviews
@Composable
private fun ConfirmServerPreview() = PreviewSurface {
    ConfirmServerScreen(
        host = "pass.example.com",
        fingerprint = "0123456789abcdef0123456789abcdef01234567",
        loading = false,
        onConfirm = {}, onCancel = {},
    )
}

@ThemePreviews
@Composable
private fun MfaPreview() = PreviewSurface {
    MfaScreen(
        code = "123",
        error = UiError(ErrorKind.MFA_INVALID),
        loading = false,
        canConfirm = false,
        onCodeChange = {}, onConfirm = {}, onCancel = {},
        autoFocus = false,
    )
}

@ThemePreviews
@Composable
private fun UnreachablePreview() = PreviewSurface {
    UnreachableScreen(loading = false, onRetry = {}, onBack = {})
}

@ThemePreviews
@Composable
private fun EnableBiometricPreview() = PreviewSurface {
    EnableBiometricScreen(
        status = BiometricStatus.AVAILABLE,
        message = BiometricMessage.CANCELLED,
        loading = false,
        onEnable = {}, onSkip = {},
    )
}

@ThemePreviews
@Composable
private fun EnableBiometricNoneEnrolledPreview() = PreviewSurface {
    EnableBiometricScreen(
        status = BiometricStatus.NONE_ENROLLED,
        message = null,
        loading = false,
        onEnable = {}, onSkip = {},
    )
}

@ThemePreviews
@Composable
private fun KeySavedPreview() = PreviewSurface {
    KeySavedScreen(keyFileName = "ana.souza-private.asc", onAck = {})
}
