package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.InvalidRoleException;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.RoleAssignmentNotAllowedException;
import com.kodicia.billing.roles.domain.RoleInUseException;
import com.kodicia.billing.roles.domain.RoleNameTakenException;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.RoleUserNotFoundException;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.domain.SystemRoleImmutableException;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.TransactionsTestSupport;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;

/**
 * The domain layer of roles and permissions on the real stack (H2 here, PostgreSQL in the Pg subclass; rolled back per
 * test): custom role rules, system role protection, assignment rules, effective permissions and the startup catalog
 * sync. Reuses the {@link TransactionsTestSupport} context: it adds no Spring context of its own.
 */
@ExtendWith(OutputCaptureExtension.class)
public class RolesModelTest extends TransactionsTestSupport {

	private static final PermissionScope PLATFORM = PermissionScope.PLATFORM;
	private static final PermissionScope TENANT = PermissionScope.TENANT;

	// TransactionsTestSupport keeps its fields package-private (another package): these are this class's own handles
	@Autowired
	org.springframework.jdbc.core.JdbcTemplate jdbc;
	@Autowired
	com.kodicia.billing.tenants.repository.TenantRepository tenants;
	@Autowired
	RoleService roles;
	@Autowired
	RoleAssignmentService assignments;
	@Autowired
	EffectivePermissionService effective;
	@Autowired
	PermissionCatalogSync sync;
	@Autowired
	PermissionCatalog catalog;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	UserRepository userRepository;
	@Autowired
	DataSource dataSource;
	@Autowired
	Clock clock;
	@Autowired
	ApplicationContext context;

	// ---------------------------------------------------------------------------------------------- helpers

