package com.maxrave.simpmusic.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Beamed pair of notes, filled — what the lyric strip shows through an
 * instrumental section. Kang of BitChord's `Instrumental` glyph
 * (GPL-3.0; maintainer-directed): no Material Symbols glyph is a bare beamed
 * pair (`MusicNote` is a single flagged note), so the path is ported in the
 * generated-file shape instead of fetched.
 */
@Suppress("CheckReturnValue")
val SimpIcons.Instrumental: ImageVector
  get() {
    if (_Instrumental != null) {
      return _Instrumental!!
    }
    _Instrumental =
      ImageVector.Builder(
          name = "Instrumental",
          defaultWidth = 24.dp,
          defaultHeight = 24.dp,
          viewportWidth = 24f,
          viewportHeight = 24f,
        )
        .apply {
          path(
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            stroke = null,
            strokeAlpha = 1f,
            strokeLineWidth = 1f,
            strokeLineCap = StrokeCap.Butt,
            strokeLineJoin = StrokeJoin.Bevel,
            strokeLineMiter = 1f,
            pathFillType = PathFillType.EvenOdd,
          ) {
            moveTo(19.952f, 1.651f)
            arcToRelative(0.75f, 0.75f, 0f, false, true, 0.298f, 0.599f)
            verticalLineTo(16.303f)
            arcToRelative(3f, 3f, 0f, false, true, -2.176f, 2.884f)
            lineToRelative(-1.32f, 0.377f)
            arcToRelative(2.553f, 2.553f, 0f, true, true, -1.403f, -4.909f)
            lineToRelative(2.311f, -0.66f)
            arcToRelative(1.5f, 1.5f, 0f, false, false, 1.088f, -1.442f)
            verticalLineTo(6.994f)
            lineToRelative(-9f, 2.572f)
            verticalLineToRelative(9.737f)
            arcToRelative(3f, 3f, 0f, false, true, -2.176f, 2.884f)
            lineToRelative(-1.32f, 0.377f)
            arcToRelative(2.553f, 2.553f, 0f, true, true, -1.402f, -4.909f)
            lineToRelative(2.31f, -0.66f)
            arcToRelative(1.5f, 1.5f, 0f, false, false, 1.088f, -1.442f)
            verticalLineTo(5.25f)
            arcToRelative(0.75f, 0.75f, 0f, false, true, 0.544f, -0.721f)
            lineToRelative(10.5f, -3f)
            arcToRelative(0.75f, 0.75f, 0f, false, true, 0.658f, 0.122f)
            close()
          }
        }
        .buildSimpIcon()
    return _Instrumental!!
  }

private var _Instrumental: ImageVector? = null
