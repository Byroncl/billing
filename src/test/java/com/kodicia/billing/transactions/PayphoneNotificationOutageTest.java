package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * What the public endpoint answers when the database is unreachable (the standard 503 problem with {@code Retry-After},
 * never a 5xx by exception and never driver text) and when something unexpected goes wrong (the documented 222, no detail).
 */
@SpringBootTest
@AutoConfigureMockMvc
class PayphoneNotificationOutageTest {

	static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?user=admin&password=hunter2";
	static final String PATH = "/api/v1/webhooks/payphone/%s/NotificacionPago";
	static final String BODY = "{\"ClientTransactionId\":\"ABCDEFGHIJKLMN\",\"StatusCode\":3,\"Email\":\"PIISENT@x.test\"}";

	@Autowired
	MockMvc mvc;
	@MockitoBean
	TenantGatewayRepository tenantGateways;

	private MvcResult send() throws Exception {
		return mvc.perform(post(String.format(PATH, "k".repeat(43))).contentType(MediaType.APPLICATION_JSON)
				.content(BODY.getBytes(StandardCharsets.UTF_8))).andReturn();
	}

	@Test
	void aDatabaseOutageAnswersTheStandard503() throws Exception {
		when(tenantGateways.findByNotificationKey(anyString()))
				.thenThrow(new CannotGetJdbcConnectionException(LEAK, new SQLException(LEAK, "08001")));

		MvcResult result = send();

		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
		assertThat(result.getResponse().getHeader("Retry-After")).isEqualTo("5");
		String body = result.getResponse().getContentAsString();
		assertThat(body).contains("\"status\":503").contains("temporarily unavailable");
		assertThat(body).doesNotContain("secret-host").doesNotContain("hunter2").doesNotContain("jdbc").doesNotContain("PIISENT");
	}

	@Test
	void anyConnectionClassFailureIsAnOutageNotAnUnexpectedError() throws Exception {
		when(tenantGateways.findByNotificationKey(anyString()))
				.thenThrow(new org.springframework.dao.DataAccessResourceFailureException(LEAK, new SQLException(LEAK, "08006")));

		assertThat(send().getResponse().getStatus()).isEqualTo(503);
	}

	@Test
	void anUnexpectedFailureAnswers222WithNoDetail() throws Exception {
		when(tenantGateways.findByNotificationKey(anyString())).thenThrow(new IllegalStateException(LEAK + " PIISENT"));

		MvcResult result = send();

		assertThat(result.getResponse().getStatus()).as("never a 5xx for a failure that is not an outage").isEqualTo(200);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		assertThat(result.getResponse().getContentAsString().replace(" ", ""))
				.isEqualTo("{\"Response\":false,\"ErrorCode\":\"222\"}");
	}

	@Test
	void aLockConflictIsNotAnOutageEitherTheCheckIsAlreadyBeingHandled() throws Exception {
		when(tenantGateways.findByNotificationKey(anyString()))
				.thenThrow(new org.springframework.dao.CannotAcquireLockException(LEAK));

		MvcResult result = send();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		assertThat(result.getResponse().getContentAsString().replace(" ", ""))
				.isEqualTo("{\"Response\":true,\"ErrorCode\":\"000\"}");
	}
}
