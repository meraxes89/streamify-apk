package com.kmpalette.palette.graphics

import androidx.compose.ui.graphics.ImageBitmap

class Palette(
    val swatches: List<Swatch> = emptyList(),
) {
    class Swatch(val rgb: Int, val population: Int)

    class Builder {
        fun generate(): Palette = Palette()
    }

    fun getDarkVibrantColor(defaultColor: Int): Int = defaultColor
    fun getDarkMutedColor(defaultColor: Int): Int = defaultColor
    fun getVibrantColor(defaultColor: Int): Int = defaultColor
    fun getMutedColor(defaultColor: Int): Int = defaultColor
    fun getLightVibrantColor(defaultColor: Int): Int = defaultColor
    fun getLightMutedColor(defaultColor: Int): Int = defaultColor
    fun getDominantColor(defaultColor: Int): Int = defaultColor

    companion object {
        fun from(bitmap: ImageBitmap): Builder = Builder()
    }
}
