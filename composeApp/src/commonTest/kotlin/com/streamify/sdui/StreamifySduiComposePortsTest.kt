package com.streamify.sdui

import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Home
import com.maxrave.simpmusic.ui.icon.Settings
import com.maxrave.simpmusic.ui.navigation.destination.home.HomeDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.MoodDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiDiagnosticEvent
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.SduiText
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPageResult
import com.streamify.sdui.core.ports.SduiTelemetryPort
import com.streamify.sdui.core.runtime.SduiRuntime
import com.streamify.sdui.ui.SduiIconMapper
import com.streamify.sdui.ui.SduiRouteMapper
import com.streamify.sdui.ui.StreamifySduiComposePorts
import com.streamify.sdui.compose.render.SduiRenderContext
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamifySduiComposePortsTest {

    @Test
    fun routeMapperResolvesTopLevelAndParameterizedRoutes() {
        assertEquals(HomeDestination, SduiRouteMapper.resolve("home"))
        assertEquals(SettingsDestination, SduiRouteMapper.resolve("/settings"))
        assertEquals(MoodDestination("gg_123"), SduiRouteMapper.resolve("mood/gg_123"))
        assertEquals(PlaylistDestination("PL_1"), SduiRouteMapper.resolve("playlist/PL_1"))
        assertEquals(AlbumDestination("MPRE_1"), SduiRouteMapper.resolve("album/MPRE_1"))
        assertEquals(ArtistDestination("UC_1"), SduiRouteMapper.resolve("artist/UC_1"))
        assertNull(SduiRouteMapper.resolve(""))
        assertNull(SduiRouteMapper.resolve("playlist/"))
        assertNull(SduiRouteMapper.resolve("unknown/123"))
    }

    @Test
    fun iconMapperResolvesKnownGlyphsAndReturnsNullForUnknown() {
        assertEquals(SimpIcons.Home, SduiIconMapper.resolve("home"))
        assertEquals(SimpIcons.Settings, SduiIconMapper.resolve("SETTINGS"))
        assertNull(SduiIconMapper.resolve("nonexistent_glyph"))
    }

    @Test
    fun portsDispatchActionsAndPageLoadersSafely() = runTest {
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
        val emitted = mutableListOf<String>()
        var customParam: String? = null

        val ports = StreamifySduiComposePorts(
            pageLoaders = mapOf(
                "home.feed" to { page ->
                    SduiPageResult(
                        items = listOf(mapOf("title" to SduiValue.Str("Track p$page"))),
                        hasMore = false,
                    )
                },
            ),
            customHandlers = mapOf(
                "refresh_home" to { params, _ ->
                    customParam = params?.get("source")?.toString()
                },
            ),
            onOpenUrl = { opened += it },
            onCopyText = { copied += it },
            onEmitEvent = { name, _ -> emitted += name },
        )

        val storage = DataStoreSduiStorageAdapter()
        val clock = SystemSduiClockAdapter()
        val runtime = SduiRuntime.create(
            document = SduiScreenDocument(schemaVersion = 1, screenId = "home", revision = 1),
            shell = ShellConfig(),
            storage = storage,
            stringRes = ComposeStringResAdapter(),
            telemetry = object : SduiTelemetryPort {
                override fun emit(event: SduiDiagnosticEvent) {}
            },
            clock = clock,
            locale = "en",
        )
        val context = SduiRenderContext(runtime = runtime, ports = ports, clock = clock)

        ports.onAction(SduiAction.OpenUrl("https://streamify.app"), context)
        ports.onAction(SduiAction.OpenUrl("http://insecure.example"), context)
        assertEquals(listOf("https://streamify.app"), opened)

        ports.onAction(SduiAction.CopyToClipboard(SduiText.Literal("Copied!")), context)
        assertEquals(listOf("Copied!"), copied)

        ports.onAction(SduiAction.Emit("sdui.test_event"), context)
        assertEquals(listOf("sdui.test_event"), emitted)

        ports.onAction(
            SduiAction.Custom("refresh_home", JsonObject(mapOf("source" to JsonPrimitive("cta")))),
            context,
        )
        assertTrue(customParam?.contains("cta") == true)

        val page1 = ports.loadPage("home.feed", 1)
        assertEquals("Track p1", (page1?.items?.first()?.get("title") as? SduiValue.Str)?.s)
        assertNull(ports.loadPage("unknown.source", 1))
    }
}
