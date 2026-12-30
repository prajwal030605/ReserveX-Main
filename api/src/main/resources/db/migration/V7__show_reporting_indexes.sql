-- Historical orders keep their receipts. The current snapshot only needs active groups.
CREATE INDEX ix_active_show_orders ON reservex.orders (show_id, status, id)
    INCLUDE (expires_at) WHERE status IN ('HELD', 'CONFIRMED');

-- All captured amounts count, including successful charges that never issued tickets.
CREATE INDEX ix_show_captures ON reservex.payments (order_id, settled_at)
    INCLUDE (id, amount_paise) WHERE status = 'SUCCEEDED';
