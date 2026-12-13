package com.bennoura.laya.skills.python

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeoutException

class PythonSandboxClient(context: Context) {
    private val appContext = context.applicationContext

    suspend fun execute(source: String): String = withContext(Dispatchers.IO) {
        require(source.isNotBlank()) { "Le script Python est vide." }
        require(source.length <= MAX_SOURCE_CHARS) { "Script trop long (maximum $MAX_SOURCE_CHARS caractères)." }

        val remoteReady = CompletableDeferred<Messenger>()
        val remotePid = CompletableDeferred<Int>()
        val executionResult = CompletableDeferred<String>()
        val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                PythonSandboxProtocol.READY -> remotePid.complete(message.arg1)
                PythonSandboxProtocol.RESULT -> executionResult.complete(
                    message.data?.getString(PythonSandboxProtocol.KEY_OUTPUT).orEmpty()
                )
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                if (binder == null) remoteReady.completeExceptionally(IllegalStateException("Binder Python indisponible."))
                else remoteReady.complete(Messenger(binder))
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                val error = IllegalStateException("Le processus Python s'est arrêté.")
                remoteReady.completeExceptionally(error)
                remotePid.completeExceptionally(error)
                executionResult.completeExceptionally(error)
            }

            override fun onBindingDied(name: ComponentName?) {
                val error = IllegalStateException("La liaison au processus Python a été interrompue.")
                remoteReady.completeExceptionally(error)
                remotePid.completeExceptionally(error)
                executionResult.completeExceptionally(error)
            }

            override fun onNullBinding(name: ComponentName?) {
                remoteReady.completeExceptionally(IllegalStateException("Le service Python n'a fourni aucun Binder."))
            }
        }

        val intent = Intent(appContext, PythonSandboxService::class.java)
        var bound = false
        var pid = -1
        try {
            bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(bound) { "Impossible de démarrer le service Python." }
            val remote = withTimeout(SERVICE_START_TIMEOUT_MS) { remoteReady.await() }
            remote.send(Message.obtain(null, PythonSandboxProtocol.GET_PID).apply { replyTo = replyMessenger })
            pid = withTimeout(SERVICE_START_TIMEOUT_MS) { remotePid.await() }
            remote.send(Message.obtain(null, PythonSandboxProtocol.EXECUTE).apply {
                data = Bundle().apply { putString(PythonSandboxProtocol.KEY_CODE, source) }
                replyTo = replyMessenger
            })
            withTimeout(EXECUTION_TIMEOUT_MS) { executionResult.await() }
        } catch (timeout: TimeoutCancellationException) {
            if (pid > 0) runCatching { Process.killProcess(pid) }
            throw TimeoutException("Exécution Python interrompue après 5 secondes.")
        } catch (error: RemoteException) {
            throw IllegalStateException("Communication avec le bac à sable Python impossible.", error)
        } finally {
            if (bound) runCatching { appContext.unbindService(connection) }
        }
    }

    companion object {
        const val MAX_SOURCE_CHARS = 100_000
        const val MAX_OUTPUT_CHARS = 4_000
        const val EXECUTION_TIMEOUT_MS = 5_000L
        private const val SERVICE_START_TIMEOUT_MS = 20_000L
    }
}
