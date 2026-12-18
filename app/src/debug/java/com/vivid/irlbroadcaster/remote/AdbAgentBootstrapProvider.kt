package com.vivid.irlbroadcaster.remote

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.vivid.core.coroutines.rethrowCancellation
import com.vivid.core.remote.AgentConnection
import com.vivid.core.remote.AgentControlServer
import com.vivid.core.remote.AgentPermission
import com.vivid.irlbroadcaster.CrashSafeModeState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Runs in debug builds. An authorized ADB shell writes requests via run-as. */
class AdbAgentBootstrapProvider : ContentProvider() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun agentControlServer(): AgentControlServer
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = Channel<String>(Channel.BUFFERED)
    private lateinit var observer: FileObserver
    private lateinit var leaseFile: AtomicFile
    private var owned: AgentConnection? = null

    override fun onCreate(): Boolean {
        val application = context?.applicationContext ?: return false
        // Providers are initialized before Application.onCreate and its safe-mode check.
        Handler(Looper.getMainLooper()).post {
            val directory = File(application.cacheDir, "vivid-agent-adb")
            if (!directory.isDirectory && !directory.mkdirs()) return@post
            leaseFile = AtomicFile(File(application.noBackupFilesDir, "vivid-agent-lease"))
            val server = EntryPointAccessors.fromApplication(application, Dependencies::class.java).agentControlServer()
            startWatching(directory, server)
        }
        return true
    }

    @Suppress("DEPRECATION") // The File constructor is available from API 29.
    private fun startWatching(directory: File, server: AgentControlServer) {
        observer = object : FileObserver(directory.path, MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && REQUEST.matches(path)) pending.trySend(path)
            }
        }
        observer.startWatching()
        scope.launch {
            directory.list().orEmpty().filter(REQUEST::matches).forEach { handle(directory, it, server) }
            for (name in pending) handle(directory, name, server)
        }
    }

    private suspend fun handle(directory: File, name: String, server: AgentControlServer) {
        val request = File(directory, name)
        if (!request.isFile) return
        val cutoff = System.currentTimeMillis() - MAX_AGE_MILLIS
        val response = try {
            if (request.lastModified() < cutoff || request.length() !in 1..MAX_REQUEST_BYTES) {
                errorReply(INVALID_REQUEST)
            } else {
                val data = Json.parseToJsonElement(request.readText()) as? JsonObject
                    ?: throw IllegalArgumentException()
                exchange(data, server)
            }
        } catch (failure: Exception) {
            bootstrapFailure(failure)
        } finally {
            request.delete()
        }
        runCatching {
            directory.listFiles().orEmpty().filter {
                (RESPONSE.matches(it.name) || it.name.endsWith(".tmp")) && it.lastModified() < cutoff
            }.forEach { it.delete() }
            val reply = File(directory, name.replaceFirst("request-", "response-"))
            val temporary = File(directory, reply.name + ".tmp")
            temporary.writeText(response.toString())
            if (!temporary.renameTo(reply)) temporary.delete()
        }
    }

    private fun bootstrapFailure(failure: Exception): JsonObject {
        if (failure !is TimeoutCancellationException) failure.rethrowCancellation()
        return errorReply(if (failure is IllegalArgumentException) INVALID_REQUEST else "BOOTSTRAP_FAILED")
    }

    private suspend fun exchange(data: JsonObject, server: AgentControlServer): JsonObject {
        if (CrashSafeModeState.active) return errorReply("SAFE_MODE")
        return when (val action = (data["action"] as? JsonPrimitive)?.content) {
            "open", "resume" -> openSession(data, server, resuming = action == "resume")
            "close" -> {
                if (!server.closeManagedSession(owned) { clearLease() }) return errorReply("SESSION_IN_USE")
                owned = null
                buildJsonObject { put("revoked", true) }
            }
            else -> errorReply(INVALID_REQUEST)
        }
    }

    private suspend fun openSession(
        data: JsonObject,
        server: AgentControlServer,
        resuming: Boolean,
    ): JsonObject {
        val requested = data["scopes"] as? JsonArray ?: return errorReply(INVALID_REQUEST)
        val permissions = requested.map {
            val name = (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
                ?: throw IllegalArgumentException()
            AgentPermission.valueOf(name)
        }.toSet()
        if (permissions.isEmpty()) return errorReply(INVALID_REQUEST)
        val prefix = permissions.map(AgentPermission::name).sorted().joinToString(",", postfix = ":")
        val lease = if (resuming) {
            val requestedLease = (data["lease"] as? JsonPrimitive)?.content
            val stored = readLease()
            if (stored == null || stored != requestedLease || !stored.startsWith(prefix)) {
                return errorReply("SESSION_REVOKED")
            }
            stored
        } else {
            leaseFor(prefix)
        }
        val connection = server.openManagedSession(
            permissions, owned, mayOpen = { readLease() == lease }, onRevoke = { clearLease(lease) },
        ) ?: return errorReply(if (resuming && readLease() != lease) "SESSION_REVOKED" else "SESSION_IN_USE")
        owned = connection
        return buildJsonObject {
            put("port", connection.port)
            put("token", connection.token)
            put("lease", lease)
        }
    }

    @Synchronized
    private fun readLease(): String? = try {
        leaseFile.readFully().decodeToString()
    } catch (_: FileNotFoundException) {
        null
    }

    @Synchronized
    private fun leaseFor(prefix: String): String {
        readLease()?.takeIf { it.startsWith(prefix) }?.let { return it }
        val lease = prefix + UUID.randomUUID()
        val output = leaseFile.startWrite()
        try {
            output.write(lease.encodeToByteArray())
            leaseFile.finishWrite(output)
        } catch (failure: Exception) {
            leaseFile.failWrite(output)
            throw failure
        }
        return lease
    }

    @Synchronized
    private fun clearLease(expected: String? = null) {
        if (expected == null || readLease() == expected) {
            leaseFile.delete()
            check(readLease() == null)
        }
    }

    private fun errorReply(reason: String) = buildJsonObject { put("error", reason) }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        val REQUEST = Regex("request-[0-9a-f]{32}\\.json")
        val RESPONSE = Regex("response-[0-9a-f]{32}\\.json")
        const val INVALID_REQUEST = "INVALID_REQUEST"
        const val MAX_REQUEST_BYTES = 1_024L
        const val MAX_AGE_MILLIS = 60_000L
    }
}
