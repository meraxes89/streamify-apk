-- ============================================================================
-- Plane H: Hybrid Targeted Blend Invites (Zero New Tables)
-- ============================================================================
-- Unifies link invites (accept_blend_invite) and direct in-app invites
-- (accept_targeted_blend_invite) onto public.playlist_invites and a single
-- atomic join core (private._finalize_blend_join).
--
-- Also hardens legacy Plane G targeted RPCs against playlist_kind = 'blend',
-- replaces 0-arg get_my_playlist_invites() with a rolling-upgrade-safe
-- get_my_playlist_invites(p_include_blend BOOLEAN DEFAULT FALSE), and adds a
-- narrow partial index for the pending inbox query.
-- ============================================================================

-- 1. Narrow partial index for pending targeted inbox lookups
CREATE INDEX IF NOT EXISTS idx_playlist_invites_pending_inbox
    ON public.playlist_invites (invitee_user_id, expires_at DESC)
    WHERE status = 'pending' AND invitee_user_id IS NOT NULL;

-- 2. Defense-in-depth Plane G guards: reject playlist_kind = 'blend'
CREATE OR REPLACE FUNCTION public.create_targeted_playlist_invite(
    p_playlist_id     UUID,
    p_invitee_user_id UUID,
    p_role            TEXT DEFAULT 'editor',
    p_expires_in_days INTEGER DEFAULT 7
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid           UUID := auth.uid();
    v_days          INTEGER := LEAST(GREATEST(COALESCE(p_expires_in_days, 7), 1), 30);
    v_expires_at    TIMESTAMPTZ := now() + make_interval(days => v_days);
    v_playlist_kind TEXT;
    v_token_hash    TEXT;
    v_invite_id     UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT playlist_kind INTO v_playlist_kind
    FROM public.playlists
    WHERE id = p_playlist_id AND NOT COALESCE(deleted, FALSE);

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_playlist_kind = 'blend' THEN
        RETURN jsonb_build_object('status', 'USE_BLEND_INVITE_RPC');
    END IF;

    IF private.playlist_role(p_playlist_id) IS DISTINCT FROM 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    IF p_role NOT IN ('editor', 'viewer') THEN
        RETURN jsonb_build_object('status', 'INVALID_ROLE');
    END IF;

    IF p_invitee_user_id IS NULL OR p_invitee_user_id = v_uid THEN
        RETURN jsonb_build_object('status', 'CANNOT_INVITE_SELF');
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE id = p_invitee_user_id) THEN
        RETURN jsonb_build_object('status', 'USER_NOT_FOUND');
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.playlist_members
        WHERE playlist_id = p_playlist_id
          AND user_id = p_invitee_user_id
          AND removed_at IS NULL
    ) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'create_invite', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    v_token_hash := replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', '');

    BEGIN
        INSERT INTO public.playlist_invites (
            playlist_id, inviter_id, invitee_user_id, role, token_hash, status, expires_at, max_uses
        )
        VALUES (
            p_playlist_id, v_uid, p_invitee_user_id, p_role, v_token_hash, 'pending', v_expires_at, 1
        )
        RETURNING id INTO v_invite_id;
    EXCEPTION WHEN unique_violation THEN
        RETURN jsonb_build_object('status', 'ALREADY_INVITED');
    END;

    RETURN jsonb_build_object(
        'status',     'OK',
        'invite_id',  v_invite_id::TEXT,
        'expires_at', v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_targeted_playlist_invite(UUID, UUID, TEXT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_targeted_playlist_invite(UUID, UUID, TEXT, INTEGER) TO authenticated;

CREATE OR REPLACE FUNCTION public.accept_targeted_playlist_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid      UUID := auth.uid();
    v_invite   RECORD;
    v_playlist RECORD;
    v_head_seq BIGINT;
    v_hlc      BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT * INTO v_invite
    FROM public.playlist_invites
    WHERE id = p_invite_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_invite.invitee_user_id IS DISTINCT FROM v_uid THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN');
    END IF;

    IF v_invite.status <> 'pending' THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_PENDING');
    END IF;

    IF v_invite.expires_at <= now() THEN
        UPDATE public.playlist_invites SET status = 'expired' WHERE id = p_invite_id;
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    SELECT id, head_seq, deleted, playlist_kind
    INTO v_playlist
    FROM public.playlists
    WHERE id = v_invite.playlist_id
    FOR UPDATE;

    IF NOT FOUND OR COALESCE(v_playlist.deleted, FALSE) THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_playlist.playlist_kind = 'blend' THEN
        RETURN jsonb_build_object('status', 'USE_BLEND_INVITE_RPC');
    END IF;

    INSERT INTO public.playlist_members (playlist_id, user_id, role, added_by, removed_at)
    VALUES (v_invite.playlist_id, v_uid, v_invite.role, v_invite.inviter_id, NULL)
    ON CONFLICT (playlist_id, user_id) DO UPDATE
        SET role       = EXCLUDED.role,
            added_by   = EXCLUDED.added_by,
            joined_at  = now(),
            removed_at = NULL;

    UPDATE public.playlist_invites
    SET status     = 'accepted',
        used_count = used_count + 1
    WHERE id = p_invite_id;

    PERFORM private._plane_g_recompute_collab(v_invite.playlist_id);

    v_head_seq := v_playlist.head_seq + 1;
    v_hlc := private._plane_g_server_hlc(v_invite.playlist_id);

    UPDATE public.playlists
    SET head_seq     = v_head_seq,
        modified_hlc = v_hlc,
        modified_by  = 'server',
        updated_at   = now()
    WHERE id = v_invite.playlist_id;

    INSERT INTO public.playlist_oplog (
        playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc
    )
    VALUES (
        v_invite.playlist_id, v_head_seq, NULL, v_uid, 'member_joined', v_uid::TEXT,
        jsonb_build_object('role', v_invite.role, 'via', 'targeted_invite'), v_hlc
    );

    RETURN jsonb_build_object(
        'status',      'OK',
        'playlist_id', v_invite.playlist_id::TEXT,
        'role',        v_invite.role,
        'head_seq',    v_head_seq::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION public.accept_targeted_playlist_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_targeted_playlist_invite(UUID) TO authenticated;

-- 3. Rolling-upgrade-safe inbox RPC (drop 0-arg to avoid PostgREST PGRST203 overload ambiguity)
DROP FUNCTION IF EXISTS public.get_my_playlist_invites();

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
            pl.name AS playlist_title,
            pl.cover_url AS playlist_cover_url,
            COALESCE(pl.playlist_kind, 'standard') AS playlist_kind,
            inv.display_name AS inviter_name,
            inv.avatar_url AS inviter_avatar_url
        FROM public.playlist_invites i
        JOIN public.playlists pl ON pl.id = i.playlist_id
        LEFT JOIN public.profiles inv ON inv.id = i.inviter_id
        WHERE i.invitee_user_id = v_uid
          AND i.status = 'pending'
          AND i.expires_at > now()
          AND COALESCE(pl.deleted, FALSE) = FALSE
          AND (p_include_blend OR COALESCE(pl.playlist_kind, 'standard') <> 'blend')
    ),
    track_counts AS (
        SELECT pt.playlist_id, COUNT(*)::INTEGER AS track_count
        FROM public.playlist_tracks pt
        WHERE COALESCE(pt.deleted, FALSE) = FALSE
          AND pt.playlist_id IN (SELECT playlist_id FROM visible_invites)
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

-- 4. Shared deadlock-free atomic join core (private schema, never exposed via PostgREST)
--    Lock order: playlists -> blend_sessions -> playlist_invites (matches _apply_single_blend_slate)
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
    v_new_epoch   BIGINT;
    v_new_seq     BIGINT;
    v_hlc         BIGINT;
BEGIN
    IF p_actor_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- Deterministic lock order: 1) playlists -> 2) blend_sessions -> 3) playlist_invites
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

    -- Serialize concurrent activations for the exact same member set to eliminate duplicate active Blends
    PERFORM pg_advisory_xact_lock(hashtextextended(v_hash, 0));

    SELECT playlist_id INTO v_existing_id
    FROM public.blend_sessions
    WHERE status = 'active'
      AND member_set_hash = v_hash
    LIMIT 1;

    IF v_existing_id IS NOT NULL THEN
        UPDATE public.playlist_invites
        SET used_count = used_count + 1,
            status = CASE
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
            'status', 'REDIRECTED_EXISTING',
            'playlist_id', v_existing_id::TEXT,
            'requires_assembly', FALSE
        );
    END IF;

    v_new_seq := v_pl.head_seq + 1;
    v_hlc := private._plane_g_server_hlc(v_pl.id);

    INSERT INTO public.playlist_members (playlist_id, user_id, role, added_by, joined_at, removed_at, updated_seq)
    VALUES (v_pl.id, p_actor_uid, 'viewer', v_inv.inviter_id, now(), NULL, v_new_seq)
    ON CONFLICT (playlist_id, user_id) DO UPDATE
    SET removed_at  = NULL,
        role        = 'viewer',
        updated_seq = v_new_seq;

    UPDATE public.playlist_invites
    SET used_count = used_count + 1,
        status = CASE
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
            'via', CASE WHEN v_inv.invitee_user_id IS NOT NULL THEN 'targeted_blend_invite' ELSE 'blend_link' END
        ),
        v_hlc
    );

    RETURN jsonb_build_object(
        'status', 'ACCEPTED_NEEDS_ASSEMBLY',
        'playlist_id', v_pl.id::TEXT,
        'blend_epoch', v_new_epoch
    );
