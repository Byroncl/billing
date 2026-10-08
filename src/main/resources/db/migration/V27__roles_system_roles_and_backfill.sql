-- System role rows and the backfill of existing users (T40a). Valid on H2 and PostgreSQL. V24 and V25 are reserved by
-- another branch.
--
-- Portable identifiers: a UUID generation function differs between H2 and PostgreSQL, so the eight system roles get FIXED,
-- documented public ids (stable system identifiers). They are the same literals as com.kodicia.billing.roles.domain.SystemRoles
-- (a test compares them). Every row is inserted only when no role with that scope, no tenant and that name exists yet, so
-- the file is safe on a table the startup sync already filled.
--
-- Only the role rows and the user assignments are created here. The permissions of the system roles (SUPER_ADMIN and
-- VIEWER included) are written from code by the startup sync (PermissionCatalogSync, an ApplicationRunner that runs after
-- Flyway and before the first-admin bootstrap); until it has run the roles carry no permission rows.
--
-- Backfill (least privilege where nothing enforces tenant permissions yet): every EXISTING platform user becomes
-- SUPER_ADMIN (today every active staff account has full access, so behavior does not change), every EXISTING tenant user
-- becomes VIEWER. Users created afterwards get no role from this migration.

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000a001' AS UUID), 'PLATFORM', NULL, 0, 'SUPER_ADMIN', 'super_admin',
       'Full access to every platform permission, including those added later.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'PLATFORM' AND r.tenant_key = 0 AND r.name_key = 'super_admin');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000a002' AS UUID), 'PLATFORM', NULL, 0, 'SUPPORT', 'support',
       'Read access to the whole platform plus the operational permissions.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'PLATFORM' AND r.tenant_key = 0 AND r.name_key = 'support');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000a003' AS UUID), 'PLATFORM', NULL, 0, 'FINANCE', 'finance',
       'Read access to transactions and reports.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'PLATFORM' AND r.tenant_key = 0 AND r.name_key = 'finance');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000a004' AS UUID), 'PLATFORM', NULL, 0, 'READ_ONLY', 'read_only',
       'Read access to the whole platform, no changes.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'PLATFORM' AND r.tenant_key = 0 AND r.name_key = 'read_only');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000b001' AS UUID), 'TENANT', NULL, 0, 'OWNER', 'owner',
       'Full access to every tenant permission, including those added later.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'TENANT' AND r.tenant_key = 0 AND r.name_key = 'owner');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000b002' AS UUID), 'TENANT', NULL, 0, 'ADMIN', 'admin',
       'Every tenant permission except managing roles.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'TENANT' AND r.tenant_key = 0 AND r.name_key = 'admin');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000b003' AS UUID), 'TENANT', NULL, 0, 'FINANCE', 'finance',
       'Read access to transactions, reports and refunds, and permission to request refunds.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'TENANT' AND r.tenant_key = 0 AND r.name_key = 'finance');

INSERT INTO roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, created_at, updated_at, version)
SELECT CAST('00000000-0000-4000-8000-00000000b004' AS UUID), 'TENANT', NULL, 0, 'VIEWER', 'viewer',
       'Read access to the tenant, no changes.', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.scope = 'TENANT' AND r.tenant_key = 0 AND r.name_key = 'viewer');

INSERT INTO platform_user_roles (platform_user_id, role_id, scope, created_at)
SELECT pu.id, r.id, r.scope, CURRENT_TIMESTAMP
FROM platform_users pu CROSS JOIN roles r
WHERE r.scope = 'PLATFORM' AND r.tenant_key = 0 AND r.name_key = 'super_admin' AND r.is_system = TRUE
  AND NOT EXISTS (SELECT 1 FROM platform_user_roles x WHERE x.platform_user_id = pu.id AND x.role_id = r.id);

INSERT INTO user_roles (user_id, role_id, scope, created_at)
SELECT u.id, r.id, r.scope, CURRENT_TIMESTAMP
FROM users u CROSS JOIN roles r
WHERE r.scope = 'TENANT' AND r.tenant_key = 0 AND r.name_key = 'viewer' AND r.is_system = TRUE
  AND NOT EXISTS (SELECT 1 FROM user_roles x WHERE x.user_id = u.id AND x.role_id = r.id);
