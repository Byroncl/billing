package com.kodicia.billing.roles.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * THE one place where permissions and system roles are declared. To add a permission, add one line to
 * {@link #defaults()}: the startup sync creates it, and the system roles whose rule matches (SUPER_ADMIN and OWNER hold
 * everything of their scope, SUPPORT/READ_ONLY/VIEWER every {@code :read}) pick it up automatically.
 *
 * <p>The catalog is a value: {@code PermissionCatalogSync} takes it as a parameter, so tests can pass a smaller or a
 * different one.
 */
public record PermissionCatalog(List<PermissionDef> permissions, List<SystemRoleDef> systemRoles) {

	public PermissionCatalog {
		permissions = List.copyOf(permissions);
		systemRoles = List.copyOf(systemRoles);
		Set<String> seen = new LinkedHashSet<>();
		for (PermissionDef p : permissions) {
			if (!seen.add(p.scope() + "/" + p.code())) {
				throw new IllegalArgumentException("Duplicate permission " + p.scope() + " " + p.code());
			}
		}
	}

	/** The permission codes the given system role holds in this catalog (codes of its own scope only). */
	public Set<String> codesGrantedTo(SystemRoleDef role) {
		return permissions.stream().filter(role::holds).map(PermissionDef::code)
				.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	public Optional<PermissionDef> find(PermissionScope scope, String code) {
		return permissions.stream().filter(p -> p.scope() == scope && p.code().equals(code)).findFirst();
	}

	/** A copy with one more permission (a test helper, and the way code would extend the defaults). */
	public PermissionCatalog with(PermissionDef permission) {
		List<PermissionDef> copy = new ArrayList<>(permissions);
		copy.add(permission);
		return new PermissionCatalog(copy, systemRoles);
	}

	/** A copy without one permission: the sync marks it inactive and removes it from the system roles. */
	public PermissionCatalog without(PermissionScope scope, String code) {
		return new PermissionCatalog(
				permissions.stream().filter(p -> !(p.scope() == scope && p.code().equals(code))).toList(), systemRoles);
	}

	public PermissionCatalog withSystemRoles(List<SystemRoleDef> roles) {
		return new PermissionCatalog(permissions, roles);
	}

	/** The catalog of this application. */
	public static PermissionCatalog defaults() {
		PermissionScope pl = PermissionScope.PLATFORM;
		PermissionScope te = PermissionScope.TENANT;
		List<PermissionDef> p = List.of(
				// PLATFORM: Kodicia staff. T40b completes it by mapping every admin endpoint.
				new PermissionDef(pl, "tenants:read", "View tenants."),
				new PermissionDef(pl, "tenants:write", "Create, change, activate, deactivate and block tenants."),
				new PermissionDef(pl, "users:read", "View the users of any tenant."),
				new PermissionDef(pl, "users:write", "Create and change the users of any tenant."),
				new PermissionDef(pl, "apikeys:read", "View the API keys of any tenant."),
				new PermissionDef(pl, "apikeys:write", "Create, change and revoke the API keys of any tenant."),
				new PermissionDef(pl, "gateways:read", "View the payment gateway catalog and each tenant's gateways."),
				new PermissionDef(pl, "gateways:write", "Change the gateway catalog and each tenant's gateway configuration."),
				new PermissionDef(pl, "settings:read", "View the settings of any tenant."),
				new PermissionDef(pl, "settings:write", "Change the settings of any tenant."),
				new PermissionDef(pl, "limits:read", "View the transaction limits of any tenant."),
				new PermissionDef(pl, "limits:write", "Change the transaction limits of any tenant."),
				new PermissionDef(pl, "transactions:read", "View the transactions of any tenant."),
				new PermissionDef(pl, "reports:read", "View the platform reports."),
				new PermissionDef(pl, "platform-users:read", "View the platform staff accounts."),
				new PermissionDef(pl, "platform-users:write", "Create, change, deactivate and block platform staff accounts."),
				new PermissionDef(pl, "roles:read", "View roles and permissions."),
				new PermissionDef(pl, "roles:write", "Create, change and delete custom roles and assign roles."),
				new PermissionDef(pl, "crypto:read", "View the encryption key status."),
				new PermissionDef(pl, "crypto:rotate", "Start and cancel encryption key rotation runs."),
				new PermissionDef(pl, "ops:read", "View the operational status of the platform."),
				new PermissionDef(pl, "ops:write", "Run operational actions on the platform."),
				new PermissionDef(pl, "audit:read", "View the audit log of administrative actions."),
				new PermissionDef(pl, "refunds:read", "View the refunds of any tenant."),
				new PermissionDef(pl, "refunds:write", "Request refunds of any tenant's approved transactions."),
				// TENANT: the users of one tenant (tenant portal).
				new PermissionDef(te, "transactions:read", "View the tenant's transactions."),
				new PermissionDef(te, "reports:read", "View the tenant's reports."),
				new PermissionDef(te, "apikeys:read", "View the tenant's API keys."),
				new PermissionDef(te, "apikeys:write", "Create, change and revoke the tenant's API keys."),
				new PermissionDef(te, "webhooks:read", "View the tenant's webhook configuration."),
				new PermissionDef(te, "webhooks:write", "Change the tenant's webhook configuration."),
				new PermissionDef(te, "settings:read", "View the tenant's settings."),
				new PermissionDef(te, "settings:write", "Change the tenant's settings."),
				new PermissionDef(te, "users:read", "View the tenant's users."),
				new PermissionDef(te, "users:write", "Create and change the tenant's users."),
				new PermissionDef(te, "roles:read", "View the tenant's roles."),
				new PermissionDef(te, "roles:write", "Create, change and delete the tenant's custom roles and assign roles."),
				new PermissionDef(te, "refunds:read", "View the tenant's refunds."),
				new PermissionDef(te, "refunds:write", "Request refunds for the tenant."));

		List<SystemRoleDef> roles = List.of(
				new SystemRoleDef(pl, "SUPER_ADMIN", SystemRoles.PLATFORM_SUPER_ADMIN,
						"Full access to every platform permission, including those added later.", d -> true),
				new SystemRoleDef(pl, "SUPPORT", SystemRoles.PLATFORM_SUPPORT,
						"Read access to the whole platform plus the operational permissions.",
						d -> d.isRead() || d.code().startsWith("ops:")),
				new SystemRoleDef(pl, "FINANCE", SystemRoles.PLATFORM_FINANCE,
						"Read access to transactions and reports, and permission to view and request refunds.",
						d -> d.code().equals("transactions:read") || d.code().equals("reports:read")
								|| d.code().startsWith("refunds:")),
				new SystemRoleDef(pl, "READ_ONLY", SystemRoles.PLATFORM_READ_ONLY,
						"Read access to the whole platform, no changes.", PermissionDef::isRead),
				new SystemRoleDef(te, "OWNER", SystemRoles.TENANT_OWNER,
						"Full access to every tenant permission, including those added later.", d -> true),
				new SystemRoleDef(te, "ADMIN", SystemRoles.TENANT_ADMIN,
						"Every tenant permission except managing roles.", d -> !d.code().equals("roles:write")),
				new SystemRoleDef(te, "FINANCE", SystemRoles.TENANT_FINANCE,
						"Read access to transactions, reports and refunds, and permission to request refunds.",
						d -> d.code().equals("transactions:read") || d.code().equals("reports:read")
								|| d.code().startsWith("refunds:")),
				new SystemRoleDef(te, "VIEWER", SystemRoles.TENANT_VIEWER,
						"Read access to the tenant, no changes.", PermissionDef::isRead));
		return new PermissionCatalog(p, roles);
	}
}
