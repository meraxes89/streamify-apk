-- ============================================================================
-- #527 Phase 2 (cloud step): admin audit log + self-demotion guard
-- ============================================================================
-- Additive only: creates public.admin_audit_log, public.log_admin_action(),
-- a self-demotion trigger on profiles, and replaces set_user_admin_role()
-- with a version that rejects self-demotion and writes an audit row in the
-- same transaction. No existing data is modified.
--
-- set_user_admin_role() is the only server-side write path for role changes
-- (the client calls it via PostgREST RPC since this migration); the trigger
-- covers direct REST profile updates as defense in depth.

CREATE TABLE IF NOT EXISTS public.admin_audit_log (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id UUID REFERENCES auth.users(id) ON DELETE SET NULL,
    action TEXT NOT NULL CHECK (char_length(action) BETWEEN 1 AND 64),
    target_id TEXT,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_admin_audit_log_actor_created
    ON public.admin_audit_log (actor_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_admin_audit_log_target_created
    ON public.admin_audit_log (target_id, created_at DESC);

ALTER TABLE public.admin_audit_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.admin_audit_log FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS admin_audit_log_select_admin ON public.admin_audit_log;
CREATE POLICY admin_audit_log_select_admin
    ON public.admin_audit_log
    FOR SELECT
    TO authenticated
    USING (public.is_admin());

REVOKE ALL ON public.admin_audit_log FROM PUBLIC, anon;
GRANT SELECT ON public.admin_audit_log TO authenticated;

COMMENT ON TABLE public.admin_audit_log IS
    'Append-only audit trail for admin actions (#527). Written only via log_admin_action() and set_user_admin_role(); readable only by admins.';

-- Generic audit entry point. The actor always comes from auth.uid() so a
-- caller cannot forge another admin's identity in the trail.
CREATE OR REPLACE FUNCTION public.log_admin_action(
    p_action TEXT,
    p_target_id TEXT DEFAULT NULL,
    p_metadata JSONB DEFAULT '{}'::jsonb
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_id BIGINT;
    v_created_at TIMESTAMPTZ;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_action IS NULL OR char_length(trim(p_action)) = 0 THEN
        RAISE EXCEPTION 'action must not be blank' USING ERRCODE = '22023';
    END IF;

    INSERT INTO public.admin_audit_log (actor_id, action, target_id, metadata)
    VALUES (auth.uid(), trim(p_action), p_target_id, COALESCE(p_metadata, '{}'::jsonb))
    RETURNING id, created_at INTO v_id, v_created_at;

    RETURN jsonb_build_object('id', v_id, 'created_at', v_created_at);
END;
$$;

REVOKE ALL ON FUNCTION public.log_admin_action(TEXT, TEXT, JSONB) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.log_admin_action(TEXT, TEXT, JSONB) TO authenticated, service_role;

-- Defense in depth: no client path (RPC or direct REST update) may demote
-- the caller's own account. service_role traffic has auth.uid() = NULL and
-- is unaffected.
CREATE OR REPLACE FUNCTION public.guard_profiles_self_demotion()
RETURNS TRIGGER AS $$
BEGIN
    IF OLD.is_admin AND NOT NEW.is_admin AND NEW.id = auth.uid() THEN
        RAISE EXCEPTION 'cannot remove your own admin access' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql SECURITY INVOKER SET search_path = public, pg_temp;

DROP TRIGGER IF EXISTS profiles_prevent_self_demotion ON public.profiles;
CREATE TRIGGER profiles_prevent_self_demotion
    BEFORE UPDATE ON public.profiles
    FOR EACH ROW EXECUTE FUNCTION public.guard_profiles_self_demotion();

-- Role manager: admin-only, self-demotion rejected, audit row written in
-- the same transaction as the change. No-op updates (flag unchanged) write
-- no audit row.
CREATE OR REPLACE FUNCTION public.set_user_admin_role(
    target_user_id UUID,
    new_admin_status BOOLEAN
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_previous BOOLEAN;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'Access denied: Admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF NOT new_admin_status AND target_user_id = auth.uid() THEN
        RAISE EXCEPTION 'cannot remove your own admin access' USING ERRCODE = '42501';
    END IF;

    SELECT is_admin INTO v_previous FROM public.profiles WHERE id = target_user_id;
    IF NOT FOUND THEN
        RETURN FALSE;
    END IF;

    IF v_previous = new_admin_status THEN
        RETURN TRUE;
    END IF;

    UPDATE public.profiles
    SET is_admin = new_admin_status
    WHERE id = target_user_id;

    INSERT INTO public.admin_audit_log (actor_id, action, target_id, metadata)
    VALUES (
        auth.uid(),
        CASE WHEN new_admin_status THEN 'admin_promoted' ELSE 'admin_removed' END,
        target_user_id::text,
        jsonb_build_object(
            'previous_is_admin', v_previous,
            'new_is_admin', new_admin_status
        )
    );

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.set_user_admin_role(UUID, BOOLEAN) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.set_user_admin_role(UUID, BOOLEAN) TO authenticated, service_role;
