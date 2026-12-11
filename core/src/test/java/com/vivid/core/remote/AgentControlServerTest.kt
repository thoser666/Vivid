package com.vivid.core.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@Timeout(30)
class AgentControlServerTest {
    @Test
    fun advertisedInputsUseJsonSchemaAndRetainLegacyFields() {
        val fields = buildJsonObject {
            put("id", "string|null")
            put("expectedRevision", "revision")
            put("changes", buildJsonObject {
                put("fields", JsonArray(listOf(JsonPrimitive("streamKey"), JsonPrimitive("videoFps"))))
                put("writeOnly", JsonArray(listOf(JsonPrimitive("streamKey"))))
                put("videoFps", JsonArray(listOf(JsonPrimitive(30), JsonPrimitive(60))))
            })
        }
        val action = AgentMethod(AgentPermission.CONFIGURE, fields, optionalFields = setOf("id")) { JsonPrimitive(true) }
        val catalog = object : AgentOperations {
            override val methods = mapOf("profiles.save" to action)
            override fun state(permissions: Set<AgentPermission>) = MutableStateFlow(JsonObject(emptyMap()))
        }.capabilities(setOf(AgentPermission.READ))
        val tool = catalog.getValue("methods").jsonObject.getValue("profiles.save").jsonObject
        assertEquals(JsonPrimitive(false), tool["allowed"])
        assertEquals(fields, tool["params"])
        val schema = tool.getValue("inputSchema").jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("expectedRevision"), JsonPrimitive("changes"))), schema["required"])
        val props = schema.getValue("properties").jsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null"))), props.getValue("id").jsonObject["type"])
        val profile = props.getValue("changes").jsonObject.getValue("properties").jsonObject
        assertEquals(JsonPrimitive(true), profile.getValue("streamKey").jsonObject["writeOnly"])
        assertEquals(JsonArray(listOf(JsonPrimitive(30), JsonPrimitive(60))), profile.getValue("videoFps").jsonObject["enum"])
    }

    @Test
    fun managedSessionsReuseTheirOwnGrantAndLeaveManualPairingAlone() {
        val server = AgentControlServer { Stub() }
        val read = setOf(AgentPermission.READ)
        val live = read + AgentPermission.LIVE
        runTest(timeout = 20.seconds) {
            try {
                server.start(read)
                val manual = requireNotNull(server.connection.value)
                assertNull(server.openManagedSession(live, previous = null))
                assertFalse(server.closeManagedSession(previous = null))
                assertSame(manual, server.connection.value)
                server.stop()

                val first = requireNotNull(server.openManagedSession(read, previous = null))
                assertSame(first, server.openManagedSession(read, previous = first))
                val next = requireNotNull(server.openManagedSession(live, previous = first))
                assertNotEquals(first.token, next.token)
                assertFalse(server.closeManagedSession(previous = first))
                Socket(next.port, next.token).use {
                    assertNotNull(it.call("counter.add")["result"])
                    assertTrue(server.closeManagedSession(previous = next))
                    it.closed.get(5, SECONDS)
                }
                assertNull(server.connection.value)
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun localStopInvalidatesTheManagedResumptionGrant() {
        val server = AgentControlServer { Stub() }
        val permissions = setOf(AgentPermission.READ)
        runTest(timeout = 20.seconds) {
            var valid = true
            val first = server.openManagedSession(permissions, previous = null,
                mayOpen = { valid }, onRevoke = { valid = false })
            try {
                assertNotNull(first)
                server.stop()
                assertFalse(valid)
                assertNull(server.openManagedSession(permissions, previous = first, mayOpen = { valid }))
                assertNull(server.connection.value)
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun upgradeRequiresAuthorizationAndRejectsOrigin() {
        val server = AgentControlServer { Stub() }
        runTest(timeout = 20.seconds) {
            server.start(setOf(AgentPermission.READ))
            try {
                val connection = requireNotNull(server.connection.value)
                for ((token, origin) in listOf(
                    null to null, "wrong" to null, connection.token to "https://example.org",
                )) {
                    val error = assertThrows(ExecutionException::class.java) {
                        Socket(connection.port, token, origin)
                    }.cause as WebSocketHandshakeException
                    assertEquals(401, error.response.statusCode())
                }
                Socket(connection.port, connection.token).use {
                    assertNotNull(it.call("capabilities.get")["result"])
                    val denied = it.call("counter.add")["error"]!!.jsonObject
                    assertEquals(JsonPrimitive("FORBIDDEN"), denied["message"])
                }
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun invalidRequestsReturnProtocolErrorsAndKeepTheConnectionUsable() {
        val server = AgentControlServer { Stub() }
        runTest(timeout = 20.seconds) {
            server.start(setOf(AgentPermission.READ))
            try {
                val connection = requireNotNull(server.connection.value)
                Socket(connection.port, connection.token).use { socket ->
                    val malformed = socket.exchange("{")
                    assertEquals(JsonNull, malformed["id"])
                    assertEquals(JsonPrimitive(-32700), malformed.getValue("error").jsonObject["code"])

                    val invalidCall = socket.exchange("""{"jsonrpc":"2.0","id":true,"method":"capabilities.get"}""")
                    assertEquals(JsonNull, invalidCall["id"])
                    assertEquals(JsonPrimitive(-32600), invalidCall.getValue("error").jsonObject["code"])

                    val invalidParams = socket.exchange("""{"jsonrpc":"2.0","id":"p1","method":"capabilities.get","params":[]}""")
                    assertEquals(JsonPrimitive("p1"), invalidParams["id"])
                    assertEquals(JsonPrimitive(-32602), invalidParams.getValue("error").jsonObject["code"])
                    assertNotNull(socket.call("capabilities.get")["result"])
                }
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun subscriptionAndDeduplicationSurviveReconnectUntilRevocation() {
        val service = Stub()
        val server = AgentControlServer { service }
        runTest(timeout = 20.seconds) {
            server.start(setOf(AgentPermission.LIVE, AgentPermission.READ))
            try {
                val active = requireNotNull(server.connection.value)
                val params = buildJsonObject { put("operationId", "unique") }
                Socket(active.port, active.token).use {
                    assertEquals(JsonPrimitive(0), it.call("events.subscribe")["result"]!!.jsonObject["sequence"])
                    it.call("counter.add", params)
                    val change = it.receiveEvent()
                    assertEquals(JsonPrimitive(1), change["params"]!!.jsonObject["sequence"])
                }
                Socket(active.port, active.token).use {
                    assertEquals(JsonPrimitive(1), it.call("counter.add", params)["result"])
                    assertEquals(1, service.counter.get())
                    val reused = it.call("counter.add", JsonObject(params + ("other" to JsonPrimitive(true))))
                    assertEquals(JsonPrimitive("OPERATION_ID_REUSED"), reused["error"]!!.jsonObject["message"])
                    server.stop()
                    it.closed.get(5, SECONDS)
                }
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun expiryClosesExistingConnectionsAndRetractsPairing() {
        val server = AgentControlServer { Stub() }
        runTest(timeout = 20.seconds) {
            server.startSession(setOf(AgentPermission.READ), lifetimeMillis = 5_000)
            try {
                val active = requireNotNull(server.connection.value)
                Socket(active.port, active.token).use { socket ->
                    assertNotNull(socket.call("capabilities.get")["result"])
                    socket.closed.get(10, SECONDS)
                }
                assertNull(server.connection.value)
                assertThrows(ExecutionException::class.java) { Socket(active.port, active.token).close() }
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun oversizedResponsesAreRejectedAndOversizedRequestsDoNotDispatch() {
        val service = Stub()
        val server = AgentControlServer { service }
        runTest(timeout = 20.seconds) {
            server.start(setOf(AgentPermission.READ, AgentPermission.LIVE))
            try {
                val active = requireNotNull(server.connection.value)
                Socket(active.port, active.token).use { socket ->
                    val response = socket.call("counter.large")
                    assertEquals(JsonPrimitive("RESPONSE_TOO_LARGE"), response.getValue("error").jsonObject["message"])
                    socket.send("counter.add", buildJsonObject { put("unused", "x".repeat(256 * 1024)) })
                    socket.closed.get(5, SECONDS)
                    assertEquals(0, service.counter.get())
                }
            } finally {
                server.stop()
            }
        }
    }

    private class Stub : AgentOperations {
        val counter = AtomicInteger()
        private val snapshot = MutableStateFlow(buildJsonObject { put("count", 0) })
        override val methods = mapOf(
            "counter.add" to AgentMethod(AgentPermission.LIVE, JsonObject(emptyMap())) {
                val count = counter.incrementAndGet()
                snapshot.value = buildJsonObject { put("count", count) }
                JsonPrimitive(count)
            },
            "counter.large" to AgentMethod(AgentPermission.READ, JsonObject(emptyMap())) {
                JsonPrimitive("x".repeat(256 * 1024))
            },
        )
        override fun state(permissions: Set<AgentPermission>) = snapshot
    }

    private class Socket(port: Int, token: String?, origin: String? = null) : AutoCloseable {
        private val messages = LinkedBlockingQueue<JsonObject>()
        private val events = LinkedBlockingQueue<JsonObject>()
        val closed = java.util.concurrent.CompletableFuture<Unit>()
        private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
        private val socket: WebSocket

        init {
            val builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(3))
            if (token != null) builder.header("Authorization", "Bearer " + token)
            if (origin != null) builder.header("Origin", origin)
            try {
                socket = builder.buildAsync(URI("ws://127.0.0.1:" + port + "/api/v1/ws"), object : WebSocket.Listener {
                    private val text = StringBuilder()
                    override fun onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        text.append(data)
                        if (last) {
                            val message = Json.parseToJsonElement(text.toString()).jsonObject
                            if ("method" in message) events.add(message) else messages.add(message)
                            text.clear()
                        }
                        socket.request(1)
                        return null
                    }

                    override fun onClose(socket: WebSocket, code: Int, reason: String): CompletionStage<*>? {
                        closed.complete(Unit)
                        return null
                    }

                    override fun onError(socket: WebSocket, error: Throwable) { closed.complete(Unit) }
                }).get(5, SECONDS)
            } catch (failure: Exception) {
                client.shutdownNow()
                throw failure
            }
        }

        fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
            send(method, params)
            return requireNotNull(messages.poll(5, SECONDS)) { "No response to " + method }
        }

        fun exchange(text: String): JsonObject {
            socket.sendText(text, true).get(5, SECONDS)
            return requireNotNull(messages.poll(5, SECONDS)) { "No response to request" }
        }

        fun send(method: String, params: JsonObject) {
            val request = buildJsonObject {
                put("jsonrpc", "2.0"); put("id", 1); put("method", method); put("params", params)
            }
            socket.sendText(request.toString(), true).get(5, SECONDS)
        }

        fun receiveEvent(): JsonObject = requireNotNull(events.poll(5, SECONDS))

        override fun close() {
            socket.abort()
            client.shutdownNow()
        }
    }
}
