package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AppleMusicUnifiedChromeUiTest {
    @Test
    fun queueHeadingMotionAndSectionPresenceSurviveRtlAndLargeFontScale() =
        runComposeUiTest {
            val heading = mutableStateOf("Now Playing")
            val showAction = mutableStateOf(false)
            val showSection = mutableStateOf(true)

            setContent {
                val h = remember { heading }
                val a = remember { showAction }
                val s = remember { showSection }
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(density = 2f, fontScale = 2f),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        QueueHeadingLayout(
                            modifier = Modifier.fillMaxWidth(),
                            reduceAnimation = false,
                            textEndGap = 12.dp,
                            actions = { animate ->
                                QueueHeadingAction(visible = a.value, animate = animate) { _ ->
                                    Text("Clear", color = Color.White)
                                }
                            },
                            text = { widths ->
                                QueueHeadingText(
                                    text = h.value,
                                    width = widths,
                                    style = TextStyle(fontSize = 14.sp),
                                    color = Color.White,
                                    reduceAnimation = false,
                                )
                            },
                        )
                        Box(modifier = Modifier.queueSectionPresence(visible = s.value, reduceAnimation = false)) {
                            Text("Playlist Source", color = Color.White)
                        }
                    }
                }
            }

            runOnIdle {
                heading.value = "Radio Mix · Repeat All · Shuffle"
                showAction.value = true
                showSection.value = false
            }
            waitForIdle()
            runOnIdle {
                heading.value = "Now Playing"
                showAction.value = false
                showSection.value = true
            }
            waitForIdle()
            onRoot().assertExists()
        }
}
