package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The role NAMES of users for the {@code roles} field of the user resources (T40b2): one statement for any number of users
 * (a page of a list included), names sorted, users without roles absent from the map.
 */
@Service
public class RoleNameLookup {

	private final RoleAssignmentRepository assignments;

	public RoleNameLookup(RoleAssignmentRepository assignments) {
		this.assignments = assignments;
	}

	@Transactional(readOnly = true)
	public Map<Long, List<String>> platformUserRoleNames(Collection<Long> platformUserIds) {
		return assignments.platformRoleNames(platformUserIds);
	}

	@Transactional(readOnly = true)
	public Map<Long, List<String>> tenantUserRoleNames(Collection<Long> userIds) {
		return assignments.tenantRoleNames(userIds);
	}
}