	private Tenant newTenant() {
		return tenants.saveAndFlush(Tenant.create("T", "slug-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
	}

	private long newTenantUser(Tenant tenant) {
		return userRepository.saveAndFlush(User.create(tenant.getId(), UUID.randomUUID() + "@u.com", "hash", "A", "B", null, null))
				.getId();
	}

	private long newPlatformUser() {
		return platformUsers.saveAndFlush(PlatformUser.create(UUID.randomUUID() + "@k.com", "hash", "A", "B")).getId();
	}

	private Role custom(PermissionScope scope, Long tenantId, String name, String... codes) {
		return roles.createCustomRole(scope, tenantId, name, null, Set.of(codes));
	}

	private Set<String> grantedCodes(long roleId) {
		return jdbc.queryForList("select p.code from role_permissions rp join permissions p on p.id = rp.permission_id "
				+ "where rp.role_id = ?", String.class, roleId).stream().collect(Collectors.toSet());
	}

	private long roleId(UUID publicId) {
		return jdbc.queryForObject("select id from roles where public_id = ?", Long.class, publicId);
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	private static long lines(CapturedOutput output, String fragment) {
		return output.getAll().lines().filter(l -> l.contains(fragment)).count();
	}

	private void emptyTheRoleTables() {
		jdbc.update("delete from platform_user_roles");
		jdbc.update("delete from user_roles");
		jdbc.update("delete from role_permissions");
		jdbc.update("delete from roles");
		jdbc.update("delete from permissions");
	}

	private PermissionCatalogSync syncOn(CountingJdbcTemplate template) {
		return new PermissionCatalogSync(new PermissionRepository(template), new RoleRepository(template), catalog, clock);
	}

	private Set<String> platformCodes() {
		return catalog.permissions().stream().filter(p -> p.scope() == PLATFORM).map(PermissionDef::code)
				.collect(Collectors.toSet());
	}

	// ---------------------------------------------------------------------------------- startup wiring

	@Test
	void theSyncIsAnApplicationRunnerAndTheCatalogIsAnInjectableBean() {
		assertThat(context.getBeansOfType(ApplicationRunner.class).values()).contains((ApplicationRunner) sync);
		assertThat(catalog.permissions()).isNotEmpty();
	}

	@Test
	void afterStartupTheSystemRolesHaveTheirPermissionSetsFromCode() {
		for (SystemRoleDef def : catalog.systemRoles()) {
			Role role = roles.requireSystemRole(def.scope(), def.name());
			assertThat(role.publicId()).isEqualTo(def.publicId());
			assertThat(role.system()).isTrue();
			assertThat(role.tenantId()).isNull();
			assertThat(roles.permissionCodes(role.publicId())).as("%s %s", def.scope(), def.name())
					.isEqualTo(catalog.codesGrantedTo(def));
		}
	}

	// ----------------------------------------------------------------------------- system role protection

	@Test
	void systemRolesAreFoundByScopeAndNameIgnoringCase() {
		assertThat(roles.findGlobalRole(PLATFORM, "super_admin")).get().extracting(Role::publicId)
				.isEqualTo(SystemRoles.PLATFORM_SUPER_ADMIN);
		assertThat(roles.findGlobalRole(TENANT, "Viewer")).get().extracting(Role::publicId).isEqualTo(SystemRoles.TENANT_VIEWER);
		assertThat(roles.findGlobalRole(PLATFORM, "VIEWER")).isEmpty();
		assertThat(roles.findByPublicId(SystemRoles.TENANT_OWNER)).get().extracting(Role::name).isEqualTo("OWNER");
		assertThat(roles.findByPublicId(UUID.randomUUID())).isEmpty();
		assertThatThrownBy(() -> roles.requireSystemRole(PLATFORM, "NOPE")).isInstanceOf(RoleNotFoundException.class);
	}

	@Test
	void systemRolesCanNeverBeUpdatedOrDeleted() {
		for (SystemRoleDef def : catalog.systemRoles()) {
			Role before = roles.requireSystemRole(def.scope(), def.name());
			Set<String> codes = roles.permissionCodes(before.publicId());
			assertThatThrownBy(() -> roles.updateCustomRole(before.publicId(), "renamed", "x", Set.of()))
					.isInstanceOf(SystemRoleImmutableException.class);
			assertThatThrownBy(() -> roles.deleteCustomRole(before.publicId()))
					.isInstanceOf(SystemRoleImmutableException.class);
			Role after = roles.requireSystemRole(def.scope(), def.name());
			assertThat(after).isEqualTo(before);
			assertThat(roles.permissionCodes(after.publicId())).isEqualTo(codes);
		}
	}

	// ------------------------------------------------------------------------------ custom role rules

	@Test
	void namesAreTrimmedAndBoundedFromOneToSixtyFourCharacters() {
		assertThat(roles.createCustomRole(PLATFORM, null, "  Auditor  ", null, Set.of()).name()).isEqualTo("Auditor");
		assertThat(roles.createCustomRole(PLATFORM, null, "n".repeat(64), null, Set.of()).name()).hasSize(64);
		assertThat(roles.createCustomRole(PLATFORM, null, "x", null, Set.of()).name()).isEqualTo("x");
		for (String bad : new String[] { null, "", "   ", "n".repeat(65), "bad\nname", "tab\tname" }) {
			assertThatThrownBy(() -> roles.createCustomRole(PLATFORM, null, bad, null, Set.of())).as("name %s", bad)
					.isInstanceOf(InvalidRoleException.class);
		}
	}

	@Test
	void descriptionIsOptionalAndAtMost255Characters() {
		assertThat(roles.createCustomRole(PLATFORM, null, "d1", "x".repeat(255), Set.of()).description()).hasSize(255);
		assertThat(roles.createCustomRole(PLATFORM, null, "d2", "   ", Set.of()).description()).isNull();
		assertThat(roles.createCustomRole(PLATFORM, null, "d3", null, Set.of()).description()).isNull();
		assertThatThrownBy(() -> roles.createCustomRole(PLATFORM, null, "d4", "x".repeat(256), Set.of()))
				.isInstanceOf(InvalidRoleException.class);
	}

	@Test
	void scopeAndTenantCombinationsAreValidated() {
		Tenant tenant = newTenant();
		// platform roles are global only
		assertThatThrownBy(() -> roles.createCustomRole(PLATFORM, tenant.getId(), "p", null, Set.of()))
				.isInstanceOf(InvalidRoleException.class);
		// tenant roles: tenant-owned, or global
		Role owned = roles.createCustomRole(TENANT, tenant.getId(), "owned", null, Set.of());
		Role global = roles.createCustomRole(TENANT, null, "global", null, Set.of());
		assertThat(owned.tenantId()).isEqualTo(tenant.getId());
		assertThat(owned.scope()).isEqualTo(TENANT);
		assertThat(owned.system()).isFalse();
		assertThat(global.tenantId()).isNull();
		// a tenant that does not exist
		assertThatThrownBy(() -> roles.createCustomRole(TENANT, 987654321L, "ghost", null, Set.of()))
				.isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> roles.createCustomRole(null, null, "noscope", null, Set.of()))
				.isInstanceOf(InvalidRoleException.class);
	}

	@Test
	void nameUniquenessPerScopeTenantAndCaseGivesADomainException() {
		Tenant a = newTenant();
		Tenant b = newTenant();
		custom(PLATFORM, null, "Auditor");
		assertThatThrownBy(() -> custom(PLATFORM, null, "auditor")).isInstanceOf(RoleNameTakenException.class);
		assertThatThrownBy(() -> custom(PLATFORM, null, "AUDITOR")).isInstanceOf(RoleNameTakenException.class);
		// the same name in another scope, and for two tenants, is fine
		custom(TENANT, a.getId(), "Auditor");
		custom(TENANT, b.getId(), "Auditor");
		custom(TENANT, null, "Auditor");
		assertThatThrownBy(() -> custom(TENANT, a.getId(), "aUDITOR")).isInstanceOf(RoleNameTakenException.class);
		// a name of a system role (global role of the scope) cannot be reused by a custom role, not even tenant-owned
		assertThatThrownBy(() -> custom(PLATFORM, null, "super_admin")).isInstanceOf(RoleNameTakenException.class);
		assertThatThrownBy(() -> custom(TENANT, a.getId(), "Owner")).isInstanceOf(RoleNameTakenException.class);
		assertThatThrownBy(() -> custom(TENANT, null, "VIEWER")).isInstanceOf(RoleNameTakenException.class);
		// but a platform system name is free in the tenant scope
		custom(TENANT, a.getId(), "SUPPORT");
	}

	@Test
	void aRoleOnlyReceivesPermissionsOfItsOwnScope() {
		Tenant tenant = newTenant();
		// tenants:write exists only in the platform catalog
		assertThatThrownBy(() -> custom(TENANT, tenant.getId(), "wrong", "tenants:write"))
				.isInstanceOf(InvalidRoleException.class);
		// webhooks:read exists only in the tenant catalog (refunds:* are in both since T35b)
		assertThatThrownBy(() -> custom(PLATFORM, null, "wrong", "webhooks:read")).isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> custom(PLATFORM, null, "unknown", "nothing:here")).isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> custom(PLATFORM, null, "badcode", "Bad Code")).isInstanceOf(InvalidRoleException.class);
		// nothing was created by the failed attempts
		assertThat(roles.findGlobalRole(PLATFORM, "wrong")).isEmpty();
		assertThat(roles.findGlobalRole(PLATFORM, "unknown")).isEmpty();

		// the same code in both scopes resolves to the permission of the role's scope
		Role platform = custom(PLATFORM, null, "p", "transactions:read");
		Role tenantRole = custom(TENANT, tenant.getId(), "t", "transactions:read");
		assertThat(jdbc.queryForList("select permission_scope from role_permissions where role_id = ?", String.class,
				roleId(platform.publicId()))).containsExactly("PLATFORM");
		assertThat(jdbc.queryForList("select permission_scope from role_permissions where role_id = ?", String.class,
				roleId(tenantRole.publicId()))).containsExactly("TENANT");
	}

