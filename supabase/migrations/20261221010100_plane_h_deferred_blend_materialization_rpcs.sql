-- ============================================================================
-- Plane H: Deferred Blend Materialization — RPCs & Atomic Join Core
-- ============================================================================
-- Commit 2 of Deferred Materialization (Invite-First, Materialize-on-Accept):
--   1. private._finalize_blend_join: single atomic core supporting both
--      unmaterialized invites (playlist_id IS NULL, materialize-on-accept
--      under advisory lock on member_set_hash) and already-materialized
--      Blends (seats 2..4 / add-member flow).
--   2. public.create_blend_invite: removes playlists/blend_sessions inserts
--      when p_playlist_id IS NULL; adds p_existing_invite_id UUID DEFAULT NULL
--      handshake returning reused = true without rotating token_hash when the
--      caller's cached unmaterialized invite is still active, else upserts
--      against uq_playlist_invites_pending_blend_generic. Keeps raw_token
--      wire key for backwards compatibility with PlaneHBlendClient.
--   3. public.create_targeted_blend_invite: removes playlists/blend_sessions
--      inserts when p_playlist_id IS NULL; returns ALREADY_EXISTS if an active
--      2-member Blend already exists for {caller, invitee}; else upserts
--      against uq_playlist_invites_pending_blend_direct.
--   4. public.accept_blend_invite / public.accept_targeted_blend_invite:
--      allow playlist_id IS NULL and delegate to private._finalize_blend_join.
--   5. public.get_my_playlist_invites: LEFT JOIN public.playlists so
--      unmaterialized targeted Blend invites appear in the invitee inbox.
--   6. public.preview_playlist_invite: handle playlist_id IS NULL using
--      inviter profile from pi.inviter_id.
--   7. public.revoke_playlist_invite: authorize unmaterialized invites via
--      inviter_id = auth.uid() and skip _plane_g_recompute_collab when NULL.
--   (public.decline_playlist_invite already authorizes strictly by
--    invitee_user_id = auth.uid() and never joins playlists.)
-- ============================================================================

