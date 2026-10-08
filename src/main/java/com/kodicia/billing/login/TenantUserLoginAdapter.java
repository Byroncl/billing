package com.kodicia.billing.login;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Login source for tenant users: the existing {@code users} table. The user must be active and not blocked AND its
 * tenant must be active and not blocked. Tokens of this kind open the tenant portal ({@code /api/v1/tenant/**}), where
 * {@code TenantAuthenticationFilter} re-checks the user and its tenant on every request.
 */
@Component
public class TenantUserLoginAdapter implements LoginAdapter {

	private final TenantUserLoginRepository users;
	private final TenantRepository tenants;
	private final CredentialVerifier verifier;
	private final Clock clock;

	public TenantUserLoginAdapter(TenantUserLoginRepository users, TenantRepository tenants,
			CredentialVerifier verifier, Clock clock) {
		this.users = users;
		this.tenants = tenants;
		this.verifier = verifier;
		this.clock = clock;
	}

	@Override
	public LoginKind kind() {
		return LoginKind.TENANT;
	}

	@Override
	public Optional<AuthenticatedPrincipal> authenticate(String email, String password, boolean recordLogin) {
		Optional<User> found = email == null || email.isEmpty() ? Optional.empty() : users.findByEmail(email);
		// Exactly one BCrypt verification (against a dummy hash for an unknown email), then the state checks.
		boolean passwordOk = verifier.verify(password, found.map(User::getPasswordHash).orElse(null));
		if (!passwordOk) {
			return Optional.empty();
		}
		User user = found.get();
		if (!user.isActive() || user.isBlocked()) {
			return Optional.empty();
		}
		Optional<Tenant> tenant = tenants.findById(user.getTenantId());
		if (tenant.isEmpty() || !tenant.get().isActive() || tenant.get().isBlocked()) {
			return Optional.empty();
		}
		if (recordLogin) {
			users.recordLogin(user.getId(), clock.instant());
		}
		return Optional.of(new AuthenticatedPrincipal(LoginKind.TENANT, user.getPublicId(), tenant.get().getPublicId()));
	}
}