	@Test
	void inactiveCatalogCodesCannotBeGrantedToNewRoles() {
		jdbc.update("update permissions set active = false where code = 'ops:write' and scope = 'PLATFORM'");
		assertThatThrownBy(() -> custom(PLATFORM, null, "ops-writer", "ops:write")).isInstanceOf(InvalidRoleException.class);
		custom(PLATFORM, null, "ops-reader", "ops:read");
	}

	@Test
	void updateReplacesNameDescriptionAndPermissionsAndBumpsTheVersion() {
		Tenant tenant = newTenant();
		Role role = roles.createCustomRole(TENANT, tenant.getId(), "Support", "first", Set.of("reports:read", "apikeys:read"));
		assertThat(role.version()).isZero();

		Role updated = roles.updateCustomRole(role.publicId(), "Helpdesk", "second", Set.of("reports:read", "webhooks:read"));

		assertThat(updated.name()).isEqualTo("Helpdesk");
		assertThat(updated.description()).isEqualTo("second");
		assertThat(updated.version()).isEqualTo(1L);
		assertThat(updated.publicId()).isEqualTo(role.publicId());
		assertThat(updated.tenantId()).isEqualTo(tenant.getId());
		assertThat(roles.permissionCodes(role.publicId())).containsExactlyInAnyOrder("reports:read", "webhooks:read");
		assertThat(roles.updateCustomRole(role.publicId(), "Helpdesk", null, Set.of()).description()).isNull();
		assertThat(roles.permissionCodes(role.publicId())).isEmpty();
	}

