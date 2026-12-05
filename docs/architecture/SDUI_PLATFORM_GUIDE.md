# SDUI Platform Guide (`S26`)

> Authoritative capability, screen-hosting, security, and authoring guide for Streamify's Server-Driven UI (SDUI) platform.
> See also: [S26 — SDUI platform](../systems/S26-sdui-platform.md) and [ADR-019](../adr/ADR-019-server-driven-ui-platform.md).

---

## 1. Architecture & Module Map

Streamify's SDUI platform is split into four isolated modules plus thin `composeApp` platform wiring, with zero edits to `core/`.

| Module / Package | Role | Targets | Key Entry Points |
|---|---|---|---|
| `:streamify-sdui-contract` (`com.streamify.sdui.contract`) | Pure-KMP serializable schema, 20-node hierarchy, expressions, actions, patches, tokens, signed envelopes, limits | `android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64` | `SduiScreenDocument`, `SduiNode`, `SduiAction`, `SduiExpr`, `SduiPatchDocument`, `SignedEnvelope`, `ShellConfig`, `SduiLimits` |
| `:streamify-sdui-core` (`com.streamify.sdui.core`) | Pure-KMP runtime: bundle store, Ed25519/SHA-256 verifier, preloader, validator, patch engine, expr evaluator, text resolver, state store, bucketer, trigger engine, circuit breaker, telemetry, diagnostics | `android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64` | `SduiRuntime`, `SduiBundleStore`, `SduiEnvelopeVerifier`, `SduiPreloader`, `SduiValidator`, `SduiCircuitBreaker`, `SduiDiagnosticsCollector` |
| `:streamify-sdui-compose` (`com.streamify.sdui.compose`) | Pure-KMP Compose Multiplatform renderer & diagnostics UI | `android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64` | `SduiScreen`, `SduiOverlayHost`, `SduiComposePorts`, `SduiDiagnosticsCard`, `SduiTokenMapper` |
| `:tools-sdui-studio` (`com.streamify.sdui.studio`) | Authoring Kotlin DSL, canonical JSON encoder, schema diff, validator runner, Ed25519 signer CLI | `jvm` | `Main` CLI (`validate`, `diff`, `sign`, `keygen`, `schema`), `sduiScreen` DSL, `EnvelopeSigner` |
| `composeApp` (`com.streamify.sdui`) | Koin DI, platform adapters, screen coordinator, Compose ports, startup preloading, screen hosting | All app targets | `sduiModule`, `SduiRuntimeConfig`, `SduiScreenCoordinator`, `StreamifySduiComposePorts`, `SduiCryptoAdapter`, `DataStoreSduiStorageAdapter`, `KtorSduiNetworkAdapter` |

```mermaid
flowchart TD
    Startup["App.kt Startup (Dispatchers.Default)"] --> ColdBoot["SduiPreloader.coldBoot"]
    ColdBoot --> LocalVerify["SduiEnvelopeVerifier (LOCAL_CACHE_BOOT: Ed25519 + SHA-256)"]
    LocalVerify --> HotCache["HotBundleMemoryCache (LRU, max 8)"]

    Startup --> WarmRefresh["SduiPreloader.warmRefresh (with ETag)"]
    WarmRefresh --> Primary["Primary Edge CDN (sdui.streamify.app)"]
    Primary -->|HTTP 200| NetVerify["SduiEnvelopeVerifier (NETWORK_INGEST: Ed25519 + SHA-256 + TTL + anti-rollback)"]
    Primary -->|HTTP 304| HotCache
    Primary -->|Transport / 0 / 5xx| FallbackCDN["Fallback GitHub Raw (jittered backoff)"]
    FallbackCDN -->|HTTP 200| NetVerify
    NetVerify --> Persist["DataStoreSduiStorageAdapter (sdui.bundle.<screenId>)"]
    Persist --> HotCache

    HomeHost["HomeScreen.kt -> SduiScreenCoordinator"] --> KillCheck{"Kill switch or missing cache?"}
    KillCheck -->|Yes| NativeFallback["Native HomeScreen Feed"]
    KillCheck -->|No| BreakerCheck{"Poisoned or Validator fail?"}
    BreakerCheck -->|Yes| NativeFallback
    BreakerCheck -->|No| Arm["breaker.armRenderAttempt (persists pre-render strike)"]
    Arm -->|Tripped| NativeFallback
    Arm -->|OK| Render["SduiScreen + SduiOverlayHost"]
    Render -->|withFrameNanos commits| Healthy["markRenderHealthy (clears strike)"]
```

