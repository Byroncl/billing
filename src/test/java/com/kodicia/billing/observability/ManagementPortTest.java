package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.shared.MainProperties;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The REAL port topology (two embedded servers, production management settings from the main file): health and the
 * Prometheus scrape live on the management port only; the main port answers 404 for every {@code /actuator/**} path
 * and for the metrics path. MockMvc cannot show this (it has no second server), so this test uses real sockets.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMetrics
@ContextConfiguration(initializers = MainProperties.ManagementInitializer.class)
class ManagementPortTest {

	static int managementPort;

	@LocalServerPort
	int mainPort;

	static void freePort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			managementPort = socket.getLocalPort();
		}
	}

	@DynamicPropertySource
	static void management(DynamicPropertyRegistry registry) throws IOException {
		freePort();
		registry.add("management.server.port", () -> managementPort);
		registry.add("management.server.address", () -> "127.0.0.1");
	}

	private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

	private HttpResponse<String> get(int port, String path) throws Exception {
		return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void healthProbesAnswerOnTheManagementPortWithoutCredentials() throws Exception {
		for (String path : new String[] { "/actuator/health", "/actuator/health/liveness",
				"/actuator/health/readiness" }) {
			HttpResponse<String> response = get(managementPort, path);
			assertThat(response.statusCode()).as(path).isEqualTo(200);
			assertThat(response.body()).contains("\"status\":\"UP\"").doesNotContain("components");
		}
	}

	@Test
	void thePrometheusScrapeAnswersOnTheManagementPortOnly() throws Exception {
		HttpResponse<String> scrape = get(managementPort, "/actuator/prometheus");
		assertThat(scrape.statusCode()).isEqualTo(200);
		assertThat(scrape.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
		assertThat(scrape.body()).contains("jvm_memory_used_bytes").contains("hikaricp_connections_active")
				.contains("kodicia_transactions{");
	}

	@Test
	void theMainPortExposesNoActuatorEndpointAndNeverTheMetrics() throws Exception {
		for (String path : new String[] { "/actuator", "/actuator/health", "/actuator/health/liveness",
				"/actuator/health/readiness", "/actuator/prometheus", "/actuator/metrics", "/actuator/env",
				"/prometheus", "/metrics" }) {
			assertThat(get(mainPort, path).statusCode()).as("main port " + path).isEqualTo(404);
		}
		assertThat(mainPort).isNotEqualTo(managementPort);
	}

	@Test
	void onlyHealthAndPrometheusAreExposedOnTheManagementPort() throws Exception {
		for (String path : new String[] { "/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info",
				"/actuator/configprops", "/actuator/mappings", "/actuator/loggers", "/actuator/heapdump" }) {
			assertThat(get(managementPort, path).statusCode()).as(path).isEqualTo(404);
		}
		// Business paths do not exist on the management port.
		assertThat(get(managementPort, "/api/v1/auth/platform/login").statusCode()).isEqualTo(404);
		assertThat(get(managementPort, "/scalar").statusCode()).isEqualTo(404);
	}

	@Test
	void httpMetricsUseTheUriTemplateNeverTheRawPath() throws Exception {
		String raw = UUID.randomUUID().toString();
		get(mainPort, "/api/v1/merchant/checkout-sessions/" + raw);
		get(mainPort, "/this/path/does/not/exist/" + raw);
		String scrape = get(managementPort, "/actuator/prometheus").body();
		assertThat(scrape).contains("http_server_requests_seconds_count").doesNotContain(raw);
	}
}
