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
val SimpIcons.Lock: ImageVector
    get() {
        if (_Lock != null) {
            return _Lock!!
        }
        _Lock =
            ImageVector
                .Builder(
                    name = "Lock",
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
                        pathFillType = PathFillType.Companion.NonZero,
                    ) {
                        moveTo(6f, 22f)
                        quadToRelative(-0.825f, 0f, -1.412f, -0.587f)
                        reflectiveQuadTo(4f, 20f)
                        verticalLineTo(10f)
                        quadToRelative(0f, -0.825f, 0.588f, -1.412f)
                        reflectiveQuadTo(6f, 8f)
                        horizontalLineToRelative(1f)
                        verticalLineTo(6f)
                        quadToRelative(0f, -2.075f, 1.463f, -3.537f)
                        reflectiveQuadTo(12f, 1f)
                        reflectiveQuadToRelative(3.538f, 1.463f)
                        reflectiveQuadTo(17f, 6f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(1f)
                        quadToRelative(0.825f, 0f, 1.413f, 0.588f)
                        reflectiveQuadTo(20f, 10f)
                        verticalLineToRelative(10f)
                        quadToRelative(0f, 0.825f, -0.587f, 1.413f)
                        reflectiveQuadTo(18f, 22f)
                        close()
                        moveTo(12f, 17f)
                        quadToRelative(0.825f, 0f, 1.413f, -0.587f)
                        reflectiveQuadTo(14f, 15f)
                        reflectiveQuadToRelative(-0.587f, -1.412f)
                        reflectiveQuadTo(12f, 13f)
                        reflectiveQuadToRelative(-1.412f, 0.588f)
                        reflectiveQuadTo(10f, 15f)
                        reflectiveQuadToRelative(0.588f, 1.413f)
                        reflectiveQuadTo(12f, 17f)
                        moveTo(9f, 8f)
                        horizontalLineToRelative(6f)
                        verticalLineTo(6f)
                        quadToRelative(0f, -1.25f, -0.875f, -2.125f)
                        reflectiveQuadTo(12f, 3f)
                        reflectiveQuadToRelative(-2.125f, 0.875f)
                        reflectiveQuadTo(9f, 6f)
                        close()
                    }
                }.build()
        return _Lock!!
    }

@Suppress("ktlint:standard:property-naming")
private var _Lock: ImageVector? = null
