package com.maxrave.simpmusic.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.streamify.graphics.api.SovereignGraphicsRuntime
import com.streamify.graphics.api.VisualizerStyle
import com.streamify.graphics.api.streamifyGpuVisualizer
import com.streamify.graphics.api.streamifyVisualizer

/**
 * Beta-gated audio visualizer choke point:
 *  - When `LocalSovereignGraphicsBeta` is `false` or the live tier is below `Tier2_Balanced`,
 *    delegates to the CPU `drawSpectrum` lane ([Modifier.streamifyVisualizer]).
 *  - When `LocalSovereignGraphicsBeta` is `true` on Tier 1/2, routes through the GPU
 *    [FftDataTexture][com.streamify.graphics.visualizer.FftDataTexture] +
 *    [VisualizerEffect][com.streamify.graphics.effect.VisualizerEffect] shader pipeline
 *    via [Modifier.streamifyGpuVisualizer].
 */
@Composable
fun Modifier.sovereignAudioVisualizer(
    fftSource: () -> FloatArray,
    style: VisualizerStyle = VisualizerStyle.SPECTRUM_BARS,
    timeSeconds: () -> Float = { 0f },
    primaryColor: Color = Color.Unspecified,
    accentColor: Color = Color.Unspecified,
    shape: Shape = RectangleShape,
    fallbackColor: Color = Color.Unspecified,
): Modifier {
    val useGpuLane = LocalSovereignGraphicsBeta.current && SovereignGraphicsRuntime.allowsBlurEffects()
    return if (useGpuLane) {
        this.streamifyGpuVisualizer(
            fftSource = fftSource,
            style = style,
            timeSeconds = timeSeconds,
            primaryColor = primaryColor,
            accentColor = accentColor,
            shape = shape,
            fallbackColor = fallbackColor,
        )
    } else {
        this.streamifyVisualizer(
            fftSource = fftSource,
            primaryColor = primaryColor,
            accentColor = accentColor,
        )
    }
}
