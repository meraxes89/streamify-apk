package com.streamify.navigation

/**
 * Explicit capability gates for navigation motion and shared-element hero morphs.
 * Callers must pass real platform/user settings; nothing is hardcoded.
 */
object NavigationCapability {
    /**
     * Shared-element hero morphs require both motion to be enabled and a hardware-backed
     * rasterizer (Tier 4 software rasterizers fall back to standard transitions).
     */
    fun heroesAllowed(
        reduceMotion: Boolean,
        tier4SoftwareRasterizer: Boolean,
    ): Boolean = !reduceMotion && !tier4SoftwareRasterizer

    /**
     * Route transition animations are disabled when the user requests reduced motion.
     */
    fun motionAllowed(reduceMotion: Boolean): Boolean = !reduceMotion
}
