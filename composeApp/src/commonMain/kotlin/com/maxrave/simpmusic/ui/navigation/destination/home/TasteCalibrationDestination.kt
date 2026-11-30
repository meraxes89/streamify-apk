package com.maxrave.simpmusic.ui.navigation.destination.home

import kotlinx.serialization.Serializable

/**
 * Full-screen Spotify-style Taste Calibration flow (`S16 HomeBrain`).
 *
 * Opened automatically once post-auth when `has_completed_taste_calibration == false`,
 * or pushed from Settings (`isEditMode = true`) to refine the listener's anchor artists and genres.
 */
@Serializable
data class TasteCalibrationDestination(
    val isEditMode: Boolean = false,
)
