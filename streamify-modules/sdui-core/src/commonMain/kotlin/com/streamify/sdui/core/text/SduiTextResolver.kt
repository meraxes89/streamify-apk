/**
 * Resolves [com.streamify.sdui.contract.SduiText] variants into display strings: native resource
 * keys, locale maps, document string tables and CLDR plurals, with U+2068/U+2069 bidi isolation
 * around every interpolated argument.
 */
package com.streamify.sdui.core.text

import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.core.expr.SduiEvalScope
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.expr.displayString
import com.streamify.sdui.core.ports.SduiStringResPort
import kotlin.math.roundToLong

/**
 * One resolved text. [value] null means unresolvable — the renderer shows a fallback;
 * [missingKey] carries the diagnostic hint ("key", "map:<locale>" or "table:<tableId>.<key>").
 */
data class SduiResolvedText(
    val value: String?,
    val missingKey: String? = null,
)

/**
 * Stateless text resolver (the only state is the injected string-resource port).
 *
 * Resolution rules per variant:
 * - [SduiText.Literal]: verbatim.
 * - [SduiText.ResKey]: each arg is evaluated against [SduiEvalScope]; a [SduiValue.Null] arg
 *   becomes the empty string (unisolated), any other arg is wrapped in FSI/PDI
 *   (U+2068/U+2069) around its [SduiValue.displayString]; the native port then formats the key.
 * - [SduiText.LocalizedMap]: locale fallback chain — exact tag (case-insensitive) -> primary
 *   subtag -> "en" -> the single entry when the map has exactly one; otherwise unresolvable.
 * - [SduiText.TableRef]: `tables[tableId][key]` must be a [SduiText.LocalizedMap] or
 *   [SduiText.Literal] (validator rule; anything else degrades to unresolvable). The located
 *   template is resolved recursively, then positional "{0}", "{1}", ... placeholders are
 *   substituted with isolated arg strings; an index beyond the available args leaves the
 *   placeholder untouched.
 * - [SduiText.Plural]: the count is `StateRef(countRef)` evaluated — [SduiValue.IntNum] as-is,
 *   [SduiValue.DoubleNum] rounded half-up, anything else (incl. Null) as 0. The CLDR category
 *   selects the form (falling back to `other`); the "{<argName>}" placeholder is substituted
 *   with the isolated count display string.
 *
 * [depth] guards recursive table resolution; exceeding [MAX_RESOLUTION_DEPTH] throws
 * [IllegalStateException] (cycle guard) — callers degrade to their fallback rendering.
 */
class SduiTextResolver(private val stringRes: SduiStringResPort) {

