# supabase/sql/tests — the SEC-10 RLS hardening suite

Regression suite proving the Horizon-0 Supabase hardening (SEC-10) and
its SEC-09 client pairing. **Every assertion fails if a pre-SEC-10
permissive policy is restored** — anonymous track ingest, `OR TRUE`
session/history policies, the hardcoded-email admin grant, or a
client-writable `profiles.is_admin`.

## Files

| File | Role |
|---|---|
| `00_test_shim.sql` | Supabase auth-runtime emulation (roles, `auth` schema, `auth.users`, `auth.uid()/jwt()/role()`) — applied **before** `supabase/schema.sql`, test-only |
| `01_grants.sql` | Supabase-default privilege posture for the API roles — applied **after** the schema |
| `02_migration_chain_replay.sql` | Migration replay invariants & schema integrity checks (`modified_hlc`, `podcast` favorites, `uq_playlist_track_active`) |
| `03_sync_v5_rpc_tests.sql` | Sync v5 RPC contract & v4 shim behavioral assertions (`sync_push_v5`, `sync_pull_v5`, `sync_bootstrap_v5`, `own_cursor`, `CURSOR_EXPIRED`, `heartbeat_presence_v2`, `ingest_playback_events`) |
| `04_trust_boundaries.sql` | Trust boundary, privacy & security regression tests (revoked device rejection, non-owner announcement isolation, authority-100 track protection, `k >= 3` shelf anonymity, `md5:` checksum, `user_daily_activity`) |
| `05_catalog_metadata_guards.sql` | Catalog metadata quality guards (`clean_meta_text` sentinel scrubbing, the `track_index` trigger guard that strips sentinel strings on INSERT and blocks tier downgrades on UPDATE, monotonic `upsert_track_index_v5` behavior) |
| `06_sync_v5_catalog_and_contribute.sql` | Sync v5 catalog & contribute regression tests (`_plane_d_build_catalog_sidecar` NULL-title stub omission, `_v5_piggyback_track_meta` tier-1 hydration and tier-2 enrichment queueing, `sync_contribute_catalog_v5`, `get_tracks_batch` envelope contract) |
| `07_tracks_read_boundary_and_announcements.sql` | Sealed client-facing read boundary + user announcements (#623 Phase 6): `public.tracks` view never leaks NULL/sentinel-title stubs, carries its own API-role grants and rejects client writes; `get_tracks_batch` auth gate/batch cap/missing-stub/unchanged short-circuit; `user_announcements` RLS isolation and `get_targeted_announcements` filtering, ordering, and Kotlin key shape |
| `08_wrapped_and_admin_audit.sql` | Wrapped telemetry Plane B + admin audit (#623 Phase 6): `playback_telemetry_v5` RLS owner isolation, `sync_push_telemetry_v5`/`sync_pull_telemetry_v5` UNAUTHENTICATED/idempotency/normalization/since-filter; `log_admin_action` guards, `admin_audit_log` admin-only reads, `set_user_admin_role` self-demotion rejection + atomic audit writes, S27 dashboard/top-tracks envelopes |
| `rls_test.sql` | SEC-10 RLS hardening assertions — applied last |

## Run locally (throwaway DB only!)

```bash
docker run -d --name sec10-test -e POSTGRES_PASSWORD=postgres \
  -e POSTGRES_DB=streamify_test -p 5432:5432 pgvector/pgvector:pg16
PG="psql -h 127.0.0.1 -U postgres -d streamify_test -v ON_ERROR_STOP=1"
$PG -f supabase/sql/tests/00_test_shim.sql
$PG -f supabase/schema.sql
for f in supabase/migrations/*.sql; do $PG -f "$f"; done
$PG -f supabase/sql/tests/01_grants.sql
$PG -f supabase/sql/tests/02_migration_chain_replay.sql
$PG -f supabase/sql/tests/03_sync_v5_rpc_tests.sql
$PG -f supabase/sql/tests/04_trust_boundaries.sql
$PG -f supabase/sql/tests/05_catalog_metadata_guards.sql
$PG -f supabase/sql/tests/06_sync_v5_catalog_and_contribute.sql
$PG -f supabase/sql/tests/07_tracks_read_boundary_and_announcements.sql
$PG -f supabase/sql/tests/08_wrapped_and_admin_audit.sql
$PG -f supabase/sql/tests/rls_test.sql
# teardown: docker rm -f sec10-test
```

## CI

Both `.github/workflows/ci.yml` (`supabase-rls` job) and `.github/workflows/sync-governance-s23.yml` replay `supabase/migrations/*.sql` against a `pgvector/pgvector:pg16` service container and execute `02_migration_chain_replay.sql`, `03_sync_v5_rpc_tests.sql`, and `04_trust_boundaries.sql` (while `ci.yml` also runs `rls_test.sql` against the base `schema.sql` before migration replay). Since #615 the `supabase-rls` job also executes `05_catalog_metadata_guards.sql` and `06_sync_v5_catalog_and_contribute.sql`; since #623 (Phase 6) it additionally executes `07_tracks_read_boundary_and_announcements.sql` and `08_wrapped_and_admin_audit.sql` with `ON_ERROR_STOP=1` — every suite in this folder is in the blocking CI gate.

## What the suite pins

1. anonymous `tracks` INSERT/UPDATE is rejected (was `WITH CHECK (TRUE)`)
2. authenticated ingest works, capped at 60 tracks/user/hour
   (`track_ingest_allowed()`)
3. strangers cannot modify `listening_sessions` (was `... OR TRUE`);
   participants still can
4. anonymous session seeding is rejected (was `WITH CHECK (TRUE)`)
5. cross-user `user_listening_history` inserts are rejected (was `OR TRUE`)
6. anonymous `track_comments` inserts are rejected
7. `is_admin()` / `get_my_admin_status()` honor **only** the flag — the
   hardcoded maintainer email and "Sireen fan" display names grant nothing
8. no authenticated user can write `profiles.is_admin` (guard trigger)
9. admin RPCs deny non-admins (including the legacy-email account) and
   work for the flagged admin
10. sign-up (`handle_new_user`) never mints an admin
11. the admin's full track access survives (moderation intact)

Live databases: apply `supabase/migrations/2026_11_sec10_rls_hardening.sql`
(the reviewed delta — the "db dump diff" the SEC-10 gate asks for).
