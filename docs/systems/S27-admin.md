---
id: S27
title: Admin Command Center
tier: client
status: active
owner: core-engineering
sources: [composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminDashboardScreen.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/other/AdminListenerProfileScreen.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/AdminViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/viewModel/AdminListenerDetailViewModel.kt, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/component/AdminCommandCenterCard.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseAdminClient.kt, streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/v5/PlaneFCompanionClient.kt]
tests: [streamify-modules/supabase/src/commonTest/kotlin/com/streamify/supabase/v5/AdminDtoTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/AdminViewModelTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/viewModel/AdminListenerDetailViewModelTest.kt]
---

# S27 — Admin Command Center

Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- `AdminDashboardScreen` (entered from the Settings entry card, gated on `SupabaseClient.isAdmin`): Overview, Top tracks, Listeners, and Diagnostics (merged SDUI + Brain) tabs. The destination is `AdminDashboardDestination` with the secondary policy (`AppScreenPolicies`, Fade motion, no bottom bar).
- `AdminListenerProfileScreen` (full-screen destination `AdminListenerDetailDestination(userId)`, `detailScreen` policy, entered by tapping a Listeners row): header (avatar/name/ADMIN badge/email/visibility), at-a-glance metrics (plays, listening time, account age, devices), the complete registered-device list, account facts, and the promote/remove actions. It replaced the former detail bottom sheet; route args carry only the user id (seeded into the VM via `updateUserId`), never a profile object.
- `AdminViewModel`: per-section state for the `get_admin_dashboard_stats`, `get_admin_fleet_overview`, and `get_admin_top_tracks` RPCs, real per-call latency measurement, entry gate (non-admin renders the forbidden state with zero data calls; a server 42501 maps to the same state), and stale-on-refresh-failure semantics.
- `AdminListenerDetailViewModel`: per-section state for one listener's profile (`SupabaseAdminClient.getUserById`) and devices (`get_admin_listener_devices`), the same entry/stale semantics, a not-found state for missing profiles, and the role-change flow (confirm → pending → Polite announcement + snackbar Undo; self-demotion blocked in UI, VM, and server).
- Typed DTOs for the Plane F admin RPCs in `PlaneFCompanionClient` (`AdminDashboardStatsDto`, `AdminTopTracksResponseDto`, `AdminFleetOverviewResponseDto`, `AdminListenerDevicesResponseDto`; edge compute remains raw `JsonObject`).
- `SupabaseAdminClient`: only `getUsersPage` (paginated PostgREST search), `getUserById` (single profile), and `setUserAdminRole` remain.

## Does not own

- The RPC definitions, `is_admin()` enforcement, or RLS — backend lives in S22 (`supabase/migrations/20261201000500_v5_plane_f_companions_and_shelves.sql`).
- SDUI diagnostics internals (S26) and Home Brain internals (S16); this page only hosts their existing surfaces.
- Jam rooms (MetroServer), track comments (Innertube), and broadcasts (signed `RemoteAnnouncementSource`) — stub tabs/functions/models were deleted in #527 Phase 1.

## Current truth

