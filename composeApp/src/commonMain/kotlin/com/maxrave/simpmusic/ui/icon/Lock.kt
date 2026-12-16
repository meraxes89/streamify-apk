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
                        moveTo(6f, 21f)
                        quadToRelative(-0.825f, 0f, -1.412f, -0.587f)
                        reflectiveQuadTo(4f, 19f)
                        verticalLineTo(10.5f)
                        quadToRelative(0f, -0.825f, 0.588f, -1.412f)
                        reflectiveQuadTo(6f, 8.5f)
                        horizontalLineToRelative(1f)
                        verticalLineTo(6.5f)
                        quadToRelative(0f, -1.8f, 1.463f, -2.9f)
                        reflectiveQuadTo(12f, 2.5f)
                        reflectiveQuadToRelative(3.538f, 1.1f)
                        reflectiveQuadTo(17f, 6.5f)
                        verticalLineToRelative(2f)
                        horizontalLineToRelative(1f)
                        quadToRelative(0.825f, 0f, 1.413f, 0.588f)
                        reflectiveQuadTo(20f, 10.5f)
                        verticalLineTo(19f)
                        quadToRelative(0f, 0.825f, -0.587f, 1.413f)
                        reflectiveQuadTo(18f, 21f)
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
                        moveTo(9f, 8.5f)
                        horizontalLineToRelative(6f)
                        verticalLineTo(6.5f)
                        quadToRelative(0f, -1.1f, -0.875f, -1.8f)
                        reflectiveQuadTo(12f, 4f)
                        reflectiveQuadToRelative(-2.125f, 0.7f)
                        reflectiveQuadTo(9f, 6.5f)
                        close()
                    }
                }.buildSimpIcon()
        return _Lock!!
    }

@Suppress("ktlint:standard:property-naming")
private var _Lock: ImageVector? = null
