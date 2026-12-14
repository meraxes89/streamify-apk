-- ============================================================================
-- Admin Command Center: per-listener registered devices & app versions
-- ============================================================================
-- Additive only: exposes get_admin_listener_devices(p_user_id) for the
-- Listeners detail sheet in AdminDashboardScreen so admins can inspect which
-- app_version / version_code / platform / build_flavor each user is running.
-- Fleet-wide version aggregation already exists in get_admin_fleet_overview().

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
                'platform', d.platform,
                'app_version', d.app_version,
                'version_code', d.version_code,
                'build_flavor', d.build_flavor,
                'git_sha', d.git_sha,
                'last_active_at', d.last_active_at,
                'is_revoked', d.is_revoked
            )
            ORDER BY d.last_active_at DESC NULLS LAST
        ),
        '[]'::jsonb
    )
    INTO v_devices
    FROM (
        SELECT
            device_id,
            platform,
            app_version,
            version_code,
            build_flavor,
            git_sha,
            last_active_at,
            is_revoked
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
