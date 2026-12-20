package com.maxrave.media3.ui

import android.view.TextureView
import androidx.media3.common.Player
import com.maxrave.domain.mediaservice.version.SurfaceOwnerToken
import com.maxrave.domain.mediaservice.version.SurfacePriority

/**
 * Pure priority/token arbiter for competing video surfaces (`PIP > FULLSCREEN > INLINE`).
 *
 * Kept free of Android types so preemption, delayed `onDispose` no-ops, and
 * fallback promotion can be unit-tested on plain JVM JUnit.
 */
class SurfaceOwnershipArbiter<T : Any> {
    private data class Entry<T : Any>(
        val token: SurfaceOwnerToken,
        val priority: SurfacePriority,
        val target: T,
    )

    private val entries = ArrayList<Entry<T>>()

    /** Current highest-priority owner, or null when no surface is registered. */
    fun activeTarget(): T? = activeEntry()?.target

    /** Current active owner token, or null when no surface is registered. */
    fun activeToken(): SurfaceOwnerToken? = activeEntry()?.token

    /**
     * Registers or updates [token] with [priority] and [target].
     * Returns the newly active target if ownership changed, or null if no rebind is needed.
     */
    fun claim(
        token: SurfaceOwnerToken,
        priority: SurfacePriority,
        target: T,
    ): ClaimResult<T> {
        val previous = activeEntry()
        entries.removeAll { it.token == token }
        entries.add(Entry(token = token, priority = priority, target = target))
        val next = activeEntry()
        return if (next != null && (previous?.token != next.token || previous.target !== next.target)) {
            ClaimResult.Bind(next.target)
        } else {
            ClaimResult.NoChange
        }
    }

    /**
     * Removes [token]. If [token] was NOT the active owner (e.g., a delayed
     * `INLINE.onDispose()` arriving after `FULLSCREEN` mounted), returns
     * [ReleaseResult.NoChange] so the active surface is never cleared by mistake.
     */
    fun release(token: SurfaceOwnerToken): ReleaseResult<T> {
        val previous = activeEntry()
        val removed = entries.removeAll { it.token == token }
        if (!removed || previous?.token != token) {
            return ReleaseResult.NoChange
        }
        val next = activeEntry()
        return if (next != null) {
            ReleaseResult.BindFallback(next.target)
        } else {
            ReleaseResult.Clear(previous.target)
        }
    }

    private fun activeEntry(): Entry<T>? = entries.maxByOrNull { it.priority.rank }

    sealed interface ClaimResult<out T : Any> {
        data object NoChange : ClaimResult<Nothing>

        data class Bind<T : Any>(
            val target: T,
        ) : ClaimResult<T>
    }

    sealed interface ReleaseResult<out T : Any> {
        data object NoChange : ReleaseResult<Nothing>

        data class BindFallback<T : Any>(
            val target: T,
        ) : ReleaseResult<T>

        data class Clear<T : Any>(
            val releasedTarget: T,
        ) : ReleaseResult<T>
    }
}

/** Priority-ordered registry binding companion video `Player` instances to Compose `TextureView`s. */
interface SurfaceRegistry {
    fun claim(
        token: SurfaceOwnerToken,
        priority: SurfacePriority,
        target: TextureView,
    )

    fun release(token: SurfaceOwnerToken)

    fun bindPlayer(player: Player?)
}

/** Default Android implementation of [SurfaceRegistry]. Must be called on the main thread. */
class DefaultSurfaceRegistry : SurfaceRegistry {
    private val arbiter = SurfaceOwnershipArbiter<TextureView>()
    private var boundPlayer: Player? = null

    override fun claim(
        token: SurfaceOwnerToken,
        priority: SurfacePriority,
        target: TextureView,
    ) {
        when (val result = arbiter.claim(token, priority, target)) {
            is SurfaceOwnershipArbiter.ClaimResult.Bind -> {
                boundPlayer?.setVideoTextureView(result.target)
            }

            SurfaceOwnershipArbiter.ClaimResult.NoChange -> {
                Unit
            }
        }
    }

    override fun release(token: SurfaceOwnerToken) {
        when (val result = arbiter.release(token)) {
            is SurfaceOwnershipArbiter.ReleaseResult.BindFallback -> {
                boundPlayer?.setVideoTextureView(result.target)
            }

            is SurfaceOwnershipArbiter.ReleaseResult.Clear -> {
                boundPlayer?.clearVideoTextureView(result.releasedTarget)
            }

            SurfaceOwnershipArbiter.ReleaseResult.NoChange -> {
                Unit
            }
        }
    }

    override fun bindPlayer(player: Player?) {
        if (boundPlayer === player) return
        val activeTarget = arbiter.activeTarget()
        if (activeTarget != null) {
            boundPlayer?.clearVideoTextureView(activeTarget)
        }
        boundPlayer = player
        if (player != null && activeTarget != null) {
            player.setVideoTextureView(activeTarget)
        }
    }
}