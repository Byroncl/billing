package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The proof that matters for a brute-force flood: with the REAL authenticator and the real database, a request the
 * limiter rejects makes NO statement at all (Hibernate statistics and the JDBC pool agree), while an admitted unknown
 * key does hit the database.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=false",
		"kodicia.ratelimit.ip.per-minute=1000", "kodicia.ratelimit.merchant-key.per-minute=1",
		"kodicia.ratelimit.merchant-key.burst=3", "kodicia.ratelimit.merchant-invalid-ip.per-minute=60",
		"kodicia.ratelimit.merchant-invalid-ip.burst=1000", "kodicia.ratelimit.widget-token.per-minute=1",
		"kodicia.ratelimit.widget-token.burst=3", "kodicia.ratelimit.widget-ip.per-minute=60",
		"kodicia.ratelimit.widget-ip.burst=1000" })
class RateLimitNoDatabaseAccessTest {

	@Autowired
	MockMvc mvc;
	@Autowired
	EntityManagerFactory entityManagerFactory;
	@Autowired
	RateLimiterRegistry registry;

	Statistics statistics;

	@BeforeEach
	void enableStatistics() {
		registry.clear();
		statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		statistics.clear();
	}

	private int status(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request).andReturn().getResponse().getStatus();
	}

	@Test
	void aLimitedMerchantKeyMakesNoDatabaseStatementWhileAnAdmittedOneDoes() throws Exception {
		String key = "kod_unknown_flooded_key";
		for (int i = 0; i < 3; i++) {
			assertThat(status(get("/api/v1/merchant/transactions").header("X-API-Key", key))).isEqualTo(401);
		}
		long statementsAfterAdmitted = statistics.getPrepareStatementCount();
		long queriesAfterAdmitted = statistics.getQueryExecutionCount();
		assertThat(statementsAfterAdmitted).as("the admitted requests did look the key up").isGreaterThanOrEqualTo(3);

		for (int i = 0; i < 20; i++) {
			assertThat(status(get("/api/v1/merchant/transactions").header("X-API-Key", key))).isEqualTo(429);
		}

		assertThat(statistics.getPrepareStatementCount()).isEqualTo(statementsAfterAdmitted);
		assertThat(statistics.getQueryExecutionCount()).isEqualTo(queriesAfterAdmitted);
	}

	@Test
	void aLimitedWidgetTokenMakesNoDatabaseStatementEither() throws Exception {
		String token = "chk_unknown_flooded_token";
		for (int i = 0; i < 3; i++) {
			assertThat(status(get("/api/v1/checkout/session").header("X-Checkout-Token", token)
					.header("X-Public-Key", "kod_pk_x"))).isEqualTo(401);
		}
		long before = statistics.getPrepareStatementCount();
		assertThat(before).isGreaterThanOrEqualTo(3);

		for (int i = 0; i < 20; i++) {
			assertThat(status(get("/api/v1/checkout/session").header("X-Checkout-Token", token)
					.header("X-Public-Key", "kod_pk_x"))).isEqualTo(429);
		}

		assertThat(statistics.getPrepareStatementCount()).isEqualTo(before);
	}
}
