package com.maxrave.simpmusic.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

@Suppress("CheckReturnValue")
val SimpIcons.Visibility: ImageVector
    get() {
        if (cachedVisibility != null) {
            return cachedVisibility!!
        }
        cachedVisibility =
            ImageVector
                .Builder(
                    name = "Visibility",
                    defaultWidth = 24.dp,
                    defaultHeight = 24.dp,
                    viewportWidth = 24f,
                    viewportHeight = 24f,
                ).apply {
                    path(
                        fill = SolidColor(Color.Black),
                        fillAlpha = 1f,
                        stroke = null,
                        strokeAlpha = 1f,
                        strokeLineWidth = 1f,
                        strokeLineCap = StrokeCap.Butt,
                        strokeLineJoin = StrokeJoin.Bevel,
                        strokeLineMiter = 1f,
                        pathFillType = PathFillType.NonZero,
                    ) {
                        moveTo(12f, 4.5f)
                        curveTo(7f, 4.5f, 2.73f, 7.61f, 1f, 12f)
                        curveTo(2.73f, 16.39f, 7f, 19.5f, 12f, 19.5f)
                        reflectiveCurveToRelative(9.27f, -3.11f, 11f, -7.5f)
                        curveToRelative(-1.73f, -4.39f, -6f, -7.5f, -11f, -7.5f)
                        close()
                        moveTo(12f, 17f)
                        curveToRelative(-2.76f, 0f, -5f, -2.24f, -5f, -5f)
                        reflectiveCurveToRelative(2.24f, -5f, 5f, -5f)
                        reflectiveCurveToRelative(5f, 2.24f, 5f, 5f)
                        reflectiveCurveToRelative(-2.24f, 5f, -5f, 5f)
                        close()
                        moveTo(12f, 9f)
                        curveToRelative(-1.66f, 0f, -3f, 1.34f, -3f, 3f)
                        reflectiveCurveToRelative(1.34f, 3f, 3f, 3f)
                        reflectiveCurveToRelative(3f, -1.34f, 3f, -3f)
                        reflectiveCurveToRelative(-1.34f, -3f, -3f, -3f)
                        close()
                    }
                }.buildSimpIcon()
        return cachedVisibility!!
    }

private var cachedVisibility: ImageVector? = null