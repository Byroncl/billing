package com.kodicia.billing.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxScheduler;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.shared.MainProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * A REAL outage: the throwaway PostgreSQL container owned by this test JVM is PAUSED (its processes are frozen, the
 * mapped host port stays the same) while one Spring context keeps running, then unpaused. The application must answer
 * 503 (never 401/500) during the outage, keep its liveness UP and its readiness DOWN, survive a scheduler tick, and
 * recover by itself, WITHOUT restarting the context. Only the container created by {@link PostgresSupport} is touched
 * (by its own container id). Every wait is bounded.
 */
@Import({ AdminTokens.class, PgDatabaseOutageTest.Config.class })
@ContextConfiguration(initializers = { PostgresSupport.Initializer.class, MainProperties.ManagementInitializer.class })
@TestPropertySource(properties = {
		// Small timeouts so an outage is noticed in about a second; production keeps the main-file values.
		"spring.datasource.hikari.connection-timeout=1000", "spring.datasource.hikari.validation-timeout=1000",
		"spring.datasource.hikari.keepalive-time=0", "spring.datasource.hikari.data-source-properties.socketTimeout=3",
		"spring.datasource.hikari.data-source-properties.connectTimeout=2" })
class PgDatabaseOutageTest extends PgIntegrationTest {

	static final Duration RECOVERY_DEADLINE = Duration.ofSeconds(45);
	static final JsonMapper JSON = JsonMapper.builder().build();

	static class OutageHandler implements OutboxJobHandler {
		final List<Long> handled = new CopyOnWriteArrayList<>();

		@Override
		public String type() {
			return "PGOUTAGE";
		}

		@Override
		public JobOutcome handle(OutboxJob job) {
			handled.add(job.getAggregateId());
			return JobOutcome.done();
		}
	}

	@TestConfiguration
	static class Config {
		@Bean
		OutageHandler pgOutageHandler() {
			return new OutageHandler();
		}
	}

	@Autowired
	AdminTokens adminTokens;
	@Autowired
	OutboxWorker worker;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	OutageHandler handler;

	private final PostgreSQLContainer container = PostgresSupport.container();
	private boolean paused;

	@BeforeEach
	void clean() {
		handler.handled.clear();
		jdbc.update("delete from outbox_jobs");
	}

	@AfterEach
	void neverLeaveTheDatabaseFrozen() {
		resume();
	}

	private void pause() {
		container.getDockerClient().pauseContainerCmd(container.getContainerId()).exec();
		paused = true;
	}

	private void resume() {
		if (paused) {
			container.getDockerClient().unpauseContainerCmd(container.getContainerId()).exec();
			paused = false;
		}
	}

	@FunctionalInterface
	interface Check {
		boolean ok() throws Exception;
	}

	/** Polls {@code condition} until it holds or the deadline passes; never waits unbounded. */
	private static void eventually(String what, Check condition) throws InterruptedException {
		long deadline = System.nanoTime() + RECOVERY_DEADLINE.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				if (condition.ok()) {
					return;
				}
			}
			catch (Exception | AssertionError ignored) {
				// still recovering
			}
			Thread.sleep(500);
		}
		throw new AssertionError("Not recovered within " + RECOVERY_DEADLINE.toSeconds() + "s: " + what);
	}

	private int statusOf(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
			throws Exception {
		return mvc.perform(request).andReturn().getResponse().getStatus();
	}

	@Test
	void theApplicationAnswers503DuringAnOutageAndRecoversByItselfWithoutARestart() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_CREATE, ApiKeyScope.TRANSACTIONS_READ);
		String admin = adminTokens.bearer();
		MvcResult created = mvc.perform(post(SESSIONS).header(KEY_HEADER, m.apiKey()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"externalId\":\"outage-1\",\"amount\":10.00,\"gatewayCode\":\"" + m.code() + "\"}"))
				.andExpect(status().isCreated()).andReturn();
		String sessionId = JSON.readTree(created.getResponse().getContentAsString()).get("publicId").asString();
		String token = JSON.readTree(created.getResponse().getContentAsString()).get("token").asString();
		OutboxJob job = outbox.enqueue("PGOUTAGE", 1L, null);
		OutboxScheduler scheduler = new OutboxScheduler(worker);

		// Healthy baseline.
		mvc.perform(get("/api/v1/merchant/checkout-sessions/" + sessionId).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk());
		mvc.perform(get("/api/v1/checkout/session").header("X-Checkout-Token", token).header("X-Public-Key", m.publicKey())).andExpect(status().isOk());
		mvc.perform(get("/api/v1/tenants").header("Authorization", admin)).andExpect(status().isOk());
		mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
		int portBefore = container.getMappedPort(5432);

		pause();
		try {
			// Readiness goes DOWN, liveness stays UP: an outage must never restart the application.
			String readiness = mvc.perform(get("/actuator/health/readiness")).andExpect(status().isServiceUnavailable())
					.andExpect(jsonPath("$.status").value("DOWN")).andReturn().getResponse().getContentAsString();
			assertThat(readiness).doesNotContain("jdbc").doesNotContain("postgres").doesNotContain("components");
			mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk())
					.andExpect(jsonPath("$.status").value("UP"));

			// Merchant (API key filter), widget (token filter) and admin (platform filter): 503, never 401/500.
			for (var request : List.of(
					get("/api/v1/merchant/checkout-sessions/" + sessionId).header(KEY_HEADER, m.apiKey()),
					get("/api/v1/checkout/session").header("X-Checkout-Token", token).header("X-Public-Key", m.publicKey()),
					get("/api/v1/tenants").header("Authorization", admin))) {
				String body = mvc.perform(request).andExpect(status().isServiceUnavailable())
						.andExpect(header().string("Retry-After", "5"))
						.andExpect(header().string("Content-Type",
								org.hamcrest.Matchers.startsWith("application/problem+json")))
						.andExpect(jsonPath("$.detail").value("The service is temporarily unavailable. Please retry."))
						.andReturn().getResponse().getContentAsString();
				assertThat(body).doesNotContain("jdbc").doesNotContain("kodicia_billing_it").doesNotContain("Exception")
						.doesNotContain(PostgresSupport.container().getPassword());
			}
			// A controller-level failure (no auth filter involved) goes through the shared exception mapping.
			mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"nobody@kodicia.test\",\"password\":\"whatever-password\"}"))
					.andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "5"));

			// A scheduler tick during the outage neither throws nor touches the job.
			scheduler.poll();
			assertThat(handler.handled).isEmpty();
		}
		finally {
			resume();
		}

		// Restored: the same context recovers by itself (no restart, no new pool).
		assertThat(container.getMappedPort(5432)).as("pause/unpause keeps the mapped host port").isEqualTo(portBefore);
		eventually("merchant request", () -> statusOf(
				get("/api/v1/merchant/checkout-sessions/" + sessionId).header(KEY_HEADER, m.apiKey())) == 200);
		eventually("widget request",
				() -> statusOf(get("/api/v1/checkout/session").header("X-Checkout-Token", token).header("X-Public-Key", m.publicKey())) == 200);
		eventually("admin request", () -> statusOf(get("/api/v1/tenants").header("Authorization", admin)) == 200);
		eventually("readiness UP", () -> statusOf(get("/actuator/health/readiness")) == 200);
		mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
		eventually("scheduler resumes", () -> {
			scheduler.poll();
			return jobs.findById(job.getId()).orElseThrow().getStatus() == OutboxStatus.DONE;
		});
		assertThat(handler.handled).containsExactly(1L);
	}
}
