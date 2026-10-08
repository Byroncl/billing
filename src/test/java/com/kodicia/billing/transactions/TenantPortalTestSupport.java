package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.login.AuthenticatedPrincipal;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Shared seeding of the tenant portal tests (T40c). It sits in the {@code transactions} test package because the seeding
 * helpers of {@link TransactionsTestSupport} are package-private, and it adds NO Spring context: it is the same context as
 * every other class that extends {@link TransactionsTestSupport}. Subclasses in other packages use only the public helpers.
 */
public abstract class TenantPortalTestSupport extends TransactionsTestSupport {

	public static final String PORTAL = "/api/v1/tenant";

	/** A tenant with an enabled gateway (so transactions can be seeded for it). */
	public record Account(Tenant tenant, TenantGateway gateway) {
	}

	@Autowired
	protected UserRepository tenantUsers;
	@Autowired
	protected AccessTokenService tokenService;
	@Autowired
	protected RoleAssignmentService roleAssignments;
	@Autowired
	protected PlatformUserRepository platformUserRepository;
	@Autowired
	protected PasswordEncoder passwordEncoder;
	/** The fields of {@link TransactionsTestSupport} are package-private: subclasses of other packages use these handles. */
	@Autowired
	protected org.springframework.test.web.servlet.MockMvc http;
	@Autowired
	protected org.springframework.jdbc.core.JdbcTemplate sql;

	protected Account account() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		return new Account(m.tenant(), m.tenantGateway());
	}

	protected Transaction transaction(Account account, String externalId, String amount, TransactionStatus status) {
		return seedTransaction(account.tenant(), account.gateway(), externalId, amount, status, Instant.now());
	}

	/** A committed-in-the-test active tenant user holding exactly the given system roles (none gives no role at all). */
	protected User tenantUser(Tenant tenant, UUID... roles) {
		User user = tenantUsers.saveAndFlush(User.create(tenant.getId(), "tu-" + UUID.randomUUID() + "@acme.test",
				passwordEncoder.encode("a-long-password-123"), "Tina", "User", null, null));
		for (UUID role : roles) {
			roleAssignments.assignTenantUserRole(user.getId(), role);
		}
		return user;
	}

	/** A real tenant token for the user (its tenant claim is the user's own tenant). */
	protected String tokenOf(User user, Tenant tenant) {
		return tokenService.issue(new AuthenticatedPrincipal(LoginKind.TENANT, user.getPublicId(), tenant.getPublicId()))
				.token();
	}

	protected String bearerOf(User user, Tenant tenant) {
		return "Bearer " + tokenOf(user, tenant);
	}

	/** A platform token of a SUPER_ADMIN (the admin API of the tests). */
	protected String adminBearer() {
		return new AdminTokens(platformUserRepository, tokenService, passwordEncoder, roleAssignments).bearer();
	}
}
