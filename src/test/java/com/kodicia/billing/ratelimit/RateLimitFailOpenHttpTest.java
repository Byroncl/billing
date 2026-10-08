package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The limiter never causes a 5xx: when its registry blows up the request is served and the failure logged once a minute. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=false" })
@Import(RateLimitFailOpenHttpTest.Config.class)
class RateLimitFailOpenHttpTest {

	static final List<String> LINES = Collections.synchronizedList(new ArrayList<>());

	@TestConfiguration
	static class Config {

		@Bean
		@Primary
		MutableClock failOpenTestClock() {
			return new MutableClock(Instant.parse("2026-05-01T12:00:00Z"));
		}

		@Bean
		@Primary
		FailOpenReporter recordingFailOpenReporter(MutableClock clock) {
			return new FailOpenReporter(LINES::add, clock, Duration.ofMinutes(1));
		}

		@RestController
		static class Probe {

			@GetMapping("/api/v1/rl-fail-open")
			String ping() {
				return "served";
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	MutableClock clock;
	@MockitoBean
	RateLimiterRegistry registry;

	@BeforeEach
	void breakTheRegistry() {
		LINES.clear();
		when(registry.acquire(anyList(), anyList()))
				.thenThrow(new IllegalStateException("secret alice@example.com kod_SECRETKEY"));
	}

	@Test
	void everyRequestIsServedAndNeverA5xxWhileTheFailureIsLoggedOncePerMinuteWithoutSubjects() throws Exception {
		for (int i = 0; i < 30; i++) {
			var response = mvc.perform(get("/api/v1/rl-fail-open").header("X-API-Key", "kod_SECRETKEY")).andReturn()
					.getResponse();
			assertThat(response.getStatus()).isEqualTo(200);
			assertThat(response.getContentAsString()).isEqualTo("served");
			clock.advance(Duration.ofSeconds(1));
		}
		assertThat(LINES).hasSize(1);
		assertThat(LINES.get(0)).contains("IllegalStateException").doesNotContain("alice").doesNotContain("SECRET");

		clock.advance(Duration.ofMinutes(1));
		mvc.perform(get("/api/v1/rl-fail-open"));
		assertThat(LINES).hasSize(2);
	}

	@Test
	void anAuthenticationFailureStillAnswersItsOwn401WhenTheLimiterIsBroken() throws Exception {
		assertThat(mvc.perform(get("/api/v1/merchant/transactions")).andReturn().getResponse().getStatus()).isEqualTo(401);
		assertThat(mvc.perform(get("/api/v1/tenants")).andReturn().getResponse().getStatus()).isEqualTo(401);
	}
}
