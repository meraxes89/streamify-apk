-- Plane H / B6: Expose playlist_kind in preview_playlist_invite so App.kt can
-- disambiguate standard Plane G invites from Plane H Blend invites even when
-- pasted as a raw token or legacy join URL.

CREATE OR REPLACE FUNCTION public.preview_playlist_invite(p_token_hash TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid          UUID := auth.uid();
    v_inv          RECORD;
    v_playlist     RECORD;
    v_track_count  INTEGER;
    v_member_role  TEXT;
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
            'status', 'ALREADY_MEMBER',
            'playlist_id', v_playlist.id::TEXT,
            'playlist_kind', v_playlist.playlist_kind,
            'role', v_member_role
        );
    END IF;

    SELECT count(*)::INTEGER INTO v_track_count
    FROM public.playlist_tracks
    WHERE playlist_id = v_inv.playlist_id AND NOT deleted;

    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', v_playlist.id::TEXT,
        'playlist_kind', v_playlist.playlist_kind,
        'preview', jsonb_build_object(
            'playlist_name', v_playlist.name,
            'cover_url', v_playlist.cover_url,
            'owner_display_name', COALESCE(v_playlist.owner_display_name, ''),
            'owner_avatar_url', v_playlist.owner_avatar_url,
            'track_count', v_track_count,
            'member_count', v_playlist.member_count,
            'granted_role', v_inv.role,
            'expires_at', v_inv.expires_at
        )
    );
END;
$$;
