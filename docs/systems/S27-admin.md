---
id: S27
title: Admin Command Center
tier: client
status: active
owner: core-engineering
sources: [composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminDashboardScreen.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/AdminViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdminCommandCenterCard.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseAdminClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneFCompanionClient.kt]
tests: [streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/AdminDtoTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/AdminViewModelTest.kt]
---

# S27 — Admin Command Center

Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- `AdminDashboardScreen` (entered from the Settings entry card, gated on `SupabaseClient.isAdmin`): Overview, Top tracks, Listeners (interim), SDUI, and Brain tabs. The destination is `AdminDashboardDestination` with the secondary policy (`AppScreenPolicies`, Fade motion, no bottom bar).
- `AdminViewModel`: per-section state for the `get_admin_dashboard_stats` and `get_admin_top_tracks` RPCs, real per-call latency measurement, entry gate (non-admin renders the forbidden state with zero data calls; a server 42501 maps to the same state), and stale-on-refresh-failure semantics.
- Typed DTOs for the four Plane F admin RPCs in `PlaneFCompanionClient` (`AdminDashboardStatsDto`, `AdminTopTracksResponseDto`; fleet/edge remain raw `JsonObject` until their tabs exist).
- `SupabaseAdminClient`: only `getUsersPage` (paginated PostgREST search) and `setUserAdminRole` remain.

## Does not own

- The RPC definitions, `is_admin()` enforcement, or RLS — backend lives in S22 (`supabase/migrations/20261201000500_v5_plane_f_companions_and_shelves.sql`).
- SDUI diagnostics internals (S26) and Home Brain internals (S16); this page only hosts their existing surfaces.
- Jam rooms (MetroServer), track comments (Innertube), and broadcasts (signed `RemoteAnnouncementSource`) — stub tabs/functions/models were deleted in #527 Phase 1.

## Current truth

- `AdminViewModel` keeps independent per-section state (`Loading` / `Content` / `Error(AdminErrorKind)`): the Overview health/audience/playback/catalog groups and Top tracks render server data with real `computed_at` freshness and measured request duration — no fabricated latency, no hand-summed profile pages, no structural zeros. A failed refresh keeps the last good data marked stale (`admin_showing_stale_from`) instead of blanking.
- Entry is gated twice: the Settings card (`AdminCommandCenterCard`) renders only for `SupabaseClient.isAdmin`, and the screen re-checks before any RPC fires. Route registration itself is unconditional, so the screen-level gate is load-bearing.
- Top tracks uses `get_admin_top_tracks` (plays, unique listeners, listened seconds, last played, metadata authority) with a 7/30/90-day window selector; the old REST `getTopSongs` was deleted with the migration.
- The Listeners tab loads through `SupabaseAdminClient.getUsersPage` (server-side `ilike` search over display name/email, `limit`/`offset` paging, exact total via `content-range`, 300 ms debounced queries) with a detail sheet (untruncated, copyable fields). Role changes follow the confirmation pattern: verb-first button → confirm dialog naming listener and consequence → pending state → Polite announcement + snackbar, with Undo after a promotion. Self-demotion is blocked in the ViewModel and UI; the server-side rejection and the `admin_audit_log` migration + `log_admin_action` RPC are intentionally deferred to the final cloud step after the client redesign (Phase 2 client behavior is complete without them).
- The Overview ends with the 14-day trend chart (Phase 4 of #527): grouped DAU/plays bars normalized per series with labeled maxima in the legend, sparse localized date labels, a semantics summary of both maxima, and a "Show daily values" disclosure listing every day as text (the chart is never the only carrier of the data). Bars animate once over 300 ms and snap instantly under reduced motion. Catalog zero-duration surfacing shipped with the Phase 1 catalog group (warning icon + caption card).
- The Diagnostics tab (Phase 3 of #527) merges the former SDUI and Brain tabs into headed sections driven by `AdminViewModel.refreshDiagnostics()`: SDUI keeps the shared `SduiDiagnosticsCard` (reset actions now confirmed) plus labeled per-screen switches with on/off state descriptions; Home Brain renders label/value rows (prior, dropped signals, policy arm, ESS/DR/examined) and the affect layer (psychology weight, goal-posterior bars with text values, last-session appraisal, craving traps/safe harbors). Kill-switch semantics preserve the legacy buttons: Force static policy v1 is a labeled switch with a Polite announcement, turning Affect scoring off confirms first, and resets confirm before executing. All values are tabular and read through the shared Polite live region/snackbar announcements.

## Interfaces

- `composeApp` → `:streamify-supabase` (`PlaneFCompanionClient.getAdminDashboardStats/getAdminTopTracks`, `SupabaseAdminClient.getUsers/setUserAdminRole`, `SupabaseClient.isAdmin`).
- Settings → `AdminDashboardDestination` via `AdminCommandCenterCard`.

## Decisions and specs

- Redesign spec: issue #527 (phased: 1 accuracy/honesty, 2 Listeners safety + audit log, 3 Diagnostics polish, 4 trend chart).

## Known limits / debt

- Rendered contrast pairs, TalkBack traversal, and 320dp/200%-font rendering are implementation-time checks (Phase 4), not yet verified on device.
- `getUsersPage`/`setUserAdminRole` rely on server RLS plus the screen gate; `setUserAdminRole` has no client-side admin check of its own, and no audit entry is written until the Phase 2 cloud migration lands.

<!-- doc-verified-against: 4e282c7b67e73cc53636f83163fe3e0e377437c5 -->
