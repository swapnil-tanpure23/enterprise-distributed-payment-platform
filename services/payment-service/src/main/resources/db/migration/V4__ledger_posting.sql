-- Payments captured before the ledger existed still have to be recorded in it. The saga asks for
-- each of them as if the answer were overdue.
UPDATE payment_sagas s
SET current_step = 'LEDGER_POSTING', requests_sent = 0, next_request_at = now(), updated_at = now()
FROM payments p
WHERE p.id = s.payment_id AND p.status = 'CAPTURED';
