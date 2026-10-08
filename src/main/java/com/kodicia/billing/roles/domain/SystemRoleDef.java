package com.kodicia.billing.roles.domain;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * A system role as the CODE declares it. Its permission set is a RULE over the catalog of its scope (for example "every
 * permission", "every :read"), so a permission added to the catalog later reaches the matching roles with no other
 * change. System roles are global (no tenant), never editable and never deletable; the sync restores their sets.
 *
 * @param publicId fixed, documented identifier (also written by migration V27, so a UUID function is not needed)
 * @param grants decides which catalog permissions of the role's scope the role holds
 */
public record SystemRoleDef(PermissionScope scope, String name, UUID publicId, String description,
		Predicate<PermissionDef> grants) {

	public SystemRoleDef {
		Objects.requireNonNull(scope, "scope");
		Objects.requireNonNull(publicId, "publicId");
		Objects.requireNonNull(grants, "grants");
		if (name == null || name.isBlank() || name.length() > 64) {
			throw new IllegalArgumentException("A system role name has 1 to 64 characters");
		}
		if (description == null || description.isBlank() || description.length() > 255) {
			throw new IllegalArgumentException("A system role description has 1 to 255 characters");
		}
	}

	/** True when this role holds {@code permission}: same scope and the rule accepts it. */
	public boolean holds(PermissionDef permission) {
		return permission.scope() == scope && grants.test(permission);
	}
}
