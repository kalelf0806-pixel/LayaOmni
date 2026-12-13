package com.bennoura.laya.skills.python

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeoutException

@RunWith(AndroidJUnit4::class)
class PythonSandboxRuntimeTest {
    private fun client() = PythonSandboxClient(
        InstrumentationRegistry.getInstrumentation().targetContext
    )

    @Test
    fun executesPythonNumpyAndRejectsNetworkImports() = runBlocking {
        val sandbox = client()
        assertEquals("42", sandbox.execute("print(6 * 7)").trim())
        assertTrue(sandbox.execute("import numpy as np; print(np.array([1, 2, 3]).sum())").lines().any { it.trim() == "6" })
        assertTrue(sandbox.execute("import socket").contains("Accès réseau/système interdit"))
        assertTrue(sandbox.execute("import urllib.request").contains("Accès réseau/système interdit"))
    }

    @Test
    fun timeoutKillsOnlySandboxAndAllowsRestart() = runBlocking {
        val sandbox = client()
        assertEquals("ready", sandbox.execute("print('ready')").trim())
        val startedAt = SystemClock.elapsedRealtime()
        val failure = runCatching { sandbox.execute("while True: pass") }.exceptionOrNull()
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        assertTrue("Expected a timeout, got $failure", failure is TimeoutException)
        assertTrue("Execution exceeded the five-second timeout by too much: $elapsed ms", elapsed < 15_000L)
        assertEquals("7", sandbox.execute("print(3 + 4)").trim())
    }
}
