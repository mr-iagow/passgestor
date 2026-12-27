package app.passgestor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import app.passgestor.data.PassboltGateway
import app.passgestor.security.ActivityLog
import app.passgestor.security.BiometricStatus
import app.passgestor.security.CallLog
import app.passgestor.security.Vault
import app.passgestor.ui.login.LoginFlow
import app.passgestor.ui.main.MainDeps
import app.passgestor.ui.main.MainShell
import app.passgestor.ui.main.VaultMetadataKeys
import app.passgestor.ui.theme.AppearanceStore
import app.passgestor.ui.unlock.AccessRoute
import app.passgestor.ui.unlock.AccessViewModel
import app.passgestor.ui.unlock.BusyScreen
import app.passgestor.ui.unlock.UnlockFlow

/**
 * Raiz da interface (CONTRATO 5.4): Setup (primeiro acesso), Desbloqueio ou `MainShell`.
 * Sem pilha de navegação: trocar de rota descarta a tela anterior inteira, então "Voltar"
 * depois do bloqueio nunca mostra dados.
 *
 * @param onExpectExternal antes de sair do app de propósito sem sessão (seletor da chave, MFA).
 * @param onExpectExternalInSession antes do seletor do CSV da Atividade, com sessão aberta
 *   (tolerância curta; ver MainActivity). Caminho separado de [onExpectExternal] de propósito.
 */
@Composable
fun PassGestorContent(
    access: AccessViewModel,
    gateway: PassboltGateway,
    callLog: CallLog,
    activityLog: ActivityLog,
    clipboard: app.passgestor.security.SecureClipboard,
    vault: Vault,
    appearance: AppearanceStore,
    onExpectExternal: () -> Unit,
    onExpectExternalInSession: () -> Unit = {},
) {
    // Sem lifecycle: a rota muda mesmo com o app em segundo plano (bloqueio no ON_STOP), e a
    // primeira tela na volta já é a nova, nunca a área logada.
    val route by access.route.collectAsState()
    when (val r = route) {
        AccessRoute.Busy -> BusyScreen()
        AccessRoute.Setup -> LoginFlow(access.login, onExpectExternal = onExpectExternal)
        AccessRoute.Unlock -> UnlockFlow(access.unlock, onSignOut = access::onSignOut, onExpectExternal = onExpectExternal)
        is AccessRoute.Main -> key(r.sessionId) {
            val deps = remember(r) {
                MainDeps(
                    gateway = gateway,
                    callLog = callLog,
                    activityLog = activityLog,
                    clipboard = clipboard,
                    // F3-08 item 4: só com conta guardada e biometria forte disponível.
                    canConfirmWrites = r.saved && vault.biometricStatus() == BiometricStatus.AVAILABLE,
                    confirmWrites = vault::confirmWrites,
                    account = r.account,
                    appearance = appearance,
                    autoLockMinutes = AUTO_LOCK_MINUTES,
                    sessionId = r.sessionId,
                    // F5-17: impressão confiada da chave de metadados (cofre).
                    metadataKeyVault = VaultMetadataKeys(vault),
                )
            }
            MainShell(
                deps = deps,
                onLockNow = access::onLockNow,
                onSessionExpired = access::onSessionExpired,
                onSignOut = access::onSignOut,
                onExpectExternal = onExpectExternalInSession,
            )
        }
    }
}

/** Bloqueio por inatividade fixo na Fase 2 (AutoLock.DEFAULT_TIMEOUT_MILLIS). */
private const val AUTO_LOCK_MINUTES = 2
