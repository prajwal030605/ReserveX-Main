-- Application tables in these invoker functions are schema-qualified.
-- Resolve built-ins consistently, independent of the calling session's search path.
ALTER FUNCTION reservex.check_order_transition() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_allocation_release() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_replay_result() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_payment() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_simulator_transition() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_refund() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION reservex.check_ticket() SET search_path = pg_catalog, pg_temp;
