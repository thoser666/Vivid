package com.vivid.core.remote

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

class AgentConnection(val port: Int, val token: String, val permissions: Set<AgentPermission>)

@Singleton
class AgentControlServer @Inject constructor(private val operations: Provider<AgentOperations>) {
    private val lifecycle = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _connection = MutableStateFlow<AgentConnection?>(null)
    val connection = _connection.asStateFlow()
    private var listener: EmbeddedServer<*, *>? = null
    private var grant: Grant? = null
    private var expiration: Job? = null
    private var revokeManaged: (() -> Unit)? = null

    suspend fun start(permissions: Set<AgentPermission>) {
        startSession(permissions, SESSION_MILLIS)
    }

    internal suspend fun startSession(permissions: Set<AgentPermission>, lifetimeMillis: Long) = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            revokeManaged?.invoke()
            startLocked(permissions, lifetimeMillis)
        }
    }

    /** A local client may reuse or rotate only the session it opened. */
    suspend fun openManagedSession(
        permissions: Set<AgentPermission>,
        previous: AgentConnection?,
        mayOpen: () -> Boolean = { true },
        onRevoke: () -> Unit = {},
    ): AgentConnection? = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            val current = _connection.value
            if (current != null && current !== previous) return@withLock null
            if (!mayOpen()) return@withLock null
            if (current != null && current.permissions == permissions && grant?.isValid == true) {
                return@withLock current
            }
            startLocked(permissions, SESSION_MILLIS).also { revokeManaged = onRevoke }
        }
    }

    suspend fun closeManagedSession(previous: AgentConnection?, onRevoke: (() -> Unit)? = null): Boolean = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            val current = _connection.value
            if (current != null && current !== previous) return@withLock false
            (onRevoke ?: revokeManaged)?.invoke()
            stopLocked()
            true
        }
    }

    private suspend fun startLocked(permissions: Set<AgentPermission>, lifetimeMillis: Long): AgentConnection {
        stopLocked()
        val active = Grant(permissions.toSet(), lifetimeMillis)
        val server = scope.embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets) { maxFrameSize = MAX_MESSAGE_BYTES.toLong() }
            routing {
                route(PATH) {
                    intercept(ApplicationCallPipeline.Plugins) {
                        val headers = call.request.headers
                        if (headers[HttpHeaders.Origin] != null || !active.authorizes(headers[HttpHeaders.Authorization])) {
                            call.respond(HttpStatusCode.Unauthorized)
                            finish()
                        }
                    }
                    webSocket {
                        val peers = active.peers.incrementAndGet()
                        try {
                            if (peers <= MAX_CLIENTS) serve(active, operations.get())
                        } finally {
                            active.peers.decrementAndGet()
                        }
                    }
                }
            }
        }
        var started = false
        try {
            server.startSuspend(wait = false)
            val port = withTimeout(5_000) { server.engine.resolvedConnectors().single().port }
            check(port > 0)
            grant = active
            listener = server
            val connection = AgentConnection(port, active.token, active.permissions)
            _connection.value = connection
            expiration = scope.launch {
                delay(lifetimeMillis)
                lifecycle.withLock { if (grant === active) stopLocked() }
            }
            started = true
            return connection
        } finally {
            if (!started) withContext(NonCancellable) {
                active.scope.cancel()
                server.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500)
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            revokeManaged?.invoke()
            stopLocked()
        }
    }

    private suspend fun stopLocked() {
        revokeManaged = null
        grant?.scope?.cancel()
        grant = null
        _connection.value = null
        val previous = listener
        listener = null
        previous?.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500)
        expiration?.cancel()
        expiration = null
    }

    private suspend fun DefaultWebSocketServerSession.serve(active: Grant, service: AgentOperations) = coroutineScope {
        var events: Job? = null
        try {
            for (frame in incoming) {
                if (!active.isValid) break
                val text = (frame as? Frame.Text)?.takeIf { it.data.size <= MAX_MESSAGE_BYTES }?.readText() ?: break
                val message = try {
                    Json.parseToJsonElement(text)
                } catch (_: IllegalArgumentException) {
                    send(Frame.Text(error(JsonNull, "PARSE_ERROR", -32700).toString()))
                    continue
                }
                val request = message as? JsonObject
                val id = request?.get("id") as? JsonPrimitive
                val method = (request?.get("method") as? JsonPrimitive)?.takeIf { it.isString }?.content
                val validId = id?.takeUnless { it === JsonNull || !it.isString && it.booleanOrNull != null }
                if (request?.get("jsonrpc") != JsonPrimitive("2.0") || method == null || validId == null) {
                    send(Frame.Text(error(validId ?: JsonNull, "INVALID_REQUEST", -32600).toString()))
                    continue
                }
                val rawParams = request["params"]
                val params = (rawParams as? JsonObject) ?: JsonObject(emptyMap())
                val response = try {
                    if (rawParams != null && rawParams !is JsonObject) throw AgentFailure("INVALID_PARAMS", -32602)
                    val result = when (method) {
                        "capabilities.get" -> service.capabilities(active.permissions)
                        "events.subscribe" -> {
                            if (AgentPermission.READ !in active.permissions) throw AgentFailure("FORBIDDEN")
                            events?.cancel()
                            val snapshots = service.state(active.permissions).buffer(1).produceIn(this)
                            var sequence = 0L
                            val baseline = withTimeout(5_000) { snapshots.receive() }
                            if (!active.isValid) {
                                snapshots.cancel()
                                break
                            }
                            send(Frame.Text(success(validId, sequenced(sequence, baseline)).toString()))
                            events = launch {
                                try {
                                    for (value in snapshots) {
                                        if (!active.isValid) break
                                        send(Frame.Text(buildJsonObject {
                                            put("jsonrpc", "2.0")
                                            put("method", "state.changed")
                                            put("params", sequenced(++sequence, value))
                                        }.toString()))
                                    }
                                } finally {
                                    snapshots.cancel()
                                }
                            }
                            continue
                        }
                        else -> {
                            val operation = service.methods[method] ?: throw AgentFailure("METHOD_NOT_FOUND", -32601)
                            if (operation.permission !in active.permissions) throw AgentFailure("FORBIDDEN")
                            active.execute(method, operation, params)
                        }
                    }
                    success(validId, result)
                } catch (failure: AgentFailure) {
                    error(validId, failure.reason, failure.code)
                } catch (_: IllegalArgumentException) {
                    error(validId, "INVALID_PARAMS", -32602)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error(validId, "OPERATION_FAILED", -32603)
                }
                val packet = response.toString()
                if (active.isValid) send(Frame.Text(if (packet.toByteArray().size <= MAX_MESSAGE_BYTES) packet
                    else error(validId, "RESPONSE_TOO_LARGE", -32000).toString()))
            }
        } finally {
            events?.cancel()
        }
    }

    private class Grant(val permissions: Set<AgentPermission>, lifetimeMillis: Long) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val token = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val peers = AtomicInteger()
        private val deadline = System.nanoTime() + lifetimeMillis * 1_000_000
        private val domains = ConcurrentHashMap<String, Mutex>()
        private val receipts = Mutex()
        private val operations = LinkedHashMap<String, Pair<ByteArray, Deferred<JsonElement>>>()
        val isValid: Boolean get() = scope.coroutineContext[Job]?.isActive == true && System.nanoTime() < deadline

        fun authorizes(header: String?): Boolean = isValid && header?.startsWith("Bearer ") == true &&
            MessageDigest.isEqual(token.toByteArray(), header.removePrefix("Bearer ").toByteArray())

        suspend fun execute(method: String, action: AgentMethod, params: JsonObject): JsonElement {
            val request = AgentParameters(params, permissions)
            val id = request.optionalString("operationId") ?: return invoke(method, action, request)
            if (id.isBlank() || id.length > 128) throw AgentFailure("INVALID_OPERATION_ID", -32602)
            val fingerprint = MessageDigest.getInstance("SHA-256")
                .digest((method + params.toSortedMap().toString()).toByteArray())
            return receipts.withLock {
                operations[id]?.let { (previous, result) ->
                    if (!MessageDigest.isEqual(previous, fingerprint)) throw AgentFailure("OPERATION_ID_REUSED")
                    return@withLock result
                }
                if (operations.size >= MAX_RECEIPTS) {
                    val oldest = operations.entries.first()
                    if (!oldest.value.second.isCompleted) throw AgentFailure("BUSY")
                    operations.remove(oldest.key)
                }
                scope.async { invoke(method, action, request) }.also { operations[id] = fingerprint to it }
            }.await()
        }

        private suspend fun invoke(name: String, method: AgentMethod, params: AgentParameters): JsonElement =
            domains.getOrPut(name.substringBefore('.')) { Mutex() }.withLock {
                if (!isValid) throw AgentFailure("SESSION_EXPIRED")
                method.action(params)
            }
    }

    private companion object {
        const val PATH = "/api/v1/ws"
        const val MAX_MESSAGE_BYTES = 256 * 1024
        const val MAX_CLIENTS = 4
        const val MAX_RECEIPTS = 128
        const val SESSION_MILLIS = 30L * 60 * 1000

        fun success(id: JsonPrimitive, value: JsonElement) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", value)
        }

        fun error(id: JsonPrimitive, message: String, code: Int) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        }

        fun sequenced(sequence: Long, state: JsonObject) = buildJsonObject {
            put("sequence", sequence)
            put("state", state)
        }
    }
}
