# `:streamify-sdui-compose`

Compose Multiplatform UI rendering layer (`com.streamify.sdui.compose`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract`, `:streamify-sdui-core`, Compose Multiplatform (`runtime`, `foundation`, `material3`, `ui`).
- **No** direct imports from `composeApp`, `HomeBrain`, `Room`, `StreamifyNavigator`, or `SovereignGraphics` — call `SduiComposePorts` callbacks instead.

## Responsibilities
- `SduiInteractiveWrapper`: central `Modifier.minimumInteractiveComponentSize()` (`>= 48.dp`) + `SduiA11ySpec` semantics (`heading`, `liveRegion`, `mergeDescendants`, `contentDescription`, `stateDescription`).
- `SduiScreenRenderer` & `SduiSectionRenderer`: flat `LazyColumn` keyed by `sectionId` + `contentType`, sticky header/footer, `${sectionId}__pager_footer` inline loading/retry footer, and RTL logical `start`/`end` spacing + `autoMirrorInRtl`.
- Layout & tokenized atom composables (`VStack`, `HStack`, `BoxOverlay`, `HorizontalCarousel`, `Grid`, `TokenText`, `TokenButton`, `FilterChip`, `BadgePill`, `ProgressBar`).
- `SduiComposePorts` interface for domain widgets (`TrackRow`, `MediaCard`, `GlassCard`, `ArtworkImage`, `LocalSlot`, `onAction`).
- Native `SduiDiagnosticsCard` rendering `SduiDiagnosticsSnapshot` + `"Reset SDUI Cache"` / `"Reset Promos & Nudges"` callbacks.
