package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.util.stream.Stream;
import org.hibernate.exception.JDBCConnectionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every connection-class failure thrown from a controller answers the same fixed 503 with {@code Retry-After}; the
 * body never carries SQL, host, URL or driver text; lock timeouts and every other mapping are untouched.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(DatabaseUnavailableMappingTest.Probe.class)
class DatabaseUnavailableMappingTest {

	static final String PATH = "/api/v1/probe/db";
	static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?user=admin&password=hunter2 select * from tenants";

	@TestConfiguration
	static class Probe {

		@RestController
		static class ProbeController {

			@GetMapping(PATH)
			String fail(@RequestParam String type) throws Exception {
				SQLException down = new SQLException(LEAK, "08001");
				throw switch (type) {
					case "cannot-get-connection" -> new CannotGetJdbcConnectionException(LEAK, down);
					case "resource-failure" -> new DataAccessResourceFailureException(LEAK, down);
					case "cannot-create-tx" -> new CannotCreateTransactionException(LEAK, down);
					case "transient-resource" -> new TransientDataAccessResourceException(LEAK, down);
					case "query-timeout" -> new QueryTimeoutException(LEAK, down);
					case "hibernate-connection" -> new JDBCConnectionException(LEAK, down);
					case "jpa-system-connection" -> new JpaSystemException(
							new PersistenceException(LEAK, new JDBCConnectionException(LEAK, down)));
					case "jpa-system-plain" -> new JpaSystemException(new PersistenceException(LEAK));
					case "hikari-transient" -> new SQLTransientConnectionException(LEAK);
					case "sql-recoverable" -> new SQLRecoverableException(LEAK);
					case "sql-non-transient-connection" -> new SQLNonTransientConnectionException(LEAK);
					case "sql-state-08" -> new SQLException(LEAK, "08006");
					case "lock-timeout" -> new CannotAcquireLockException(LEAK);
					case "integrity" -> new DataIntegrityViolationException(LEAK);
					case "not-found" -> new TenantNotFoundException(java.util.UUID.randomUUID());
					default -> new IllegalStateException(type);
				};
			}
		}
	}

	@Autowired
	MockMvc mvc;

	static Stream<String> connectionClassTypes() {
		return Stream.of("cannot-get-connection", "resource-failure", "cannot-create-tx", "transient-resource",
				"query-timeout", "hibernate-connection", "jpa-system-connection", "hikari-transient", "sql-recoverable",
				"sql-non-transient-connection", "sql-state-08");
	}

	@ParameterizedTest
	@MethodSource("connectionClassTypes")
	void connectionClassFailuresAnswerTheFixed503WithRetryAfter(String type) throws Exception {
		String body = mvc.perform(get(PATH).param("type", type)).andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(header().string("Retry-After", "5")).andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.detail").value("The service is temporarily unavailable. Please retry."))
				.andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain("jdbc")
				.doesNotContain("select").doesNotContain("08001").doesNotContain("Exception")
				.doesNotContain("trace").doesNotContain("at com.");
	}

	@Test
	void aJpaSystemExceptionWithoutAConnectionCauseIsNotMappedTo503() {
		assertThatThrownBy(() -> mvc.perform(get(PATH).param("type", "jpa-system-plain")))
				.hasRootCauseInstanceOf(PersistenceException.class);
	}

	@Test
	void theLockTimeoutKeepsItsOwnBusy503() throws Exception {
		mvc.perform(get(PATH).param("type", "lock-timeout")).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.detail").value("The account is busy with another request, retry shortly"))
				.andExpect(header().doesNotExist("Retry-After"));
	}

	@Test
	void otherMappingsAreUnchanged() throws Exception {
		mvc.perform(get(PATH).param("type", "not-found")).andExpect(status().isNotFound());
		assertThatThrownBy(() -> mvc.perform(get(PATH).param("type", "integrity")))
				.hasRootCauseInstanceOf(DataIntegrityViolationException.class);
	}
}
