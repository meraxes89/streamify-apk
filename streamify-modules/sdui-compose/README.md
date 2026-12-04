# `:streamify-sdui-compose`

Compose Multiplatform UI rendering layer (`com.streamify.sdui.compose`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract`, `:streamify-sdui-core`, Compose Multiplatform (`runtime`, `foundation`, `material3`, `ui`).
- **No** direct imports from `composeApp`, `HomeBrain`, `Room`, `StreamifyNavigator`, or `SovereignGraphics` — call `SduiComposePorts` callbacks instead.

## `SduiComposePorts` — the app seam
Composable widget slots with graceful in-module fallback defaults, so the app overrides only
what it owns: `SduiTrackRow`, `SduiMediaCard`, `SduiGlassSurface` (liquid-glass), `SduiArtwork`
(Coil/palette pipeline), `SduiLocalSlot` (HomeBrain slots; `false` = render the server fallback
tree), `SduiIcon` (app icon set), plus non-composable `suspend loadPage(sourceKey, page)`
(Room/HomeBrain paging for `LocalDataBoundList`) and `onAction(action, context)`
(StreamifyNavigator / NavigationSeedStore dispatch).

## Rendering pipeline
- **`SduiRenderContext`** — runtime + ports + clock + current item scope; `resolveText`
  (null-safe), `visible` (predicate gate), `stateOf(ref)` (state-flow read), `withItem(...)`
  (item-scope copy for data-bound templates), motion tier / reduced-motion gating.
- **`SduiScreen`** — flat `LazyColumn` keyed by `sectionId` (`contentType = "sdui_section"`),
  `stickyHeader` support, reactive to `SduiRuntime.documentFlow` (patches re-render in place);
  `SduiOverlayHost` renders bottom-sheet/dialog overlays from `SduiScreenDocument.overlay`.
- **`SduiSection` / `SduiNode`** — exhaustive dispatch over the 20 node leaves (layouts:
  VStack/HStack/BoxOverlay/Grid/HorizontalCarousel/Spacer; atoms: TokenText/TokenButton/
  FilterChip/BadgePill/ProgressBar/TokenIcon/ArtworkImage; composites: GlassCard/GradientBanner/
  HeroCollapseHeader; domain: TrackRow/MediaCard; hybrid data: LocalSlot/LocalDataBoundList).
- **`SduiInteractiveWrapper`** — central `Modifier.sduiInteractive`: `minimumInteractiveComponentSize()`
  (≥ 48 dp) + full `SduiA11ySpec` semantics (role/heading/liveRegion/mergeDescendants/
  contentDescription/stateDescription) + click; `Modifier.sduiAutoMirror` for RTL mirroring.
- **`LocalDataBoundList`** — item templates resolved through the runtime store's item scope
  (`item.<field>` refs), initial page + generation-guarded pagination through the core
  `SectionPaginationState` actor, `${sectionId}__pager_footer` inline loading/retry footer
  (`sduiPagerFooterKey`), prefetch triggered from the host list scroll position.
- **`HeroCollapseHeader`** — scroll-driven collapse via the owning `LazyListState`
  (`collapseFraction`), parallaxed artwork, hero-key semantics; **`SduiHero`** —
  `heroArtworkRequestKey(uri, heroKey, w, h)` stable cache keying for StreamifyArtworkRequests
  so hero transitions reuse decodes.
- **`SduiDiagnosticsCard`** — native card rendering `SduiDiagnosticsSnapshot` (bundles, hot
  cache, telemetry stats, poisoned revisions, bounded recent-event log) with
  "Reset SDUI Cache" / "Reset Promos & Nudges" callbacks.
- **Token mappers** — `TypoToken`/`ColorToken`/`ElevationToken`/`ArtworkShapeToken`/
  `SduiTextOverflow`/`SduiAlignment`/`SduiEdgeInsets` → Compose equivalents (SUCCESS/WARNING
  borrow tertiary/secondary-container pairs until the app ships dedicated tokens — documented).
- RTL: logical `start`/`end` spacing via `PaddingValues`, `sduiAutoMirror` for directional glyphs.

## Tests (`src/commonTest/`) — 62 tests
Pure-logic coverage (no Robolectric needed — composables stay thin by design): a11y semantics
plan + role mapping table (including the TAB/LINK/HEADER null degradations of this Compose
build), auto-mirror truth table, pager footer state machine + prefetch boundary math, collapse
fraction clamping, hero key format/stability, gradient endpoint vectors, token mapper pins
(elevation steps 0/2/4/6/8/24 dp, content-scale singletons, overflow mapping incl. the
FADE→Ellipsis degradation).

## Building
Pre-integration standalone (module-local [settings.gradle.kts](settings.gradle.kts) mirroring
the root catalog and project paths; requires an Android SDK for the `android` target —
`jvmTest` runs on any JDK):

```bash
cd streamify-modules/sdui-compose && ../../gradlew jvmTest
```

Post-integration suggested root include:

```kotlin
include(":streamify-sdui-compose")
project(":streamify-sdui-compose").projectDir = File(streamifyDir, "sdui-compose")
```
