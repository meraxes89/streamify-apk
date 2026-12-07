package com.streamify.brain.api

import com.streamify.brain.affect.AffectDiagnosticsSnapshot
import com.streamify.brain.config.HomeBrainConfig
import kotlinx.coroutines.flow.StateFlow

data class BrainDiagnosticsSnapshot(
    val priorVersion: Long = 0L,
    val priorLoadMs: Long = 0L,
    val priorRamBytes: Long = 0L,
    val droppedSignalCount: Long = 0L,
    val examinedImpressionRate: Double = 0.0,
    val activePolicyArm: String = "static-v1",
    val rollingEss30d: Double = 0.0,
    val drEstimateVsBaseline: Double = 0.0,
    val forceStaticPolicyV1: Boolean = false,
)

interface HomeBrain {
    val feed: StateFlow<HomeFeedSnapshot>

    val tasteCore: TasteCore

    fun currentConfig(): HomeBrainConfig

    fun onEvent(event: HomeEvent)

    suspend fun refresh(forceRemote: Boolean = false)

    suspend fun applyStagedRefresh()

    suspend fun saveCalibration(
        artists: List<AnchorArtist>,
        genres: List<GenreId>,
    )

    fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig)

    /** Read-only affect diagnostics for the admin panel; null when the layer is unavailable. */
    fun affectDiagnostics(): AffectDiagnosticsSnapshot? = null

    /** Read-only OPE, prior asset, and WAL durability diagnostics for the admin panel. */
    suspend fun brainDiagnostics(): BrainDiagnosticsSnapshot? = null

    /** Ephemeral Trust-Repair directive active for UI/queue adaptation. */
    fun undoTrustRepair(): Set<String> = emptySet()

    fun close() {}
}
