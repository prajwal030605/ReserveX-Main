-- Tickets and refund requests inherit the locked booking decision time.
-- Only permit these values on INSERT. Lifecycle and price restrictions in V6 still apply.
GRANT INSERT (created_at, updated_at) ON reservex.tickets, reservex.refunds TO reservex_app;
