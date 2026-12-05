package com.streamify.sdui.core.validate

import com.streamify.sdui.contract.ChipRow
import com.streamify.sdui.contract.FilterChip
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiPlayMode
import com.streamify.sdui.contract.SduiRouteTemplate
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiSection
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.contract.StickyActionBar
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.core.expr.SduiEvalScope
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.ports.SduiStringResPort
import com.streamify.sdui.core.text.SduiTextResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SduiValidatorPhase1Test {
    private val validator = SduiValidator()

    @Test
    fun `validates ChipRow StickyActionBar and TrackRow media actions`() {
        val doc =
            SduiScreenDocument(
                schemaVersion = 1,
                screenId = "home",
                sections =
                    listOf(
                        SduiSection(
                            sectionId = "main",
                            children =
                                listOf(
                                    ChipRow(
                                        children =
                                            listOf(
                                                FilterChip(label = SduiText.Literal("All")),
                                            ),
                                    ),
                                    StickyActionBar(
                                        primaryAction = SduiAction.PlayCollection("pl_1", "playlist", shuffle = false),
                                        primaryLabel = SduiText.Literal("Play"),
                                        saveAction = SduiAction.ToggleLibrarySave("pl_1", "playlist"),
                                    ),
                                    TrackRow(
                                        trackRef = "trk_1",
                                        onTap = SduiAction.PlayMedia("trk_1", listKey = "quick_picks", index = 0, mode = SduiPlayMode.REPLACE_QUEUE),
                                        onSecondaryAction = SduiAction.OpenMediaMenu("trk_1", listKey = "quick_picks"),
                                        bindNowPlayingId = "sys.activeMediaId",
                                    ),
                                ),
                        ),
                    ),
            )
        val result = validator.validateDocument(doc, ShellConfig())
        assertTrue(result.isValid, "Expected valid doc, got: ${result.errors}")
    }

    @Test
    fun `validates parameterized routeTemplates and blocks admin or debug`() {
        val shell =
            ShellConfig(
                routeTemplates = listOf(SduiRouteTemplate("artist/{id}")),
            )
        val validDoc =
            SduiScreenDocument(
                schemaVersion = 1,
                screenId = "home",
                sections =
                    listOf(
                        SduiSection(
                            sectionId = "nav",
                            children =
                                listOf(
                                    TrackRow(
                                        trackRef = "trk_1",
                                        onTap = SduiAction.Navigate("artist/UC123_abc"),
                                    ),
                                ),
                        ),
                    ),
            )
        assertTrue(validator.validateDocument(validDoc, shell).isValid)

        val blockedDoc =
            validDoc.copy(
                sections =
                    listOf(
                        SduiSection(
                            sectionId = "nav",
                            children =
                                listOf(
                                    TrackRow(
                                        trackRef = "trk_1",
                                        onTap = SduiAction.Navigate("debug/panel"),
                                    ),
                                ),
                        ),
                    ),
            )
        val blocked = validator.validateDocument(blockedDoc, shell)
        assertFalse(blocked.isValid)
        assertTrue(blocked.errors.any { it.issue == SduiValidationIssue.ROUTE_NOT_ALLOWED })
    }

    @Test
    fun `ResKey falls back to fallback text when port returns null`() {
        val resolver =
            SduiTextResolver(
                object : SduiStringResPort {
                    override fun resolve(
                        key: String,
                        locale: String,
                        args: List<String>,
                    ): String? = null
                },
            )
        val resolved =
            resolver.resolve(
                text = SduiText.ResKey("sdui.missing.key", fallback = "Fallback Title"),
                locale = "en",
                scope = object : SduiEvalScope {
                override fun read(ref: String): SduiValue = SduiValue.Null
            },
                evaluator = SduiExprEvaluator(),
                tables = emptyMap(),
            )
        assertEquals("Fallback Title", resolved.value)
    }
}