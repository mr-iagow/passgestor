package app.passgestor

import android.os.Bundle
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.security.SecureWindow
import app.passgestor.ui.PassGestorContent
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.main.SHELL_KEY
import app.passgestor.ui.main.ShellStoreHolder
import app.passgestor.ui.theme.isDark
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.unlock.AccessViewModel
import app.passgestor.ui.unlock.UnlockViewModel
import kotlinx.coroutines.launch

/** `FragmentActivity` porque o `BiometricPrompt` do cofre exige. */
class MainActivity : FragmentActivity() {

    private val app: PassGestorApp get() = application as PassGestorApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecureWindow.apply(this)
        // Autofill (Samsung Pass, Google) fora da janela inteira: não oferece nem salva
        // passphrase e código MFA (seção 18). O campo seguro do Compose sempre se anuncia
        // como senha e não há tipo de conteúdo "não preencher", então a exclusão é na raiz:
        // View.isImportantForAutofill() de toda view filha (inclusive a AndroidComposeView)
        // passa a ser falso e a estrutura enviada ao serviço sai vazia.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        enableEdgeToEdge()
        app.foreground.set(this)
        val app = this.app
        setContent {
            val mode by app.appearance.mode.collectAsStateWithLifecycle()
            val dark = mode.isDark(isSystemInDarkTheme())
            PassGestorTheme(darkTheme = dark) {
                val login = viewModel { LoginViewModel(app.gateway, keyVault = app.keyVault) }
                val unlock = viewModel { UnlockViewModel(app.gateway, app.keyVault) }
                // Store da área logada (do MainShell): limpo assim que a sessão termina, mesmo em
                // segundo plano, quando a composição está pausada e o MainShell ainda não saiu.
                val shellStore: ShellStoreHolder = viewModel(key = SHELL_KEY) { ShellStoreHolder() }
                val access = viewModel {
                    AccessViewModel(
                        gateway = app.gateway,
                        vault = app.keyVault,
                        autoLock = app.autoLock,
                        clearCallLog = app::clearCallLog,
                        login = login,
                        unlock = unlock,
                        onSessionClosed = shellStore::clear,
                    )
                }
                PassGestorContent(
                    access = access,
                    gateway = app.gateway,
                    callLog = app.callLog,
                    appearance = app.appearance,
                    // Só antes do login (seletor de arquivos, MFA): com sessão aberta a tolerância
                    // deixaria a área logada destravada fora do app sem o ticker rodando. As telas
                    // que chamam isto só existem sem sessão; a guarda garante mesmo assim.
                    onExpectExternal = { if (app.autoLock.locked.value) app.autoLock.expectExternal() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.foreground.set(this)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        app.autoLock.onUserInteraction()
    }

    override fun onDestroy() {
        app.foreground.clear(this)
        // Qualquer destruição que não seja troca de configuração (rotação, tema) descarta os
        // ViewModels; a sessão do gateway (singleton) não pode sobreviver a eles.
        if (!isChangingConfigurations) {
            // Encerra a sessão sem segurar a UI; o gateway já descarta tudo da memória na hora.
            val app = this.app
            app.autoLock.lockNow()
            app.appScope.launch { app.gateway.logout() }
        }
        super.onDestroy()
    }
}
