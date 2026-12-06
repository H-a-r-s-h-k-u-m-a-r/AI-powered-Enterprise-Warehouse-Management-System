ALTER TABLE config.policy_draft
    DROP CONSTRAINT policy_draft_family_check,
    ADD CONSTRAINT policy_draft_family_check
        CHECK (family IN ('SHIPPING', 'OUTBOUND', 'RECEIVING', 'INVENTORY'));
