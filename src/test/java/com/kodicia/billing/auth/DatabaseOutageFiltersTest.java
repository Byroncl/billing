package com.kodicia.billing.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.hibernate.exception.JDBCConnectionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every authentication filter that touches the database FAILS CLOSED when the database is unreachable: the same
 * fixed 503 problem with {@code Retry-After}, never 401 (it is not the caller's fault), never a pass-through. Filters
 * run before the MVC advice, so each one has to answer for itself.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import({ AdminTokens.class, DatabaseOutageFiltersTest.Probe.class })
class DatabaseOutageFiltersTest {

	static final String LEAK = "jdbc:postgresql://secret-host.internal:5432/billing?user=admin&password=hunter2";
	static final String MERCHANT = "/api/v1/merchant/t23-ping";
	static final String CHECKOUT = "/api/v1/checkout/t23-ping";
	static final String ADMIN = "/api/v1/admin/t23-ping";
	static final String DETAIL = "The service is temporarily unavailable. Please retry.";

	static final AtomicInteger REACHED = new AtomicInteger();

	@TestConfiguration
	static class Probe {

		@RestController
		static class ProbeController {

			@GetMapping({ MERCHANT, CHECKOUT, ADMIN })
			String ping() {
				REACHED.incrementAndGet();
				return "reached";
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens adminTokens;
	@MockitoBean
	ApiKeyAuthenticator authenticator;
	@MockitoBean
	CheckoutSessionLookup sessions;
	@MockitoBean
	PublicKeyLookup publicKeys;
	@MockitoBean
	CheckoutOriginPolicy originPolicy;
	@MockitoBean
	PlatformUserLookup platformUsers;

	static Stream<RuntimeException> failures() {
		SQLException down = new SQLException(LEAK, "08001");
		return Stream.of(new CannotGetJdbcConnectionException(LEAK, down), new DataAccessResourceFailureException(LEAK),
				new CannotCreateTransactionException(LEAK, down), new TransientDataAccessResourceException(LEAK),
				new QueryTimeoutException(LEAK), new JDBCConnectionException(LEAK, down),
				new JpaSystemException(new PersistenceException(LEAK, new JDBCConnectionException(LEAK, down))),
				// The mocked methods declare no checked exceptions: a driver failure arrives wrapped.
				wrapped(new SQLTransientConnectionException(LEAK)), wrapped(new SQLRecoverableException(LEAK)),
				wrapped(new SQLNonTransientConnectionException(LEAK)), wrapped(down));
	}

	private static RuntimeException wrapped(SQLException failure) {
		return new IllegalStateException("driver failure", failure);
	}

	@BeforeEach
	void reset() {
		REACHED.set(0);
	}

	private static MerchantPrincipal merchant() {
		return new MerchantPrincipal(1L, UUID.randomUUID(), 2L, Set.of(ApiKeyScope.TRANSACTIONS_READ), Set.of());
	}

	private static CheckoutSessionAccess openSession() {
		return new CheckoutSessionAccess(1L, UUID.randomUUID(), 7L, CheckoutSessionAccess.State.OPEN,
				Instant.now().plus(5, ChronoUnit.MINUTES), null, 3L);
	}

	/** The public key of the key (id 3, tenant 7) that created {@link #openSession()}. */
	private static PublicKeyAccess usableKey() {
		return new PublicKeyAccess(3L, 7L, true, null, true);
	}

	private void assertUnavailable(ResultActions result) throws Exception {
		String body = result.andExpect(status().isServiceUnavailable())
				.andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("application/problem+json")))
				.andExpect(header().string("Retry-After", "5")).andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.detail").value(DETAIL)).andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("hunter2").doesNotContain("secret-host").doesNotContain("jdbc")
				.doesNotContain("08001").doesNotContain("Exception");
		assertThat(REACHED.get()).as("a request must never pass the filter during an outage").isZero();
	}

	@ParameterizedTest
	@MethodSource("failures")
	void apiKeyLookupFailsClosedWith503(RuntimeException failure) throws Exception {
		when(authenticator.authenticate(anyString())).thenThrow(failure);

		assertUnavailable(mvc.perform(get(MERCHANT).header("X-API-Key", "kb_live_whatever")));
	}

	@ParameterizedTest
	@MethodSource("failures")
	void apiKeyUseRecordingFailsClosedWith503(RuntimeException failure) throws Exception {
		when(authenticator.authenticate(anyString())).thenReturn(Optional.of(merchant()));
		doThrow(failure).when(authenticator).recordUse(anyLong());

		assertUnavailable(mvc.perform(get(MERCHANT).header("X-API-Key", "kb_live_whatever")));
	}

	@ParameterizedTest
	@MethodSource("failures")
	void checkoutTokenLookupFailsClosedWith503(RuntimeException failure) throws Exception {
		when(sessions.findByTokenHash(anyString())).thenThrow(failure);

		assertUnavailable(mvc.perform(get(CHECKOUT).header("X-Checkout-Token", "chk_whatever")
				.header("X-Public-Key", "kod_pk_whatever")));
		verifyNoInteractions(publicKeys);
	}

	@ParameterizedTest
	@MethodSource("failures")
	void checkoutPublicKeyLookupFailsClosedWith503(RuntimeException failure) throws Exception {
		when(sessions.findByTokenHash(anyString())).thenReturn(Optional.of(openSession()));
		when(publicKeys.findByPublicKey(anyString())).thenThrow(failure);

		ResultActions result = mvc.perform(get(CHECKOUT).header("X-Checkout-Token", "chk_whatever")
				.header("X-Public-Key", "kod_pk_whatever").header("Origin", "https://shop.example"));

		assertUnavailable(result);
		assertThat(result.andReturn().getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
		verifyNoInteractions(originPolicy);
	}

	@ParameterizedTest
	@MethodSource("failures")
	void checkoutOriginPolicyFailsClosedWith503(RuntimeException failure) throws Exception {
		when(sessions.findByTokenHash(anyString())).thenReturn(Optional.of(openSession()));
		when(publicKeys.findByPublicKey(anyString())).thenReturn(Optional.of(usableKey()));
		when(originPolicy.isAllowed(any(), anyString())).thenThrow(failure);

		ResultActions result = mvc.perform(get(CHECKOUT).header("X-Checkout-Token", "chk_whatever")
				.header("X-Public-Key", "kod_pk_whatever").header("Origin", "https://shop.example"));

		assertUnavailable(result);
		assertThat(result.andReturn().getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
	}

	@ParameterizedTest
	@MethodSource("failures")
	void platformUserLivenessFailsClosedWith503(RuntimeException failure) throws Exception {
		String bearer = adminTokens.bearer();
		when(platformUsers.isActiveAndNotBlocked(any(UUID.class))).thenThrow(failure);

		ResultActions result = mvc.perform(get(ADMIN).header("Authorization", bearer));

		assertUnavailable(result);
		assertThat(result.andReturn().getResponse().getHeader("WWW-Authenticate")).isNull();
	}

	@Test
	void aNonConnectionFailureInAFilterKeepsTodaysBehaviourAndIsNotSwallowed() {
		when(authenticator.authenticate(anyString())).thenThrow(new IllegalStateException("bug"));

		assertThatThrownBy(() -> mvc.perform(get(MERCHANT).header("X-API-Key", "kb_live_whatever")))
				.isInstanceOf(IllegalStateException.class).hasMessage("bug");
		assertThat(REACHED.get()).isZero();
	}

	@Test
	void anUnknownKeyIsStillA401WhenTheDatabaseWorks() throws Exception {
		when(authenticator.authenticate(anyString())).thenReturn(Optional.empty());

		mvc.perform(get(MERCHANT).header("X-API-Key", "kb_live_whatever")).andExpect(status().isUnauthorized());
	}

	@Test
	void aPreflightNeedsNoDatabaseAndStillAnswers() throws Exception {
		when(sessions.findByTokenHash(anyString())).thenThrow(wrapped(new SQLTransientConnectionException(LEAK)));

		mvc.perform(options(CHECKOUT).header("Origin", "https://shop.example")
				.header("Access-Control-Request-Method", "POST")).andExpect(status().isNoContent());
	}

	@Test
	void aNonConnectionFailureInThePublicKeyLookupIsNotSwallowedNorTurnedInto401() {
		when(sessions.findByTokenHash(anyString())).thenReturn(Optional.of(openSession()));
		when(publicKeys.findByPublicKey(anyString())).thenThrow(new IllegalStateException("bug"));

		assertThatThrownBy(() -> mvc.perform(get(CHECKOUT).header("X-Checkout-Token", "chk_whatever")
				.header("X-Public-Key", "kod_pk_whatever"))).isInstanceOf(IllegalStateException.class)
				.hasMessage("bug");
		assertThat(REACHED.get()).isZero();
	}

	@Test
	void aGoodCheckoutLookupPassesTheRequestThrough() throws Exception {
		when(sessions.findByTokenHash(anyString())).thenReturn(Optional.of(openSession()));
		when(publicKeys.findByPublicKey(eq("kod_pk_whatever"))).thenReturn(Optional.of(usableKey()));

		mvc.perform(get(CHECKOUT).header("X-Checkout-Token", "chk_whatever").header("X-Public-Key", "kod_pk_whatever"))
				.andExpect(status().isOk());
		assertThat(REACHED.get()).isEqualTo(1);
	}

	@Test
	void aGoodLookupStillPassesTheRequestThrough() throws Exception {
		when(authenticator.authenticate(eq("kb_live_whatever"))).thenReturn(Optional.of(merchant()));

		mvc.perform(get(MERCHANT).header("X-API-Key", "kb_live_whatever")).andExpect(status().isOk());
		assertThat(REACHED.get()).isEqualTo(1);
	}
}
