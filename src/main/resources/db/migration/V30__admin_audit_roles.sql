-- The staff audit trail learns the role actions (T40b2). Valid on H2 and PostgreSQL.
--
-- 1. V25 restricted the "action" and "target_type" columns with two list CHECKs. They are dropped and NOT replaced, in any
--    form: a list hard-coded here would silently refuse the values a later feature adds (the refunds migrations V28/V29 are
--    numbered below this one and land first). The Java enums AdminAction and AuditTargetType are the single list of accepted
--    values, covered by tests; the CHECK on the fixed result codes is untouched.
-- 2. related_public_id: the second object of an action. A role assignment names the USER as the target and the ROLE here.
--    Nullable, no foreign key (like target_public_id, the row must outlive what it names), no default; existing rows keep NULL.
ALTER TABLE admin_audit_log DROP CONSTRAINT ck_admin_audit_log_action;
ALTER TABLE admin_audit_log DROP CONSTRAINT ck_admin_audit_log_target_type;
ALTER TABLE admin_audit_log ADD COLUMN related_public_id UUID;
