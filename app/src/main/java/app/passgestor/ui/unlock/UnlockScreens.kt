package app.passgestor.ui.unlock

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.security.StoredAccount
import app.passgestor.ui.UiError
import app.passgestor.ui.components.AppLogo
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
import app.passgestor.ui.components.fieldColors
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.login.MfaScreen
import app.passgestor.ui.login.UnreachableScreen
import app.passgestor.ui.login.formatFingerprint
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme

/**
 * Desbloqueio ligado ao [UnlockViewModel].
 *
 * @param onSignOut "Sair e apagar chave" depois da confirmação.
 * @param onExpectExternal antes de ir ao autenticador do MFA: `AutoLock.expectExternal()`.
 */
@Composable
fun UnlockFlow(
    viewModel: UnlockViewModel,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    onExpectExternal: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmWipe by remember { mutableStateOf(false) }

    // O prompt automático só abre com a tela à frente (não durante o bloqueio em segundo plano).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(state.autoPromptPending, resumed) {
        if (state.autoPromptPending && resumed) viewModel.onAutoPrompt()
    }

    val step = state.step
    val onMfa = step is UnlockStep.Mfa
    LaunchedEffect(onMfa) { if (onMfa) onExpectExternal() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onAppStopped(SystemClock.elapsedRealtime()) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onAppStarted(SystemClock.elapsedRealtime()) }

    // No Desbloqueio, "Voltar" sai do app (sem handler); nas etapas internas volta ao início.
    BackHandler(enabled = step is UnlockStep.Mfa || step is UnlockStep.ServerChanged || step is UnlockStep.Unreachable) {
        viewModel.onBack()
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        when (step) {
            is UnlockStep.Mfa -> {
                StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)
                MfaScreen(
                    code = state.mfaCode,
                    error = state.error,
                    loading = state.loading,
                    canConfirm = state.canConfirmMfa,
                    onCodeChange = viewModel::onMfaCodeChange,
                    onConfirm = viewModel::onConfirmMfa,
                    onCancel = viewModel::onBack,
                )
            }
            is UnlockStep.ServerChanged -> {
                StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)
                ServerChangedScreen(
                    stored = step.stored,
                    received = step.received,
                    onSignOut = { confirmWipe = true },
                    onBack = viewModel::onBack,
                )
            }
            UnlockStep.Unreachable -> {
                StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)
                UnreachableScreen(loading = state.loading, onRetry = viewModel::onRetry, onBack = viewModel::onBack)
            }
            UnlockStep.Idle, is UnlockStep.Done, is UnlockStep.VaultGone -> UnlockScreen(
                state = state,
                onBiometric = viewModel::onBiometric,
                onUsePassphrase = viewModel::onUsePassphrase,
                onSubmitPassphrase = viewModel::onSubmitPassphrase,
                onRetry = viewModel::onRetry,
                onDismissError = viewModel::onBack,
                onSignOut = { confirmWipe = true },
            )
        }
    }

    if (confirmWipe) {
        WipeDialog(
            onConfirm = {
                confirmWipe = false
                onSignOut()
            },
            onDismiss = { confirmWipe = false },
        )
    }
}

/** Tela de Desbloqueio: marca no topo azul-marinho e cartão com a conta guardada. */
@Composable
fun UnlockScreen(
    state: UnlockUiState,
    onBiometric: () -> Unit,
    onUsePassphrase: () -> Unit,
    onSubmitPassphrase: (CharArray) -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PassGestorTheme.colors
    StatusBarIcons(lightIcons = true)
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(colors.navy),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            BrandHeader()
            Surface(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                UnlockSheet(
                    state = state,
                    onBiometric = onBiometric,
                    onUsePassphrase = onUsePassphrase,
                    onSubmitPassphrase = onSubmitPassphrase,
                    onRetry = onRetry,
                    onDismissError = onDismissError,
                    onSignOut = onSignOut,
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                )
            }
        }
    }
}

