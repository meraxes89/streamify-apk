-- Plane G hardening: preserve collaborator attribution & stop re-push oplog floods.
--
-- Fixes observed on production playlist `Og PL`:
-- 1. Re-pushing an already-active track with a fresh mutation_id + newer HLC
--    overwrote `added_by` (clobbering editor attribution), bumped `entry_epoch`,
--    and appended redundant `track_added` rows to `playlist_oplog` (5x amplification).
-- 2. `_plane_g_rebalance_keys` could emit keys ending in '0' when `v_idx * v_step`
--    was divisible by 62, violating client `FractionalIndex.isValid()`.

CREATE OR REPLACE FUNCTION private._plane_g_rebalance_keys(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_total      INTEGER;
    v_step       INTEGER;
    v_idx        INTEGER := 0;
    v_val        INTEGER;
    v_key        TEXT;
    v_map        JSONB := '{}'::jsonb;
    v_hlc        BIGINT := private._plane_g_server_hlc(p_playlist_id);
    v_rec        RECORD;
BEGIN
    SELECT count(*)::INTEGER
    INTO v_total
    FROM public.playlist_tracks
    WHERE playlist_id = p_playlist_id AND NOT deleted;

    IF v_total = 0 THEN
        RETURN v_map;
    END IF;

    -- 62^4 = 14,776,336 total slots; keep a clean margin at both ends.
    v_step := GREATEST(1, 14000000 / (v_total + 1));

    FOR v_rec IN
        SELECT track_id
        FROM public.playlist_tracks
        WHERE playlist_id = p_playlist_id AND NOT deleted
        ORDER BY sort_key COLLATE "C", track_id
    LOOP
        v_idx := v_idx + 1;
        v_val := v_idx * v_step;
        IF v_val % 62 = 0 THEN
            v_val := v_val + 1;
        END IF;
        v_key := private._plane_g_base62_4(v_val);

        UPDATE public.playlist_tracks
        SET sort_key     = v_key,
            modified_hlc = v_hlc,
            modified_by  = 'server',
            updated_at   = now()
        WHERE playlist_id = p_playlist_id AND track_id = v_rec.track_id;

        v_map := v_map || jsonb_build_object(v_rec.track_id, v_key);
    END LOOP;

    RETURN v_map;
END;
$$;

REVOKE ALL ON FUNCTION private._plane_g_rebalance_keys(UUID) FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION public.push_playlist_ops(
    p_playlist_id UUID,
    p_device_id   TEXT,
    p_ops         JSONB
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid            UUID := auth.uid();
    v_device_id      TEXT := btrim(COALESCE(p_device_id, ''));
    v_server_now_ms  BIGINT := (extract(epoch FROM clock_timestamp()) * 1000)::BIGINT;
    v_max_future_ms  CONSTANT BIGINT := 300000;
    v_role           TEXT;
    v_owner_id       UUID;
    v_head_seq       BIGINT;
    v_deleted        BOOLEAN;
    v_op_item        JSONB;
    v_mut_id         UUID;
    v_op_kind        TEXT;
    v_target_key     TEXT;
    v_payload        JSONB;
    v_hlc            BIGINT;
    v_hlc_ms         BIGINT;
    v_expected_epoch BIGINT;
    v_existing_seq   BIGINT;
    v_results        JSONB := '[]'::jsonb;
    v_applied        BOOLEAN;
    v_sort_key       TEXT;
    v_cur_deleted    BOOLEAN;
    v_cur_epoch      BIGINT;
    v_cur_hlc        BIGINT;
    v_cur_by         TEXT;
    v_max_key_len    INTEGER;
    v_rebal_map      JSONB;
    v_rebal_seq      BIGINT;
    v_name           TEXT;
    v_bool           BOOLEAN;
    v_ts             TIMESTAMPTZ;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF char_length(v_device_id) NOT BETWEEN 1 AND 128 THEN
        RETURN jsonb_build_object('status', 'INVALID_DEVICE_ID');
    END IF;

    IF p_ops IS NULL OR jsonb_typeof(p_ops) <> 'array' THEN
        RETURN jsonb_build_object('status', 'INVALID_BATCH');
    END IF;

    IF jsonb_array_length(p_ops) = 0 OR jsonb_array_length(p_ops) > 200 THEN
        RETURN jsonb_build_object('status', 'BATCH_SIZE_INVALID', 'max_batch_size', 200);
    END IF;

    IF octet_length(p_ops::TEXT) > 262144 THEN
        RETURN jsonb_build_object('status', 'PAYLOAD_TOO_LARGE', 'max_bytes', 262144);
    END IF;

    -- Lock exactly one playlist row (O(1) write contention).
    SELECT user_id, head_seq, deleted
    INTO v_owner_id, v_head_seq, v_deleted
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    v_role := private.playlist_role(p_playlist_id);
    IF v_role IS NULL OR v_role = 'public' THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED', 'head_seq', v_head_seq::TEXT);
    END IF;

    FOR v_op_item IN SELECT value FROM jsonb_array_elements(p_ops) LOOP
        v_hlc := public._v5_try_parse_bigint(v_op_item->>'hlc');

        IF (v_op_item->>'mutation_id') IS NULL
           OR (v_op_item->>'mutation_id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
           OR v_hlc IS NULL
           OR (v_op_item->>'op_kind') NOT IN ('meta_updated', 'playlist_deleted', 'track_added', 'track_moved', 'track_removed')
           OR (v_op_item->'payload') IS NULL
           OR jsonb_typeof(v_op_item->'payload') <> 'object'
        THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', COALESCE(v_op_item->>'mutation_id', ''),
                'status', 'rejected',
                'error_code', 'INVALID_PAYLOAD'
            );
            CONTINUE;
        END IF;

        v_mut_id     := (v_op_item->>'mutation_id')::UUID;
        v_op_kind    := v_op_item->>'op_kind';
        v_target_key := COALESCE(v_op_item->>'target_key', '');
        v_payload    := v_op_item->'payload';
        v_hlc_ms     := (v_hlc >> 22);

        -- Idempotency check
        SELECT seq INTO v_existing_seq
        FROM public.playlist_oplog
        WHERE mutation_id = v_mut_id;

        IF FOUND THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'duplicate',
                'seq', v_existing_seq::TEXT
            );
            CONTINUE;
        END IF;

        -- Clock skew guard (>300s future)
        IF v_hlc <= 0 OR v_hlc_ms > (v_server_now_ms + v_max_future_ms) THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'CLOCK_SKEW_EXCESSIVE',
                'server_time_ms', v_server_now_ms::TEXT
            );
            CONTINUE;
        END IF;

        IF v_deleted THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'PLAYLIST_DELETED'
            );
            CONTINUE;
        END IF;

        IF v_op_kind IN ('meta_updated', 'playlist_deleted') AND v_role <> 'owner' THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', CASE WHEN v_op_kind = 'meta_updated' THEN 'FORBIDDEN_META' ELSE 'NOT_OWNER' END
            );
            CONTINUE;
        END IF;

        IF v_op_kind IN ('track_added', 'track_moved', 'track_removed') AND v_role NOT IN ('owner', 'editor') THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'FORBIDDEN_TRACK'
            );
            CONTINUE;
        END IF;

        v_applied := FALSE;

        IF v_op_kind = 'meta_updated' THEN
            v_name := btrim(COALESCE(v_payload->>'name', ''));
            IF v_payload ? 'name' AND char_length(v_name) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            IF v_payload ? 'is_public' AND v_payload->>'is_public' IS NOT NULL THEN
                v_bool := public._v5_try_parse_boolean(v_payload->>'is_public');
                IF v_bool IS NULL THEN
                    v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                    CONTINUE;
                END IF;
            ELSE
                v_bool := NULL;
            END IF;

            UPDATE public.playlists
            SET name                = CASE WHEN v_payload ? 'name' THEN v_name ELSE name END,
                description         = CASE WHEN v_payload ? 'description' THEN COALESCE(v_payload->>'description', '') ELSE description END,
                cover_url           = CASE WHEN v_payload ? 'cover_url' THEN v_payload->>'cover_url' ELSE cover_url END,
                is_public           = COALESCE(v_bool, is_public),
                youtube_playlist_id = CASE WHEN v_payload ? 'youtube_playlist_id' THEN v_payload->>'youtube_playlist_id' ELSE youtube_playlist_id END,
                modified_hlc        = v_hlc,
                modified_by         = v_device_id,
                updated_at          = now()
            WHERE id = p_playlist_id
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (p_playlist_id, v_head_seq, v_mut_id, v_uid, 'meta_updated', p_playlist_id::TEXT, v_payload, v_hlc);
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'playlist_deleted' THEN
            UPDATE public.playlists
            SET deleted      = TRUE,
                deleted_at   = now(),
                modified_hlc = GREATEST(modified_hlc + 1, v_hlc),
                modified_by  = v_device_id,
                head_seq     = v_head_seq + 1,
                updated_at   = now()
            WHERE id = p_playlist_id;

            v_head_seq := v_head_seq + 1;
            v_deleted  := TRUE;

            INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
            VALUES (p_playlist_id, v_head_seq, v_mut_id, v_uid, 'playlist_deleted', p_playlist_id::TEXT, '{}'::jsonb, v_hlc);

            v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);

        ELSIF v_op_kind = 'track_added' THEN
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            v_sort_key := COALESCE(v_payload->>'sort_key', 'V');
            IF char_length(v_sort_key) NOT BETWEEN 1 AND 128 OR v_sort_key !~ '^[0-9A-Za-z]+$' THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), now());
            PERFORM public._v5_piggyback_track_meta(v_target_key, v_payload);

            -- Only overwrite added_by and bump entry_epoch when resurrecting a deleted track.
            -- Active track re-adds preserve the original collaborator's attribution and are
            -- ignored as stale no-ops so re-syncs cannot flood playlist_oplog.
            INSERT INTO public.playlist_tracks (
                playlist_id, track_id, user_id, added_by, sort_key, added_at,
                deleted, deleted_at, modified_hlc, modified_by, entry_epoch, updated_at
            ) VALUES (
                p_playlist_id, v_target_key, v_owner_id, v_uid, v_sort_key, v_ts,
                FALSE, NULL, v_hlc, v_device_id, v_head_seq + 1, now()
            )
            ON CONFLICT (playlist_id, track_id) DO UPDATE SET
                added_by     = v_uid,
                sort_key     = EXCLUDED.sort_key,
                added_at     = EXCLUDED.added_at,
                deleted      = FALSE,
                deleted_at   = NULL,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                entry_epoch  = v_head_seq + 1,
                updated_at   = now()
            WHERE playlist_tracks.deleted = TRUE
              AND (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (playlist_tracks.modified_hlc, playlist_tracks.modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_added', v_target_key,
                    jsonb_build_object(
                        'sort_key', v_sort_key,
                        'entry_epoch', v_head_seq::TEXT,
                        'added_at', v_ts,
                        'track_title_snapshot', COALESCE(v_payload->>'title', '')
                    ),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object(
                    'mutation_id', v_mut_id::TEXT,
                    'status', 'applied',
                    'seq', v_head_seq::TEXT,
                    'entry_epoch', v_head_seq::TEXT
                );
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'track_moved' THEN
            v_sort_key := COALESCE(v_payload->>'sort_key', '');
            v_expected_epoch := public._v5_try_parse_bigint(v_op_item->>'expected_entry_epoch');
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256
               OR char_length(v_sort_key) NOT BETWEEN 1 AND 128
               OR v_sort_key !~ '^[0-9A-Za-z]+$'
               OR v_expected_epoch IS NULL
            THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            SELECT deleted, entry_epoch, modified_hlc, modified_by
            INTO v_cur_deleted, v_cur_epoch, v_cur_hlc, v_cur_by
            FROM public.playlist_tracks
            WHERE playlist_id = p_playlist_id AND track_id = v_target_key;

            IF NOT FOUND OR v_cur_deleted OR v_cur_epoch <> v_expected_epoch THEN
                v_results := v_results || jsonb_build_object(
                    'mutation_id', v_mut_id::TEXT,
                    'status', 'stale_move',
                    'error_code', 'STALE_MOVE'
                );
                CONTINUE;
            END IF;

            UPDATE public.playlist_tracks
            SET sort_key     = v_sort_key,
                modified_hlc = v_hlc,
                modified_by  = v_device_id,
                updated_at   = now()
            WHERE playlist_id = p_playlist_id
              AND track_id = v_target_key
              AND NOT deleted
              AND entry_epoch = v_expected_epoch
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_moved', v_target_key,
                    jsonb_build_object('sort_key', v_sort_key, 'entry_epoch', v_expected_epoch::TEXT),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'track_removed' THEN
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            UPDATE public.playlist_tracks
            SET deleted      = TRUE,
                deleted_at   = now(),
                modified_hlc = v_hlc,
                modified_by  = v_device_id,
                updated_at   = now()
            WHERE playlist_id = p_playlist_id
              AND track_id = v_target_key
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_removed', v_target_key,
                    jsonb_build_object('track_title_snapshot', COALESCE(v_payload->>'title', '')),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;
        END IF;
    END LOOP;

    -- Server-atomic Base62 key rebalance if any active sort_key exceeds 64 chars
    IF NOT v_deleted THEN
        SELECT COALESCE(MAX(char_length(sort_key)), 0)
        INTO v_max_key_len
        FROM public.playlist_tracks
        WHERE playlist_id = p_playlist_id AND NOT deleted;

        IF v_max_key_len > 64 THEN
            v_rebal_map := private._plane_g_rebalance_keys(p_playlist_id);
            v_rebal_seq := v_head_seq + 1;
            v_head_seq  := v_rebal_seq;

            UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
            INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
            VALUES (
                p_playlist_id, v_rebal_seq, NULL, v_uid, 'order_rebalanced', p_playlist_id::TEXT,
                jsonb_build_object('keys', v_rebal_map),
                private._plane_g_server_hlc(p_playlist_id)
            );
        END IF;
    END IF;

    RETURN jsonb_build_object(
        'status', 'OK',
        'head_seq', v_head_seq::TEXT,
        'rebalanced', (v_rebal_seq IS NOT NULL),
        'server_time_ms', v_server_now_ms::TEXT,
        'results', v_results
    );
END;
$$;

REVOKE ALL ON FUNCTION public.push_playlist_ops(UUID, TEXT, JSONB) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.push_playlist_ops(UUID, TEXT, JSONB) TO authenticated;
