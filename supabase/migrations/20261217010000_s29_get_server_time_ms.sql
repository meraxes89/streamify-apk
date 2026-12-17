-- Phase 1 (S29): Sub-30ms Cristian clock sync RPC returning server clock_timestamp() in ms.

BEGIN;

CREATE OR REPLACE FUNCTION public.get_server_time_ms()
RETURNS JSONB
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT jsonb_build_object(
        'server_time_ms',
        (EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT::TEXT
    );
$$;

REVOKE ALL ON FUNCTION public.get_server_time_ms() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.get_server_time_ms() TO authenticated;

COMMIT;
