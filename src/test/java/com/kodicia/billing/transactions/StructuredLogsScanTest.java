package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import com.kodicia.billing.observability.RequestIdFilter;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer.Reply;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Captures the application log as Spring Boot's structured JSON (the {@code logstash} format that
 * {@code kodicia.log-format=json} selects) across a login, a pay and a Payphone notification flow, checks that every line
 * is valid JSON, that request lines carry the {@code requestId} field, and scans the whole capture for sentinels: tokens,
 * keys, passwords, e-mails, phone numbers and IP addresses must never appear.
 */
public class StructuredLogsScanTest extends PayphoneTestSupport {

	static final String PII = "PIISENT";
	static final String PASSWORD = "SENTINEL password horse staple";

	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;

	private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
	private OutputStreamAppender<ILoggingEvent> appender;
	private final JsonMapper json = JsonMapper.builder().build();

	@BeforeEach
	void captureJson() {
		LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
		context.putObject(org.springframework.core.env.Environment.class.getName(), new MockEnvironment());
		StructuredLogEncoder encoder = new StructuredLogEncoder();
		encoder.setFormat("logstash");
		encoder.setContext(context);
		encoder.start();
		appender = new OutputStreamAppender<>();
		appender.setContext(context);
		appender.setEncoder(encoder);
		appender.setOutputStream(captured);
		appender.start();
		((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).addAppender(appender);
	}

	@AfterEach
	void detach() {
		((Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME)).detachAppender(appender);
		appender.stop();
	}

	@Test
	void jsonLogsAcrossLoginPayAndNotificationFlowsCarryNoSecretsAndAreCorrelated() throws Exception {
		Merchant m = payphoneMerchant();
		String key = PayphoneNotificationTest.newKey();
		var tg = m.tenantGateway();
		tg.rotateNotificationKey(key);
		tenantGateways.saveAndFlush(tg);
		String email = "sentinel-staff-" + UUID.randomUUID() + "@kodicia.com";
		platformUsers.saveAndFlush(PlatformUser.create(email, encoder.encode(PASSWORD), "Sta", "Ff"));

		// Login: one success and one failure.
		for (String password : new String[] { PASSWORD, "wrong-" + PASSWORD }) {
			mvc.perform(post("/api/v1/auth/platform/login").header(RequestIdFilter.HEADER, "req-login-1")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
		}

		// Pay: Payphone rejects the credentials (logs a WARN), then a normal pay.
		PAYPHONE.createLink = r -> Reply.status(401);
		Seeded rejected = seedOpenSession(m, "10.00");
		pay(rejected.token());
		PAYPHONE.createLink = r -> Reply.ok("https://payp.page.link/aYu55");
		Seeded s = seedOpenSession(m, "10.00");
		mvc.perform(post(PAY).headers(widgetHeaders(s.token())).header(RequestIdFilter.HEADER, "req-pay-1"))
				.andExpect(status().isOk());

		// Notification with personal data in the payload.
		String ref = jdbc.queryForObject(
				"select gateway_client_ref from transactions where tenant_id = ? and gateway_client_ref is not null order by id desc limit 1",
				String.class, m.tenant().getId());
		mvc.perform(post("/api/v1/webhooks/payphone/" + key + "/NotificacionPago")
				.header(RequestIdFilter.HEADER, "req-notify-1").contentType(MediaType.APPLICATION_JSON)
				.content(PayphoneNotificationTest.realisticPayload(ref, STORE).getBytes(StandardCharsets.UTF_8)));

		String logs = captured.toString(StandardCharsets.UTF_8);
		assertThat(logs).isNotBlank();

		List<JsonNode> lines = new ArrayList<>();
		for (String line : logs.split("\n")) {
			if (!line.isBlank()) {
				lines.add(json.readTree(line));
			}
		}
		assertThat(lines).isNotEmpty();
		assertThat(lines).allSatisfy(line -> assertThat(line.has("message")).isTrue());
		assertThat(lines).anySatisfy(line -> assertThat(line.path("requestId").asString("")).matches("[A-Za-z0-9._-]{1,64}"));

		assertThat(logs).doesNotContain(email).doesNotContain(PASSWORD).doesNotContain(TOKEN).doesNotContain(STORE)
				.doesNotContain(s.token()).doesNotContain(rejected.token()).doesNotContain(m.apiKey())
				.doesNotContain(m.publicKey()).doesNotContain(key).doesNotContain(PII).doesNotContain("pii-example")
				.doesNotContain("+59399").doesNotContain("SENTINEL");
		assertThat(logs).doesNotContainPattern("\\b\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b")
				.doesNotContainPattern("[A-Za-z0-9._-]+@[A-Za-z0-9-]+\\.[a-z]+");
	}
}
