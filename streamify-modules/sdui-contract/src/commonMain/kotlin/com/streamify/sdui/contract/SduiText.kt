/**
 * Localizable text variants for every user-visible string on the wire, plus the CLDR plural
 * forms model used by the resolver's plural rule engine.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A piece of localizable text. The runtime resolver (sdui-core) resolves each variant to a
 * display string:
 * 1. [Literal] is used verbatim.
 * 2. [ResKey] is looked up in the app's native string tables via the string-resource port.
 * 3. [LocalizedMap] picks the best BCP-47 match for the active locale.
 * 4. [TableRef] looks up [SduiScreenDocument.tables] by [TableRef.tableId]/[TableRef.key] and
 *    then resolves the located template (which must itself be a [LocalizedMap] or [Literal] —
 *    validator rule).
 * 5. [Plural] resolves [Plural.countRef] to a number, selects a CLDR category and formats the
 *    matching form.
 *
 * Placeholders are positional ("{0}", "{1}", ...) for [LocalizedMap] templates and native
 * formatter arguments; [Plural] binds the count to [Plural.argName]. Bidi isolation
 * (U+2068 FSI / U+2069 PDI) around interpolated arguments is applied by the resolver at
 * resolution time, never stored in contract payloads.
 */
@Serializable
sealed interface SduiText {
    /**
     * Native string-table key resolved by the app through the string-resource port.
     *
     * @property key native resource key.
     * @property args pre-resolved expression values passed as positional formatter arguments.
     */
    @Serializable
    @SerialName("res")
    data class ResKey(
        val key: String,
        val args: List<SduiExpr> = emptyList(),
        val fallback: String? = null,
    ) : SduiText

    /**
     * Inline BCP-47 tag to template map.
     *
     * @property values locale tag (e.g. "en-US") to template with "{0}", "{1}" placeholders.
     */
    @Serializable
    @SerialName("map")
    data class LocalizedMap(val values: Map<String, String>) : SduiText

    /**
     * Document-scoped string-table lookup: [SduiScreenDocument.tables][tableId][key]. The
     * located value must itself be a [LocalizedMap] or [Literal] template (validator rule).
     */
    @Serializable
    @SerialName("table")
    data class TableRef(
        val tableId: String,
        val key: String,
        val args: List<SduiExpr> = emptyList(),
    ) : SduiText

    /**
     * CLDR plural selection driven by a numeric state ref.
     *
     * @property countRef state ref resolved to the governing count.
     * @property forms per-category templates; "other" is the mandatory fallback.
     * @property argName template placeholder name the count is bound to (default "count").
     */
    @Serializable
    @SerialName("plural")
    data class Plural(
        val countRef: String,
        val forms: SduiPluralForms,
        val argName: String = "count",
    ) : SduiText

    /**
     * Non-localizable literal text (numbers, symbols, debug content).
     */
    @Serializable
    @SerialName("literal")
    data class Literal(val value: String) : SduiText
}

/**
 * CLDR plural templates per category. [other] is mandatory and is the fallback whenever no
 * more specific category applies.
 */
@Serializable
data class SduiPluralForms(
    val zero: String? = null,
    val one: String? = null,
    val two: String? = null,
    val few: String? = null,
    val many: String? = null,
    val other: String,
)

/**
 * CLDR plural cardinals computed by the resolver's rule engine from the resolved count and
 * active locale, then used to select a [SduiPluralForms] template.
 */
@Serializable
enum class SduiPluralCategory {
    @SerialName("zero") ZERO,
    @SerialName("one") ONE,
    @SerialName("two") TWO,
    @SerialName("few") FEW,
    @SerialName("many") MANY,
    @SerialName("other") OTHER,
}
