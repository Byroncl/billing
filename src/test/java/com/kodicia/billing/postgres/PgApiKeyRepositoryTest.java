package com.kodicia.billing.postgres;

import com.kodicia.billing.apikeys.repository.ApiKeyRepositoryTest;

/** API key persistence (scopes, allowed IPs, cascades), unchanged, on real PostgreSQL. */
@PostgresTest
class PgApiKeyRepositoryTest extends ApiKeyRepositoryTest {
}