- `AdminViewModel` keeps independent per-section state (`Loading` / `Content` / `Error(AdminErrorKind)`): the Overview health/audience/playback/catalog groups and Top tracks render server data with real `computed_at` freshness and measured request duration — no fabricated latency, no hand-summed profile pages, no structural zeros. A failed refresh keeps the last good data marked stale (`admin_showing_stale_from`) instead of blanking.
- Entry is gated twice: the Settings card (`AdminCommandCenterCard`) renders only for `SupabaseClient.isAdmin`, and the screen re-checks before any RPC fires. Route registration itself is unconditional, so the screen-level gate is load-bearing.
- Top tracks uses `get_admin_top_tracks` (plays, unique listeners, listened seconds, last played, metadata authority) with a 7/30/90-day window selector; the old REST `getTopSongs` was deleted with the migration.
- The Listeners tab loads through `SupabaseAdminClient.getUsersPage` (server-side `ilike` search over display name/email, `limit`/`offset` paging, exact total via `content-range`, 300 ms debounced queries). Tapping a row opens the full-screen listener profile (`AdminListenerDetailDestination`) with untruncated, copyable fields. Role changes follow the confirmation pattern: verb-first button → confirm dialog naming listener and consequence → pending state → Polite announcement + snackbar, with Undo after a promotion. Self-demotion is blocked in the ViewModel and UI, and rejected server-side as well: `setUserAdminRole` calls the `set_user_admin_role` RPC, which refuses self-demotion with 42501 and writes the `admin_audit_log` row (`admin_promoted`/`admin_removed`, previous/new flag in metadata) in the same transaction (migration `20261209000000_admin_audit_log.sql`, applied to `dbgtvzgwixerhnwvhtil`); a `profiles_prevent_self_demotion` trigger covers direct REST updates, and `log_admin_action` is available for future admin write paths.
- The Overview ends with the 14-day trend chart (Phase 4 of #527) and the **App versions** fleet breakdown (`get_admin_fleet_overview`, `admin_fleet_overview` view) showing `app_version`, `version_code`, `platform`, `build_flavor`, and 24h/online/total counts. Catalog zero-duration surfacing shipped with the Phase 1 catalog group (warning icon + caption card).
- The listener profile fetches `get_admin_listener_devices(p_user_id)` (`supabase/migrations/20261214000000_admin_listener_devices.sql`, extended by `20261216000000_admin_listener_devices_extend.sql`) to list each listener's registered devices and their identity fields (`device_name`, `device_model`, `os_version`, `architecture`, first-seen) alongside `app_version`, `version_code`, `platform`, `build_flavor`, `last_active_at`, and revoked status/reason. The list shows a "Showing X of Y" count with an explicit Show-all disclosure instead of silently truncating at five.
- Per-user activity/history/top-tracks/library server data is `FORCE RLS` owner-only: `is_admin()` reads zero rows of another listener directly. Each profile section therefore has its own narrow `SECURITY DEFINER` + `is_admin()` → 42501 RPC (the `get_admin_listener_devices` pattern), never a broad admin SELECT policy; `user_settings` raw values, Vault keys/files, and raw search queries stay out of the admin surface by design. Landed so far: `get_admin_listener_activity(p_user_id, p_days)` (daily rollup rows + totals + busiest day from `user_listening_daily`, window clamped 1–90, `ButtonGroup` 7/30/90 selector, dual plays/listened chart with expandable daily table) and `get_admin_listener_history(p_user_id, p_limit, p_offset)` (newest-first pages over denormalized snapshots, exact `total_count`, Load-more with failure-keeps-rows) — migration `20261216000100_admin_listener_activity_history.sql`; plus migration `20261216000200_admin_listener_top_library_presence.sql` adding `get_admin_listener_top` (server-side per-listener track/artist aggregates over counted plays), `get_admin_listener_library` (counts + playlist summaries only), and `get_admin_listener_presence` (live-lease snapshot; the profile renders a "Listening now" tile only while the lease is unexpired). The profile also shows the listener's `admin_audit_log` trail (actions on them and, for admins, by them — direct admin-select table read via `SupabaseAdminClient.getAuditTrailForUser`), and opening a profile writes a best-effort `listener_profile_viewed` audit row via `log_admin_action` (actor from `auth.uid()` server-side; failures never block the screen).
- The Diagnostics tab (Phase 3 of #527) merges the former SDUI and Brain tabs into headed sections driven by `AdminViewModel.refreshDiagnostics()`: SDUI keeps the shared `SduiDiagnosticsCard` (reset actions now confirmed) plus labeled per-screen switches with on/off state descriptions; Home Brain renders label/value rows (prior, dropped signals, policy arm, ESS/DR/examined) and the affect layer (psychology weight, goal-posterior bars with text values, last-session appraisal, craving traps/safe harbors). Kill-switch semantics preserve the legacy buttons: Force static policy v1 is a labeled switch with a Polite announcement, turning Affect scoring off confirms first, and resets confirm before executing. All values are tabular and read through the shared Polite live region/snackbar announcements.

## Interfaces

- `composeApp` → `:streamify-supabase` (`PlaneFCompanionClient.getAdminDashboardStats/getAdminTopTracks/getAdminListenerDevices`, `SupabaseAdminClient.getUsersPage/getUserById/setUserAdminRole`, `SupabaseClient.isAdmin`).
- Settings → `AdminDashboardDestination` via `AdminCommandCenterCard`; Listeners row → `AdminListenerDetailDestination(userId)`.

## Decisions and specs

- The server-side contracts the Command Center depends on are regression-pinned (#623 Phase 6): `supabase/sql/tests/08_wrapped_and_admin_audit.sql` proves non-admins/anon get 42501 on `log_admin_action`, `set_user_admin_role`, `get_admin_dashboard_stats`, and `get_admin_top_tracks`; self-demotion is rejected; promotion/demotion writes its `admin_audit_log` row atomically (no row for no-ops); and the dashboard/top-tracks envelopes keep the exact key sets `AdminDashboardStatsDto`/`AdminTopTracksResponseDto` parse (cross-checked Kotlin-side by `Phase6RpcContractJsonTest` in `streamify-modules/supabase`).
- Redesign spec: issue #527 (phased: 1 accuracy/honesty, 2 Listeners safety + audit log, 3 Diagnostics polish, 4 trend chart).

## Known limits / debt

- Rendered contrast pairs, TalkBack traversal, and 320dp/200%-font rendering are implementation-time checks, not yet verified on device. Source-level semantics are in place (chart expand toggles carry button role + Expanded/Collapsed state, listener rows merge into one button node, fleet bars speak their counts, detail-row labels flex instead of a fixed 132dp column, promotion Undo snackbars use Long duration), but an on-device TalkBack/zoom pass is still outstanding.
- `getUsersPage` relies on server RLS plus the screen gate (its client-side admin check returns the same "Admin privileges required" failure the ViewModel maps to the forbidden state); role changes are enforced and audited server-side in `set_user_admin_role`. A fleet-wide audit-log viewer UI is backlog (#527 §6) — the per-listener trail section is the only client surface so far.
- The entry gate is evaluated once at ViewModel init: if the session resolves after VM creation, `forbidden` stays sticky until the screen is recreated (refresh is a no-op while forbidden; re-seeding the listener profile with a new user id re-checks it).
- Role changes made on the listener profile are not reflected in the Listeners tab row until the list is refreshed (the old sheet flipped it in place); the presence tile is a point-in-time read shown with its capture time, so it can outlive the 45-second lease while the screen stays open.

<!-- doc-verified-against: 74e9b70440805d2b725cec64e88dd27cbe33952d -->
