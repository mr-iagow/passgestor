package app.passgestor

import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.security.SecureWindow
import app.passgestor.ui.PassGestorContent
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.UsersViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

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
        val gateway = (application as PassGestorApp).gateway
        setContent {
            PassGestorTheme {
                val loginViewModel = viewModel { LoginViewModel(gateway) }
                val usersViewModel = viewModel { UsersViewModel(gateway) }
                PassGestorContent(loginViewModel, usersViewModel)
            }
        }
    }

    override fun onDestroy() {
        // Qualquer destruição que não seja troca de configuração (rotação, tema) descarta os
        // ViewModels; a sessão do gateway (singleton) não pode sobreviver a eles.
        if (!isChangingConfigurations) {
            // Encerra a sessão sem segurar a UI; o gateway já descarta tudo da memória na hora.
            val app = application as PassGestorApp
            app.appScope.launch { app.gateway.logout() }
        }
        super.onDestroy()
    }
}
