package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.roles.domain.LastTenantOwnerException;
import com.kodicia.billing.roles.domain.OwnerProtectedException;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.service.RoleAdminService;
import com.kodicia.billing.roles.service.RoleNameLookup;
import com.kodicia.billing.roles.service.UserRoleAdminService;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.dto.UserPageRequests;
import com.kodicia.billing.users.service.UserService;
import com.kodicia.billing.users.usecase.ActivateUser;
import com.kodicia.billing.users.usecase.BlockUser;
import com.kodicia.billing.users.usecase.CreateUser;
import com.kodicia.billing.users.usecase.DeactivateUser;
import com.kodicia.billing.users.usecase.ListUsers;
import com.kodicia.billing.users.usecase.UnblockUser;
import com.kodicia.billing.users.usecase.UpdateUser;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Users and roles of a tenant managed by the tenant's own users (tenant portal). It adds NO user or role rule of its own to the
 * existing use cases and role services (the same ones the staff API calls, so the last-OWNER rule of {@link
 * com.kodicia.billing.roles.service.LastTenantOwnerGuard} applies to both); it adds:
 * <ul>
 * <li><b>Scoping.</b> Every operation starts from the caller's tenant ({@link TenantPrincipal#tenantPublicId()}); a user of
 * another tenant is the same 404 as a missing one.</li>
 * <li><b>OWNER protection.</b> A caller that does not hold OWNER cannot change a user that does (update, activate, deactivate,
 * block, unblock, roles), nor give or remove the OWNER role: 403 {@link OwnerProtectedException}. Without it {@code users:write}
 * (ADMIN) could lock the owners out and {@code roles:write} of a custom role could make anyone an owner.</li>
 * <li><b>The trail.</b> The staff audit table ({@code admin_audit_log}) has only a platform user as actor, so a tenant actor
 * cannot be audited there yet (a documented gap pending a migration). Instead, every change and every refused attempt writes ONE
 * structured log line (tenant, actor, action, target, result; public ids only, never an e-mail or a secret) and increments
 * {@code kodicia.tenant.user.actions{action,result}}. A role replacement writes one line per role really added or removed.</li>
 * </ul>
 */
@Service
public class TenantUserManagement {

	private static final Logger LOG = LoggerFactory.getLogger(TenantUserManagement.class);

	private final UserService users;
	private final CreateUser createUser;
	private final ListUsers listUsers;
	private final UpdateUser updateUser;
	private final ActivateUser activateUser;
	private final DeactivateUser deactivateUser;
	private final BlockUser blockUser;
	private final UnblockUser unblockUser;
	private final UserRoleAdminService roles;
	private final RoleAdminService roleAdmin;
	private final RoleAssignmentRepository assignments;
	private final RoleNameLookup roleNames;
	private final TransactionTemplate transactions;