	@Test
	void updateAppliesTheSameRulesAsCreate() {
		Tenant tenant = newTenant();
		Role one = custom(TENANT, tenant.getId(), "One");
		custom(TENANT, tenant.getId(), "Two");
		assertThatThrownBy(() -> roles.updateCustomRole(one.publicId(), "two", null, Set.of()))
				.isInstanceOf(RoleNameTakenException.class);
		assertThatThrownBy(() -> roles.updateCustomRole(one.publicId(), "Owner", null, Set.of()))
				.isInstanceOf(RoleNameTakenException.class);
		// renaming only the case of its own name is fine
		assertThat(roles.updateCustomRole(one.publicId(), "ONE", null, Set.of()).name()).isEqualTo("ONE");
		assertThatThrownBy(() -> roles.updateCustomRole(one.publicId(), " ", null, Set.of()))
				.isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> roles.updateCustomRole(one.publicId(), "One", "x".repeat(256), Set.of()))
				.isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> roles.updateCustomRole(one.publicId(), "One", null, Set.of("tenants:write")))
				.isInstanceOf(InvalidRoleException.class);
		assertThatThrownBy(() -> roles.updateCustomRole(UUID.randomUUID(), "x", null, Set.of()))
				.isInstanceOf(RoleNotFoundException.class);
		// a failed update leaves the role as it was
		assertThat(roles.findByPublicId(one.publicId())).get().extracting(Role::name).isEqualTo("ONE");
	}

	@Test
	void deleteRemovesACustomRoleWithItsPermissionLinksButNotWhileItIsAssigned() {
		Tenant tenant = newTenant();
		long member = newTenantUser(tenant);
		Role role = custom(TENANT, tenant.getId(), "Temp", "reports:read");
		long id = roleId(role.publicId());
		assignments.assignTenantUserRole(member, role.publicId());

		assertThatThrownBy(() -> roles.deleteCustomRole(role.publicId())).isInstanceOf(RoleInUseException.class);
		assertThat(roles.findByPublicId(role.publicId())).isPresent();

		assignments.unassignTenantUserRole(member, role.publicId());
		roles.deleteCustomRole(role.publicId());

		assertThat(roles.findByPublicId(role.publicId())).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from role_permissions where role_id = ?", Long.class, id)).isZero();
		assertThatThrownBy(() -> roles.deleteCustomRole(role.publicId())).isInstanceOf(RoleNotFoundException.class);
	}

	// ----------------------------------------------------------------------------------- assignments

	@Test
	void platformRolesAreAssignedAndUnassignedIdempotently() {
		long staff = newPlatformUser();
		Role role = custom(PLATFORM, null, "Auditor", "audit:read");

		assertThat(assignments.assignPlatformRole(staff, role.publicId())).isTrue();
		assertThat(assignments.assignPlatformRole(staff, role.publicId())).as("second time: no-op").isFalse();
		assertThat(count("platform_user_roles where platform_user_id = " + staff)).isOne();
		assertThat(assignments.rolesOfPlatformUser(staff)).extracting(Role::publicId).containsExactly(role.publicId());

		assertThat(assignments.unassignPlatformRole(staff, role.publicId())).isTrue();
		assertThat(assignments.unassignPlatformRole(staff, role.publicId())).isFalse();
		assertThat(assignments.rolesOfPlatformUser(staff)).isEmpty();
	}

	@Test
	void aPlatformUserCanOnlyReceiveRolesOfScopePlatform() {
		long staff = newPlatformUser();
		Tenant tenant = newTenant();
		Role tenantRole = custom(TENANT, tenant.getId(), "tenant-role");
		assertThatThrownBy(() -> assignments.assignPlatformRole(staff, tenantRole.publicId()))
				.isInstanceOf(RoleAssignmentNotAllowedException.class);
		assertThatThrownBy(() -> assignments.assignPlatformRole(staff, SystemRoles.TENANT_OWNER))
				.isInstanceOf(RoleAssignmentNotAllowedException.class);
		assertThatThrownBy(() -> assignments.assignPlatformRole(staff, UUID.randomUUID()))
				.isInstanceOf(RoleNotFoundException.class);
		assertThatThrownBy(() -> assignments.assignPlatformRole(987654321L, SystemRoles.PLATFORM_SUPPORT))
				.isInstanceOf(RoleUserNotFoundException.class);
		assertThat(assignments.rolesOfPlatformUser(staff)).isEmpty();
		// system roles can be assigned
		assertThat(assignments.assignPlatformRole(staff, SystemRoles.PLATFORM_SUPPORT)).isTrue();
	}

	@Test
	void aTenantUserMayHoldGlobalTenantRolesAndCustomRolesOfItsOwnTenantOnly() {
		Tenant mine = newTenant();
		Tenant other = newTenant();
		long member = newTenantUser(mine);
		Role own = custom(TENANT, mine.getId(), "own", "reports:read");
		Role foreign = custom(TENANT, other.getId(), "foreign", "reports:read");
		Role globalCustom = custom(TENANT, null, "global-custom", "reports:read");

		assertThat(assignments.assignTenantUserRole(member, own.publicId())).isTrue();
		assertThat(assignments.assignTenantUserRole(member, own.publicId())).isFalse();
		assertThat(assignments.assignTenantUserRole(member, SystemRoles.TENANT_ADMIN)).isTrue();
		assertThat(assignments.assignTenantUserRole(member, globalCustom.publicId())).isTrue();

		// another tenant's custom role: rejected by the service
		assertThatThrownBy(() -> assignments.assignTenantUserRole(member, foreign.publicId()))
				.isInstanceOf(RoleAssignmentNotAllowedException.class);
		// a PLATFORM role: rejected
		assertThatThrownBy(() -> assignments.assignTenantUserRole(member, SystemRoles.PLATFORM_SUPER_ADMIN))
				.isInstanceOf(RoleAssignmentNotAllowedException.class);
		Role platformCustom = custom(PLATFORM, null, "platform-custom");
		assertThatThrownBy(() -> assignments.assignTenantUserRole(member, platformCustom.publicId()))
				.isInstanceOf(RoleAssignmentNotAllowedException.class);
		assertThatThrownBy(() -> assignments.assignTenantUserRole(member, UUID.randomUUID()))
				.isInstanceOf(RoleNotFoundException.class);
		assertThatThrownBy(() -> assignments.assignTenantUserRole(987654321L, SystemRoles.TENANT_VIEWER))
				.isInstanceOf(RoleUserNotFoundException.class);

		assertThat(assignments.rolesOfTenantUser(member)).extracting(Role::name)
				.containsExactlyInAnyOrder("own", "ADMIN", "global-custom");

		assertThat(assignments.unassignTenantUserRole(member, own.publicId())).isTrue();
		assertThat(assignments.unassignTenantUserRole(member, own.publicId())).isFalse();
		assertThat(assignments.rolesOfTenantUser(member)).extracting(Role::name)
				.containsExactlyInAnyOrder("ADMIN", "global-custom");
	}

	// ------------------------------------------------------------------------------ effective permissions

	@Test
	void effectivePermissionsAreTheUnionOverTheRolesOfTheUser() {
		long staff = newPlatformUser();
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).isEmpty();
		Role a = custom(PLATFORM, null, "A", "tenants:read", "ops:read");
		Role b = custom(PLATFORM, null, "B", "ops:read", "audit:read");
		assignments.assignPlatformRole(staff, a.publicId());
		assignments.assignPlatformRole(staff, b.publicId());
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).containsExactlyInAnyOrder("tenants:read", "ops:read",
				"audit:read");
		assignments.assignPlatformRole(staff, SystemRoles.PLATFORM_FINANCE);
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).contains("transactions:read", "reports:read");

		Tenant tenant = newTenant();
		long member = newTenantUser(tenant);
		assignments.assignTenantUserRole(member, SystemRoles.TENANT_VIEWER);
		assertThat(effective.effectivePermissionsOfTenantUser(member)).isEqualTo(catalog.codesGrantedTo(
				catalog.systemRoles().stream().filter(r -> r.publicId().equals(SystemRoles.TENANT_VIEWER)).findFirst().orElseThrow()));
		assertThat(effective.effectivePermissionsOfTenantUser(member)).doesNotContain("users:write");
		assertThat(effective.effectivePermissionsOfTenantUser(newTenantUser(tenant))).isEmpty();
		assertThat(effective.effectivePermissionsOfTenantUser(987654321L)).isEmpty();
		assertThat(effective.effectivePermissionsOfPlatformUser(987654321L)).isEmpty();
	}

	@Test
	void inactiveCatalogCodesAreExcludedFromEffectivePermissions() {
		long staff = newPlatformUser();
		Role role = custom(PLATFORM, null, "R", "tenants:read", "tenants:write");
		assignments.assignPlatformRole(staff, role.publicId());
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).containsExactlyInAnyOrder("tenants:read", "tenants:write");

		jdbc.update("update permissions set active = false where code = 'tenants:write' and scope = 'PLATFORM'");
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).containsExactly("tenants:read");

		// the tenant scope code with the same text is a different permission and stays active
		long member = newTenantUser(newTenant());
		assignments.assignTenantUserRole(member, SystemRoles.TENANT_VIEWER);
		jdbc.update("update permissions set active = false where code = 'transactions:read' and scope = 'PLATFORM'");
		assertThat(effective.effectivePermissionsOfTenantUser(member)).contains("transactions:read");
	}

	@Test
	void theNumberOfSqlStatementsDoesNotDependOnTheNumberOfRolesOrPermissions() {
		List<String> platform = new ArrayList<>(platformCodes());
		long few = newPlatformUser();
		long many = newPlatformUser();
		for (int i = 0; i < 22; i++) {
			Role role = roles.createCustomRole(PLATFORM, null, "load-" + i, null,
					Set.of(platform.get(i % platform.size()), platform.get((i + 5) % platform.size()),
							platform.get((i + 11) % platform.size())));
			if (i < 2) {
				assignments.assignPlatformRole(few, role.publicId());
			}
			if (i >= 2) {
				assignments.assignPlatformRole(many, role.publicId());
			}
		}
		Tenant tenant = newTenant();
		long tenantFew = newTenantUser(tenant);
		long tenantMany = newTenantUser(tenant);
		List<String> tenantCodes = catalog.permissions().stream().filter(p -> p.scope() == TENANT).map(PermissionDef::code)
				.toList();
		for (int i = 0; i < 22; i++) {
			Role role = roles.createCustomRole(TENANT, tenant.getId(), "tload-" + i, null,
					Set.of(tenantCodes.get(i % tenantCodes.size()), tenantCodes.get((i + 3) % tenantCodes.size())));
			assignments.assignTenantUserRole(i < 2 ? tenantFew : tenantMany, role.publicId());
		}

		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		RoleAssignmentRepository repository = new RoleAssignmentRepository(template);

		template.reset();
		Set<String> fewPermissions = repository.effectivePlatformPermissions(few);
		int fewStatements = template.statements().size();
		template.reset();
		Set<String> manyPermissions = repository.effectivePlatformPermissions(many);
		int manyStatements = template.statements().size();
		assertThat(fewPermissions.size()).isLessThan(manyPermissions.size());
		assertThat(fewStatements).as("2 roles").isEqualTo(1);
		assertThat(manyStatements).as("20 roles").isEqualTo(fewStatements);

		template.reset();
		Set<String> tenantFewPermissions = repository.effectiveTenantPermissions(tenantFew);
		int tenantFewStatements = template.statements().size();
		template.reset();
		Set<String> tenantManyPermissions = repository.effectiveTenantPermissions(tenantMany);
		assertThat(tenantFewPermissions.size()).isLessThan(tenantManyPermissions.size());
		assertThat(tenantFewStatements).isEqualTo(1);
		assertThat(template.statements()).hasSize(1);

		// the service issues no more statements than the repository (it only delegates)
		assertThat(effective.effectivePermissionsOfPlatformUser(many)).isEqualTo(manyPermissions);
	}

	// ---------------------------------------------------------------------------------- catalog sync

	@Test
	void theFirstRunOnEmptyTablesCreatesEverythingAndLogsOneInfoLinePerChange(CapturedOutput output) {
		emptyTheRoleTables();
		long before = lines(output, "Roles sync change:");

		PermissionCatalogSync.Result result = sync.sync();

		int grants = catalog.systemRoles().stream().mapToInt(r -> catalog.codesGrantedTo(r).size()).sum();
		assertThat(result.permissionsCreated()).isEqualTo(catalog.permissions().size());
		assertThat(result.rolesCreated()).isEqualTo(8);
		assertThat(result.grantsAdded()).isEqualTo(grants);
		assertThat(result.permissionsUpdated() + result.permissionsDeactivated() + result.grantsRemoved()
				+ result.rolesUpdated()).isZero();
		assertThat(count("permissions")).isEqualTo(catalog.permissions().size());
		assertThat(count("roles")).isEqualTo(8);
		assertThat(count("role_permissions")).isEqualTo(grants);
		for (SystemRoleDef def : catalog.systemRoles()) {
			Role role = roles.requireSystemRole(def.scope(), def.name());
			assertThat(role.publicId()).isEqualTo(def.publicId());
			assertThat(grantedCodes(roleId(role.publicId()))).isEqualTo(catalog.codesGrantedTo(def));
		}
		assertThat(lines(output, "Roles sync change:") - before).isEqualTo(result.changes());
		assertThat(output.getAll()).doesNotContain("jdbc:").doesNotContain("password");
	}

	@Test
	void aSecondRunWritesNothing(CapturedOutput output) {
		emptyTheRoleTables();
		sync.sync();
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		long before = lines(output, "Roles sync change:");

		PermissionCatalogSync.Result second = syncOn(template).sync();

		assertThat(second.changes()).isZero();
		assertThat(second).isEqualTo(PermissionCatalogSync.Result.NONE);
		assertThat(template.statements()).as("it still reads").isNotEmpty();
		assertThat(template.writes()).as("insert/update/delete statements").isZero();
		assertThat(lines(output, "Roles sync change:") - before).isZero();
	}

	@Test
	void aSmallerCatalogMarksCodesInactiveWithoutDeletingAndARestoredCatalogReactivatesThem() {
		long permissionsBefore = count("permissions");
		long rolesBefore = count("roles");
		PermissionCatalog smaller = catalog.without(PLATFORM, "tenants:write").without(TENANT, "refunds:write");

		PermissionCatalogSync.Result shrunk = sync.sync(smaller);

		assertThat(shrunk.permissionsDeactivated()).isEqualTo(2);
		assertThat(count("permissions")).as("never deletes").isEqualTo(permissionsBefore);
		assertThat(count("roles")).isEqualTo(rolesBefore);
		assertThat(jdbc.queryForObject("select active from permissions where code = 'tenants:write' and scope = 'PLATFORM'",
				Boolean.class)).isFalse();
		assertThat(jdbc.queryForObject("select active from permissions where code = 'refunds:write' and scope = 'TENANT'",
				Boolean.class)).isFalse();
		assertThat(jdbc.queryForObject("select active from permissions where code = 'tenants:read' and scope = 'PLATFORM'",
				Boolean.class)).isTrue();
		// the inactive codes also leave the system roles' sets
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_SUPER_ADMIN)).doesNotContain("tenants:write");
		assertThat(roles.permissionCodes(SystemRoles.TENANT_OWNER)).doesNotContain("refunds:write");
		// a second run of the same smaller catalog is quiet
		assertThat(sync.sync(smaller).changes()).isZero();

		PermissionCatalogSync.Result restored = sync.sync(catalog);

		assertThat(restored.permissionsUpdated()).as("reactivated").isEqualTo(2);
		assertThat(jdbc.queryForObject("select active from permissions where code = 'tenants:write' and scope = 'PLATFORM'",
				Boolean.class)).isTrue();
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_SUPER_ADMIN)).contains("tenants:write");
		assertThat(roles.permissionCodes(SystemRoles.TENANT_OWNER)).contains("refunds:write");
		assertThat(count("permissions")).isEqualTo(permissionsBefore);
		assertThat(sync.sync(catalog).changes()).isZero();
	}

	@Test
	void aCodeRemovedFromTheCodeStaysOnCustomRolesButIsInactiveAndIgnored() {
		long staff = newPlatformUser();
		Role role = custom(PLATFORM, null, "keeper", "tenants:read", "audit:read");
		assignments.assignPlatformRole(staff, role.publicId());

		sync.sync(catalog.without(PLATFORM, "audit:read"));

		assertThat(roles.permissionCodes(role.publicId())).as("custom roles are never touched")
				.containsExactlyInAnyOrder("tenants:read", "audit:read");
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).containsExactly("tenants:read");
		sync.sync(catalog);
		assertThat(effective.effectivePermissionsOfPlatformUser(staff)).containsExactlyInAnyOrder("tenants:read", "audit:read");
	}

	@Test
	void descriptionsAreUpdatedFromCode() {
		jdbc.update("update permissions set description = 'stale text' where code = 'tenants:read' and scope = 'PLATFORM'");

		PermissionCatalogSync.Result result = sync.sync();

		assertThat(result.permissionsUpdated()).isOne();
		PermissionDef def = catalog.find(PLATFORM, "tenants:read").orElseThrow();
		assertThat(jdbc.queryForObject("select description from permissions where code = 'tenants:read' and scope = 'PLATFORM'",
				String.class)).isEqualTo(def.description());
		assertThat(sync.sync().changes()).isZero();
	}

	@Test
	void systemRolePermissionSetsAreResynchronizedAndCustomRolesAreNeverTouched() {
		Role customRole = custom(PLATFORM, null, "custom", "tenants:read", "ops:read");
		Set<String> customBefore = roles.permissionCodes(customRole.publicId());
		long superAdmin = roleId(SystemRoles.PLATFORM_SUPER_ADMIN);
		long readOnly = roleId(SystemRoles.PLATFORM_READ_ONLY);
		// remove a grant of SUPER_ADMIN by raw SQL
		jdbc.update("delete from role_permissions where role_id = ? and permission_id = (select id from permissions "
				+ "where code = 'crypto:rotate' and scope = 'PLATFORM')", superAdmin);
		// add an extra permission to READ_ONLY by raw SQL
		jdbc.update("insert into role_permissions (role_id, role_scope, permission_id, permission_scope) "
				+ "select ?, 'PLATFORM', id, scope from permissions where code = 'tenants:write' and scope = 'PLATFORM'", readOnly);
		assertThat(grantedCodes(superAdmin)).doesNotContain("crypto:rotate");
		assertThat(grantedCodes(readOnly)).contains("tenants:write");

		PermissionCatalogSync.Result result = sync.sync();

		assertThat(result.grantsAdded()).isOne();
		assertThat(result.grantsRemoved()).isOne();
		assertThat(grantedCodes(superAdmin)).contains("crypto:rotate");
		assertThat(grantedCodes(readOnly)).doesNotContain("tenants:write");
		assertThat(roles.permissionCodes(customRole.publicId())).isEqualTo(customBefore);
		assertThat(sync.sync().changes()).isZero();
	}

	@Test
	void aMissingSystemRoleRowIsRecreatedWithItsFixedIdAndAStaleDescriptionIsRestored() {
		jdbc.update("update roles set description = 'stale' where public_id = ?", SystemRoles.PLATFORM_SUPPORT);
		jdbc.update("delete from role_permissions where role_id = ?", roleId(SystemRoles.PLATFORM_FINANCE));
		jdbc.update("delete from roles where public_id = ?", SystemRoles.PLATFORM_FINANCE);

		PermissionCatalogSync.Result result = sync.sync();

		assertThat(result.rolesCreated()).isOne();
		assertThat(result.rolesUpdated()).isOne();
		Role finance = roles.findByPublicId(SystemRoles.PLATFORM_FINANCE).orElseThrow();
		assertThat(finance.system()).isTrue();
		assertThat(roles.permissionCodes(finance.publicId())).containsExactlyInAnyOrder("transactions:read", "reports:read",
				"refunds:read", "refunds:write");
		SystemRoleDef support = catalog.systemRoles().stream().filter(r -> r.publicId().equals(SystemRoles.PLATFORM_SUPPORT))
				.findFirst().orElseThrow();
		assertThat(roles.findByPublicId(SystemRoles.PLATFORM_SUPPORT)).get().extracting(Role::description)
				.isEqualTo(support.description());
	}

	@Test
	void superAdminGetsAPermissionAddedToTheCatalogAutomatically() {
		PermissionCatalog extended = catalog.with(new PermissionDef(PLATFORM, "zz-test:read", "Test read."))
				.with(new PermissionDef(PLATFORM, "zz-test:run", "Test run."))
				.with(new PermissionDef(TENANT, "zz-test:run", "Test run for tenants."));

		PermissionCatalogSync.Result result = sync.sync(extended);

		assertThat(result.permissionsCreated()).isEqualTo(3);
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_SUPER_ADMIN)).contains("zz-test:read", "zz-test:run");
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_READ_ONLY)).contains("zz-test:read").doesNotContain("zz-test:run");
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_SUPPORT)).contains("zz-test:read").doesNotContain("zz-test:run");
		assertThat(roles.permissionCodes(SystemRoles.PLATFORM_FINANCE)).doesNotContain("zz-test:read");
		assertThat(roles.permissionCodes(SystemRoles.TENANT_OWNER)).contains("zz-test:run");
		assertThat(roles.permissionCodes(SystemRoles.TENANT_VIEWER)).doesNotContain("zz-test:run");
		assertThat(sync.sync(extended).changes()).isZero();
	}

	@Test
	void aNonSystemRoleWithTheNameOfANewSystemRoleIsLeftAloneWithOneWarning(CapturedOutput output) {
		Role custom = roles.createCustomRole(PLATFORM, null, "Auditor", null, Set.of("tenants:read"));
		SystemRoleDef auditor = new SystemRoleDef(PLATFORM, "AUDITOR", UUID.fromString("00000000-0000-4000-8000-00000000a0ff"),
				"Auditor role.", p -> true);
		List<SystemRoleDef> defs = new ArrayList<>(catalog.systemRoles());
		defs.add(auditor);
		PermissionCatalog withAuditor = new PermissionCatalog(catalog.permissions(), defs);
		long before = lines(output, "WARN") ;

		PermissionCatalogSync.Result result = sync.sync(withAuditor);

		Role stored = roles.findByPublicId(custom.publicId()).orElseThrow();
		assertThat(stored.system()).isFalse();
		assertThat(roles.permissionCodes(stored.publicId())).containsExactly("tenants:read");
		assertThat(result.rolesCreated()).isZero();
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("AUDITOR")).count()).isOne();
		assertThat(lines(output, "WARN") - before).isOne();
	}

	@Test
	void aDatabaseOutageIsLoggedOnceAtWarnWithTheClassNameOnlyAndTheNextRunSucceeds(CapturedOutput output) {
		int mark = output.getAll().length();
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		PermissionCatalogSync failing = syncOn(template);
		template.failWith(new DataAccessResourceFailureException("could not connect to jdbc:postgresql://db.secret:5432 password=hunter2"));

		assertThatCode(() -> failing.run(null)).doesNotThrowAnyException();

		String logged = output.getAll().substring(mark);
		List<String> warnings = logged.lines().filter(l -> l.contains("WARN")).toList();
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains("Roles sync").contains("DataAccessResourceFailureException")
				.doesNotContain("hunter2").doesNotContain("db.secret").doesNotContain("jdbc");
		assertThat(logged).doesNotContain("hunter2").doesNotContain("db.secret");
		assertThat(logged).as("no stack trace").doesNotContain("\tat ").doesNotContain("Exception:");

		// a later run, once the database is back, works and leaves the catalog complete
		template.recover();
		jdbc.update("update permissions set description = 'stale' where code = 'tenants:read' and scope = 'PLATFORM'");
		assertThatCode(() -> failing.run(null)).doesNotThrowAnyException();
		assertThat(jdbc.queryForObject("select description from permissions where code = 'tenants:read' and scope = 'PLATFORM'",
				String.class)).isEqualTo(catalog.find(PLATFORM, "tenants:read").orElseThrow().description());
		assertThat(output.getAll().substring(mark).lines().filter(l -> l.contains("WARN")).count()).isOne();
	}

	@Test
	void everyPermissionOfTheCatalogExistsInTheDatabaseWithItsFixedEnglishDescription() {
		for (PermissionDef def : catalog.permissions()) {
			assertThat(jdbc.queryForObject("select description from permissions where code = ? and scope = ?", String.class,
					def.code(), def.scope().name())).isEqualTo(def.description());
		}
		Set<String> unexpected = new HashSet<>(jdbc.queryForList("select scope || ':' || code from permissions", String.class));
		unexpected.removeAll(catalog.permissions().stream().map(p -> p.scope() + ":" + p.code()).collect(Collectors.toSet()));
		assertThat(unexpected).as("no permission outside the catalog").isEmpty();
	}
}
