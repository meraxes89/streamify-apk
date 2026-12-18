package com.maxrave.simpmusic.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.poppins_medium

@Composable
fun fontFamily(): FontFamily {
    val poppinsMedium = Font(Res.font.poppins_medium, FontWeight.Normal, FontStyle.Normal)
    return remember(poppinsMedium) { FontFamily(poppinsMedium) }
}

/**
 * Pure geometry-only typography builder.
 *
 * Every [TextStyle] intentionally leaves `color = Color.Unspecified` so Compose `Text`
 * inherits [androidx.compose.material3.LocalContentColor] from its enclosing `Surface`,
 * `Button`, `FilledTonalButton`, `OutlinedButton`, `TextButton`, or `ForceDarkContent` subtree.
 */
internal fun buildAppTypography(
    fontFamily: FontFamily,
    rtl: Boolean,
): Typography {
    // Right-to-left layouts only. Compose gives every paragraph the layout's direction unless told
    // otherwise (TextStyle.resolveTextDirection), so a Latin title or URL was laid out right-to-left:
    // its closing punctuation jumped to the front, and titles mixing Latin with Hebrew came out
    // scrambled. Content lets each paragraph take its direction from its own text. Content alone
    // would also move Latin text to the left edge, so Right keeps it on the layout's start edge,
    // where a TextView keeps it with gravity START.
    val textDirection = if (rtl) TextDirection.Content else TextDirection.Unspecified
    val textAlign = if (rtl) TextAlign.Right else TextAlign.Unspecified

    return Typography(
        titleSmall =
            TextStyle(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        titleMedium =
            TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        titleLarge =
            TextStyle(
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        bodySmall =
            TextStyle(
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        bodyMedium =
            TextStyle(
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        bodyLarge =
            TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        displayLarge =
            TextStyle(
                fontSize = 20.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        headlineMedium =
            TextStyle(
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        headlineLarge =
            TextStyle(
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        labelLarge =
            TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        labelMedium =
            TextStyle(
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
        labelSmall =
            TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily,
                color = Color.Unspecified,
                textDirection = textDirection,
                textAlign = textAlign,
            ),
    )
}

@Composable
internal fun rememberAppTypography(): Typography {
    val fontFamily = fontFamily()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return remember(fontFamily, rtl) {
        buildAppTypography(fontFamily = fontFamily, rtl = rtl)
    }
}

@Composable
@ReadOnlyComposable
fun typo(): Typography = MaterialTheme.typography