	public TenantUserManagement(UserService users, CreateUser createUser, ListUsers listUsers, UpdateUser updateUser,
			ActivateUser activateUser, DeactivateUser deactivateUser, BlockUser blockUser, UnblockUser unblockUser,
			UserRoleAdminService roles, RoleAdminService roleAdmin, RoleAssignmentRepository assignments,
			RoleNameLookup roleNames, PlatformTransactionManager transactionManager) {
		this.users = users;
		this.createUser = createUser;
		this.listUsers = listUsers;
		this.updateUser = updateUser;
		this.activateUser = activateUser;
		this.deactivateUser = deactivateUser;
		this.blockUser = blockUser;
		this.unblockUser = unblockUser;
		this.roles = roles;
		this.roleAdmin = roleAdmin;
		this.assignments = assignments;
		this.roleNames = roleNames;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	// ---------------------------------------------------------------------------------------------- reads

	public PageResponse<PortalUserResponse> list(TenantPrincipal caller, UserFilter filter, int page, int size, String sort) {
		var result = listUsers.execute(caller.tenantPublicId(), filter, UserPageRequests.of(page, size, sort));
		var names = roleNames.tenantUserRoleNames(result.getContent().stream().map(User::getId).toList());
		return PageResponse.from(result,
				result.getContent().stream().map(u -> PortalUserResponse.from(u, names.getOrDefault(u.getId(), List.of()))).toList());
	}

	public PortalUserResponse get(TenantPrincipal caller, UUID userPublicId) {
		return respond(users.findOrThrow(caller.tenantPublicId(), userPublicId));
	}

	public List<Role> rolesOf(TenantPrincipal caller, UUID userPublicId) {
		users.findOrThrow(caller.tenantPublicId(), userPublicId);
		return roles.tenantUserRoles(caller.tenantPublicId(), userPublicId);
	}

	/** The TENANT roles a user of the caller's tenant may hold: the system roles and the tenant's own custom roles. */
	public List<PortalRoleResponse> assignableRoles(TenantPrincipal caller) {
		return roleAdmin.list(PermissionScope.TENANT, users.resolveTenantId(caller.tenantPublicId())).stream()
				.map(PortalRoleResponse::from).toList();
	}

	// ---------------------------------------------------------------------------------------------- changes

	public PortalUserResponse create(TenantPrincipal caller, CreatePortalUserRequest request) {
		// A refused creation (duplicate e-mail, invalid input) is a plain 4xx of input, not a refusal of the owner rules: nothing to count.
		User created = createUser.execute(caller.tenantPublicId(), request.email(), request.password(), request.firstName(),
				request.lastName(), request.phone(), request.profilePhotoUrl(), null);
		record(caller, TenantUserAction.USER_CREATE, created.getPublicId(), null, TenantUserResult.OK);
		return respond(created);
	}

	public PortalUserResponse update(TenantPrincipal caller, UUID userPublicId, String firstName, String lastName, String phone,
			String profilePhotoUrl, String email) {
		return change(caller, userPublicId, TenantUserAction.USER_UPDATE, id -> updateUser.execute(caller.tenantPublicId(), id,
				firstName, lastName, phone, profilePhotoUrl, email));
	}

	public PortalUserResponse activate(TenantPrincipal caller, UUID userPublicId) {
		return change(caller, userPublicId, TenantUserAction.USER_ACTIVATE, id -> activateUser.execute(caller.tenantPublicId(), id));
	}

	public PortalUserResponse deactivate(TenantPrincipal caller, UUID userPublicId) {
		return change(caller, userPublicId, TenantUserAction.USER_DEACTIVATE,
				id -> deactivateUser.execute(caller.tenantPublicId(), id));
	}

	public PortalUserResponse block(TenantPrincipal caller, UUID userPublicId) {
		return change(caller, userPublicId, TenantUserAction.USER_BLOCK, id -> blockUser.execute(caller.tenantPublicId(), id));
	}

	public PortalUserResponse unblock(TenantPrincipal caller, UUID userPublicId) {
		return change(caller, userPublicId, TenantUserAction.USER_UNBLOCK, id -> unblockUser.execute(caller.tenantPublicId(), id));
	}

	/** Replaces the roles of a user with exactly {@code roleIds}; returns the roles it holds afterwards. */
	public List<Role> replaceRoles(TenantPrincipal caller, UUID userPublicId, List<UUID> roleIds) {
		try {
			UserRoleAdminService.TenantRoleChange change = inTransaction(() -> {
				// the target's row lock FIRST: who holds OWNER is read under it, so a concurrent OWNER grant cannot slip past
				User target = users.findForUpdateOrThrow(caller.tenantPublicId(), userPublicId);
				boolean callerIsOwner = isOwner(caller.userId());
				requireOwnerToTouchOwner(callerIsOwner, target);
				return roles.replaceTenantUserRolesByTenantUser(caller.tenantPublicId(), userPublicId, roleIds, (added, removed) -> {
					if (!callerIsOwner && (holdsOwnerRole(added) || holdsOwnerRole(removed))) {
						throw new OwnerProtectedException();
					}
				});
			});
			change.added().forEach(r -> record(caller, TenantUserAction.ROLE_ASSIGN, userPublicId, r.publicId(), TenantUserResult.OK));
			change.removed().forEach(r -> record(caller, TenantUserAction.ROLE_UNASSIGN, userPublicId, r.publicId(), TenantUserResult.OK));
			return change.roles();
		}
		catch (LastTenantOwnerException e) {
			record(caller, TenantUserAction.ROLE_UNASSIGN, userPublicId, null, TenantUserResult.LAST_OWNER_REFUSED);
			throw e;
		}
		catch (OwnerProtectedException e) {
			record(caller, TenantUserAction.ROLE_ASSIGN, userPublicId, null, TenantUserResult.OWNER_ONLY_REFUSED);
			throw e;
		}
	}

	// ---------------------------------------------------------------------------------------------- internals

	/**
	 * One change of a user. The OWNER-protection decision and the change run in ONE transaction that takes the target's row lock
	 * first (same lock order as {@code LastTenantOwnerGuard}: user row, then the OWNER role row inside the guard), so the owner
	 * status of the target cannot change between the check and the change (a concurrent grant waits for the lock and is then seen).
	 * The log line and the counter are written after the transaction ended, so a failed commit is never reported as OK.
	 */
	private PortalUserResponse change(TenantPrincipal caller, UUID userPublicId, TenantUserAction action, Function<UUID, User> operation) {
		try {
			User changed = inTransaction(() -> {
				User target = users.findForUpdateOrThrow(caller.tenantPublicId(), userPublicId);
				requireOwnerToTouchOwner(isOwner(caller.userId()), target);
				return operation.apply(userPublicId);
			});
			record(caller, action, userPublicId, null, TenantUserResult.OK);
			return respond(changed);
		}
		catch (LastTenantOwnerException e) {
			record(caller, action, userPublicId, null, TenantUserResult.LAST_OWNER_REFUSED);
			throw e;
		}
		catch (OwnerProtectedException e) {
			record(caller, action, userPublicId, null, TenantUserResult.OWNER_ONLY_REFUSED);
			throw e;
		}
	}

	private <T> T inTransaction(java.util.function.Supplier<T> work) {
		return transactions.execute(status -> work.get());
	}

	private boolean isOwner(Long userId) {
		return assignments.holdsTenantRole(userId, SystemRoles.TENANT_OWNER);
	}

	private void requireOwnerToTouchOwner(boolean callerIsOwner, User target) {
		if (!callerIsOwner && isOwner(target.getId())) {
			throw new OwnerProtectedException();
		}
	}

	private static boolean holdsOwnerRole(List<Role> list) {
		return list.stream().anyMatch(r -> r.publicId().equals(SystemRoles.TENANT_OWNER));
	}

	private PortalUserResponse respond(User user) {
		return PortalUserResponse.from(user, roleNames.tenantUserRoleNames(Collections.singletonList(user.getId()))
				.getOrDefault(user.getId(), List.of()));
	}

	private void record(TenantPrincipal caller, TenantUserAction action, UUID target, UUID role, TenantUserResult result) {
		KodiciaMetrics.tenantUserAction(action.name(), result.name());
		var event = result == TenantUserResult.OK ? LOG.atInfo() : LOG.atWarn();
		event.addKeyValue("tenant", caller.tenantPublicId()).addKeyValue("actor", caller.publicId()).addKeyValue("action", action)
				.addKeyValue("target", target).addKeyValue("role", role).addKeyValue("result", result)
				.log("tenant user change: tenant={} actor={} action={} target={} role={} result={} at={}", caller.tenantPublicId(),
						caller.publicId(), action, target, role, result, Instant.now());
	}
}
