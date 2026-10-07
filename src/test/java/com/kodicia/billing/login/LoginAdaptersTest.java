package com.kodicia.billing.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Both adapters: success, and EMPTY for every failure with exactly one BCrypt verification each time, so an unknown
 * email costs the same as a wrong password (dummy hash) and nothing distinguishes the failure causes.
 */
class LoginAdaptersTest {

	static final String PASSWORD = "correct horse battery staple";
	static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");

	/** Real BCrypt that counts the verifications performed. */
	static class CountingEncoder implements PasswordEncoder {
		final PasswordEncoder delegate = new BCryptPasswordEncoder();
		final AtomicInteger matches = new AtomicInteger();

		@Override
		public String encode(CharSequence rawPassword) {
			return delegate.encode(rawPassword);
		}

		@Override
		public boolean matches(CharSequence rawPassword, String encodedPassword) {
			matches.incrementAndGet();
			return delegate.matches(rawPassword, encodedPassword);
		}
	}

	private CountingEncoder encoder;
	private CredentialVerifier verifier;
	private MutableClock clock;
	private String hash;

	@BeforeEach
	void setUp() {
		encoder = new CountingEncoder();
		verifier = new CredentialVerifier(encoder);
		clock = new MutableClock(NOW);
		hash = encoder.encode(PASSWORD);
		encoder.matches.set(0);
	}

	// ---------------- platform ----------------

	private PlatformUserRepository platformRepo() {
		return mock(PlatformUserRepository.class);
	}

	private PlatformUser platformUser() {
		return PlatformUser.create("staff@kodicia.com", hash, "Sta", "Ff");
	}