-- 1. Shared atomic join & materialization core (private schema)
CREATE OR REPLACE FUNCTION private._finalize_blend_join(
    p_playlist_id UUID,
    p_invite_id   UUID,
    p_actor_uid   UUID
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_pl          RECORD;
    v_bs          RECORD;
    v_inv         RECORD;
    v_members     UUID[];
    v_hash        TEXT;
    v_existing_id UUID;
    v_new_pid     UUID;
    v_new_epoch   BIGINT;
    v_new_seq     BIGINT;
    v_hlc         BIGINT;
BEGIN
    IF p_actor_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- ------------------------------------------------------------------------
    -- Path A: Unmaterialized Blend invite (p_playlist_id IS NULL at lookup)
    -- ------------------------------------------------------------------------
    IF p_playlist_id IS NULL THEN
        SELECT * INTO v_inv
        FROM public.playlist_invites
        WHERE id = p_invite_id
        FOR UPDATE;

        IF NOT FOUND OR v_inv.invite_kind <> 'blend' THEN
            RETURN jsonb_build_object('status', 'INVITE_INVALID');
        END IF;
        IF v_inv.status <> 'pending' OR v_inv.expires_at <= now() THEN
            RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
        END IF;
        IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
            RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
        END IF;
        IF v_inv.inviter_id = p_actor_uid THEN
            RETURN jsonb_build_object('status', 'CANNOT_JOIN_OWN_INVITE');
        END IF;
        IF v_inv.invitee_user_id IS NOT NULL AND v_inv.invitee_user_id IS DISTINCT FROM p_actor_uid THEN
            RETURN jsonb_build_object('status', 'FORBIDDEN');
        END IF;

        -- Concurrent accept race: another invitee materialized this invite while
        -- we waited on FOR UPDATE. Fall through into materialized join using
        -- the newly bound v_inv.playlist_id.
        IF v_inv.playlist_id IS NULL THEN
            v_members := ARRAY(
                SELECT u
                FROM (SELECT DISTINCT u FROM unnest(ARRAY[v_inv.inviter_id, p_actor_uid]) AS u) s
                ORDER BY u::text
            );
            v_hash := private._compute_blend_member_hash(v_members);

            -- Serialize simultaneous materializations for the exact same 2-member
            -- pair (e.g., concurrent A->B and B->A mutual invites).
            PERFORM pg_advisory_xact_lock(hashtextextended(v_hash, 0));

            SELECT playlist_id INTO v_existing_id
            FROM public.blend_sessions
            WHERE status = 'active'
              AND member_set_hash = v_hash
            LIMIT 1;

            IF v_existing_id IS NOT NULL THEN
                UPDATE public.playlist_invites
                SET playlist_id = v_existing_id,
                    used_count  = used_count + 1,
                    status      = CASE
                        WHEN invitee_user_id IS NOT NULL
                          OR (max_uses IS NOT NULL AND used_count + 1 >= max_uses)
                        THEN 'accepted'
                        ELSE status
                    END
                WHERE id = v_inv.id;

                RETURN jsonb_build_object(
                    'status',            'REDIRECTED_EXISTING',
                    'playlist_id',       v_existing_id::TEXT,
                    'requires_assembly', FALSE
                );
            END IF;

            -- Materialize the active 2-member Blend aggregate atomically.
            v_new_pid := gen_random_uuid();
            v_new_seq := 1;
            v_hlc := private._plane_g_server_hlc(v_new_pid);
            v_new_epoch := 1;

            INSERT INTO public.playlists (
                id, user_id, name, is_public, is_collaborative, playlist_kind,
                member_count, head_seq, modified_hlc, modified_by
            )
            VALUES (
                v_new_pid,
                v_inv.inviter_id,
                private._format_blend_title(v_members),
                FALSE,
                TRUE,
                'blend',
                cardinality(v_members),
                v_new_seq,
                v_hlc,
                'plane_h'
            );

            INSERT INTO public.blend_sessions (
                playlist_id, status, member_set_hash, blend_epoch
            )
            VALUES (
                v_new_pid, 'active', v_hash, v_new_epoch
            );

            INSERT INTO public.playlist_members (
                playlist_id, user_id, role, added_by, joined_at, removed_at, updated_seq
            )
            VALUES (
                v_new_pid, p_actor_uid, 'viewer', v_inv.inviter_id, now(), NULL, v_new_seq
            )
            ON CONFLICT (playlist_id, user_id) DO UPDATE
            SET removed_at  = NULL,
                role        = 'viewer',
                updated_seq = v_new_seq;

            UPDATE public.playlist_invites
            SET playlist_id = v_new_pid,
                used_count  = used_count + 1,
                status      = CASE
                    WHEN invitee_user_id IS NOT NULL
                      OR (max_uses IS NOT NULL AND used_count + 1 >= max_uses)
                    THEN 'accepted'
                    ELSE status
                END
            WHERE id = v_inv.id;

            INSERT INTO public.playlist_oplog (
                playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc
            )
            VALUES (
                v_new_pid,
                v_new_seq,
                gen_random_uuid(),
                p_actor_uid,
                'member_joined',
                p_actor_uid::TEXT,
                jsonb_build_object(
                    'blend_epoch', v_new_epoch,
                    'via', CASE
                        WHEN v_inv.invitee_user_id IS NOT NULL THEN 'targeted_blend_invite'
                        ELSE 'blend_link'
                    END
                ),
                v_hlc
            );

            RETURN jsonb_build_object(
                'status',      'ACCEPTED_NEEDS_ASSEMBLY',
                'playlist_id', v_new_pid::TEXT,
                'blend_epoch', v_new_epoch
            );
        END IF;

        -- v_inv was just materialized by a concurrent acceptor; continue below
        p_playlist_id := v_inv.playlist_id;
    END IF;

    -- ------------------------------------------------------------------------
    -- Path B: Already-materialized Blend (seats 2..4 or add-member invite)
    -- Deterministic lock order: playlists -> blend_sessions -> playlist_invites
    -- ------------------------------------------------------------------------
    SELECT * INTO v_pl
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND OR COALESCE(v_pl.deleted, FALSE) OR v_pl.playlist_kind <> 'blend' THEN
        RETURN jsonb_build_object('status', 'INVITE_INVALID');
    END IF;

    SELECT * INTO v_bs
    FROM public.blend_sessions
    WHERE playlist_id = v_pl.id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'INVITE_INVALID');
    END IF;

    -- Re-check invite under lock (when Path A fell through, lock is already held).
    SELECT * INTO v_inv
    FROM public.playlist_invites
    WHERE id = p_invite_id
      AND playlist_id = v_pl.id
    FOR UPDATE;

    IF NOT FOUND OR v_inv.status <> 'pending' OR v_inv.expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;
    IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;
    IF v_inv.invitee_user_id IS NOT NULL AND v_inv.invitee_user_id IS DISTINCT FROM p_actor_uid THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN');
    END IF;

    v_members := private._blend_active_participants(v_pl.id);
    IF p_actor_uid = ANY(v_members) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_pl.id::TEXT);
    END IF;

    v_members := ARRAY(
        SELECT u
        FROM (SELECT DISTINCT u FROM unnest(array_append(v_members, p_actor_uid)) AS u) s
        ORDER BY u::text
    );
    IF cardinality(v_members) > 5 THEN
        RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
    END IF;

    v_hash := private._compute_blend_member_hash(v_members);

    -- Serialize concurrent activations for the exact same member set.
    PERFORM pg_advisory_xact_lock(hashtextextended(v_hash, 0));

    SELECT playlist_id INTO v_existing_id
    FROM public.blend_sessions
    WHERE status = 'active'
      AND member_set_hash = v_hash
    LIMIT 1;

    IF v_existing_id IS NOT NULL THEN
        UPDATE public.playlist_invites
        SET used_count = used_count + 1,
            status     = CASE
                WHEN max_uses IS NOT NULL AND used_count + 1 >= max_uses THEN 'accepted'
                ELSE status
            END
        WHERE id = v_inv.id;

        IF v_bs.status = 'pending' THEN
            UPDATE public.playlists
            SET deleted     = TRUE,
                deleted_at  = now(),
                modified_by = 'plane_h',
                updated_at  = now()
            WHERE id = v_pl.id;
            UPDATE public.blend_sessions
            SET status     = 'archived',
                updated_at = now()
            WHERE playlist_id = v_pl.id;
        END IF;

        RETURN jsonb_build_object(
            'status',            'REDIRECTED_EXISTING',
            'playlist_id',       v_existing_id::TEXT,
            'requires_assembly', FALSE
        );
    END IF;

    v_new_seq := v_pl.head_seq + 1;
    v_hlc := private._plane_g_server_hlc(v_pl.id);

    INSERT INTO public.playlist_members (
        playlist_id, user_id, role, added_by, joined_at, removed_at, updated_seq
    )
    VALUES (
        v_pl.id, p_actor_uid, 'viewer', v_inv.inviter_id, now(), NULL, v_new_seq
    )
    ON CONFLICT (playlist_id, user_id) DO UPDATE
    SET removed_at  = NULL,
        role        = 'viewer',
        updated_seq = v_new_seq;

    UPDATE public.playlist_invites
    SET used_count = used_count + 1,
        status     = CASE
            WHEN max_uses IS NOT NULL AND used_count + 1 >= max_uses THEN 'accepted'
            ELSE status
        END
    WHERE id = v_inv.id;

    UPDATE public.playlists
    SET is_collaborative = TRUE,
        member_count     = cardinality(v_members),
        name             = private._format_blend_title(v_members),
        head_seq         = v_new_seq,
        modified_hlc     = v_hlc,
        modified_by      = 'plane_h',
        updated_at       = now()
    WHERE id = v_pl.id;

    UPDATE public.blend_sessions
    SET status          = 'active',
        member_set_hash = v_hash,
        blend_epoch     = blend_epoch + 1,
        updated_at      = now()
    WHERE playlist_id = v_pl.id
    RETURNING blend_epoch INTO v_new_epoch;

    INSERT INTO public.playlist_oplog (
        playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc
    )
    VALUES (
        v_pl.id,
        v_new_seq,
        gen_random_uuid(),
        p_actor_uid,
        'member_joined',
        p_actor_uid::TEXT,
        jsonb_build_object(
            'blend_epoch', v_new_epoch,
            'via', CASE
                WHEN v_inv.invitee_user_id IS NOT NULL THEN 'targeted_blend_invite'
                ELSE 'blend_link'
            END
        ),
        v_hlc
    );

    RETURN jsonb_build_object(
        'status',      'ACCEPTED_NEEDS_ASSEMBLY',
        'playlist_id', v_pl.id::TEXT,
        'blend_epoch', v_new_epoch
    );
