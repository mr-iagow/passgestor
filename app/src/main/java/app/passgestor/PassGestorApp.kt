package app.passgestor

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.passgestor.data.GoPassboltGateway
import app.passgestor.data.PassboltGateway
import app.passgestor.security.AutoLock
import app.passgestor.security.CallLog
import app.passgestor.security.Vault
import app.passgestor.ui.theme.AppearanceStore
import app.passgestor.ui.unlock.AndroidKeyVault
import app.passgestor.ui.unlock.ForegroundActivity
import app.passgestor.ui.unlock.KeyVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Objetos únicos do app: gateway (sessão em memória), cofre, bloqueio, registro e aparência. */
class PassGestorApp : Application() {

    /** Escopo para tarefas que sobrevivem à tela, como o logout ao fechar o app. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val callLog: CallLog by lazy { CallLog(this) }

    private val goGateway: GoPassboltGateway by lazy { GoPassboltGateway(callLog = callLog) }
    val gateway: PassboltGateway get() = goGateway

    val vault: Vault by lazy { Vault(this) }

    /** Atividade à frente, para o prompt de biometria do cofre. */
    val foreground = ForegroundActivity()

    val keyVault: KeyVault by lazy { AndroidKeyVault(vault, foreground) }

    /** Começa travado; trava ao ir para segundo plano e após 2 min sem toque. */
    val autoLock = AutoLock()

    val appearance: AppearanceStore by lazy { AppearanceStore(this) }

    override fun onCreate() {
        super.onCreate()
        // Cofre órfão (save interrompido, sem conta) sai antes de a tela decidir Setup × Desbloqueio.
        vault.sweepIncomplete()
        val process = ProcessLifecycleOwner.get()
        autoLock.start(process.lifecycle)
        // Verifica a inatividade só com o app à frente (fora dele o ON_STOP já travou).
        process.lifecycleScope.launch {
            process.repeatOnLifecycle(Lifecycle.State.STARTED) {
                autoLock.launchTicker(this).join()
            }
        }
        // Retenção de 90 dias do registro de chamadas.
        appScope.launch { runCatching { callLog.purgeExpired() } }
    }

    /** Apaga o registro de chamadas depois das gravações pendentes (logoff). */
    suspend fun clearCallLog() {
        goGateway.awaitCallLog()
        callLog.clear()
    }
}
