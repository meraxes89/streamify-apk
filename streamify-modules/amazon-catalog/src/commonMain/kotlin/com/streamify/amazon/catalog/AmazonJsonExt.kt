package com.streamify.amazon.catalog

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Safely extracts text from a [JsonElement] without throwing on non-primitive values.
 * Handles primitives directly, common nested wrapper objects (`URL`, `url`, `text`, `name`,
 * `label`, `value`), and arrays by inspecting the first element.
 */
internal fun JsonElement?.asTextOrNull(): String? = when (this) {
    is JsonPrimitive -> contentOrNull
    is JsonObject ->
        this["URL"]?.asTextOrNull()
            ?: this["url"]?.asTextOrNull()
            ?: this["text"]?.asTextOrNull()
            ?: this["name"]?.asTextOrNull()
            ?: this["label"]?.asTextOrNull()
            ?: this["value"]?.asTextOrNull()
    is JsonArray -> firstOrNull()?.asTextOrNull()
    else -> null
}

/**
 * Safely extracts a [Double] from a [JsonPrimitive], returning `null` for non-primitive elements.
 */
internal fun JsonElement?.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.doubleOrNull

/**
 * Safely extracts an [Int] from a [JsonPrimitive], returning `null` for non-primitive elements.
 */
internal fun JsonElement?.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
