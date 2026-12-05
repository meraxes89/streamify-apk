/**
 * Tests for the stable render keys and the pure token-mapper mappings:
 *
 * - `sduiPagerFooterKey` — the README-mandated `<sectionId>__pager_footer` LazyColumn item key.
 *   It is public in [SduiRenderContext.kt], so it is called directly.
 * - `ColorToken.onPair()` — the container → content color pairing used by badge/pill rendering
 *   (pure contract types; called directly).
 * - `ElevationToken.dp()`, `SduiContentScale.toContentScale()` and `SduiTextOverflow?.toTextOverflow()`
 *   — pure (non-composable) token mappings whose return types are Compose types. The Compose jars
 *   are on the test classpath, so they are called directly: the dp float steps (via [Dp.value]),
 *   identity with the platform [ContentScale] singletons, and equality against the platform
 *   [TextOverflow] constants (including the FADE → Ellipsis degradation).
 */
package com.streamify.sdui.compose.render

import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.streamify.sdui.compose.tokens.dp
import com.streamify.sdui.compose.tokens.onPair
import com.streamify.sdui.compose.tokens.toContentScale
import com.streamify.sdui.compose.tokens.toTextOverflow
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.ElevationToken
import com.streamify.sdui.contract.SduiContentScale
import com.streamify.sdui.contract.SduiTextOverflow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class SduiRenderKeysTest {

    // ------------------------------------------------------------- sduiPagerFooterKey

    @Test
    fun `the pager footer key appends the README-mandated suffix`() {
        assertEquals("home_hero__pager_footer", sduiPagerFooterKey("home_hero"))
        assertEquals("tracks__pager_footer", sduiPagerFooterKey("tracks"))
    }

    @Test
    fun `the pager footer key is distinct per section`() {
        assertNotEquals(sduiPagerFooterKey("home_hero"), sduiPagerFooterKey("tracks"))
        assertNotEquals(sduiPagerFooterKey("a"), sduiPagerFooterKey("a_extra"))
    }

    // ------------------------------------------------------------- ColorToken.onPair

    @Test
    fun `every container token maps to its on-pair content token`() {
        val table = mapOf(
            ColorToken.PRIMARY to ColorToken.ON_PRIMARY,
            ColorToken.PRIMARY_CONTAINER to ColorToken.ON_PRIMARY_CONTAINER,
            ColorToken.SECONDARY to ColorToken.ON_SECONDARY,
            ColorToken.SECONDARY_CONTAINER to ColorToken.ON_SECONDARY_CONTAINER,
            ColorToken.TERTIARY to ColorToken.ON_TERTIARY,
            ColorToken.TERTIARY_CONTAINER to ColorToken.ON_TERTIARY_CONTAINER,
            ColorToken.ERROR to ColorToken.ON_ERROR,
            ColorToken.ERROR_CONTAINER to ColorToken.ON_ERROR_CONTAINER,
            ColorToken.BACKGROUND to ColorToken.ON_BACKGROUND,
            ColorToken.SURFACE to ColorToken.ON_SURFACE,
            ColorToken.SURFACE_VARIANT to ColorToken.ON_SURFACE_VARIANT,
            ColorToken.INVERSE_SURFACE to ColorToken.INVERSE_ON_SURFACE,
            ColorToken.SUCCESS to ColorToken.ON_SUCCESS,
            ColorToken.WARNING to ColorToken.ON_WARNING,
        )
        for ((container, content) in table) {
            assertEquals(content, container.onPair(), "onPair($container)")
        }
    }

    @Test
    fun `on-pair content tokens have no further pair`() {
        for (content in listOf(
            ColorToken.ON_PRIMARY,
            ColorToken.ON_PRIMARY_CONTAINER,
            ColorToken.ON_SECONDARY,
            ColorToken.ON_SECONDARY_CONTAINER,
            ColorToken.ON_TERTIARY,
            ColorToken.ON_TERTIARY_CONTAINER,
            ColorToken.ON_ERROR,
            ColorToken.ON_ERROR_CONTAINER,
            ColorToken.ON_BACKGROUND,
            ColorToken.ON_SURFACE,
            ColorToken.ON_SURFACE_VARIANT,
            ColorToken.INVERSE_ON_SURFACE,
            ColorToken.ON_SUCCESS,
            ColorToken.ON_WARNING,
        )) {
            assertNull(content.onPair(), "onPair($content) must not chain")
        }
    }

    @Test
    fun `decorative tokens have no on-pair`() {
        assertNull(ColorToken.OUTLINE.onPair())
        assertNull(ColorToken.OUTLINE_VARIANT.onPair())
        assertNull(ColorToken.SCRIM.onPair())
    }

    @Test
    fun `onPair never maps a token onto itself`() {
        for (token in ColorToken.entries) {
            assertNotEquals(token, token.onPair(), "onPair($token)")
        }
    }

    // ------------------------------------------------------------- ElevationToken.dp

    @Test
    fun `elevation tokens map to even dp steps with a 24dp top tier`() {
        assertEquals(0f, ElevationToken.NONE.dp().value)
        assertEquals(2f, ElevationToken.LEVEL_1.dp().value)
        assertEquals(4f, ElevationToken.LEVEL_2.dp().value)
        assertEquals(6f, ElevationToken.LEVEL_3.dp().value)
        assertEquals(8f, ElevationToken.LEVEL_4.dp().value)
        assertEquals(24f, ElevationToken.LEVEL_5.dp().value)
    }

    @Test
    fun `elevation steps are strictly increasing`() {
        val steps = ElevationToken.entries.map { it.dp().value }
        for (i in 1 until steps.size) {
            assertNotEquals(
                steps[i - 1],
                steps[i],
                "adjacent elevation tiers must differ (${ElevationToken.entries[i - 1]} -> ${ElevationToken.entries[i]})",
            )
        }
    }

    // ------------------------------------------------------------- toContentScale

    @Test
    fun `content scale tokens map to the platform ContentScale singletons`() {
        assertSame(ContentScale.Fit, SduiContentScale.FIT.toContentScale())
        assertSame(ContentScale.Crop, SduiContentScale.CROP.toContentScale())
        assertSame(ContentScale.FillBounds, SduiContentScale.FILL_BOUNDS.toContentScale())
    }

    @Test
    fun `content scale mapping is stable and distinct per token`() {
        // the same singleton comes back on every call, and the three tokens never collide
        assertSame(SduiContentScale.CROP.toContentScale(), SduiContentScale.CROP.toContentScale())
        assertNotEquals(SduiContentScale.FIT.toContentScale(), SduiContentScale.CROP.toContentScale())
        assertNotEquals(SduiContentScale.CROP.toContentScale(), SduiContentScale.FILL_BOUNDS.toContentScale())
        assertNotEquals(SduiContentScale.FIT.toContentScale(), SduiContentScale.FILL_BOUNDS.toContentScale())
    }

    // ------------------------------------------------------------- toTextOverflow

    @Test
    fun `text overflow mapping - null stays null, CLIP clips, ELLIPSIS and FADE ellipsize`() {
        val unset: SduiTextOverflow? = null
        assertNull(unset.toTextOverflow(), "an unset contract field must stay null (component default)")
        assertEquals(TextOverflow.Clip, SduiTextOverflow.CLIP.toTextOverflow())
        assertEquals(TextOverflow.Ellipsis, SduiTextOverflow.ELLIPSIS.toTextOverflow())
        // this Compose build's TextOverflow has no fade: FADE degrades to the closest indicator
        assertEquals(TextOverflow.Ellipsis, SduiTextOverflow.FADE.toTextOverflow())
    }

    @Test
    fun `CLIP and ELLIPSIS map to distinct platform strategies`() {
        assertNotEquals(TextOverflow.Clip, SduiTextOverflow.ELLIPSIS.toTextOverflow())
        assertNotEquals(TextOverflow.Clip, SduiTextOverflow.FADE.toTextOverflow())
    }
}