	@Test
	void platformAdapterAuthenticatesAnActiveUserAndRecordsTheLogin() {
		PlatformUserRepository repo = platformRepo();
		PlatformUser user = platformUser();
		ReflectionTestUtils.setField(user, "id", 7L);
		when(repo.findByEmail("staff@kodicia.com")).thenReturn(Optional.of(user));
		PlatformUserLoginAdapter adapter = new PlatformUserLoginAdapter(repo, verifier, clock);

		Optional<AuthenticatedPrincipal> principal = adapter.authenticate("staff@kodicia.com", PASSWORD);

		assertThat(adapter.kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(principal).isPresent();
		assertThat(principal.get().kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(principal.get().subject()).isEqualTo(user.getPublicId());
		assertThat(principal.get().tenantPublicId()).isNull();
		assertThat(encoder.matches.get()).isEqualTo(1);
		verify(repo).recordLogin(7L, NOW);
	}

	@Test
	void platformAdapterNormalizesTheEmailBeforeLookup() {
		PlatformUserRepository repo = platformRepo();
		when(repo.findByEmail("staff@kodicia.com")).thenReturn(Optional.of(platformUser()));
		PlatformUserLoginAdapter adapter = new PlatformUserLoginAdapter(repo, verifier, clock);

		assertThat(adapter.authenticate("  Staff@Kodicia.COM ", PASSWORD)).isPresent();
	}

	@Test
	void platformUnknownEmailRunsTheDummyVerificationAndIsEmpty() {
		PlatformUserRepository repo = platformRepo();
		when(repo.findByEmail(any())).thenReturn(Optional.empty());
		PlatformUserLoginAdapter adapter = new PlatformUserLoginAdapter(repo, verifier, clock);

		assertThat(adapter.authenticate("nobody@kodicia.com", PASSWORD)).isEmpty();

		assertThat(encoder.matches.get()).as("dummy BCrypt verification executed").isEqualTo(1);
		verify(repo, never()).recordLogin(any(), any());
	}

	@Test
	void platformEveryFailureCostsExactlyOneVerificationAndIsEmpty() {
		PlatformUserRepository repo = platformRepo();
		PlatformUser inactive = platformUser();
		inactive.deactivate();
		PlatformUser blocked = platformUser();
		blocked.block();
		when(repo.findByEmail("wrongpw@kodicia.com")).thenReturn(Optional.of(platformUser()));
		when(repo.findByEmail("inactive@kodicia.com")).thenReturn(Optional.of(inactive));
		when(repo.findByEmail("blocked@kodicia.com")).thenReturn(Optional.of(blocked));
		PlatformUserLoginAdapter adapter = new PlatformUserLoginAdapter(repo, verifier, clock);

		String[][] cases = { { "wrongpw@kodicia.com", "not the password" }, { "inactive@kodicia.com", PASSWORD },
				{ "blocked@kodicia.com", PASSWORD }, { "unknown@kodicia.com", PASSWORD } };
		for (String[] c : cases) {
			encoder.matches.set(0);
			assertThat(adapter.authenticate(c[0], c[1])).as(c[0]).isEmpty();
			assertThat(encoder.matches.get()).as(c[0] + " BCrypt verifications").isEqualTo(1);
		}
		verify(repo, never()).recordLogin(any(), any());
	}

	@Test
	void platformPasswordLongerThanBcryptLimitIsAFailureNotATruncatedMatch() {
		PlatformUserRepository repo = platformRepo();
		String seventyTwo = "a".repeat(72);
		PlatformUser user = PlatformUser.create("staff@kodicia.com", encoder.encode(seventyTwo), "Sta", "Ff");
		when(repo.findByEmail("staff@kodicia.com")).thenReturn(Optional.of(user));
		PlatformUserLoginAdapter adapter = new PlatformUserLoginAdapter(repo, verifier, clock);

		assertThat(adapter.authenticate("staff@kodicia.com", seventyTwo)).isPresent();
		assertThat(adapter.authenticate("staff@kodicia.com", seventyTwo + "extra")).isEmpty();
	}

	// ---------------- tenant ----------------

	private final TenantUserLoginRepository users = mock(TenantUserLoginRepository.class);
	private final TenantRepository tenants = mock(TenantRepository.class);

	private Tenant tenant(boolean active, boolean blocked) {
		Tenant t = Tenant.create("Acme", "acme", null, null, "acme@t.com");
		ReflectionTestUtils.setField(t, "id", 3L);
		if (!active) {
			t.deactivate();
		}
		if (blocked) {
			t.block();
		}
		return t;
	}

	private User tenantUser(String email, boolean active, boolean blocked) {
		User u = User.create(3L, email, hash, "Ana", "Lopez", null, null);
		ReflectionTestUtils.setField(u, "id", 11L);
		if (!active) {
			u.deactivate();
		}
		if (blocked) {
			u.block();
		}
		return u;
	}

	private TenantUserLoginAdapter tenantAdapter() {
		return new TenantUserLoginAdapter(users, tenants, verifier, clock);
	}

	@Test
	void tenantAdapterAuthenticatesAndCarriesTheTenantPublicId() {
		Tenant tenant = tenant(true, false);
		User user = tenantUser("ana@acme.com", true, false);
		when(users.findByEmail("ana@acme.com")).thenReturn(Optional.of(user));
		when(tenants.findById(3L)).thenReturn(Optional.of(tenant));
		TenantUserLoginAdapter adapter = tenantAdapter();

		Optional<AuthenticatedPrincipal> principal = adapter.authenticate("ana@acme.com", PASSWORD);

		assertThat(adapter.kind()).isEqualTo(LoginKind.TENANT);
		assertThat(principal).isPresent();
		assertThat(principal.get().kind()).isEqualTo(LoginKind.TENANT);
		assertThat(principal.get().subject()).isEqualTo(user.getPublicId());
		assertThat(principal.get().tenantPublicId()).isEqualTo(tenant.getPublicId());
		assertThat(encoder.matches.get()).isEqualTo(1);
		verify(users).recordLogin(11L, NOW);
	}

	@Test
	void tenantUnknownEmailRunsTheDummyVerificationAndIsEmpty() {
		when(users.findByEmail(any())).thenReturn(Optional.empty());

		assertThat(tenantAdapter().authenticate("nobody@acme.com", PASSWORD)).isEmpty();

		assertThat(encoder.matches.get()).as("dummy BCrypt verification executed").isEqualTo(1);
		verify(users, never()).recordLogin(any(), any());
	}

	@Test
	void tenantEveryFailureCostsExactlyOneVerificationAndIsEmpty() {
		when(users.findByEmail("wrongpw@acme.com")).thenReturn(Optional.of(tenantUser("wrongpw@acme.com", true, false)));
		when(users.findByEmail("inactive@acme.com")).thenReturn(Optional.of(tenantUser("inactive@acme.com", false, false)));
		when(users.findByEmail("blocked@acme.com")).thenReturn(Optional.of(tenantUser("blocked@acme.com", true, true)));
		when(users.findByEmail("tenantblocked@acme.com"))
				.thenReturn(Optional.of(tenantUser("tenantblocked@acme.com", true, false)));
		when(users.findByEmail("tenantinactive@acme.com"))
				.thenReturn(Optional.of(tenantUser("tenantinactive@acme.com", true, false)));
		when(users.findByEmail("orphan@acme.com")).thenReturn(Optional.of(tenantUser("orphan@acme.com", true, false)));
		// All users above point at tenant 3; the tenant state is switched per case below.
		TenantUserLoginAdapter adapter = tenantAdapter();

		record Case(String email, String password, Optional<Tenant> tenant) {
		}
		Case[] cases = { new Case("wrongpw@acme.com", "not the password", Optional.of(tenant(true, false))),
				new Case("inactive@acme.com", PASSWORD, Optional.of(tenant(true, false))),
				new Case("blocked@acme.com", PASSWORD, Optional.of(tenant(true, false))),
				new Case("tenantblocked@acme.com", PASSWORD, Optional.of(tenant(true, true))),
				new Case("tenantinactive@acme.com", PASSWORD, Optional.of(tenant(false, false))),
				new Case("orphan@acme.com", PASSWORD, Optional.empty()),
				new Case("unknown@acme.com", PASSWORD, Optional.empty()) };
		for (Case c : cases) {
			when(tenants.findById(eq(3L))).thenReturn(c.tenant());
			encoder.matches.set(0);
			assertThat(adapter.authenticate(c.email(), c.password())).as(c.email()).isEmpty();
			assertThat(encoder.matches.get()).as(c.email() + " BCrypt verifications").isEqualTo(1);
		}
		verify(users, never()).recordLogin(any(), any());
	}

	// ---------------- service routing ----------------

	@Test
	void loginServiceRoutesByKindAndIssuesATokenOfThatKind() {
		PlatformUserRepository repo = platformRepo();
		PlatformUser user = platformUser();
		when(repo.findByEmail("staff@kodicia.com")).thenReturn(Optional.of(user));
		AccessTokenService tokens = new AccessTokenService(TestJwts.TEST_SECRET_BASE64,
				java.time.Duration.ofMinutes(60), clock);
		LoginService service = new LoginService(
				java.util.List.of(new PlatformUserLoginAdapter(repo, verifier, clock), tenantAdapter()), tokens);

		Optional<IssuedAccessToken> ok = service.login(LoginKind.PLATFORM, "staff@kodicia.com", PASSWORD);
		assertThat(ok).isPresent();
		assertThat(ok.get().kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(ok.get().subject()).isEqualTo(user.getPublicId());
		assertThat(tokens.verify(ok.get().token())).isPresent();

		// The platform credentials do not work on the tenant adapter (different table) and the other way round.
		when(users.findByEmail(any())).thenReturn(Optional.empty());
		assertThat(service.login(LoginKind.TENANT, "staff@kodicia.com", PASSWORD)).isEmpty();
		assertThat(service.login(LoginKind.PLATFORM, "staff@kodicia.com", "wrong")).isEmpty();
	}
}
