-- ============================================================================
-- Admin Command Center: extend get_admin_listener_devices with identity fields
-- ============================================================================
-- Additive only: replaces get_admin_listener_devices(p_user_id) (see
-- 20261214000000_admin_listener_devices.sql) adding device_name, device_model,
-- os_version, architecture, first_seen_at, revoked_at and revoke_reason so
-- the full-screen listener profile can identify each device, not just its
-- app version. Same is_admin() gate, same LIMIT 25 and ordering; no grants
-- change. Columns verified against user_devices (Plane C:
-- 20261201000300 adds device_name/revoked_at/revoke_reason; device_model,
-- os_version, architecture and first_seen_at predate it).

CREATE OR REPLACE FUNCTION public.get_admin_listener_devices(
    p_user_id UUID
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_devices JSONB;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'device_id', d.device_id,
                'device_name', d.device_name,
                'platform', d.platform,
                'app_version', d.app_version,
                'version_code', d.version_code,
                'build_flavor', d.build_flavor,
                'git_sha', d.git_sha,
                'device_model', d.device_model,
                'os_version', d.os_version,
                'architecture', d.architecture,
                'first_seen_at', d.first_seen_at,
                'last_active_at', d.last_active_at,
                'is_revoked', d.is_revoked,
                'revoked_at', d.revoked_at,
                'revoke_reason', d.revoke_reason
            )
            ORDER BY d.last_active_at DESC NULLS LAST
        ),
        '[]'::jsonb
    )
    INTO v_devices
    FROM (
        SELECT
            device_id,
            device_name,
            platform,
            app_version,
            version_code,
            build_flavor,
            git_sha,
            device_model,
            os_version,
            architecture,
            first_seen_at,
            last_active_at,
            is_revoked,
            revoked_at,
            revoke_reason
        FROM public.user_devices
        WHERE user_id = p_user_id
        ORDER BY last_active_at DESC NULLS LAST
        LIMIT 25
    ) d;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'devices', v_devices
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_devices(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_devices(UUID) TO authenticated, service_role;
