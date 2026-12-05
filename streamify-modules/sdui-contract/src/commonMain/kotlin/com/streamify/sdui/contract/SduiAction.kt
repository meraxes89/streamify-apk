/**
 * The closed action vocabulary dispatched by the runtime to the host shell (navigation,
 * clipboard, events, state writes) plus the three-tier state scope enum.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Persistence scope of a state binding. EPHEMERAL_SCREEN dies with the screen instance;
 * DEVICE_PERSISTED survives restarts on this device; PROFILE_PERSISTED follows the user's
 * profile across devices.
 */
@Serializable
enum class SduiStateScope {
    @SerialName("ephemeral_screen") EPHEMERAL_SCREEN,
    @SerialName("device_persisted") DEVICE_PERSISTED,
    @SerialName("profile_persisted") PROFILE_PERSISTED,
}

/**
 * A user-intent verb emitted by interactive nodes and dispatched by the runtime. Sealed so the
 * shell can exhaustively route every wire action (plus [Custom] for app-registered handlers).
 */
@Serializable
sealed interface SduiAction {
    /**
     * In-app navigation.
     *
     * @property route route id matched against [ShellConfig.deepLinkAllowlist] by the validator.
     * @property entryMode optional push/replace/modal override (defaults to the document's mode).
     */
    @Serializable
    @SerialName("navigate")
    data class Navigate(
        val route: String,
        val entryMode: SduiEntryMode? = null,
    ) : SduiAction

    /**
     * Opens a URL; https-only targets are enforced by the validator.
     *
     * @property external true = system browser, false = in-app web view.
     */
    @Serializable
    @SerialName("open_url")
    data class OpenUrl(
        val url: String,
        val external: Boolean = true,
    ) : SduiAction

    /**
     * Emits a named event to the host app (analytics, cross-feature signals).
     *
     * @property name event name, e.g. "sdui.cta_tapped".
     * @property payload free-form JSON attached to the event.
     */
    @Serializable
    @SerialName("emit")
    data class Emit(
        val name: String,
        val payload: JsonObject? = null,
    ) : SduiAction

    /**
     * Writes a value into the state store at [ref] (path must match [SduiIds.STATE_REF]).
     */
    @Serializable
    @SerialName("set_state")
    data class SetState(
        val ref: String,
        val value: SduiExpr,
    ) : SduiAction

    /**
     * Copies localized text to the system clipboard.
     */
    @Serializable
    @SerialName("copy")
    data class CopyToClipboard(val text: SduiText) : SduiAction

    /**
     * App-registered custom action handler; the runtime looks up [actionId] in the host's
     * action-handler registry and passes [params] through verbatim.
     */
    @Serializable
    @SerialName("custom")
    data class Custom(
        val actionId: String,
        val params: JsonObject? = null,
    ) : SduiAction

    /**
     * Starts or queues playback for a single media item, optionally within a contextual list.
     */
    @Serializable
    @SerialName("play_media")
    data class PlayMedia(
        val mediaId: String,
        val listKey: String? = null,
        val index: Int? = null,
        val mode: SduiPlayMode = SduiPlayMode.REPLACE_QUEUE,
    ) : SduiAction

    /**
     * Starts playback for an album, playlist, artist, or mix collection.
     */
    @Serializable
    @SerialName("play_collection")
    data class PlayCollection(
        val collectionId: String,
        val collectionType: String,
        val shuffle: Boolean = false,
    ) : SduiAction

    /**
     * Enqueues a single media item into the active queue.
     */
    @Serializable
    @SerialName("enqueue_media")
    data class EnqueueMedia(
        val mediaId: String,
        val position: SduiEnqueuePosition = SduiEnqueuePosition.NEXT,
    ) : SduiAction

    /**
     * Opens the native context menu / bottom sheet for a media item.
     */
    @Serializable
    @SerialName("open_media_menu")
    data class OpenMediaMenu(
        val mediaId: String,
        val listKey: String? = null,
    ) : SduiAction

    /**
     * Toggles saved/liked library state for an entity.
     */
    @Serializable
    @SerialName("toggle_library_save")
    data class ToggleLibrarySave(
        val entityId: String,
        val entityType: String,
    ) : SduiAction
}

/**
 * Queue replacement strategy for [SduiAction.PlayMedia].
 */
@Serializable
enum class SduiPlayMode {
    @SerialName("replace_queue") REPLACE_QUEUE,
    @SerialName("play_next") PLAY_NEXT,
    @SerialName("append") APPEND,
}

/**
 * Queue insertion position for [SduiAction.EnqueueMedia].
 */
@Serializable
enum class SduiEnqueuePosition {
    @SerialName("next") NEXT,
    @SerialName("end") END,
}
