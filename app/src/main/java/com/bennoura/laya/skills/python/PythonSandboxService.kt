package com.bennoura.laya.skills.python

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.Executors

internal object PythonSandboxProtocol {
    const val GET_PID = 1
    const val READY = 2
    const val EXECUTE = 3
    const val RESULT = 4
    const val KEY_CODE = "code"
    const val KEY_OUTPUT = "output"
}

/**
 * Chaquopy lives in a dedicated app process so a timed-out execution can be
 * terminated without killing the UI or the local LLM process.
 *
 * This process shares the app UID. Network APIs are denied by the Python
 * runtime guard, but this is not an OS-level network isolation boundary.
 */
class PythonSandboxService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private var startupFailure: Throwable? = null
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        if (!Python.isStarted()) {
            runCatching { Python.start(AndroidPlatform(this)) }
                .onFailure { startupFailure = it }
        }
        messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                PythonSandboxProtocol.GET_PID -> {
                    message.replyTo?.send(
                        Message.obtain(null, PythonSandboxProtocol.READY).apply {
                            arg1 = Process.myPid()
                        }
                    )
                    true
                }
                PythonSandboxProtocol.EXECUTE -> {
                    val replyTo = message.replyTo ?: return@Handler true
                    val source = message.data?.getString(PythonSandboxProtocol.KEY_CODE).orEmpty()
                    executor.execute {
                        val output = runCatching {
                            startupFailure?.let { throw IllegalStateException("CPython indisponible", it) }
                            Python.getInstance()
                                .getModule("laya_sandbox")
                                .callAttr("execute", source, 4_000)
                                .toString()
                        }.getOrElse { error ->
                            "Erreur Python : ${error.message ?: error.javaClass.simpleName}"
                        }
                        runCatching {
                            replyTo.send(
                                Message.obtain(null, PythonSandboxProtocol.RESULT).apply {
                                    data = Bundle().apply {
                                        putString(PythonSandboxProtocol.KEY_OUTPUT, output.take(4_000))
                                    }
                                }
                            )
                        }
                    }
                    true
                }
                else -> false
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
