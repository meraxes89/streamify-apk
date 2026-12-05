/**
 * Tests for [SduiTextResolver]: every [SduiText] variant — literal passthrough, localized-map
 * fallback chains, native resource keys through the string port, document string tables with
 * positional substitution, and CLDR plural selection — including the U+2068/U+2069 bidi
 * isolation applied to every interpolated argument.
 */
package com.streamify.sdui.core.text

import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiPluralForms
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.fakes.FakeStringResPort
import com.streamify.sdui.core.fakes.MapScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SduiTextResolverTest {

    /** First strong isolate / pop directional isolation, wrapped around interpolated args. */
    private val fsi = "\u2068"
    private val pdi = "\u2069"

    private val stringRes = FakeStringResPort()
    private val resolver = SduiTextResolver(stringRes)
    private val evaluator = SduiExprEvaluator()

    // ------------------------------------------------------------- literals

    @Test
    fun `literals pass through verbatim`() {
        assertEquals(SduiResolvedText("Streamify"), resolve(SduiText.Literal("Streamify")))
        assertEquals(SduiResolvedText(""), resolve(SduiText.Literal("")))
    }

    // ------------------------------------------------------------- localized maps

    @Test
    fun `localized maps pick the exact locale tag`() {
        val text = SduiText.LocalizedMap(mapOf("pt-BR" to "Ola BR", "pt" to "Ola PT"))
        assertEquals(SduiResolvedText("Ola BR"), resolve(text, locale = "pt-BR"))
        // when no case-sensitive key matches, the exact tag match is case-insensitive
        val cased = SduiText.LocalizedMap(mapOf("PT-br" to "Ola CASE"))
        assertEquals(SduiResolvedText("Ola CASE"), resolve(cased, locale = "pt-BR"))
    }

    @Test
    fun `localized maps fall back to the primary subtag`() {
        val text = SduiText.LocalizedMap(mapOf("pt" to "Ola PT", "en" to "Hello"))
        assertEquals(SduiResolvedText("Ola PT"), resolve(text, locale = "pt-BR"))
    }

    @Test
    fun `localized maps fall back to en before giving up`() {
        val text = SduiText.LocalizedMap(mapOf("de" to "Hallo", "en" to "Hello"))
        assertEquals(SduiResolvedText("Hello"), resolve(text, locale = "fr-FR"))
    }

    @Test
    fun `a single-entry map is the last resort`() {
        val only = SduiText.LocalizedMap(mapOf("ja" to "Konnichiwa"))
        assertEquals(SduiResolvedText("Konnichiwa"), resolve(only, locale = "en"))

        // with two entries and no match anywhere the map is unresolvable
        val two = SduiText.LocalizedMap(mapOf("ja" to "Konnichiwa", "de" to "Hallo"))
        val result = resolve(two, locale = "fr")
        assertNull(result.value)
        assertEquals("map:fr", result.missingKey)
    }

    @Test
    fun `an empty map is unresolvable`() {
        val result = resolve(SduiText.LocalizedMap(emptyMap()), locale = "en")
        assertNull(result.value)
        assertEquals("map:en", result.missingKey)
    }

    // ------------------------------------------------------------- resource keys

    @Test
    fun `resource keys resolve through the string port with isolated args`() {
        stringRes.table["en|greeting"] = "Hello"
        val text = SduiText.ResKey(
            key = "greeting",
            args = listOf(SduiExpr.StateRef("user.name"), SduiExpr.IntLit(3)),
        )
        val result = resolve(text, locale = "en", scope = MapScope(mapOf("user.name" to SduiValue.Str("Ada"))))
        assertEquals(SduiResolvedText("Hello"), result)
        // the port received the pre-rendered args, each wrapped in FSI/PDI
        val call = stringRes.calls.single()
        assertEquals("greeting", call.first)
        assertEquals("en", call.second)
        assertEquals(listOf("${fsi}Ada$pdi", "${fsi}3$pdi"), call.third)
    }

    @Test
    fun `resource keys pass null args as empty strings and report missing keys`() {
        stringRes.table["en|greeting"] = "Hello"
        val withNull = SduiText.ResKey(key = "greeting", args = listOf(SduiExpr.StateRef("user.missing")))
        assertEquals(SduiResolvedText("Hello"), resolve(withNull, locale = "en"))
        // a Null arg becomes the empty string WITHOUT bidi isolation
        assertEquals(listOf(""), stringRes.calls.last().third)

        // a key the port cannot resolve reports the raw key back
        val missing = resolve(SduiText.ResKey(key = "absent"), locale = "en")
        assertNull(missing.value)
        assertEquals("absent", missing.missingKey)

        // the fake's "default|<key>" row covers any locale
        stringRes.table["default|universal"] = "Universal"
        assertEquals(SduiResolvedText("Universal"), resolve(SduiText.ResKey(key = "universal"), locale = "fr"))
    }

    // ------------------------------------------------------------- string tables

    @Test
    fun `table refs substitute isolated positional args`() {
        val tables = mapOf(
            "promo" to mapOf("listen" to SduiText.LocalizedMap(mapOf("en" to "Listen to {0} now"))),
        )
        val text = SduiText.TableRef(tableId = "promo", key = "listen", args = listOf(SduiExpr.StateRef("user.name")))
        val result = resolve(
            text,
            locale = "en",
            scope = MapScope(mapOf("user.name" to SduiValue.Str("Ada"))),
            tables = tables,
        )
        assertEquals(SduiResolvedText("Listen to ${fsi}Ada$pdi now"), result)

        // placeholders beyond the available args are left untouched
        val twoSlots = mapOf("promo" to mapOf("listen" to SduiText.Literal("{0} and {1}")))
        val oneArg = SduiText.TableRef(tableId = "promo", key = "listen", args = listOf(SduiExpr.IntLit(1)))
        assertEquals(SduiResolvedText("${fsi}1$pdi and {1}"), resolve(oneArg, locale = "en", tables = twoSlots))
    }

    @Test
    fun `table refs resolve literal values and degrade on missing or illegal entries`() {
        val tables = mapOf("promo" to mapOf("tag" to SduiText.Literal("NEW")))
        assertEquals(
            SduiResolvedText("NEW"),
            resolve(SduiText.TableRef(tableId = "promo", key = "tag"), locale = "en", tables = tables),
        )

        // missing table and missing key both report table:<tableId>.<key>
        val missingKey = resolve(SduiText.TableRef(tableId = "promo", key = "absent"), locale = "en", tables = tables)
        assertNull(missingKey.value)
        assertEquals("table:promo.absent", missingKey.missingKey)
        val missingTable = resolve(SduiText.TableRef(tableId = "ghost", key = "tag"), locale = "en", tables = tables)
        assertNull(missingTable.value)
        assertEquals("table:ghost.tag", missingTable.missingKey)

        // values the validator would reject (here a ResKey) degrade to unresolvable, not throw
        val illegal = mapOf("promo" to mapOf("tag" to SduiText.ResKey("native_key")))
        val degraded = resolve(SduiText.TableRef(tableId = "promo", key = "tag"), locale = "en", tables = illegal)
        assertNull(degraded.value)
        assertEquals("table:promo.tag", degraded.missingKey)
    }

    // ------------------------------------------------------------- plurals

    @Test
    fun `plurals select the one and other forms by count`() {
        val text = SduiText.Plural(
            countRef = "queue.count",
            forms = SduiPluralForms(one = "{count} song", other = "{count} songs"),
        )
        assertEquals(
            SduiResolvedText("${fsi}1$pdi song"),
            resolve(text, scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(1)))),
        )
        assertEquals(
            SduiResolvedText("${fsi}5$pdi songs"),
            resolve(text, scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(5)))),
        )

        // category selection is locale-driven: ru 5 is MANY
        val ru = SduiText.Plural(
            countRef = "queue.count",
            forms = SduiPluralForms(few = "{count} skladki", many = "{count} skladek", other = "{count} skladki"),
        )
        assertEquals(
            SduiResolvedText("${fsi}5$pdi skladek"),
            resolve(ru, locale = "ru", scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(5)))),
        )
    }

    @Test
    fun `plurals fall back to other when the category form is missing`() {
        val text = SduiText.Plural(countRef = "queue.count", forms = SduiPluralForms(other = "{count} items"))
        assertEquals(
            SduiResolvedText("${fsi}1$pdi items"),
            resolve(text, scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(1)))),
        )
    }

    @Test
    fun `plurals round double counts and zero non-numeric counts`() {
        val text = SduiText.Plural(
            countRef = "queue.count",
            forms = SduiPluralForms(one = "{count} song", other = "{count} songs"),
        )
        // 1.6 rounds half-up to 2, which lands in en's OTHER form
        assertEquals(
            SduiResolvedText("${fsi}2$pdi songs"),
            resolve(text, scope = MapScope(mapOf("queue.count" to SduiValue.DoubleNum(1.6)))),
        )
        // missing and non-numeric counts degrade to 0 (OTHER in en)
        assertEquals(SduiResolvedText("${fsi}0$pdi songs"), resolve(text, scope = MapScope()))
        assertEquals(
            SduiResolvedText("${fsi}0$pdi songs"),
            resolve(text, scope = MapScope(mapOf("queue.count" to SduiValue.Str("many")))),
        )
    }

    @Test
    fun `plurals substitute the configured arg name only`() {
        val custom = SduiText.Plural(
            countRef = "queue.count",
            forms = SduiPluralForms(other = "{n} items"),
            argName = "n",
        )
        assertEquals(
            SduiResolvedText("${fsi}3$pdi items"),
            resolve(custom, scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(3)))),
        )
        // substitution matches the exact arg name: a "{count}" placeholder survives a custom name
        val defaultName = SduiText.Plural(
            countRef = "queue.count",
            forms = SduiPluralForms(other = "{count} items"),
            argName = "n",
        )
        assertEquals(
            SduiResolvedText("{count} items"),
            resolve(defaultName, scope = MapScope(mapOf("queue.count" to SduiValue.IntNum(3)))),
        )
    }

    // ------------------------------------------------------------- helper

    private fun resolve(
        text: SduiText,
        locale: String = "en",
        scope: MapScope = MapScope(),
        tables: Map<String, Map<String, SduiText>> = emptyMap(),
    ): SduiResolvedText = resolver.resolve(text, locale, scope, evaluator, tables)
}