    /**
     * Resolves [text] for [locale] against [scope] (expression args), [evaluator] and the
     * document's [tables].
     */
    fun resolve(
        text: SduiText,
        locale: String,
        scope: SduiEvalScope,
        evaluator: SduiExprEvaluator,
        tables: Map<String, Map<String, SduiText>>,
        depth: Int = 0,
    ): SduiResolvedText {
        if (depth > MAX_RESOLUTION_DEPTH) {
            throw IllegalStateException("text resolution depth exceeds $MAX_RESOLUTION_DEPTH")
        }
        return when (text) {
            is SduiText.Literal -> SduiResolvedText(text.value)

            is SduiText.ResKey -> {
                val args = text.args.map { arg -> evaluatedArg(arg, scope, evaluator) }
                val resolved = stringRes.resolve(text.key, locale, args)
                when {
                    resolved != null -> SduiResolvedText(resolved)
                    !text.fallback.isNullOrEmpty() -> SduiResolvedText(substitutePositional(text.fallback!!, args))
                    else -> SduiResolvedText(null, text.key)
                }
            }

            is SduiText.LocalizedMap -> {
                val template = pickLocalizedTemplate(text.values, locale)
                    ?: return SduiResolvedText(null, "map:$locale")
                SduiResolvedText(template)
            }

            is SduiText.TableRef -> {
                val located = tables[text.tableId]?.get(text.key)
                    ?: return SduiResolvedText(null, "table:${text.tableId}.${text.key}")
                if (located !is SduiText.LocalizedMap && located !is SduiText.Literal) {
                    // Only LocalizedMap/Literal are legal table values (validator rule);
                    // anything else degrades to unresolvable here.
                    return SduiResolvedText(null, "table:${text.tableId}.${text.key}")
                }
                val base = resolve(located, locale, scope, evaluator, tables, depth + 1)
                val template = base.value
                    ?: return SduiResolvedText(null, base.missingKey ?: "table:${text.tableId}.${text.key}")
                val args = text.args.map { arg -> evaluatedArg(arg, scope, evaluator) }
                SduiResolvedText(substitutePositional(template, args))
            }

            is SduiText.Plural -> {
                val countValue = evaluator.evaluate(SduiExpr.StateRef(text.countRef), scope)
                val count: Long = when (countValue) {
                    is SduiValue.IntNum -> countValue.v
                    is SduiValue.DoubleNum -> countValue.v.roundToLong()
                    else -> 0L
                }
                val category = SduiPluralRules.category(locale, count)
                val template = templateFor(text.forms, category)
                val isolatedCount = isolate(count.toString())
                SduiResolvedText(template.replace("{${text.argName}}", isolatedCount))
            }
        }
    }

    // ------------------------------------------------------------------ private helpers

    /** Evaluates one formatter argument: Null -> "", otherwise the isolated display string. */
    private fun evaluatedArg(arg: SduiExpr, scope: SduiEvalScope, evaluator: SduiExprEvaluator): String {
        val value = evaluator.evaluate(arg, scope)
        if (value == SduiValue.Null) return ""
        return isolate(value.displayString())
    }

    /** Bidi isolation: FSI + content + PDI. */
    private fun isolate(content: String): String = "\u2068$content\u2069"

    /**
     * Locale fallback chain: exact tag (case-insensitive) -> primary subtag -> "en" -> the
     * single entry when the map has exactly one; null when nothing matches.
     */
    private fun pickLocalizedTemplate(values: Map<String, String>, locale: String): String? {
        values[locale]?.let { return it }
        for (entry in values.entries) {
            if (entry.key.equals(locale, ignoreCase = true)) return entry.value
        }
        val primary = locale.substringBefore('-').substringBefore('_')
        values[primary]?.let { return it }
        values["en"]?.let { return it }
        if (values.size == 1) return values.values.first()
        return null
    }

    /** Selects the form for [category], falling back to the mandatory `other`. */
    private fun templateFor(forms: com.streamify.sdui.contract.SduiPluralForms, category: com.streamify.sdui.contract.SduiPluralCategory): String =
        when (category) {
            com.streamify.sdui.contract.SduiPluralCategory.ZERO -> forms.zero
            com.streamify.sdui.contract.SduiPluralCategory.ONE -> forms.one
            com.streamify.sdui.contract.SduiPluralCategory.TWO -> forms.two
            com.streamify.sdui.contract.SduiPluralCategory.FEW -> forms.few
            com.streamify.sdui.contract.SduiPluralCategory.MANY -> forms.many
            com.streamify.sdui.contract.SduiPluralCategory.OTHER -> forms.other
        } ?: forms.other

    /**
     * Replaces "{0}", "{1}", ... with [args] in a single pass; indices beyond the available args
     * leave their placeholder untouched.
     */
    private fun substitutePositional(template: String, args: List<String>): String =
        POSITIONAL_PLACEHOLDER.replace(template) { match ->
            val index = match.groupValues[1].toIntOrNull()
            if (index != null && index < args.size) args[index] else match.value
        }

    private companion object {
        const val MAX_RESOLUTION_DEPTH: Int = 6
        val POSITIONAL_PLACEHOLDER: Regex = Regex("""\{(\d+)\}""")
    }
}
