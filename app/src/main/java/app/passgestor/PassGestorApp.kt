package app.passgestor

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.passgestor.data.GoPassboltGateway
import app.passgestor.data.PassboltGateway
import app.passgestor.security.AndroidSecureClipboard
import app.passgestor.security.AutoLock
import app.passgestor.security.ActivityLog
import app.passgestor.security.CallLog
import app.passgestor.security.RevealedSecrets
import app.passgestor.security.SecureClipboard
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

    /** Fase 3: ações de escrita feitas neste aparelho (contrato 7.3). */
    val activityLog: ActivityLog by lazy { ActivityLog(this) }

    private val goGateway: GoPassboltGateway by lazy { GoPassboltGateway(callLog = callLog) }
    val gateway: PassboltGateway get() = goGateway

    val vault: Vault by lazy { Vault(this) }

    /** Fase 4: área de transferência sensível (F4-04, contrato 9.3). */
    val clipboard: SecureClipboard get() = androidClipboard

    /** Instância única do processo (a mesma do alarme de limpeza). */
    val androidClipboard: AndroidSecureClipboard by lazy { AndroidSecureClipboard.get(this) }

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
        // Bloqueio (inclusive em segundo plano, sem a tela): segredo revelado sai da memória.
        // A área de transferência não é limpa aqui: espera os 30 s (F4-04 item 3).
        appScope.launch { autoLock.locked.collect { if (it) RevealedSecrets.clearAll() } }
        // Retenção de 90 dias do registro de chamadas e da atividade (F3-05 item 4).
        appScope.launch { runCatching { callLog.purgeExpired() } }
        appScope.launch { runCatching { activityLog.purgeExpired() } }
    }

    /** "Sair e apagar chave": área de transferência (se ainda for do app) e segredo revelado. */
    fun clearSecrets() {
        RevealedSecrets.clearAll()
        clipboard.clearIfOurs()
    }

    /** Apaga a atividade deste aparelho (logoff, F3-05 item 12). */
    suspend fun clearActivityLog() {
        activityLog.clear()
    }

    /** Apaga o registro de chamadas depois das gravações pendentes (logoff). */
    suspend fun clearCallLog() {
        goGateway.awaitCallLog()
        callLog.clear()
    }
}
