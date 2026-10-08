package com.kodicia.billing.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/**
 * First-admin bootstrap: creates exactly one user, only when the table is empty and both values are set, never logs
 * the password. Each test empties the table inside its own (rolled back) transaction.
 */
@SpringBootTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class PlatformAdminBootstrapTest {

	static final String EMAIL = "Root.Admin@Kodicia.com";
	static final String PASSWORD = "bootstrap-secret-pw-42";

	@Autowired
	PlatformUserRepository repository;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	JdbcTemplate jdbc;
	// T40a: the bootstrap now also assigns SUPER_ADMIN, so it needs the assignment service and a transaction manager
	@Autowired
	RoleAssignmentService roleAssignments;
	@Autowired
	EffectivePermissionService effectivePermissions;
	@Autowired
	PermissionCatalog catalog;
	@Autowired
	PlatformTransactionManager transactionManager;

	@BeforeEach
	void emptyTable() {
		jdbc.update("delete from platform_users");
	}

	private PlatformAdminBootstrap bootstrap(String email, String password) {
		return new PlatformAdminBootstrap(repository, encoder, roleAssignments, transactionManager, email, password);
	}

	private void run(PlatformAdminBootstrap bootstrap) throws Exception {
		bootstrap.run(new DefaultApplicationArguments());
	}

	@Test
	void createsExactlyOneActiveAdminWithAHashedPasswordWhenEmpty(CapturedOutput output) throws Exception {
		run(bootstrap(EMAIL, PASSWORD));

		List<PlatformUser> all = repository.findAll();
		assertThat(all).hasSize(1);
		PlatformUser admin = all.get(0);
		assertThat(admin.getEmail()).isEqualTo("root.admin@kodicia.com");
		assertThat(admin.isActive()).isTrue();
		assertThat(admin.isBlocked()).isFalse();
		assertThat(admin.getPasswordHash()).startsWith("$2").isNotEqualTo(PASSWORD);
		assertThat(encoder.matches(PASSWORD, admin.getPasswordHash())).isTrue();
		assertThat(output.getAll()).doesNotContain(PASSWORD).doesNotContain(admin.getPasswordHash());
	}

	@Test
	void assignsSuperAdminToTheAdminItCreatesAndOnlyThatRole() throws Exception {
		run(bootstrap(EMAIL, PASSWORD));

		PlatformUser admin = repository.findAll().get(0);
		assertThat(roleAssignments.rolesOfPlatformUser(admin.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.PLATFORM_SUPER_ADMIN);
		// the startup sync ran before: SUPER_ADMIN already carries every platform permission of the code
		assertThat(effectivePermissions.effectivePermissionsOfPlatformUser(admin.getId())).isEqualTo(
				catalog.codesGrantedTo(catalog.systemRoles().stream()
						.filter(r -> r.publicId().equals(SystemRoles.PLATFORM_SUPER_ADMIN)).findFirst().orElseThrow()));
		assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Long.class)).isOne();
	}

	@Test
	void doesNotAssignAnyRoleWhenNoAdminIsCreated() throws Exception {
		run(bootstrap("", ""));

		assertThat(repository.count()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Long.class)).isZero();
	}

	@Test
	void runningTwiceNeverCreatesASecondUser() throws Exception {
		PlatformAdminBootstrap bootstrap = bootstrap(EMAIL, PASSWORD);
		run(bootstrap);
		run(bootstrap);
		run(bootstrap("someone.else@kodicia.com", "another-secret-pw-42"));

		assertThat(repository.count()).isEqualTo(1);
		assertThat(repository.findByEmail("someone.else@kodicia.com")).isEmpty();
	}

	@Test
	void doesNothingWhenThePlatformAlreadyHasAUser(CapturedOutput output) throws Exception {
		PlatformUser existing = repository
				.saveAndFlush(PlatformUser.create("existing@kodicia.com", encoder.encode("existing-password-1"), "Ex", "Ist"));
		existing.deactivate(); // even an inactive user counts: the table is not empty
		repository.saveAndFlush(existing);

		run(bootstrap(EMAIL, PASSWORD));

		assertThat(repository.count()).isEqualTo(1);
		assertThat(repository.findByEmail("root.admin@kodicia.com")).isEmpty();
		assertThat(output.getAll()).doesNotContain(PASSWORD);
	}

	@Test
	void emptyTableWithoutCredentialsStartsNormallyAndWarnsOnceWithoutSecrets(CapturedOutput output) throws Exception {
		long before = warnings(output.getAll());
		for (String[] values : new String[][] { { "", "" }, { null, null }, { EMAIL, "" }, { "", PASSWORD },
				{ "  ", PASSWORD }, { EMAIL, "   " } }) {
			run(bootstrap(values[0], values[1]));
			assertThat(repository.count()).as("%s / %s", values[0], values[1]).isZero();
		}
		String log = output.getAll();
		assertThat(log).contains("PLATFORM_ADMIN_EMAIL").contains("PLATFORM_ADMIN_PASSWORD");
		assertThat(log).doesNotContain(PASSWORD);
		assertThat(warnings(log) - before).as("one warning per startup attempt").isEqualTo(6);
	}

	/** The capture also holds the log of the context startup, so tests count warnings relatively. */
	private static long warnings(String log) {
		return log.lines().filter(l -> l.contains("WARN") && l.contains("PLATFORM_ADMIN_EMAIL")).count();
	}

	@Test
	void aTooWeakPasswordFailsStartupWithoutLeakingIt(CapturedOutput output) {
		for (String weak : new String[] { "short-pw", "12345678901", "a".repeat(73), "é".repeat(37) }) {
			assertThatThrownBy(() -> run(bootstrap(EMAIL, weak))).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("PLATFORM_ADMIN_PASSWORD").hasMessageNotContaining(weak);
		}
		assertThat(repository.count()).isZero();
		assertThat(output.getAll()).doesNotContain("short-pw");
	}

	@Test
	void anInvalidEmailFailsStartupWithoutCreatingAnything() {
		for (String badEmail : new String[] { "not-an-email", "@kodicia.com", "a@", "a".repeat(250) + "@k.com" }) {
			assertThatThrownBy(() -> run(bootstrap(badEmail, PASSWORD))).isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("PLATFORM_ADMIN_EMAIL").hasMessageNotContaining(PASSWORD);
		}
		assertThat(repository.count()).isZero();
	}

	@Test
	void toStringNeverPrintsTheConfiguredPassword() {
		assertThat(bootstrap(EMAIL, PASSWORD).toString()).doesNotContain(PASSWORD);
	}
}
