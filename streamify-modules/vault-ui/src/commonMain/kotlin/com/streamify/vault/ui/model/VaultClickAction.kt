package com.streamify.vault.ui.model

/** What a primary-click on a browser item should do, given held modifiers. */
enum class VaultClickAction {
    /** Folder opens; file opens the inspector. */
    INSPECT_OR_OPEN,

    /** Toggle this item in the selection. */
    TOGGLE_SELECTION,

    /** Extend the selection range from the anchor to this item (Shift held). */
    RANGE_SELECT,
}

/**
 * Pure routing decision shared by grid/list click handlers (unit-tested).
 * Mirrors the shipped UI: Shift+click ranges only while selecting, Ctrl/Cmd+click
 * toggles even to *enter* selection, plain click toggles while selecting.
 */
fun vaultClickAction(
    selectionActive: Boolean,
    shiftHeld: Boolean,
    ctrlHeld: Boolean,
): VaultClickAction =
    when {
        shiftHeld && selectionActive -> VaultClickAction.RANGE_SELECT
        ctrlHeld || selectionActive -> VaultClickAction.TOGGLE_SELECTION
        else -> VaultClickAction.INSPECT_OR_OPEN
    }