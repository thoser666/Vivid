package com.vivid.core.remote

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val ALLOWED = "allowed"
private const val INPUT_SCHEMA = "inputSchema"

enum class AgentPermission { READ, CONFIGURE, LIVE, OBS, CREDENTIALS, DIAGNOSTICS, PREVIEW }

class AgentFailure(val reason: String, val code: Int = -32000) : RuntimeException(reason)

class AgentParameters(val values: JsonObject, val permissions: Set<AgentPermission>) {
    fun requirePermission(permission: AgentPermission) {
        if (permission !in permissions) throw AgentFailure("FORBIDDEN")
    }

    fun string(name: String): String = optionalString(name) ?: invalid(name)
    fun optionalString(name: String): String? =
        values[name]?.let { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: invalid(name) }

    fun nullableString(name: String): String? =
        if (values[name] === JsonNull) null else string(name)

    fun boolean(name: String): Boolean = primitive(name).booleanOrNull ?: invalid(name)
    fun int(name: String): Int = primitive(name).intOrNull ?: invalid(name)
    fun long(name: String): Long = primitive(name).longOrNull ?: invalid(name)
    fun float(name: String): Float =
        primitive(name).floatOrNull?.takeIf(Float::isFinite) ?: invalid(name)

    fun obj(name: String): JsonObject = values[name] as? JsonObject ?: invalid(name)
    fun array(name: String): JsonArray = values[name] as? JsonArray ?: invalid(name)

    private fun primitive(name: String): JsonPrimitive =
        (values[name] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString) ?: invalid(name)

    private fun invalid(name: String): Nothing = throw AgentFailure("INVALID_" + name, -32602)
}

data class AgentMethod(
    val permission: AgentPermission,
    val fields: JsonObject,
    val optionalFields: Set<String> = emptySet(),
    val action: suspend (AgentParameters) -> JsonElement,
)

interface AgentOperations {
    val methods: Map<String, AgentMethod>
    fun state(permissions: Set<AgentPermission>): Flow<JsonObject>

    fun capabilities(permissions: Set<AgentPermission>): JsonObject = buildJsonObject {
        put("version", 1)
        put("permissions", JsonArray(permissions.sortedBy { it.ordinal }.map { JsonPrimitive(it.name) }))
        put(
            "methods",
            buildJsonObject {
                val emptyInput = controlInputSchema(JsonObject(emptyMap()), emptySet())
                put(
                    "capabilities.get",
                    buildJsonObject {
                        put(ALLOWED, true)
                        put(INPUT_SCHEMA, emptyInput)
                    },
                )
                put(
                    "events.subscribe",
                    buildJsonObject {
                        put("permission", AgentPermission.READ.name)
                        put(ALLOWED, AgentPermission.READ in permissions)
                        put(INPUT_SCHEMA, emptyInput)
                    },
                )
                for ((name, method) in methods) {
                    put(
                        name,
                        buildJsonObject {
                            put("permission", method.permission.name)
                            put(ALLOWED, method.permission in permissions)
                            put("params", method.fields)
                            put(INPUT_SCHEMA, controlInputSchema(method.fields, method.optionalFields))
                        },
                    )
                }
            },
        )
    }
}