---

## 2. Which Screens Are Wired, Where, and How

### Current Integration Points

| Location | `screenId` / Scope | How It Works |
|---|---|---|
| [App.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/App.kt) | Tiered startup preloader (`BOOT_CRITICAL`: `["home"]`; `IDLE_PREFETCH`: `["search_explore", "library"]`) | Cold-boots and warm-refreshes `"home"` on `Dispatchers.Default`; 3s post-startup, warm-refreshes `IDLE_SOURCES` (`search_explore`, `library`) without blocking launch. |
| [HomeScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/HomeScreen.kt) | `"home"` (`SduiRuntimeConfig.HOME_SCREEN_ID`) | Collects `sduiCoordinator.stateFor("home")`, renders `SduiScreen` + `SduiOverlayHost` with `SduiPlaybackStatePort` & `SduiMediaContextRegistry`, calls `markRenderHealthy` inside `withFrameNanos`, and falls back to native `HomeScreen`. |
| [SearchScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/SearchScreen.kt) | `"search_explore"` (zero-query explore only) | Wraps `SearchUIType.EMPTY` in `SduiHostedScreen`; active search input, suggestions, history, and results stay 100% native. |
| [LibraryScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/library/LibraryScreen.kt) | `"library"` (`YOUR_LIBRARY` view) | Wraps the main `YOUR_LIBRARY` body in `SduiHostedScreen` with deterministic native fallback. |
| [ArtistScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/ArtistScreen.kt) | `"artist_detail"` (`ON_DEMAND_CACHED`, parameterized) | Wraps `ArtistScreen` in `SduiHostedScreen` with `entityKey = channelId` and `param.entityId`/`param.entityType`, reusing 1 signed template across artists. |
| [PlaylistScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/PlaylistScreen.kt) | `"playlist_detail"` (`ON_DEMAND_CACHED`, parameterized) | Wraps `PlaylistScreen` in `SduiHostedScreen` with `entityKey = id` and `param.entityId`/`param.entityType`, reusing 1 signed template across playlists. |
| [NowPlayingScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/player/NowPlayingScreen.kt) | `"player_overlays"` (`ON_DEMAND_CACHED`, overlay-only) | Attaches `SduiPlayerOverlayHost` for low-frequency promotional/info sheets only; the 60 Hz native player controls and seekbar remain 100% native. |
| [AdminDashboardScreen.kt](file:///data/data/com.termux/files/home/streamify-apk/composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminDashboardScreen.kt) | `"SDUI"` tab (`AdminSduiTab`) | Displays `SduiDiagnosticsCard`, active LRU runtime count (`<= 3`), and per-screen kill-switch toggles for every `SduiScreenSpec`. |

### Current Wiring Scope & Known Gaps

Be aware of these exact boundaries in the current `main` wiring before authoring bundles:

1. **Only `"home"` is preloaded and hosted**: `SduiRuntimeConfig.DEFAULT_SOURCES` contains only `sourceFor("home")`, and `HomeScreen.kt` is the only content screen consuming `SduiScreenCoordinator`.
2. **Default `StreamifySduiComposePorts` on `HomeScreen`**: `HomeScreen.kt` constructs `StreamifySduiComposePorts(navigator, navController, scope)` without passing `backdrop`, `slotContent`, `pageLoaders`, or `customHandlers`. As a result:
   - `GlassCard` falls back to Material `Surface` rather than `Modifier.liquidGlass`.
   - `LocalSlot` renders its `fallback` / `emptyContent` children.
   - `LocalDataBoundList` pagination `loadPage` returns `null` unless `pageLoaders` is supplied.
   - `Custom` actions are no-ops unless `customHandlers` is supplied.
3. **Domain widgets are state-driven, not `HomeBrain`-backed**: `SduiTrackRow` and `SduiMediaCard` read `item.title`, `item.subtitle`, `item.artworkUri`, and `item.index` from `SduiRenderContext.stateOf(...)`. They do not directly query `HomeBrain` or trigger playback unless wired via `Custom` / `Emit` handlers.
4. **String resources**: `ComposeStringResAdapter` in `SduiModule.kt` currently holds an empty map, so prefer `LocalizedMap`, `TableRef`, `Plural`, or `Literal` for bundle copy until resource keys are registered.

### How to Host SDUI on Another Screen

1. Register `sourceFor("<screenId>")` in `SduiRuntimeConfig.DEFAULT_SOURCES` (or pass a screen-specific `SduiBundleSource` to `SduiPreloader`).
2. Add any new internal routes to `SduiRuntimeConfig.DEFAULT_SHELL_CONFIG.deepLinkAllowlist` and `SduiRouteMapper` (`StreamifySduiComposePorts.kt`).
3. In the target Composable, collect `sduiCoordinator.stateFor("<screenId>")`, call `sduiCoordinator.loadScreen("<screenId>")` in `LaunchedEffect`, render `SduiScreen` + `SduiOverlayHost` when `Ready`, call `markRenderHealthy` after `withFrameNanos`, and keep the native screen content as the `Fallback` branch.
4. Pass any screen-specific `slotContent`, `pageLoaders`, `customHandlers`, or `backdrop` into `StreamifySduiComposePorts`.

---

## 3. Document Model & Capabilities

### `SduiScreenDocument` & Structural Limits

Defined in `streamify-modules/sdui-contract/src/commonMain/kotlin/com/streamify/sdui/contract/SduiScreen.kt` and `SduiIds.kt`:

- **Document fields**: `schemaVersion`, `screenId`, `revision`, `title: SduiText?`, `entryMode` (`push` | `replace` | `modal`), `chrome` (`topBarHidden`, `title`, `backgroundColor`, `immersive`, `motionTier`: `reduced` | `standard` | `enhanced`), `overlay` (`presentation`: `bottom_sheet` | `dialog`, `initialDetent`: `hidden` | `peek` | `half` | `full`, `dismissible`, `section`), `state` declarations, `experiments`, `triggers`, `tables`, and `sections`.
- **`SduiSection`**: `sectionId`, `title`, `stickyHeader`, `stickyFooter`, `pagination` (`sourceKey`, `pageSize` 1..100, `maxPages` 1..50, `initialPageCount` 1..`maxPages`, `prefetchDistance` 0..50), `triggerId`, `a11y`, `children`.
- **Hard limits (`SduiLimits`)**:
  - `MAX_SECTIONS = 60`
  - `MAX_TREE_DEPTH = 8`
  - `MAX_TOTAL_NODES = 600`
  - `MAX_PAYLOAD_BYTES = 256 * 1024` (256 KiB)
  - `MAX_EXPR_DEPTH = 5`
  - `MAX_SECTIONS_PER_PATCH = 10`
- **ID grammar (`SduiIds`)**:
  - `screenId`, `sectionId`, `node.meta.id`, `slotKey`, `sourceKey`: `^[a-z][a-z0-9_]{0,63}$`
  - `stateRef`: `^(?=.{1,128}$)[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)*$`

### All 20 `SduiNode` Types

Every node carries `meta: SduiNodeMeta(id, a11y, visibleWhen, testTag)`. JSON polymorphism uses `classDiscriminator = "type"`.

| Family | Type (`@SerialName`) | Key Properties | Notes |
|---|---|---|---|
| **Layout** | `VStack` (`"v_stack"`) | `children`, `spacing`, `alignment`, `padding` | Vertical stack (`Column`) |
| **Layout** | `HStack` (`"h_stack"`) | `children`, `spacing`, `alignment`, `padding` | Horizontal stack (`Row`) |
| **Layout** | `BoxOverlay` (`"box_overlay"`) | `children`, `alignment`, `padding` | Layered `Box` |
| **Layout** | `Grid` (`"grid"`) | `children`, `columns` (default 2), `verticalSpacing`, `horizontalSpacing`, `padding` | Multi-column grid |
| **Layout** | `HorizontalCarousel` (`"horizontal_carousel"`) | `children`, `itemSpacing`, `peekStartDp`, `peekEndDp`, `snap` | Horizontal `LazyRow` |
| **Layout** | `Spacer` (`"spacer"`) | `heightDp`, `widthDp` | Fixed spacing |
| **Atom** | `TokenText` (`"token_text"`) | `text`, `typo`, `color`, `maxLines`, `overflow` (`clip`\|`ellipsis`\|`fade`) | Tokenized typography |
| **Atom** | `TokenButton` (`"token_button"`) | `label`, `action`, `style` (`filled`\|`tonal`\|`outlined`\|`text`), `icon`, `enabledWhen` | Reactive enablement |
| **Atom** | `FilterChip` (`"filter_chip"`) | `label`, `selectedRef`, `action`, `leadingIcon` | Reads boolean state ref |
| **Atom** | `BadgePill` (`"badge_pill"`) | `text`, `color` | Compact pill badge |
| **Atom** | `ProgressBar` (`"progress_bar"`) | `progressRef`, `color`, `trackColor` | Determinate (`0..1`) or indeterminate |
| **Atom** | `TokenIcon` (`"token_icon"`) | `icon`, `sizeDp` (default 24), `tint`, `action` | Requires `a11y.contentDescription` when clickable |
| **Atom** | `ArtworkImage` (`"artwork_image"`) | `artworkUri`, `shape`, `contentDescription`, `decorative`, `heroKey`, `contentScale` (`fit`\|`crop`\|`fill_bounds`) | Requires `contentDescription` unless `decorative = true` |
| **Composite** | `GlassCard` (`"glass_card"`) | `children`, `elevation`, `padding`, `cornerRadiusDp`, `action` | Uses `SduiComposePorts.SduiGlassSurface` |
| **Composite** | `GradientBanner` (`"gradient_banner"`) | `children`, `colors`, `direction` (`horizontal`\|`vertical`\|`diagonal`), `padding`, `action` | Multi-stop gradient container |
| **Composite** | `HeroCollapseHeader` (`"hero_collapse_header"`) | `title`, `subtitle`, `artworkUri`, `heroKey`, `collapsedHeightDp` (96), `expandedHeightDp` (280) | Scroll-linked header at section top level |
| **Domain** | `TrackRow` (`"track_row"`) | `trackRef`, `showArtwork`, `showIndex`, `heroKey` | Delegated to `SduiComposePorts.SduiTrackRow` |
| **Domain** | `MediaCard` (`"media_card"`) | `mediaRef`, `variant` (`compact`\|`wide`\|`hero`), `heroKey` | Delegated to `SduiComposePorts.SduiMediaCard` |
| **Data** | `LocalSlot` (`"local_slot"`) | `slotKey`, `fallback`, `loadingContent`, `emptyContent` | Host-injected composable slot with fallback tree |
| **Data** | `LocalDataBoundList` (`"local_data_bound_list"`) | `sourceKey`, `itemTemplate` (non-empty), `emptyContent`, `loadingContent`, `pagination` | Paged list binding `item.*` per row; includes `SduiPagerFooter` retry |

### Design Tokens (`SduiTokens.kt`)

- **`TypoToken`** (15): `display_large|medium|small`, `headline_large|medium|small`, `title_large|medium|small`, `body_large|medium|small`, `label_large|medium|small`.
- **`ColorToken`** (31): Material 3 semantic roles (`primary`, `on_primary`, `primary_container`, `on_primary_container`, `secondary`, `on_secondary`, `secondary_container`, `on_secondary_container`, `tertiary`, `on_tertiary`, `tertiary_container`, `on_tertiary_container`, `error`, `on_error`, `error_container`, `on_error_container`, `background`, `on_background`, `surface`, `on_surface`, `surface_variant`, `on_surface_variant`, `outline`, `outline_variant`, `inverse_surface`, `inverse_on_surface`, `success`, `on_success`, `warning`, `on_warning`, `scrim`).
- **`ElevationToken`** (6): `none`, `level_1`..`level_5`.
- **`ArtworkShapeToken`** (6): `square`, `rounded_small`, `rounded_medium`, `rounded_large`, `circle`, `stadium`.

### Localization & Text (`SduiText`)

- `Literal` (`"literal"`): raw string.
- `ResKey` (`"res"`): `key` + `args: List<SduiExpr>` resolved via `SduiStringResPort`.
- `LocalizedMap` (`"map"`): BCP-47 fallback chain (exact locale → primary subtag → `"en"` → single entry).
- `TableRef` (`"table"`): looks up `document.tables[tableId][key]` (restricted to `LocalizedMap` or `Literal`) with positional `{0}`.. interpolation.
- `Plural` (`"plural"`): CLDR plural categories (`zero`, `one`, `two`, `few`, `many`, `other`) via `SduiPluralRules` over `countRef`.
- Interpolated arguments are wrapped in Unicode bidi isolation (`\u2068...\u2069`).

### State, Expressions & Predicates

- **State Scopes (`SduiStateScope`)**:
  - `ephemeral_screen`: in-memory per `SduiRuntime` instance.
  - `device_persisted`: persisted under `sdui_v1_device_persisted_<ref>` in `DataStoreSduiStorageAdapter`.
  - `profile_persisted`: persisted under `sdui_v1_profile_persisted_<ref>`.
  - `SduiValidator` requires every referenced state key to be declared in `document.state`, except `exp.*` (experiment variants, writable) and `item.*` (read-only inside `LocalDataBoundList.itemTemplate`).
- **`SduiExpr`** (10 types): `bool`, `int`, `double`, `string`, `null`, `ref`, `list`, `unary` (`not`, `neg`), `binary` (`and`, `or`, `add`, `sub`, `mul`, `div`, `mod`, `min`, `max`, `eq`, `ne`, `lt`, `le`, `gt`, `ge`, `coalesce`), `cond` (`condition`, `thenExpr`, `elseExpr`). Max depth: `5`.
- **`SduiPredicate`** (4 types): `not`, `all`, `any`, `cmp` (`eq`, `ne`, `lt`, `le`, `gt`, `ge`, `in`, `not_in`, `starts_with`, `ends_with`, `contains`).

### Actions & Deep-Link Routing (`SduiAction`)

| Action (`@SerialName`) | Fields | Runtime Handling in `StreamifySduiComposePorts` |
|---|---|---|
| `Navigate` (`"navigate"`) | `route`, `entryMode?` | Validated against `ShellConfig.deepLinkAllowlist` (blocks `admin`, `..`, `\`). `SduiRouteMapper` resolves `home`, `search`, `library`, `settings`, `notifications`, `analytics`, `wrapped`, `mix_for_you`, `taste_calibration`, and `mood/<arg>`, `playlist/<arg>`, `album/<arg>`, `artist/<arg>`, `podcast/<arg>`, `browse/<arg>`. |
| `OpenUrl` (`"open_url"`) | `url`, `external` | Enforces strict `https://` when `ShellConfig.httpsOnly = true`. |
| `Emit` (`"emit"`) | `name`, `payload?` | Invokes `onEmitEvent` callback. |
| `SetState` (`"set_state"`) | `ref`, `value: SduiExpr` | Evaluates `value` and writes to `SduiRuntimeStore`. |
| `CopyToClipboard` (`"copy"`) | `text: SduiText` | Resolves text and invokes `onCopyText`. |
| `Custom` (`"custom"`) | `actionId`, `params?` | Dispatches to `customHandlers[actionId]`. |

### Incremental Patching (`SduiPatchDocument`)

`SduiPatchEngine` validates patches against `baseRevision` and `SduiLimits.MAX_SECTIONS_PER_PATCH` (10) before applying:
- `insert_after`: inserts `sections` after `afterSectionId`.
- `replace_section`: replaces `sectionId`.
- `remove_section`: removes `sectionId`.
- `update_state`: passes state updates to `SduiRuntimeStore`.
- `append_section_items`: appends `items` to `sectionId`.

### Experiments & Triggers

- **Experiments (`SduiExperimentBucketer`)**: Deterministic FNV-1a 64-bit hash (`0..9999`) over `"<salt|name>|<name>|<subjectKey>"`, persisted in `device_persisted` as `exp.<name>` so assignments stay sticky.
- **Triggers (`SduiTriggerEngine`)**: Evaluates `event` name, `conditions` predicate, `cooldownMs`, `maxPerDay`, `minSessionGapMs`, and `MAX_CASCADE_DEPTH = 8`. Impressions persist in `device_persisted` (`sdui.trigger.<id>.*`).

---

## 4. Security, Delivery & Resilience

- **Signed Envelopes (`SignedEnvelope`)**:
  - `schemaVersion = 1`, `algorithm = "ed25519"`, `keyId = "sdui-2026-primary"` (pinned to `PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX`).
  - Domain-separated v2 transcript: `streamify-sdui-envelope-v2|$schemaVersion|$keyId|$algorithm|$screenId|$revision|$timestampMs|${expiresAtMs ?: ""}|$nonce|$payloadSha256`.
  - `VerifyMode.NETWORK_INGEST` enforces Ed25519 signature, SHA-256 hex match, `screenId` match, clock-skewed TTL (`maxClockSkewMs = 10 min`, `defaultTtlMs = 24 h`), anti-rollback (`revision >= minRevision`), and optional nonce replay protection.
  - `VerifyMode.LOCAL_CACHE_BOOT` enforces Ed25519 + SHA-256 + `screenId` without rejecting offline/expired caches.
  - Verification runs in pure Kotlin (`PureKotlinEd25519` + FIPS 180-4 SHA-256) across all targets.
- **Delivery (`SduiBundleStore`)**:
  - Primary URL: `https://sdui.streamify.app/v1/screens/<screenId>.json`
  - Fallback URL: `https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/sdui/screens/<screenId>.json`
  - Uses `If-None-Match` ETag revalidation (`304 Not Modified`), falls back only on transport error / HTTP `0` / HTTP `>= 500` with jittered backoff, and caps network payloads at `512 KiB` in `KtorSduiNetworkAdapter` (`followRedirects = false`).
- **Circuit Breaker & Kill Switch**:
  - `SduiCircuitBreaker` arms a persisted strike (`armRenderAttempt`) before rendering and clears it (`markRenderHealthy`) only after `withFrameNanos` commits. Reaching `failureThreshold = 3` for `(screenId, revision, appVersionCode)` poisons that revision and restores native fallback until a new revision or app upgrade arrives.
  - `ShellConfig.killSwitch.active` immediately forces `SduiScreenUiState.Fallback`.
- **Diagnostics & Telemetry**:
  - `RateLimitedSduiTelemetry` (60/min token bucket, 5 s dedupe) feeds `SduiDiagnosticsCollector` (50-event ring buffer, scrubs URL query tokens and `subject`/`token` keys), viewable in `AdminDashboardScreen` → `"SDUI"`.

---

## 5. Authoring, Validating & Signing (`:tools-sdui-studio`)

Use `:tools-sdui-studio` to author bundles in type-safe Kotlin (`sduiScreen(...)` DSL in `SduiDsl.kt`) and run CLI checks before publishing:

| Command | Purpose | Exit Codes |
|---|---|---|
| `validate <bundle.json> [--shell <shell.json>]` | Runs `SduiValidator` against `SduiLimits` and `ShellConfig` | `0` valid, `1` invalid, `2` usage/decode error |
| `diff <old.json> <new.json>` | Runs `SchemaDiff` for breaking changes (`version-downgrade`), warnings (`section-removed`, `state-ref-removed`, etc.), and info | `0` ok, `1` breaking, `2` error |
| `sign <payload.json> --key <seedHex> --key-id <id> [--expires-in-ms <n>]` | Produces a `SignedEnvelope` (`streamify-sdui-envelope-v2` when `screenId`/`revision` are present) | `0` ok, `2` error |
| `keygen` | Generates a fresh Ed25519 keypair (`keyId`, `publicHex`, `seedHex`) | `0` |
| `schema` | Prints `SduiSchemaCatalog` (all discriminators, operators, and token enums) | `0` |
| `help` | Prints CLI usage | `0` |
