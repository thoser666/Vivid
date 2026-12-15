package com.vivid.core.remote

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.vivid.core.log.LogStore
import com.vivid.core.network.canConnectNow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import timber.log.Timber

/**
 * Regression for Sentry VIVID-63 (#525): the port probe can pass and a foreign
 * owner can take the chosen port before Ktor's CIO engine binds it. The engine
 * coroutine then fails with BindException. Before #525 the exception escaped
 * the engine scope to the uncaught handler (reported as a non-fatal Sentry
 * event) and, depending on timing, escaped start() instead of falling back.
 *
 * The token store is the synchronous seam between probe and engine start:
 * `start()` probes the port, then calls `tokenStore.getOrCreateToken()`. A
 * DataStore whose first collection binds the preferred port reproduces the
 * race deterministically without a production test hook.
 */
class RemoteControlServerBindRaceTest {

    private class FakeControl : StreamControl {
        override val status = MutableStateFlow(RemoteStreamStatus.IDLE)
        override suspend fun start() {
            status.value = RemoteStreamStatus.STREAMING
        }

        override fun stop() {
            status.value = RemoteStreamStatus.IDLE
        }
    }

    private class CollidingPortDataStore(
        private val onFirstCollection: () -> Unit,
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        private val fired = AtomicBoolean(false)

        override val data: Flow<Preferences> = flow {
            if (fired.compareAndSet(false, true)) onFirstCollection()
            emitAll(state)
        }

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = lock.withLock {
            transform(state.value).also { state.value = it }
        }
    }

    @TempDir
    lateinit var tempDir: File

    private fun coldRangePort(): Int {
        repeat(50) {
            val candidate = 24000 + (0..7999).random()
            try {
                ServerSocket().use { it.bind(InetSocketAddress("0.0.0.0", candidate)) }
                return candidate
            } catch (_: Exception) {
                // belegt -> naechsten Kandidaten
            }
        }
        return ServerSocket(0).use { it.localPort }
    }

    @Test
    fun `port taken between probe and bind falls back without uncaught exception or error log`() = runBlocking {
        val preferred = coldRangePort()
        val holder = AtomicReference<ServerSocket?>()
        val store = CollidingPortDataStore {
            val socket = ServerSocket()
            socket.bind(InetSocketAddress("0.0.0.0", preferred))
            holder.set(socket)
        }
        val server = RemoteControlServer(
            streamControl = FakeControl(),
            tokenStore = RemoteControlTokenStore(store),
            logStore = LogStore(File(tempDir, "logs-${System.nanoTime()}")),
        )
        server.preferredPort = preferred

        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previousUncaught = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, throwable -> uncaught.add(throwable) }

        val errorLogs = CopyOnWriteArrayList<String>()
        val recordingTree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority >= 6) errorLogs.add(message + (t?.let { ": ${it.javaClass.name}" } ?: ""))
            }
        }
        Timber.plant(recordingTree)

        try {
            server.start()

            assertTrue(server.isRunning, "start() muss auf den freien Fallback-Port ausweichen")
            assertNotEquals(preferred, server.activePort.value)
            assertTrue(
                canConnectNow(server.activePort.value),
                "Fallback-Port ${server.activePort.value} muss nach start() lauschen",
            )
            delay(200)
            assertTrue(
                uncaught.isEmpty(),
                "Der Bind-Race darf nicht im Uncaught-Handler landen: $uncaught",
            )
            assertTrue(
                errorLogs.none { it.contains("Web remote control") },
                "Der erwartete Bind-Race darf nicht als ERROR geloggt werden: $errorLogs",
            )
        } finally {
            Timber.uproot(recordingTree)
            Thread.setDefaultUncaughtExceptionHandler(previousUncaught)
            server.stop()
            holder.get()?.close()
        }
    }
}