@Composable
private fun BrandHeader() {
    val colors = PassGestorTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(top = 64.dp, bottom = 48.dp, start = 16.dp, end = 16.dp),
    ) {
        AppLogo()
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = colors.onNavy,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.unlock_tagline),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onNavyMuted,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun UnlockSheet(
    state: UnlockUiState,
    onBiometric: () -> Unit,
    onUsePassphrase: () -> Unit,
    onSubmitPassphrase: (CharArray) -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        state.notice?.let { notice ->
            MessageCard(
                text = stringResource(
                    when (notice) {
                        UnlockNotice.SESSION_EXPIRED -> R.string.unlock_session_expired
                        UnlockNotice.TOO_MANY_ATTEMPTS -> R.string.unlock_too_many
                    },
                ),
                tone = if (notice == UnlockNotice.SESSION_EXPIRED) MessageTone.ERROR else MessageTone.INFO,
            )
            Spacer(Modifier.height(12.dp))
        }

        AccountCard(state.account)
        Spacer(Modifier.height(16.dp))

        state.error?.let { error ->
            ErrorCard(error, state.viaPassphrase, onRetry, onDismissError, onSignOut)
            Spacer(Modifier.height(12.dp))
        }
        if (state.vaultError) {
            MessageCard(text = stringResource(R.string.unlock_vault_error)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CardAction(stringResource(R.string.unlock_use_passphrase), onUsePassphrase)
                    CardAction(stringResource(R.string.unlock_wipe), onSignOut)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (state.passphraseMode) {
            PassphraseEntry(loading = state.loading, onSubmit = onSubmitPassphrase)
            Spacer(Modifier.height(12.dp))
            if (state.biometricAvailable) {
                SecondaryButton(
                    text = stringResource(R.string.unlock_biometric),
                    onClick = onBiometric,
                    enabled = state.canUseBiometric,
                )
            }
        } else {
            AccentButton(
                text = stringResource(R.string.unlock_biometric),
                onClick = onBiometric,
                enabled = state.biometricAvailable,
                loading = state.loading,
            )
            Spacer(Modifier.height(12.dp))
            SecondaryButton(
                text = stringResource(R.string.unlock_use_passphrase),
                onClick = onUsePassphrase,
                enabled = !state.loading,
            )
        }
        if (!state.biometricAvailable && state.account != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.unlock_no_biometric),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(28.dp))
        CreditsFooter()
    }
}

/** Servidor guardado e a conta (iniciais, nome, e-mail). */
@Composable
private fun AccountCard(account: StoredAccount?) {
    val colors = PassGestorTheme.colors
    val host = account?.let { LoginViewModel.hostOf(it.serverUrl) }.orEmpty()
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, colors.line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(R.string.unlock_server_label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = host,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        val name = account?.displayName?.takeIf { it.isNotBlank() }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.avatarContainer),
        ) {
            Text(
                text = initialsOf(name ?: account?.email.orEmpty()),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.onAvatarContainer,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = name ?: stringResource(R.string.unlock_account_unnamed),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            account?.email?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Iniciais para o avatar ("Ana Souza" → "AS"; e-mail → primeira letra). */
fun initialsOf(nameOrEmail: String): String {
    val base = nameOrEmail.substringBefore('@').trim()
    val parts = base.split(' ', '.', '_', '-').filter { it.isNotBlank() }
    val letters = when {
        parts.size >= 2 -> "${parts.first().first()}${parts.last().first()}"
        parts.size == 1 -> parts.first().take(1)
        else -> "?"
    }
    return letters.uppercase()
}

@Composable
private fun ErrorCard(
    error: UiError,
    viaPassphrase: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onSignOut: () -> Unit,
) {
    val text = when {
        error.kind == ErrorKind.BAD_KEY && viaPassphrase -> stringResource(R.string.unlock_bad_passphrase)
        error.kind == ErrorKind.AUTH_REFUSED -> stringResource(R.string.unlock_auth_refused)
        error.kind == ErrorKind.NOT_ADMIN -> stringResource(R.string.unlock_not_admin)
        else -> error.message()
    }
    val title = if (error.kind == ErrorKind.CERTIFICATE) stringResource(R.string.error_title_security) else null
    MessageCard(text = text, title = title) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            when (error.kind) {
                ErrorKind.BAD_KEY -> if (!viaPassphrase) CardAction(stringResource(R.string.unlock_wipe), onSignOut)
                ErrorKind.AUTH_REFUSED -> {
                    CardAction(stringResource(R.string.action_retry), onRetry)
                    CardAction(stringResource(R.string.unlock_wipe), onSignOut)
                }
                ErrorKind.NOT_ADMIN -> {
                    CardAction(stringResource(R.string.unlock_wipe), onSignOut)
                    CardAction(stringResource(R.string.action_back), onDismiss)
                }
                // Certificado inválido: nunca há opção de ignorar; só tentar de novo depois.
                else -> CardAction(stringResource(R.string.action_retry), onRetry)
            }
        }
    }
}

@Composable
private fun CardAction(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** Campo de passphrase com olho; o texto vai ao ViewModel como CharArray e o campo é limpo. */
@Composable
private fun PassphraseEntry(loading: Boolean, onSubmit: (CharArray) -> Unit) {
    // Sem rememberSaveable: nada vai para o Bundle.
    val field = remember { TextFieldState() }
    var visible by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { visible = false }
    val canSubmit = field.text.isNotEmpty() && !loading
    val submit = {
        if (field.text.isNotEmpty() && !loading) {
            val text = field.text
            val chars = CharArray(text.length) { text[it] }
            field.clearText()
            visible = false
            onSubmit(chars)
        }
    }
    FieldLabel(stringResource(R.string.setup_passphrase_label))
    OutlinedSecureTextField(
        state = field,
        enabled = !loading,
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) EyeIcons.Hide else EyeIcons.Show,
                    contentDescription = stringResource(
                        if (visible) R.string.setup_passphrase_hide else R.string.setup_passphrase_show,
                    ),
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
            autoCorrectEnabled = false,
        ),
        onKeyboardAction = { submit() },
        shape = MaterialTheme.shapes.medium,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    PrimaryButton(stringResource(R.string.unlock_enter), submit, enabled = canSubmit, loading = loading)
}

