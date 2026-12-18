-- Plane G fast-follow fix: allow searching, re-inviting, and re-accepting previously removed members.

CREATE OR REPLACE FUNCTION public.search_collaborator_candidates(
    p_playlist_id UUID,
    p_query       TEXT,
    p_limit       INTEGER DEFAULT 15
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
    v_limit      INTEGER := LEAST(GREATEST(COALESCE(p_limit, 15), 1), 20);
    v_candidates JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF private.playlist_role(p_playlist_id) IS DISTINCT FROM 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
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
          AND NOT EXISTS (
              SELECT 1 FROM public.playlist_members m
              WHERE m.playlist_id = p_playlist_id
                AND m.user_id = p.id
                AND m.removed_at IS NULL
          )
          AND NOT EXISTS (
              SELECT 1 FROM public.playlist_invites i
              WHERE i.playlist_id = p_playlist_id
                AND i.invitee_user_id = p.id
                AND i.status = 'pending'
                AND i.expires_at > now()
          )
        ORDER BY p.display_name ASC
        LIMIT v_limit
    ) c;

    RETURN jsonb_build_object('status', 'OK', 'candidates', v_candidates);
END;
$$;

REVOKE ALL ON FUNCTION public.search_collaborator_candidates(UUID, TEXT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.search_collaborator_candidates(UUID, TEXT, INTEGER) TO authenticated;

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
    v_uid        UUID := auth.uid();
    v_days       INTEGER := LEAST(GREATEST(COALESCE(p_expires_in_days, 7), 1), 30);
    v_expires_at TIMESTAMPTZ := now() + make_interval(days => v_days);
    v_token_hash TEXT;
    v_invite_id  UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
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
    v_uid        UUID := auth.uid();
    v_invite     RECORD;
    v_playlist   RECORD;
    v_head_seq   BIGINT;
    v_hlc        BIGINT;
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

    SELECT id, head_seq, deleted
    INTO v_playlist
    FROM public.playlists
    WHERE id = v_invite.playlist_id
    FOR UPDATE;

    IF NOT FOUND OR COALESCE(v_playlist.deleted, FALSE) THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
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
