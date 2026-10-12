package com.kodicia.billing.postgres;

import com.kodicia.billing.tenantportal.LastOwnerRuleTest;

/** The last-OWNER rule (user row lock, role row lock, per-tenant count of the other active owners) on real PostgreSQL. */
@PostgresTest
class PgLastOwnerRuleTest extends LastOwnerRuleTest {
}
