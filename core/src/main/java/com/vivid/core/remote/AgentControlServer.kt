package com.vivid.core.remote

import com.vivid.core.coroutines.rethrowCancellation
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

data class AgentConnection(val port: Int, val token: String, val permissions: Set<AgentPermission>) {
    override fun toString() = "AgentConnection(port=$port, permissions=$permissions)"
}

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
            if (!started) {
                withContext(NonCancellable) {
                    active.scope.cancel()
                    server.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500)
                }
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
                val response = handleRequest(text) { request ->
                    if (request.method == "events.subscribe") {
                        events?.cancel()
                        events = subscribeToEvents(this@coroutineScope, active, service, request.id)
                        null // The subscription sends its snapshot before launching notifications.
                    } else {
                        invokeMethod(active, service, request)
                    }
                }
                if (response != null) sendResponse(active, response)
            }
        } finally {
            events?.cancel()
        }
    }

    private data class RpcRequest(val id: JsonPrimitive, val method: String, val params: JsonObject)

    private class RequestRejected(val id: JsonPrimitive, val reason: String, val code: Int) :
        IllegalArgumentException(reason)

    private fun parseRequest(text: String): RpcRequest {
        val parsed = try {
            Json.parseToJsonElement(text)
        } catch (_: IllegalArgumentException) {
            throw RequestRejected(JsonNull, "PARSE_ERROR", -32700)
        }
        val message = parsed as? JsonObject ?: throw RequestRejected(JsonNull, "INVALID_REQUEST", -32600)
        val id = (message["id"] as? JsonPrimitive)?.takeUnless {
            it === JsonNull || !it.isString && it.booleanOrNull != null
        }
        val method = (message["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (message[JSON_RPC] != JsonPrimitive("2.0") || method == null || id == null) {
            throw RequestRejected(id ?: JsonNull, "INVALID_REQUEST", -32600)
        }
        val params = when (val value = message["params"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> throw RequestRejected(id, "INVALID_PARAMS", -32602)
        }
        return RpcRequest(id, method, params)
    }

    private suspend fun handleRequest(text: String, execute: suspend (RpcRequest) -> JsonElement?): JsonObject? {
        val request = try {
            parseRequest(text)
        } catch (failure: RequestRejected) {
            return error(failure.id, failure.reason, failure.code)
        }
        return try {
            execute(request)?.let { success(request.id, it) }
        } catch (failure: Exception) {
            operationError(request.id, failure)
        }
    }

    private fun operationError(id: JsonPrimitive, failure: Exception): JsonObject {
        failure.rethrowCancellation()
        return when (failure) {
            is AgentFailure -> error(id, failure.reason, failure.code)
            is IllegalArgumentException -> error(id, "INVALID_PARAMS", -32602)
            else -> error(id, "OPERATION_FAILED", -32603)
        }
    }

    private suspend fun invokeMethod(active: Grant, service: AgentOperations, request: RpcRequest): JsonElement {
        if (request.method == "capabilities.get") return service.capabilities(active.permissions)
        val operation = service.methods[request.method] ?: throw AgentFailure("METHOD_NOT_FOUND", -32601)
        if (operation.permission !in active.permissions) throw AgentFailure("FORBIDDEN")
        return active.execute(request.method, operation, request.params)
    }

    private suspend fun DefaultWebSocketServerSession.subscribeToEvents(
        connectionScope: CoroutineScope,
        active: Grant,
        service: AgentOperations,
        id: JsonPrimitive,
    ): Job? {
        if (AgentPermission.READ !in active.permissions) throw AgentFailure("FORBIDDEN")
        val snapshots = service.state(active.permissions).buffer(1).produceIn(connectionScope)
        try {
            val baseline = withTimeout(5_000) { snapshots.receive() }
            if (!active.isValid) {
                snapshots.cancel()
                return null
            }
            send(Frame.Text(success(id, sequenced(0, baseline)).toString()))
        } catch (failure: Exception) {
            snapshots.cancel()
            throw failure
        }
        return connectionScope.launch {
            var sequence = 0L
            for (value in snapshots) {
                if (!active.isValid) break
                val notification = buildJsonObject {
                    put(JSON_RPC, "2.0")
                    put("method", "state.changed")
                    put("params", sequenced(++sequence, value))
                }
                send(Frame.Text(notification.toString()))
            }
        }.also { updates -> updates.invokeOnCompletion { snapshots.cancel() } }
    }

    private suspend fun DefaultWebSocketServerSession.sendResponse(active: Grant, response: JsonObject) {
        if (!active.isValid) return
        val packet = response.toString()
        val text = if (packet.toByteArray().size <= MAX_MESSAGE_BYTES) {
            packet
        } else {
            error(response.getValue("id") as JsonPrimitive, "RESPONSE_TOO_LARGE", -32000).toString()
        }
        send(Frame.Text(text))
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
        const val JSON_RPC = "jsonrpc"
        const val PATH = "/api/v1/ws"
        const val MAX_MESSAGE_BYTES = 256 * 1024
        const val MAX_CLIENTS = 4
        const val MAX_RECEIPTS = 128
        const val SESSION_MILLIS = 30L * 60 * 1000

        fun success(id: JsonPrimitive, value: JsonElement) = buildJsonObject {
            put(JSON_RPC, "2.0")
            put("id", id)
            put("result", value)
        }

        fun error(id: JsonPrimitive, message: String, code: Int) = buildJsonObject {
            put(JSON_RPC, "2.0")
            put("id", id)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }

        fun sequenced(sequence: Long, state: JsonObject) = buildJsonObject {
            put("sequence", sequence)
            put("state", state)
        }
    }
}
