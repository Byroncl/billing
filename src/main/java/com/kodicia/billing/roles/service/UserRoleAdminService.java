package com.kodicia.billing.roles.service;

import com.kodicia.billing.ops.AdminAction;
import com.kodicia.billing.ops.AdminAuditService;
import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.AuditTargetType;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.RoleAssignmentNotAllowedException;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.RoleUserNotFoundException;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository.TenantUserRef;
import com.kodicia.billing.roles.repository.RoleRepository;
import com.kodicia.billing.users.repository.UserRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gives roles to users through the API (T40b2): PUT replaces the whole set of roles of a platform user or a tenant user, and
 * the creation of a user can assign its roles in the same transaction. All of it is validated BEFORE anything is written
 * (unknown role 404, wrong scope or another tenant's role 422), so a rejected request changes and audits nothing.
 *
 * <p><b>Audit.</b> One {@code ROLE_ASSIGN} row per role really added and one {@code ROLE_UNASSIGN} row per role really removed,
 * target = the USER's public id (type PLATFORM_USER or TENANT_USER), related id = the ROLE's public id, written in the same
 * transaction as the change. Sending the set the user already has writes nothing. The default roles of a NEW user (and
 * explicit {@code roleIds} at creation) are part of the user creation, which is not audited today, so they write no row.
 *
 * <p><b>The last SUPER_ADMIN rule.</b> A platform user's role change that removes SUPER_ADMIN from an ACTIVE holder runs
 * {@link LastSuperAdminGuard#protect} after the row of that user has been locked (see the guard for the lock order and why).
 * A tenant user's role change that removes OWNER from an ACTIVE owner runs {@link LastTenantOwnerGuard#protect} the same way (per tenant).
 */
@Service
public class UserRoleAdminService {

	private final RoleRepository roles;
	private final RoleAssignmentRepository assignments;
	private final LastSuperAdminGuard lastSuperAdmin;
	private final AdminAuditService audit;
	private final PlatformUserRepository platformUsers;
	private final LastTenantOwnerGuard lastOwner;
	private final UserRepository tenantUsers;

	public UserRoleAdminService(RoleRepository roles, RoleAssignmentRepository assignments, LastSuperAdminGuard lastSuperAdmin,
			AdminAuditService audit, PlatformUserRepository platformUsers, LastTenantOwnerGuard lastOwner,
			UserRepository tenantUsers) {
		this.roles = roles;
		this.assignments = assignments;
		this.lastSuperAdmin = lastSuperAdmin;
		this.audit = audit;
		this.platformUsers = platformUsers;
		this.lastOwner = lastOwner;
		this.tenantUsers = tenantUsers;
	}

	/** What a tenant role replacement really did: the roles held afterwards and the ones actually added and removed. */
	public record TenantRoleChange(List<Role> roles, List<Role> added, List<Role> removed) {
	}

	// ---------------------------------------------------------------------------------------------- reads

	@Transactional(readOnly = true)
	public List<Role> platformUserRoles(UUID userPublicId) {
		Long userId = assignments.platformUserIdByPublicId(userPublicId).orElseThrow(RoleUserNotFoundException::new);
		return assignments.rolesOfPlatformUser(userId);
	}

	@Transactional(readOnly = true)
	public List<Role> tenantUserRoles(UUID tenantPublicId, UUID userPublicId) {
		TenantUserRef ref = assignments.tenantUserRef(tenantPublicId, userPublicId).orElseThrow(RoleUserNotFoundException::new);
		return assignments.rolesOfTenantUser(ref.userId());
	}

	// ---------------------------------------------------------------------------------------------- PUT: replace the set

	/** Replaces the roles of a platform user with exactly {@code roleIds}; returns the roles it holds afterwards. */
	@Transactional
	public List<Role> replacePlatformUserRoles(UUID actorPublicId, UUID userPublicId, Collection<UUID> roleIds) {
		Long actor = audit.actorId(actorPublicId);
		Long userId = assignments.platformUserIdByPublicId(userPublicId).orElseThrow(RoleUserNotFoundException::new);
		Map<UUID, Role> wanted = platformRoles(roleIds);
		// the row of the user first: nobody can grant, activate or unblock it while its roles are being replaced
		platformUsers.findByPublicIdForUpdate(userPublicId).orElseThrow(RoleUserNotFoundException::new);
		Map<UUID, Role> current = byPublicId(assignments.rolesOfPlatformUser(userId));
		List<Role> removed = minus(current, wanted);
		List<Role> added = minus(wanted, current);
		if (removed.stream().anyMatch(r -> r.publicId().equals(SystemRoles.PLATFORM_SUPER_ADMIN))) {
			lastSuperAdmin.protect(userId);
		}
		for (Role role : added) {
			if (assignments.assignPlatform(userId, role.id())) {
				audit.record(actor, AdminAction.ROLE_ASSIGN, AuditTargetType.PLATFORM_USER, userPublicId, role.publicId(),
						AuditResult.OK);
			}
		}
		for (Role role : removed) {
			if (assignments.unassignPlatform(userId, role.id())) {
				audit.record(actor, AdminAction.ROLE_UNASSIGN, AuditTargetType.PLATFORM_USER, userPublicId, role.publicId(),
						AuditResult.OK);
			}
		}
		return assignments.rolesOfPlatformUser(userId);
	}

	/** Replaces the roles of a tenant user (who must belong to the tenant in the path) with exactly {@code roleIds}. */
	@Transactional
	public List<Role> replaceTenantUserRoles(UUID actorPublicId, UUID tenantPublicId, UUID userPublicId,
			Collection<UUID> roleIds) {
		Long actor = audit.actorId(actorPublicId);
		TenantUserRef ref = assignments.tenantUserRef(tenantPublicId, userPublicId).orElseThrow(RoleUserNotFoundException::new);
		return changeTenantRoles(ref, userPublicId, roleIds, (added, removed) -> {
		}, (action, role) -> audit.record(actor, action, AuditTargetType.TENANT_USER, userPublicId, role.publicId(),
				AuditResult.OK)).roles();
	}

	/**
	 * The same, asked by a user of the tenant itself (the tenant portal): no staff audit row (the audit trail is staff-only; the
	 * portal service logs and counts the change instead). {@code precondition} sees the roles to be added and removed BEFORE
	 * anything is written and may refuse by throwing.
	 */
	@Transactional
	public TenantRoleChange replaceTenantUserRolesByTenantUser(UUID tenantPublicId, UUID userPublicId, Collection<UUID> roleIds,
			BiConsumer<List<Role>, List<Role>> precondition) {
		TenantUserRef ref = assignments.tenantUserRef(tenantPublicId, userPublicId).orElseThrow(RoleUserNotFoundException::new);
		return changeTenantRoles(ref, userPublicId, roleIds, precondition, (action, role) -> {
		});
	}

	/**
	 * The one implementation of a tenant role replacement. Everything is validated first (unknown role 404, wrong scope or
	 * another tenant's role 422), then the user's row is locked (nobody can grant, activate or unblock it meanwhile), then the
	 * last-OWNER rule is applied when the OWNER role is among the removed ones.
	 */
	private TenantRoleChange changeTenantRoles(TenantUserRef ref, UUID userPublicId, Collection<UUID> roleIds,
			BiConsumer<List<Role>, List<Role>> precondition, BiConsumer<AdminAction, Role> audited) {
		Map<UUID, Role> wanted = tenantRoles(ref.tenantId(), roleIds);
		tenantUsers.findByPublicIdForUpdate(userPublicId).orElseThrow(RoleUserNotFoundException::new);
		Map<UUID, Role> current = byPublicId(assignments.rolesOfTenantUser(ref.userId()));
		List<Role> removed = minus(current, wanted);
		List<Role> added = minus(wanted, current);
		precondition.accept(added, removed);
		if (removed.stream().anyMatch(r -> r.publicId().equals(SystemRoles.TENANT_OWNER))) {
			lastOwner.protect(ref.userId(), ref.tenantId());
		}
		List<Role> reallyAdded = new ArrayList<>();
		List<Role> reallyRemoved = new ArrayList<>();
		for (Role role : added) {
			if (assignments.assignTenantUser(ref.userId(), role.id())) {
				audited.accept(AdminAction.ROLE_ASSIGN, role);
				reallyAdded.add(role);
			}
		}
		for (Role role : removed) {
			if (assignments.unassignTenantUser(ref.userId(), role.id())) {
				audited.accept(AdminAction.ROLE_UNASSIGN, role);
				reallyRemoved.add(role);
			}
		}
		return new TenantRoleChange(assignments.rolesOfTenantUser(ref.userId()), reallyAdded, reallyRemoved);
	}

	// ---------------------------------------------------------------------------------------------- user creation

	/**
	 * The roles a NEW platform user receives: {@code READ_ONLY} when {@code roleIds} is null, none for an empty list, else the
	 * given roles. Every id is checked (unknown or a TENANT role: 422), so nothing has to be undone.
	 */
	public List<Role> resolveForNewPlatformUser(Collection<UUID> roleIds) {
		if (roleIds == null) {
			return List.of(roles.findByPublicId(SystemRoles.PLATFORM_READ_ONLY).orElseThrow(RoleNotFoundException::new));
		}
		try {
			return List.copyOf(platformRoles(roleIds).values());
		}
		catch (RoleNotFoundException e) {
			throw unknownAtCreation();
		}
	}

	/** The roles a NEW tenant user receives: {@code VIEWER} when null, none for an empty list, else the given roles. */
	public List<Role> resolveForNewTenantUser(Long tenantId, Collection<UUID> roleIds) {
		if (roleIds == null) {
			return List.of(roles.findByPublicId(SystemRoles.TENANT_VIEWER).orElseThrow(RoleNotFoundException::new));
		}
		try {
			return List.copyOf(tenantRoles(tenantId, roleIds).values());
		}
		catch (RoleNotFoundException e) {
			throw unknownAtCreation();
		}
	}

	/** Gives the already validated roles to a user just created in this transaction. */
	public void assignToNewPlatformUser(Long platformUserId, List<Role> toAssign) {
		for (Role role : toAssign) {
			assignments.assignPlatform(platformUserId, role.id());
		}
	}

	public void assignToNewTenantUser(Long userId, List<Role> toAssign) {
		for (Role role : toAssign) {
			assignments.assignTenantUser(userId, role.id());
		}
	}

	// ---------------------------------------------------------------------------------------------- validation

	private static RoleAssignmentNotAllowedException unknownAtCreation() {
		return new RoleAssignmentNotAllowedException("One of the roles does not exist.");
	}

	/** The PLATFORM roles with these public ids (404 when one does not exist, 422 when one is a TENANT role). */
	private Map<UUID, Role> platformRoles(Collection<UUID> roleIds) {
		Map<UUID, Role> found = new LinkedHashMap<>();
		for (UUID id : roleIds) {
			if (found.containsKey(id)) {
				continue;
			}
			Role role = roles.findByPublicId(id).orElseThrow(RoleNotFoundException::new);
			if (role.scope() != PermissionScope.PLATFORM) {
				throw new RoleAssignmentNotAllowedException("Platform users can only receive platform roles.");
			}
			found.put(id, role);
		}
		return found;
	}

	/** The TENANT roles a user of {@code tenantId} may hold: global ones or the tenant's own custom roles. */
	private Map<UUID, Role> tenantRoles(Long tenantId, Collection<UUID> roleIds) {
		Map<UUID, Role> found = new LinkedHashMap<>();
		for (UUID id : roleIds) {
			if (found.containsKey(id)) {
				continue;
			}
			Role role = roles.findByPublicId(id).orElseThrow(RoleNotFoundException::new);
			if (role.scope() != PermissionScope.TENANT) {
				throw new RoleAssignmentNotAllowedException("Tenant users can only receive tenant roles.");
			}
			if (role.tenantId() != null && !role.tenantId().equals(tenantId)) {
				throw new RoleAssignmentNotAllowedException("The role belongs to another tenant.");
			}
			found.put(id, role);
		}
		return found;
	}

	private static Map<UUID, Role> byPublicId(List<Role> list) {
		Map<UUID, Role> map = new LinkedHashMap<>();
		list.forEach(r -> map.put(r.publicId(), r));
		return map;
	}

	private static List<Role> minus(Map<UUID, Role> from, Map<UUID, Role> other) {
		List<Role> result = new ArrayList<>();
		from.forEach((id, role) -> {
			if (!other.containsKey(id)) {
				result.add(role);
			}
		});
		return result;
	}
}
