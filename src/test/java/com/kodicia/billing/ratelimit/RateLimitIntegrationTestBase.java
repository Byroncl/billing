package com.kodicia.billing.ratelimit;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.when;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.auth.ApiKeyAuthenticator;
import com.kodicia.billing.auth.CheckoutOriginPolicy;
import com.kodicia.billing.auth.CheckoutSessionLookup;
import com.kodicia.billing.auth.MerchantPrincipal;
import com.kodicia.billing.auth.PublicKeyLookup;
import com.kodicia.billing.outbox.MutableClock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The whole stack with the limiter ON and tiny limits (one token per second everywhere except the admin user, which
 * gets one per 10 s), a hand-driven clock and mocked authentication lookups. Subclasses share ONE Spring context.
 *
 * <p>Limits: ip 50, login-ip 3, merchant-key 4, merchant-create-session 2, merchant-invalid-ip 3, widget-token 3,
 * widget-ip 5, webhook-key 3, webhook-ip 5, admin-user 3 (burst); the registry is emptied before every test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "kodicia.ratelimit.enabled=true", "kodicia.ratelimit.sweep-enabled=false",
		"kodicia.ratelimit.ip.per-minute=60", "kodicia.ratelimit.ip.burst=50",
		"kodicia.ratelimit.login-ip.per-minute=60", "kodicia.ratelimit.login-ip.burst=3",
		"kodicia.ratelimit.merchant-key.per-minute=60", "kodicia.ratelimit.merchant-key.burst=4",
		"kodicia.ratelimit.merchant-create-session.per-minute=60", "kodicia.ratelimit.merchant-create-session.burst=2",
		"kodicia.ratelimit.merchant-invalid-ip.per-minute=60", "kodicia.ratelimit.merchant-invalid-ip.burst=3",
		"kodicia.ratelimit.widget-token.per-minute=60", "kodicia.ratelimit.widget-token.burst=3",
		"kodicia.ratelimit.widget-ip.per-minute=60", "kodicia.ratelimit.widget-ip.burst=5",
		"kodicia.ratelimit.webhook-key.per-minute=60", "kodicia.ratelimit.webhook-key.burst=3",
		"kodicia.ratelimit.webhook-ip.per-minute=60", "kodicia.ratelimit.webhook-ip.burst=5",
		"kodicia.ratelimit.admin-user.per-minute=6", "kodicia.ratelimit.admin-user.burst=3",
		"kodicia.ratelimit.tenant-user.per-minute=6", "kodicia.ratelimit.tenant-user.burst=3" })
@Import({ RateLimitIntegrationTestBase.Config.class, AdminTokens.class })
abstract class RateLimitIntegrationTestBase {

	static final String VALID_KEY = "kod_valid_";
	static final String ADDRESS = "198.51.100.10";

	@TestConfiguration
	static class Config {

		/** The limiter reads the one unique/primary Clock: this one only moves when a test moves it. */
		@Bean
		@Primary
		MutableClock rateLimitTestClock() {
			return new MutableClock(Instant.now());
		}

		@RestController
		static class Probes {

			@GetMapping("/api/v1/merchant/rl-ping")
			String merchant() {
				return "merchant";
			}

			// an admin handler must carry a permission (deny by default); ops:read is held by the SUPER_ADMIN users of these tests
			@com.kodicia.billing.roles.RequiresPermission("ops:read")
			@GetMapping("/api/v1/admin/rl-ping")
			String admin() {
				return "admin";
			}

			// a tenant portal handler must declare what it needs (deny by default): any authenticated tenant user may call it
			@com.kodicia.billing.roles.AuthenticatedOnly
			@GetMapping("/api/v1/tenant/rl-ping")
			String tenant() {
				return "tenant";
			}

			@GetMapping("/api/v1/rl-other")
			String other() {
				return "other";
			}
		}
	}

	@Autowired
	MockMvc mvc;
	@Autowired
	RateLimiterRegistry registry;
	@Autowired
	InMemoryRateLimitStats stats;
	@Autowired
	MutableClock clock;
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

	@BeforeEach
	void resetLimiter() {
		registry.clear();
		stats.reset();
		clock.set(Instant.now());
		MerchantPrincipal principal = new MerchantPrincipal(1L, UUID.randomUUID(), 1L,
				Set.of(ApiKeyScope.TRANSACTIONS_READ), Set.of());
		when(authenticator.authenticate(argThat(key -> key != null && key.startsWith(VALID_KEY))))
				.thenReturn(Optional.of(principal));
	}

	/** The same request, from the given remote address. */
	static MockHttpServletRequestBuilder from(MockHttpServletRequestBuilder builder, String address) {
		return builder.with(request -> {
			request.setRemoteAddr(address);
			return request;
		});
	}
}
