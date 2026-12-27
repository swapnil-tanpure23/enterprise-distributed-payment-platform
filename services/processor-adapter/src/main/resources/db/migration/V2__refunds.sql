-- A refund names the charge it reverses instead of a payment method.
ALTER TABLE provider_operations
    ALTER COLUMN payment_method_token_ref DROP NOT NULL,
    ADD COLUMN charge_reference VARCHAR(160),
    ADD CONSTRAINT operation_has_its_subject CHECK (
        CASE operation_type
            WHEN 'CHARGE' THEN payment_method_token_ref IS NOT NULL AND charge_reference IS NULL
            WHEN 'REFUND' THEN charge_reference IS NOT NULL AND payment_method_token_ref IS NULL
            ELSE FALSE
        END),
    DROP CONSTRAINT provider_operations_check,
    ADD CONSTRAINT finished_operations_wait_for_nothing CHECK (
        (next_attempt_at IS NULL)
        = (status IN ('CAPTURED', 'REFUNDED', 'DECLINED', 'FAILED', 'UNRESOLVED')));