/** Botão com a cor de destaque ("Entrar com biometria"). */
@Composable
private fun AccentButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    loading: Boolean,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(
            containerColor = PassGestorTheme.colors.brand,
            contentColor = PassGestorTheme.colors.onBrand,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

/** Alerta: a impressão digital do servidor não é a guardada. Sem opção de aceitar. */
@Composable
fun ServerChangedScreen(
    stored: String,
    received: String,
    onSignOut: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 24.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        ScreenTitle(stringResource(R.string.server_changed_title), null)
        Spacer(Modifier.height(12.dp))
        MessageCard(
            text = stringResource(R.string.server_changed_text),
            title = stringResource(R.string.error_title_security),
        )
        Spacer(Modifier.height(16.dp))
        FingerprintBox(stringResource(R.string.server_changed_stored), stored)
        Spacer(Modifier.height(12.dp))
        FingerprintBox(stringResource(R.string.server_changed_received), received)
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onSignOut,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp),
        ) {
            Text(stringResource(R.string.unlock_wipe), style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.height(12.dp))
        SecondaryButton(stringResource(R.string.action_back), onBack)
    }
}

@Composable
private fun FingerprintBox(label: String, fingerprint: String) {
    val lines = remember(fingerprint) {
        formatFingerprint(fingerprint).split(' ').chunked(5).joinToString("\n") { it.joinToString(" ") }
    }
    FieldLabel(label)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, PassGestorTheme.colors.line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = lines,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                lineHeight = 24.sp,
                letterSpacing = 0.5.sp,
            ),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp, horizontal = 8.dp),
        )
    }
}

/** Confirmação de "Sair e apagar chave" (F2-16), com o aviso do registro de chamadas. */
@Composable
fun WipeDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unlock_wipe_title)) },
        text = { Text(stringResource(R.string.unlock_wipe_text)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.unlock_wipe_confirm), fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}

/** Tela neutra (lendo o cofre, saindo): nada de dados. */
@Composable
fun BusyScreen(modifier: Modifier = Modifier) {
    StatusBarIcons(lightIcons = MaterialTheme.colorScheme.background.luminance() < 0.5f)
    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
    }
}

// ---- Previews (dados falsos) ----

private val PreviewAccount = StoredAccount(
    serverUrl = "https://pass.example.com",
    fingerprint = "0123456789ABCDEF0123456789ABCDEF01234567",
    keyFileName = "ana.souza-private.asc",
    displayName = "Ana Souza",
    email = "ana.souza@example.com",
)

@ThemePreviews
@Composable
private fun UnlockPreview() = PassGestorTheme {
    UnlockScreen(
        state = UnlockUiState(account = PreviewAccount, biometricAvailable = true),
        onBiometric = {}, onUsePassphrase = {}, onSubmitPassphrase = {}, onRetry = {},
        onDismissError = {}, onSignOut = {},
    )
}

@ThemePreviews
@Composable
private fun UnlockPassphrasePreview() = PassGestorTheme {
    UnlockScreen(
        state = UnlockUiState(
            account = PreviewAccount,
            biometricAvailable = true,
            passphraseMode = true,
            notice = UnlockNotice.TOO_MANY_ATTEMPTS,
            error = UiError(ErrorKind.BAD_KEY),
            viaPassphrase = true,
        ),
        onBiometric = {}, onUsePassphrase = {}, onSubmitPassphrase = {}, onRetry = {},
        onDismissError = {}, onSignOut = {},
    )
}

@ThemePreviews
@Composable
private fun UnlockNoBiometricPreview() = PassGestorTheme {
    UnlockScreen(
        state = UnlockUiState(
            account = PreviewAccount.copy(displayName = null),
            biometricAvailable = false,
            passphraseMode = true,
            error = UiError(ErrorKind.NOT_ADMIN),
        ),
        onBiometric = {}, onUsePassphrase = {}, onSubmitPassphrase = {}, onRetry = {},
        onDismissError = {}, onSignOut = {},
    )
}

@ThemePreviews
@Composable
private fun ServerChangedPreview() = PassGestorTheme {
    Surface(color = MaterialTheme.colorScheme.background) {
        ServerChangedScreen(
            stored = "0123456789ABCDEF0123456789ABCDEF01234567",
            received = "FEDCBA9876543210FEDCBA9876543210FEDCBA98",
            onSignOut = {}, onBack = {},
        )
    }
}

@ThemePreviews
@Composable
private fun WipeDialogPreview() = PassGestorTheme {
    WipeDialog(onConfirm = {}, onDismiss = {})
}
