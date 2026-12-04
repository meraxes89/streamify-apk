/**
 * The runtime value model for evaluated [com.streamify.sdui.contract.SduiExpr] trees: JSON
 * coercion for state persistence plus display strings for text interpolation.
 */
package com.streamify.sdui.core.expr

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Dynamically typed evaluation result. Closed vocabulary: null, boolean, 64-bit integer, double,
 * string, heterogeneous list — objects are not supported in expression values and coerce to
 * [Null] (see [SduiValue.of]). Numeric leaves are named [IntNum]/[DoubleNum] to avoid clashing
 * with Kotlin's `Int`/`Double`.
 */
sealed interface SduiValue {
    /** The null value; the universal soft-failure result of expression evaluation. */
    object Null : SduiValue

    /** Boolean value. */
    data class Bool(val b: Boolean) : SduiValue

    /** 64-bit integer value. */
    data class IntNum(val v: Long) : SduiValue

    /** Double-precision value. */
    data class DoubleNum(val v: Double) : SduiValue

    /** String value. */
    data class Str(val s: String) : SduiValue

    /** Heterogeneous list value. */
    data class Lst(val items: List<SduiValue>) : SduiValue

    companion object {
        /**
         * Coerces a [JsonElement] into a [SduiValue]:
         * [JsonNull] -> [Null]; [JsonArray] -> [Lst] (element-wise); [JsonObject] -> [Null]
         * (objects are not supported in expr values); [JsonPrimitive] -> string primitives to
         * [Str], booleans to [Bool], integral syntax to [IntNum], anything numeric to
         * [DoubleNum]; unrecognized literal content falls back to [Str].
         */
        fun of(element: JsonElement): SduiValue = when (element) {
            is JsonNull -> Null
            is JsonArray -> Lst(element.map { of(it) })
            is JsonObject -> Null
            is JsonPrimitive -> {
                if (element.isString) {
                    Str(element.content)
                } else {
                    val asBool = element.booleanOrNull
                    val asLong = element.longOrNull
                    val asDouble = element.doubleOrNull
                    when {
                        asBool != null -> Bool(asBool)
                        asLong != null -> IntNum(asLong)
                        asDouble != null -> DoubleNum(asDouble)
                        else -> Str(element.content)
                    }
                }
            }
        }
    }
}

/**
 * Inverse of [SduiValue.of] for persistence: renders this value back into a [JsonElement] so it
 * can be stored as canonical JSON text by the runtime state store.
 */
fun SduiValue.toJsonElement(): JsonElement = when (this) {
    is SduiValue.Null -> JsonNull
    is SduiValue.Bool -> JsonPrimitive(b)
    is SduiValue.IntNum -> JsonPrimitive(v)
    is SduiValue.DoubleNum -> JsonPrimitive(v)
    is SduiValue.Str -> JsonPrimitive(s)
    is SduiValue.Lst -> JsonArray(items.map { it.toJsonElement() })
}

/**
 * Display string used by the text resolver and string concatenation:
 * [SduiValue.IntNum] plain; [SduiValue.DoubleNum] with trailing zeros trimmed ("2.50" -> "2.5",
 * "3.0" -> "3"; scientific notation is preserved verbatim); [SduiValue.Str] verbatim;
 * [SduiValue.Null] empty; [SduiValue.Bool] "true"/"false"; [SduiValue.Lst] comma-joined items.
 */
fun SduiValue.displayString(): String = when (this) {
    is SduiValue.Null -> ""
    is SduiValue.Bool -> if (b) "true" else "false"
    is SduiValue.IntNum -> v.toString()
    is SduiValue.DoubleNum -> trimmedDouble(v)
    is SduiValue.Str -> s
    is SduiValue.Lst -> items.joinToString(", ") { it.displayString() }
}

/**
 * Trims a double for display: trailing fractional zeros and a trailing decimal point are
 * removed unless the canonical string uses scientific notation (kept verbatim).
 */
private fun trimmedDouble(v: Double): String {
    val raw = v.toString()
    if ('E' in raw || 'e' in raw) return raw
    if ('.' in raw) {
        val trimmed = raw.trimEnd('0').trimEnd('.')
        if (trimmed.isNotEmpty() && trimmed != "-") return trimmed
    }
    return raw
}
