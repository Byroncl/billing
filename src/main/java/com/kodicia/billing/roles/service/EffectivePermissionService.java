package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a user may do right now: the codes of the ACTIVE permissions granted through the user's roles (an inactive
 * catalog code is excluded). One grouped SQL statement per call whatever the number of roles or permissions, and no cache,
 * so a role change is visible on the very next call.
 */
@Service
public class EffectivePermissionService {

	private final RoleAssignmentRepository assignments;

	public EffectivePermissionService(RoleAssignmentRepository assignments) {
		this.assignments = assignments;
	}

	@Transactional(readOnly = true)
	public Set<String> effectivePermissionsOfPlatformUser(Long platformUserId) {
		return assignments.effectivePlatformPermissions(platformUserId);
	}

	/**
	 * Same set, looked up by the public id the authentication filter carries (the request has no internal id): still ONE
	 * statement, the user is joined in. Empty for an unknown user.
	 */
	@Transactional(readOnly = true)
	public Set<String> effectivePermissionsOfPlatformUserByPublicId(UUID publicId) {
		return assignments.effectivePlatformPermissionsByPublicId(publicId);
	}

	@Transactional(readOnly = true)
	public Set<String> effectivePermissionsOfTenantUser(Long userId) {
		return assignments.effectiveTenantPermissions(userId);
	}
}