END;
$$;

REVOKE ALL ON FUNCTION private._finalize_blend_join(UUID, UUID, UUID)
    FROM PUBLIC, anon, authenticated;

-- 2. Generic Blend invite creation (deferred materialization + p_existing_invite_id handshake)
--    Drop previous 4-arg signature to prevent PostgREST PGRST203 overload ambiguity.
DROP FUNCTION IF EXISTS public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT);

CREATE OR REPLACE FUNCTION public.create_blend_invite(
    p_playlist_id        UUID    DEFAULT NULL,
    p_ttl_days           INTEGER DEFAULT 7,
    p_max_uses           INTEGER DEFAULT 4,
    p_token_hash         TEXT    DEFAULT NULL,
    p_existing_invite_id UUID    DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_playlist_id UUID := p_playlist_id;
    v_max_uses    INTEGER := LEAST(GREATEST(COALESCE(p_max_uses, 4), 1), 4);
    v_expires_at  TIMESTAMPTZ := now() + make_interval(days => LEAST(GREATEST(COALESCE(p_ttl_days, 7), 1), 30));
    v_existing    RECORD;
    v_raw_token   TEXT;
    v_token_hash  TEXT;
    v_invite_id   UUID;
    v_members     UUID[];
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- Unmaterialized generic invite path: zero playlists/blend_sessions writes.
    IF v_playlist_id IS NULL THEN
        IF p_existing_invite_id IS NOT NULL THEN
            SELECT id, expires_at
            INTO v_existing
            FROM public.playlist_invites
            WHERE inviter_id = v_uid
              AND invite_kind = 'blend'
              AND playlist_id IS NULL
              AND invitee_user_id IS NULL
              AND status = 'pending';

            IF FOUND
               AND v_existing.id = p_existing_invite_id
               AND v_existing.expires_at > now() THEN
                RETURN jsonb_build_object(
                    'status',      'OK',
                    'playlist_id', NULL,
                    'invite_id',   v_existing.id::TEXT,
                    'raw_token',   NULL,
                    'reused',      TRUE,
                    'expires_at',  v_existing.expires_at
                );
            END IF;
        END IF;

        IF p_token_hash IS NOT NULL AND char_length(p_token_hash) = 64 THEN
            v_token_hash := p_token_hash;
        ELSE
            v_raw_token := substr(
                replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', ''),
                1, 48
            );
            v_token_hash := encode(sha256(convert_to(v_raw_token, 'UTF8')), 'hex');
        END IF;

        INSERT INTO public.playlist_invites (
            playlist_id, invite_kind, inviter_id, invitee_user_id,
            role, token_hash, status, expires_at, max_uses, used_count
        )
        VALUES (
            NULL, 'blend', v_uid, NULL,
            'viewer', v_token_hash, 'pending', v_expires_at, v_max_uses, 0
        )
        ON CONFLICT (inviter_id)
            WHERE invite_kind = 'blend'
              AND playlist_id IS NULL
              AND invitee_user_id IS NULL
              AND status = 'pending'
        DO UPDATE SET
            token_hash = EXCLUDED.token_hash,
            expires_at = EXCLUDED.expires_at,
            max_uses   = EXCLUDED.max_uses,
            used_count = 0
        RETURNING id, expires_at INTO v_invite_id, v_expires_at;

        RETURN jsonb_build_object(
            'status',      'OK',
            'playlist_id', NULL,
            'invite_id',   v_invite_id::TEXT,
            'raw_token',   v_raw_token,
            'reused',      FALSE,
            'expires_at',  v_expires_at
        );
    END IF;

    -- Existing Blend invite path (p_playlist_id IS NOT NULL).
    IF private.playlist_role(v_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.playlists
        WHERE id = v_playlist_id AND playlist_kind = 'blend' AND NOT COALESCE(deleted, FALSE)
    ) THEN
        RETURN jsonb_build_object('status', 'NOT_A_BLEND');
    END IF;
    v_members := private._blend_active_participants(v_playlist_id);
    IF cardinality(v_members) >= 5 THEN
        RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
    END IF;

    IF p_token_hash IS NOT NULL AND char_length(p_token_hash) = 64 THEN
        v_token_hash := p_token_hash;
    ELSE
        v_raw_token := substr(
            replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', ''),
            1, 48
        );
        v_token_hash := encode(sha256(convert_to(v_raw_token, 'UTF8')), 'hex');
    END IF;

    INSERT INTO public.playlist_invites (
        playlist_id, invite_kind, inviter_id, role, token_hash, status, expires_at, max_uses
    )
    VALUES (
        v_playlist_id, 'blend', v_uid, 'viewer', v_token_hash, 'pending', v_expires_at, v_max_uses
    )
    RETURNING id INTO v_invite_id;

    RETURN jsonb_build_object(
        'status',      'OK',
        'playlist_id', v_playlist_id::TEXT,
        'invite_id',   v_invite_id::TEXT,
        'raw_token',   v_raw_token,
        'reused',      FALSE,
        'expires_at',  v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT, UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT, UUID) TO authenticated;

-- 3. Direct targeted Blend invite (deferred materialization)
CREATE OR REPLACE FUNCTION public.create_targeted_blend_invite(
    p_playlist_id     UUID    DEFAULT NULL,
    p_invitee_user_id UUID    DEFAULT NULL,
    p_ttl_days        INTEGER DEFAULT 7
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid           UUID := auth.uid();
    v_playlist_id   UUID := p_playlist_id;
    v_days          INTEGER := LEAST(GREATEST(COALESCE(p_ttl_days, 7), 1), 30);
    v_expires_at    TIMESTAMPTZ := now() + make_interval(days => v_days);
    v_members       UUID[];
    v_pair_hash     TEXT;
    v_existing_id   UUID;
    v_pending_count INTEGER;
    v_token_hash    TEXT;
    v_invite_id     UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_invitee_user_id IS NULL OR p_invitee_user_id = v_uid THEN
        RETURN jsonb_build_object('status', 'CANNOT_INVITE_SELF');
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE id = p_invitee_user_id) THEN
        RETURN jsonb_build_object('status', 'USER_NOT_FOUND');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'create_invite', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- Unmaterialized targeted invite path: zero playlists/blend_sessions writes.
    IF v_playlist_id IS NULL THEN
        v_pair_hash := private._compute_blend_member_hash(ARRAY[v_uid, p_invitee_user_id]);
        SELECT playlist_id INTO v_existing_id
        FROM public.blend_sessions
        WHERE status = 'active'
          AND member_set_hash = v_pair_hash
        LIMIT 1;

        IF v_existing_id IS NOT NULL THEN
            RETURN jsonb_build_object(
                'status',      'ALREADY_EXISTS',
                'playlist_id', v_existing_id::TEXT
            );
        END IF;

        v_token_hash := replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', '');

        INSERT INTO public.playlist_invites (
            playlist_id, invite_kind, inviter_id, invitee_user_id,
            role, token_hash, status, expires_at, max_uses, used_count
        )
        VALUES (
            NULL, 'blend', v_uid, p_invitee_user_id,
            'viewer', v_token_hash, 'pending', v_expires_at, 1, 0
        )
        ON CONFLICT (inviter_id, invitee_user_id)
            WHERE invite_kind = 'blend'
              AND playlist_id IS NULL
              AND invitee_user_id IS NOT NULL
              AND status = 'pending'
        DO UPDATE SET
            expires_at = EXCLUDED.expires_at,
            token_hash = EXCLUDED.token_hash,
            used_count = 0
        RETURNING id, expires_at INTO v_invite_id, v_expires_at;

        RETURN jsonb_build_object(
            'status',      'OK',
            'playlist_id', NULL,
            'invite_id',   v_invite_id::TEXT,
            'expires_at',  v_expires_at
        );
    END IF;

    -- Existing Blend invite path (p_playlist_id IS NOT NULL).
    IF NOT EXISTS (
        SELECT 1 FROM public.playlists
        WHERE id = v_playlist_id AND playlist_kind = 'blend' AND NOT COALESCE(deleted, FALSE)
    ) THEN
        RETURN jsonb_build_object('status', 'NOT_A_BLEND');
    END IF;

    v_members := private._blend_active_participants(v_playlist_id);
    IF NOT (v_uid = ANY(v_members)) THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;
    IF p_invitee_user_id = ANY(v_members) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_playlist_id::TEXT);
    END IF;
    IF cardinality(v_members) >= 5 THEN
        RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
    END IF;

    SELECT COUNT(*)::INTEGER INTO v_pending_count
    FROM public.playlist_invites
    WHERE playlist_id = v_playlist_id
      AND invitee_user_id IS NOT NULL
      AND status = 'pending'
      AND expires_at > now();

    IF v_pending_count >= 10 THEN
        RETURN jsonb_build_object('status', 'PENDING_INVITE_CAP_REACHED');
    END IF;

    v_token_hash := replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', '');

    BEGIN
        INSERT INTO public.playlist_invites (
            playlist_id, invite_kind, inviter_id, invitee_user_id,
            role, token_hash, status, expires_at, max_uses
        )
        VALUES (
            v_playlist_id, 'blend', v_uid, p_invitee_user_id,
            'viewer', v_token_hash, 'pending', v_expires_at, 1
        )
        RETURNING id INTO v_invite_id;
    EXCEPTION WHEN unique_violation THEN
        RETURN jsonb_build_object(
            'status',      'ALREADY_INVITED',
            'playlist_id', v_playlist_id::TEXT
        );
    END;

    RETURN jsonb_build_object(
        'status',      'OK',
        'playlist_id', v_playlist_id::TEXT,
        'invite_id',   v_invite_id::TEXT,
        'expires_at',  v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_targeted_blend_invite(UUID, UUID, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_targeted_blend_invite(UUID, UUID, INTEGER) TO authenticated;

-- 4. Inbox RPC: LEFT JOIN playlists so unmaterialized targeted Blend invites remain visible
CREATE OR REPLACE FUNCTION public.get_my_playlist_invites(
    p_include_blend BOOLEAN DEFAULT FALSE
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid     UUID := auth.uid();
    v_invites JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    WITH visible_invites AS (
        SELECT
            i.id,
            i.playlist_id,
            i.role,
            i.inviter_id,
            i.expires_at,
            i.created_at,
            CASE
                WHEN i.playlist_id IS NULL THEN 'Blend with ' || COALESCE(NULLIF(btrim(inv.display_name), ''), 'Friend')
                ELSE pl.name
            END AS playlist_title,
            pl.cover_url AS playlist_cover_url,
            CASE
                WHEN i.invite_kind = 'blend' THEN 'blend'
                ELSE COALESCE(pl.playlist_kind, 'standard')
            END AS playlist_kind,
            inv.display_name AS inviter_name,
            inv.avatar_url AS inviter_avatar_url
        FROM public.playlist_invites i
        LEFT JOIN public.playlists pl ON pl.id = i.playlist_id
        LEFT JOIN public.profiles inv ON inv.id = i.inviter_id
        WHERE i.invitee_user_id = v_uid
          AND i.status = 'pending'
          AND i.expires_at > now()
          AND (i.playlist_id IS NULL OR COALESCE(pl.deleted, FALSE) = FALSE)
          AND (
              p_include_blend
              OR (i.invite_kind <> 'blend' AND COALESCE(pl.playlist_kind, 'standard') <> 'blend')
          )
    ),
    track_counts AS (
        SELECT pt.playlist_id, COUNT(*)::INTEGER AS track_count
        FROM public.playlist_tracks pt
        WHERE COALESCE(pt.deleted, FALSE) = FALSE
          AND pt.playlist_id IN (SELECT playlist_id FROM visible_invites WHERE playlist_id IS NOT NULL)
        GROUP BY pt.playlist_id
    )
    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'invite_id',          vi.id::TEXT,
                'playlist_id',        vi.playlist_id::TEXT,
                'playlist_title',     vi.playlist_title,
                'playlist_cover_url', vi.playlist_cover_url,
                'playlist_kind',      vi.playlist_kind,
                'track_count',        COALESCE(tc.track_count, 0),
                'role',               vi.role,
                'inviter_id',         vi.inviter_id::TEXT,
                'inviter_name',       vi.inviter_name,
                'inviter_avatar_url', vi.inviter_avatar_url,
                'expires_at',         vi.expires_at,
                'created_at',         vi.created_at
            )
            ORDER BY vi.created_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_invites
    FROM visible_invites vi
    LEFT JOIN track_counts tc ON tc.playlist_id = vi.playlist_id;

    RETURN jsonb_build_object('status', 'OK', 'invites', v_invites);
END;
$$;

REVOKE ALL ON FUNCTION public.get_my_playlist_invites(BOOLEAN) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_my_playlist_invites(BOOLEAN) TO authenticated;

-- 5. Preview RPC: support unmaterialized Blend invites (playlist_id IS NULL)
CREATE OR REPLACE FUNCTION public.preview_playlist_invite(p_token_hash TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_inv         RECORD;
    v_playlist    RECORD;
    v_inviter     RECORD;
    v_track_count INTEGER;
    v_member_role TEXT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'invite_probe', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    SELECT * INTO v_inv
    FROM public.playlist_invites
    WHERE token_hash = btrim(COALESCE(p_token_hash, ''));

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_FOUND');
    END IF;

    IF v_inv.status = 'revoked' THEN
        RETURN jsonb_build_object('status', 'INVITE_REVOKED');
    END IF;

    IF v_inv.status = 'expired' OR v_inv.expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;

    IF v_inv.playlist_id IS NULL AND v_inv.invite_kind = 'blend' THEN
        SELECT display_name, avatar_url INTO v_inviter
        FROM public.profiles
        WHERE id = v_inv.inviter_id;

        RETURN jsonb_build_object(
            'status',        'OK',
            'playlist_id',   NULL,
            'playlist_kind', 'blend',
            'preview', jsonb_build_object(
                'playlist_name',      'Blend with ' || COALESCE(NULLIF(btrim(v_inviter.display_name), ''), 'Friend'),
                'cover_url',          NULL,
                'owner_display_name', COALESCE(v_inviter.display_name, ''),
                'owner_avatar_url',   v_inviter.avatar_url,
                'track_count',        0,
                'member_count',       1,
                'granted_role',       v_inv.role,
                'expires_at',         v_inv.expires_at
            )
        );
    END IF;

    SELECT p.id, p.user_id, p.name, p.cover_url, p.member_count, p.deleted, p.playlist_kind,
           pr.display_name AS owner_display_name, pr.avatar_url AS owner_avatar_url
    INTO v_playlist
    FROM public.playlists p
    LEFT JOIN public.profiles pr ON pr.id = p.user_id
    WHERE p.id = v_inv.playlist_id;

    IF NOT FOUND OR v_playlist.deleted THEN
        RETURN jsonb_build_object('status', 'PLAYLIST_DELETED');
    END IF;

    v_member_role := private.playlist_role(v_inv.playlist_id);
    IF v_member_role IN ('owner', 'editor', 'viewer') THEN
        RETURN jsonb_build_object(
            'status',        'ALREADY_MEMBER',
            'playlist_id',   v_playlist.id::TEXT,
            'playlist_kind', v_playlist.playlist_kind,
            'role',          v_member_role
        );
    END IF;

    SELECT count(*)::INTEGER INTO v_track_count
    FROM public.playlist_tracks
    WHERE playlist_id = v_inv.playlist_id AND NOT deleted;

    RETURN jsonb_build_object(
        'status',        'OK',
        'playlist_id',   v_playlist.id::TEXT,
        'playlist_kind', v_playlist.playlist_kind,
        'preview', jsonb_build_object(
            'playlist_name',      v_playlist.name,
            'cover_url',          v_playlist.cover_url,
            'owner_display_name', COALESCE(v_playlist.owner_display_name, ''),
            'owner_avatar_url',   v_playlist.owner_avatar_url,
            'track_count',        v_track_count,
            'member_count',       v_playlist.member_count,
            'granted_role',       v_inv.role,
            'expires_at',         v_inv.expires_at
        )
    );
END;
$$;

REVOKE ALL ON FUNCTION public.preview_playlist_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.preview_playlist_invite(TEXT) TO authenticated;

-- 6. Revoke RPC: authorize unmaterialized invites via inviter_id = auth.uid()
CREATE OR REPLACE FUNCTION public.revoke_playlist_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_playlist_id UUID;
    v_inviter_id  UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT playlist_id, inviter_id
    INTO v_playlist_id, v_inviter_id
    FROM public.playlist_invites
    WHERE id = p_invite_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_playlist_id IS NULL THEN
        IF v_inviter_id IS DISTINCT FROM v_uid THEN
            RETURN jsonb_build_object('status', 'NOT_OWNER');
        END IF;
    ELSIF private.playlist_role(v_playlist_id) IS DISTINCT FROM 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    UPDATE public.playlist_invites
    SET status = 'revoked'
    WHERE id = p_invite_id AND status = 'pending';

    IF v_playlist_id IS NOT NULL THEN
        PERFORM private._plane_g_recompute_collab(v_playlist_id);
    END IF;

    RETURN jsonb_build_object('status', 'OK', 'invite_id', p_invite_id::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.revoke_playlist_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.revoke_playlist_invite(UUID) TO authenticated;
