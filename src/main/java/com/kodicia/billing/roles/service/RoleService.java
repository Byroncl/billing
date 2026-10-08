package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.domain.InvalidRoleException;
import com.kodicia.billing.roles.domain.Permission;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.RoleInUseException;
import com.kodicia.billing.roles.domain.RoleNameTakenException;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.SystemRoleImmutableException;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Role queries and the rules for CUSTOM roles. System roles come from code (migration V27 and the startup sync) and are
 * never changed here. The rules, all enforced here and again by the database where it can:
 * <ul>
 * <li>name 1 to 64 characters after trimming, no control characters, unique per (scope, tenant, lower(name)); a
 * tenant-owned role also cannot reuse the name of a global role of its scope (a system role such as OWNER);</li>
 * <li>description at most 255 characters (blank means none);</li>
 * <li>PLATFORM roles are global only; TENANT roles are tenant-owned (an existing tenant) or global custom roles;</li>
 * <li>a role only receives ACTIVE permissions of ITS scope (the database also refuses any other combination).</li>
 * </ul>
 * The messages are fixed text. Permissions and role changes by staff are audited in T40b, not here.
 */
@Service
public class RoleService {

	static final int MAX_NAME = 64;
	static final int MAX_DESCRIPTION = 255;

	private final RoleRepository roles;
	private final PermissionRepository permissions;
	private final RoleAssignmentRepository assignments;
	private final Clock clock;

	public RoleService(RoleRepository roles, PermissionRepository permissions, RoleAssignmentRepository assignments,
			Clock clock) {
		this.roles = roles;
		this.permissions = permissions;
		this.assignments = assignments;
		this.clock = clock;
	}

	/** The global role (system or custom, no tenant) with this scope and name, ignoring case. */
	@Transactional(readOnly = true)
	public Optional<Role> findGlobalRole(PermissionScope scope, String name) {
		Objects.requireNonNull(scope, "scope");
		Objects.requireNonNull(name, "name");
		return roles.findByName(scope, null, name);
	}

	@Transactional(readOnly = true)
	public Role requireSystemRole(PermissionScope scope, String name) {
		return findGlobalRole(scope, name).filter(Role::system).orElseThrow(RoleNotFoundException::new);
	}

	@Transactional(readOnly = true)
	public Optional<Role> findByPublicId(UUID publicId) {
		return roles.findByPublicId(publicId);
	}

	/** Every permission code the role holds, active or not (an inactive code stays on custom roles but grants nothing). */
	@Transactional(readOnly = true)
	public Set<String> permissionCodes(UUID rolePublicId) {
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		return new LinkedHashSet<>(roles.grants(role.id()).keySet());
	}

	@Transactional
	public Role createCustomRole(PermissionScope scope, Long tenantId, String name, String description,
			Set<String> permissionCodes) {
		if (scope == null) {
			throw new InvalidRoleException("A role needs a scope.");
		}
		String cleanName = cleanName(name);
		String cleanDescription = cleanDescription(description);
		if (tenantId != null) {
			if (scope == PermissionScope.PLATFORM) {
				throw new InvalidRoleException("Platform roles are global and cannot belong to a tenant.");
			}
			if (!roles.tenantExists(tenantId)) {
				throw new InvalidRoleException("The tenant of the role does not exist.");
			}
		}
		List<Permission> wanted = resolve(scope, permissionCodes);
		ensureNameFree(scope, tenantId, cleanName, null);
		Role role;
		try {
			role = roles.insert(UUID.randomUUID(), scope, tenantId, cleanName, cleanDescription, false, clock.instant());
		}
		catch (DuplicateKeyException e) {
			throw new RoleNameTakenException();
		}
		for (Permission permission : wanted) {
			roles.grant(role.id(), permission.id());
		}
		return role;
	}

