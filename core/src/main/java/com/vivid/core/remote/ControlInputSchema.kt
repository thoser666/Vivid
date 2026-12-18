package com.vivid.core.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TYPE_STRING = "string"

/** JSON Schema projection of the v1 field inventory, which remains on the wire for existing clients. */
internal fun controlInputSchema(fields: JsonObject, optional: Set<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put(
        "properties",
        buildJsonObject {
            for ((name, field) in fields) put(
                name,
                when (field) {
                    is JsonPrimitive -> controlFieldSchema(field.content)
                    is JsonObject -> controlPatchSchema(field)
                    else -> JsonObject(emptyMap())
                },
            )
        },
    )
    put("required", JsonArray((fields.keys - optional).map(::JsonPrimitive)))
    put("additionalProperties", false)
}

private fun controlFieldSchema(type: String): JsonObject = buildJsonObject {
    when (type) {
        "revision" -> {
            put("type", TYPE_STRING)
            put("description", "Use the revision from the most recent read of this resource.")
        }
        "string[]" -> {
            put("type", "array")
            put("items", buildJsonObject { put("type", TYPE_STRING) })
        }
        "string|null" -> put("type", JsonArray(listOf(JsonPrimitive(TYPE_STRING), JsonPrimitive("null"))))
        else -> put("type", type)
    }
}

private fun controlPatchSchema(fields: JsonObject): JsonObject = buildJsonObject {
    put("type", "object")
    put("additionalProperties", false)
    put("minProperties", 1)
    val names = fields["fields"] as? JsonArray
    put("properties", if (names == null) fields else profilePatchFields(fields, names))
}

private fun profilePatchFields(fields: JsonObject, names: JsonArray): JsonObject = buildJsonObject {
    val writeOnly = fields["writeOnly"] as? JsonArray ?: JsonArray(emptyList())
    for (entry in names) {
        val name = (entry as? JsonPrimitive)?.content ?: continue
        val bounds = fields[name] as? JsonArray
        put(
            name,
            buildJsonObject {
                when {
                    name == "videoFps" && bounds != null -> put("enum", bounds)
                    bounds != null && bounds.size == 2 -> {
                        put("type", "integer")
                        put("minimum", bounds[0])
                        put("maximum", bounds[1])
                    }
                    name.endsWith("Enabled") || name.endsWith("Tls") || name == "encoderAutoFallback" -> put("type", "boolean")
                    else -> put("type", TYPE_STRING)
                }
                if (entry in writeOnly) put("writeOnly", true)
            },
        )
    }
}
