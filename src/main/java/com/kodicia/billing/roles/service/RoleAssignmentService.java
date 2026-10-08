package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.RoleAssignmentNotAllowedException;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.RoleUserNotFoundException;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gives and takes roles. The rules:
 * <ul>
 * <li>a platform user can only hold PLATFORM roles;</li>
 * <li>a tenant user can only hold TENANT roles that are global (system roles and global custom roles) or custom roles of
 * its OWN tenant: the tenant of the user is looked up, another tenant's role is refused;</li>
 * <li>assigning twice is a no-op (the result says whether a row was added); unassigning something not held is a no-op.</li>
 * </ul>
 * The checks live here because a database cannot express "global or my own tenant" portably (see V26); the database still
 * refuses the scope mixes by itself. The rules "the last SUPER_ADMIN cannot be demoted" and the audit rows are T40b.
 * Each assignment is one statement, so a lost race with a concurrent identical assignment is treated as already assigned.
 */
@Service
public class RoleAssignmentService {

	private final RoleRepository roles;
	private final RoleAssignmentRepository assignments;

	public RoleAssignmentService(RoleRepository roles, RoleAssignmentRepository assignments) {
		this.roles = roles;
		this.assignments = assignments;
	}

	/** True when the role was added, false when the user already held it. */
	public boolean assignPlatformRole(Long platformUserId, UUID rolePublicId) {
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		if (role.scope() != PermissionScope.PLATFORM) {
			throw new RoleAssignmentNotAllowedException("Platform users can only receive platform roles.");
		}
		if (!assignments.platformUserExists(platformUserId)) {
			throw new RoleUserNotFoundException();
		}
		try {
			return assignments.assignPlatform(platformUserId, role.id());
		}
		catch (DuplicateKeyException e) {
			return false;
		}
	}

	/** True when the user held the role and it was removed. */
	public boolean unassignPlatformRole(Long platformUserId, UUID rolePublicId) {
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		return assignments.unassignPlatform(platformUserId, role.id());
	}

	public boolean assignTenantUserRole(Long userId, UUID rolePublicId) {
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		if (role.scope() != PermissionScope.TENANT) {
			throw new RoleAssignmentNotAllowedException("Tenant users can only receive tenant roles.");
		}
		Long userTenant = assignments.tenantIdOfUser(userId).orElseThrow(RoleUserNotFoundException::new);
		if (role.tenantId() != null && !role.tenantId().equals(userTenant)) {
			throw new RoleAssignmentNotAllowedException("The role belongs to another tenant.");
		}
		try {
			return assignments.assignTenantUser(userId, role.id());
		}
		catch (DuplicateKeyException e) {
			return false;
		}
	}

	public boolean unassignTenantUserRole(Long userId, UUID rolePublicId) {
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		return assignments.unassignTenantUser(userId, role.id());
	}

	@Transactional(readOnly = true)
	public List<Role> rolesOfPlatformUser(Long platformUserId) {
		return assignments.rolesOfPlatformUser(platformUserId);
	}

	@Transactional(readOnly = true)
	public List<Role> rolesOfTenantUser(Long userId) {
		return assignments.rolesOfTenantUser(userId);
	}
}