	/** Replaces name, description and the whole permission set of a custom role. System roles are refused. */
	@Transactional
	public Role updateCustomRole(UUID publicId, String name, String description, Set<String> permissionCodes) {
		Role role = roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
		if (role.system()) {
			throw new SystemRoleImmutableException();
		}
		cleanName(name); // same order of checks as before: name, description, permissions, then the writes
		cleanDescription(description);
		List<Permission> wanted = resolve(role.scope(), permissionCodes);
		applyDetails(role, name, description);
		Map<String, Long> current = roles.grants(role.id());
		Set<Long> wantedIds = new LinkedHashSet<>();
		for (Permission permission : wanted) {
			wantedIds.add(permission.id());
			if (!current.containsKey(permission.code())) {
				roles.grant(role.id(), permission.id());
			}
		}
		for (Long currentId : current.values()) {
			if (!wantedIds.contains(currentId)) {
				roles.revoke(role.id(), currentId);
			}
		}
		return roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
	}

	/** Replaces only the name and the description of a custom role; its permissions (even inactive ones) are left as they are. */
	@Transactional
	public Role updateCustomRoleDetails(UUID publicId, String name, String description) {
		Role role = roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
		if (role.system()) {
			throw new SystemRoleImmutableException();
		}
		applyDetails(role, name, description);
		return roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
	}

	/** Validates and writes name and description of a custom role (version checked). */
	private void applyDetails(Role role, String name, String description) {
		String cleanName = cleanName(name);
		String cleanDescription = cleanDescription(description);
		ensureNameFree(role.scope(), role.tenantId(), cleanName, role.id());
		boolean updated;
		try {
			updated = roles.update(role.id(), role.version(), cleanName, cleanDescription, clock.instant());
		}
		catch (DuplicateKeyException e) {
			throw new RoleNameTakenException();
		}
		if (!updated) {
			throw new OptimisticLockingFailureException("The role was changed by someone else.");
		}
	}

	/** Deletes a custom role and its permission links; refused for system roles and for roles that are still assigned. */
	@Transactional
	public void deleteCustomRole(UUID publicId) {
		Role role = roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
		if (role.system()) {
			throw new SystemRoleImmutableException();
		}
		if (assignments.assignmentCount(role.id()) > 0) {
			throw new RoleInUseException();
		}
		try {
			roles.delete(role.id());
		}
		catch (DataIntegrityViolationException e) {
			throw new RoleInUseException();
		}
	}

	private void ensureNameFree(PermissionScope scope, Long tenantId, String name, Long ownId) {
		Optional<Role> same = roles.findByName(scope, tenantId, name);
		if (same.isPresent() && !same.get().id().equals(ownId)) {
			throw new RoleNameTakenException();
		}
		if (tenantId != null && roles.findByName(scope, null, name).isPresent()) {
			throw new RoleNameTakenException();
		}
	}

	/** The ACTIVE catalog rows of {@code scope} for the codes; anything unknown, inactive or of another scope is invalid. */
	private List<Permission> resolve(PermissionScope scope, Set<String> codes) {
		if (codes == null) {
			throw new InvalidRoleException("The set of permissions is required.");
		}
		Set<String> distinct = new LinkedHashSet<>(codes);
		List<Permission> found = permissions.findByScopeAndCodes(scope, distinct);
		List<Permission> active = new ArrayList<>();
		for (Permission permission : found) {
			if (permission.active()) {
				active.add(permission);
			}
		}
		if (active.size() != distinct.size()) {
			throw new InvalidRoleException("Every permission must exist, be active and belong to the scope of the role.");
		}
		return active;
	}

	private static String cleanName(String name) {
		String clean = name == null ? "" : name.trim();
		if (clean.isEmpty() || clean.length() > MAX_NAME) {
			throw new InvalidRoleException("The name must have between 1 and " + MAX_NAME + " characters.");
		}
		if (clean.codePoints().anyMatch(Character::isISOControl)) {
			throw new InvalidRoleException("The name cannot contain control characters.");
		}
		return clean;
	}

	private static String cleanDescription(String description) {
		if (description == null || description.isBlank()) {
			return null;
		}
		String clean = description.trim();
		if (clean.length() > MAX_DESCRIPTION) {
			throw new InvalidRoleException("The description can have at most " + MAX_DESCRIPTION + " characters.");
		}
		return clean;
	}
}