END;
$$;

REVOKE ALL ON FUNCTION private._finalize_blend_join(UUID, UUID, UUID)
    FROM PUBLIC, anon, authenticated;

-- 5. Refactor accept_blend_invite to use unlocked lookup + shared _finalize_blend_join
CREATE OR REPLACE FUNCTION public.accept_blend_invite(p_raw_token TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_token_hash  TEXT;
    v_invite_id   UUID;
    v_playlist_id UUID;
    v_status      TEXT;
    v_expires_at  TIMESTAMPTZ;
    v_used_count  INTEGER;
    v_max_uses    INTEGER;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF p_raw_token IS NULL OR trim(p_raw_token) = '' THEN
        RETURN jsonb_build_object('status', 'INVITE_INVALID');
    END IF;

    -- Support either raw token or pre-hashed 64-char sha256 hex
    IF p_raw_token ~ '^[0-9a-f]{64}$' THEN
        v_token_hash := p_raw_token;
    ELSE
        v_token_hash := encode(sha256(convert_to(p_raw_token, 'UTF8')), 'hex');
    END IF;

    -- Unlocked read to discover playlist_id before acquiring lock-ordered locks inside _finalize_blend_join
    SELECT id, playlist_id, status, expires_at, used_count, max_uses
    INTO v_invite_id, v_playlist_id, v_status, v_expires_at, v_used_count, v_max_uses
    FROM public.playlist_invites
    WHERE token_hash = v_token_hash;

    IF NOT FOUND OR v_status <> 'pending' OR v_expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;
    IF v_max_uses IS NOT NULL AND v_used_count >= v_max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;

    RETURN private._finalize_blend_join(v_playlist_id, v_invite_id, v_uid);
END;
$$;

REVOKE ALL ON FUNCTION public.accept_blend_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_blend_invite(TEXT) TO authenticated;

-- 6. Thin Blend RPC 1: Candidate search (active Blend member, or pre-creation when p_playlist_id IS NULL)
CREATE OR REPLACE FUNCTION public.search_blend_invite_candidates(
    p_playlist_id UUID DEFAULT NULL,
    p_query       TEXT DEFAULT '',
    p_limit       INTEGER DEFAULT 20
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_query      TEXT := btrim(COALESCE(p_query, ''));
    v_escaped    TEXT;
    v_limit      INTEGER := LEAST(GREATEST(COALESCE(p_limit, 20), 1), 25);
    v_members    UUID[] := ARRAY[]::UUID[];
    v_candidates JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_playlist_id IS NOT NULL THEN
        IF NOT EXISTS (
            SELECT 1 FROM public.playlists
            WHERE id = p_playlist_id AND playlist_kind = 'blend' AND NOT COALESCE(deleted, FALSE)
        ) THEN
            RETURN jsonb_build_object('status', 'NOT_A_BLEND');
        END IF;

        v_members := private._blend_active_participants(p_playlist_id);
        IF NOT (v_uid = ANY(v_members)) THEN
            RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
        END IF;
        IF cardinality(v_members) >= 5 THEN
            RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
        END IF;
    END IF;

    IF char_length(v_query) < 2 THEN
        RETURN jsonb_build_object('status', 'OK', 'candidates', '[]'::jsonb);
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'search_candidates', 60) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    v_escaped := replace(replace(replace(v_query, '\', '\\'), '%', '\%'), '_', '\_');

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'user_id',      c.id::TEXT,
                'display_name', c.display_name,
                'avatar_url',   c.avatar_url
            )
            ORDER BY c.display_name ASC
        ),
        '[]'::jsonb
    )
    INTO v_candidates
    FROM (
        SELECT p.id, p.display_name, p.avatar_url
        FROM public.profiles p
        WHERE p.id <> v_uid
          AND COALESCE(p.is_private, FALSE) = FALSE
          AND p.display_name IS NOT NULL
          AND p.display_name ILIKE ('%' || v_escaped || '%') ESCAPE '\'
          AND (p_playlist_id IS NULL OR NOT (p.id = ANY(v_members)))
          AND (
              p_playlist_id IS NULL
              OR NOT EXISTS (
                  SELECT 1 FROM public.playlist_invites i
                  WHERE i.playlist_id = p_playlist_id
                    AND i.invitee_user_id = p.id
                    AND i.status = 'pending'
                    AND i.expires_at > now()
              )
          )
        ORDER BY p.display_name ASC
        LIMIT v_limit
    ) c;

    RETURN jsonb_build_object('status', 'OK', 'candidates', v_candidates);
END;
$$;

REVOKE ALL ON FUNCTION public.search_blend_invite_candidates(UUID, TEXT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.search_blend_invite_candidates(UUID, TEXT, INTEGER) TO authenticated;

-- 7. Thin Blend RPC 2: Direct targeted Blend invite (lazily creates pending Blend if p_playlist_id IS NULL)
CREATE OR REPLACE FUNCTION public.create_targeted_blend_invite(
    p_playlist_id     UUID DEFAULT NULL,
    p_invitee_user_id UUID DEFAULT NULL,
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

    IF v_playlist_id IS NULL THEN
        v_playlist_id := gen_random_uuid();
        INSERT INTO public.playlists (
            id, user_id, name, is_public, is_collaborative, playlist_kind, member_count, head_seq, modified_hlc, modified_by
        )
        VALUES (
            v_playlist_id, v_uid, 'Blend', FALSE, FALSE, 'blend', 1, 0, private._plane_g_server_hlc(v_playlist_id), 'plane_h'
        );
        INSERT INTO public.blend_sessions (playlist_id, status, member_set_hash, blend_epoch)
        VALUES (v_playlist_id, 'pending', NULL, 0);
    ELSE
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
    END IF;

    v_token_hash := replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', '');

    BEGIN
        INSERT INTO public.playlist_invites (
            playlist_id, inviter_id, invitee_user_id, role, token_hash, status, expires_at, max_uses
        )
        VALUES (
            v_playlist_id, v_uid, p_invitee_user_id, 'viewer', v_token_hash, 'pending', v_expires_at, 1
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

-- 8. Thin Blend RPC 3: Accept targeted Blend invite -> shared _finalize_blend_join core
CREATE OR REPLACE FUNCTION public.accept_targeted_blend_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_playlist_id UUID;
    v_invitee_id  UUID;
    v_status      TEXT;
    v_expires_at  TIMESTAMPTZ;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF p_invite_id IS NULL THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    -- Unlocked lookup before lock-ordered _finalize_blend_join
    SELECT playlist_id, invitee_user_id, status, expires_at
    INTO v_playlist_id, v_invitee_id, v_status, v_expires_at
    FROM public.playlist_invites
    WHERE id = p_invite_id;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;
    IF v_invitee_id IS DISTINCT FROM v_uid THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN');
    END IF;
    IF v_status <> 'pending' THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_PENDING');
    END IF;
    IF v_expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    RETURN private._finalize_blend_join(v_playlist_id, p_invite_id, v_uid);
END;
$$;

REVOKE ALL ON FUNCTION public.accept_targeted_blend_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_targeted_blend_invite(UUID) TO authenticated;
