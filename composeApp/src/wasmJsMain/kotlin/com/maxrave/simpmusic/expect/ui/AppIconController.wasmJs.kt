package com.maxrave.simpmusic.expect.ui

actual object AppIconController {
    actual val isSupported: Boolean = false

    actual fun current(platformContext: Any?): AppIconVariant = AppIconVariant.Default

    actual fun apply(
        platformContext: Any?,
        variant: AppIconVariant,
    ) = Unit
}
