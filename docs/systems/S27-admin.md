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
- `SupabaseAdminClient`: only `getUsers` and `setUserAdminRole` remain (PostgREST, no RPC equivalent yet).

## Does not own

- The RPC definitions, `is_admin()` enforcement, or RLS — backend lives in S22 (`supabase/migrations/20261201000500_v5_plane_f_companions_and_shelves.sql`).
- SDUI diagnostics internals (S26) and Home Brain internals (S16); this page only hosts their existing surfaces.
- Jam rooms (MetroServer), track comments (Innertube), and broadcasts (signed `RemoteAnnouncementSource`) — stub tabs/functions/models were deleted in #527 Phase 1.

## Current truth

- `AdminViewModel` keeps independent per-section state (`Loading` / `Content` / `Error(AdminErrorKind)`): the Overview health/audience/playback/catalog groups and Top tracks render server data with real `computed_at` freshness and measured request duration — no fabricated latency, no hand-summed profile pages, no structural zeros. A failed refresh keeps the last good data marked stale (`admin_showing_stale_from`) instead of blanking.
- Entry is gated twice: the Settings card (`AdminCommandCenterCard`) renders only for `SupabaseClient.isAdmin`, and the screen re-checks before any RPC fires. Route registration itself is unconditional, so the screen-level gate is load-bearing.
- Top tracks uses `get_admin_top_tracks` (plays, unique listeners, listened seconds, last played, metadata authority) with a 7/30/90-day window selector; the old REST `getTopSongs` was deleted with the migration.
- The Listeners tab is interim until Phase 2 of #527: it still loads via `getUsers()` with client-side search filtering and the legacy one-tap Promote/Demote chip. Phase 2 replaces it with server-side paginated search, a detail sheet, confirmed role actions with undo, and the `admin_audit_log` migration (server-side, intentionally deferred until after the client redesign).
- SDUI and Brain tabs keep their pre-redesign bodies in Phase 1 and merge into one Diagnostics tab in Phase 3.

## Interfaces

- `composeApp` → `:streamify-supabase` (`PlaneFCompanionClient.getAdminDashboardStats/getAdminTopTracks`, `SupabaseAdminClient.getUsers/setUserAdminRole`, `SupabaseClient.isAdmin`).
- Settings → `AdminDashboardDestination` via `AdminCommandCenterCard`.

## Decisions and specs

- Redesign spec: issue #527 (phased: 1 accuracy/honesty, 2 Listeners safety + audit log, 3 Diagnostics polish, 4 trend chart).

## Known limits / debt

- Rendered contrast pairs, TalkBack traversal, and 320dp/200%-font rendering are implementation-time checks (Phase 4), not yet verified on device.
- The Listeners tab truncates at the PostgREST page cap until Phase 2 lands server-side search/pagination.
- `getUsers`/`setUserAdminRole` have no client-side admin gate (server RLS is the enforcement); the screen gate covers the UI entry path only.

<!-- doc-verified-against: 4e282c7b67e73cc53636f83163fe3e0e377437c5 -->
