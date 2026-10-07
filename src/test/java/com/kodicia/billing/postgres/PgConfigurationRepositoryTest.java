package com.kodicia.billing.postgres;

import com.kodicia.billing.configurations.repository.ConfigurationRepositoryTest;

/** Tenant settings and limits persistence (allowed origins, cascades), unchanged, on real PostgreSQL. */
@PostgresTest
class PgConfigurationRepositoryTest extends ConfigurationRepositoryTest {
}
