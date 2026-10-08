package com.kodicia.billing.roles.service;

import com.kodicia.billing.ops.AdminAction;
import com.kodicia.billing.ops.AdminAuditService;
import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.AuditTargetType;
import com.kodicia.billing.roles.domain.Permission;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.RoleNotFoundException;
import com.kodicia.billing.roles.domain.SystemRoleImmutableException;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the role APIs do (T40b2): list the catalog and the roles, and create, change and delete custom roles with the rules of
 * {@link RoleService}. Every change runs in ONE database transaction together with its audit row ({@code ROLE_CREATE},
 * {@code ROLE_UPDATE}, {@code ROLE_DELETE}, target type ROLE, target = the role's public id, written through
 * {@link AdminAuditService} whose {@code record} requires the transaction), so a failure after the change rolls back both and a
 * rejected request (404, 409, 422) writes nothing. A change that changes nothing is a no-op without a row. The audit row has
 * no free text: what changed (name, description, permission codes) is deliberately not stored, only that the role was
 * updated, by whom and when.
 */
@Service
public class RoleAdminService {

	private final RoleService roleService;
	private final RoleRepository roles;
	private final PermissionRepository permissions;
	private final AdminAuditService audit;

	public RoleAdminService(RoleService roleService, RoleRepository roles, PermissionRepository permissions,
			AdminAuditService audit) {
		this.roleService = roleService;
		this.roles = roles;
		this.permissions = permissions;
		this.audit = audit;
	}

	/** The catalog, optionally of one scope, ordered by scope then code. */
	@Transactional(readOnly = true)
	public List<Permission> permissions(PermissionScope scope) {
		return permissions.findAll().stream().filter(p -> scope == null || p.scope() == scope)
				.sorted(Comparator.comparing(Permission::scope).thenComparing(Permission::code)).toList();
	}

	/** Roles by scope and/or tenant (the roles a user of that tenant may hold), system roles first. */
	@Transactional(readOnly = true)
	public List<RoleView> list(PermissionScope scope, Long tenantId) {
		return views(roles.list(scope, tenantId));
	}

	@Transactional(readOnly = true)
	public RoleView get(UUID publicId) {
		Role role = roles.findByPublicId(publicId).orElseThrow(RoleNotFoundException::new);
		return views(List.of(role)).get(0);
	}

	@Transactional
	public RoleView createRole(UUID actorPublicId, PermissionScope scope, Long tenantId, String name, String description,
			Set<String> permissionCodes) {
		Long actor = audit.actorId(actorPublicId);
		Role role = roleService.createCustomRole(scope, tenantId, name, description, permissionCodes);
		audit.record(actor, AdminAction.ROLE_CREATE, AuditTargetType.ROLE, role.publicId(), AuditResult.OK);
		return views(List.of(role)).get(0);
	}

	/**
	 * Replaces the given fields of a custom role ({@code null} keeps the stored value; the permission codes are the WHOLE new
	 * set). Nothing to change means no write and no audit row.
	 */
	@Transactional
	public RoleView updateRole(UUID actorPublicId, UUID rolePublicId, String name, String description,
			Set<String> permissionCodes) {
		Long actor = audit.actorId(actorPublicId);
		Role role = roles.findByPublicId(rolePublicId).orElseThrow(RoleNotFoundException::new);
		if (role.system()) {
			throw new SystemRoleImmutableException();
		}
		Set<String> current = new LinkedHashSet<>(roles.grants(role.id()).keySet());
		boolean detailsChange = name != null && !name.trim().equals(role.name())
				|| description != null && !normalized(description).equals(normalized(role.description()));
		boolean permissionsChange = permissionCodes != null && !permissionCodes.equals(current);
		if (!detailsChange && !permissionsChange) {
			return views(List.of(role)).get(0);
		}
		String newName = name == null ? role.name() : name;
		String newDescription = description == null ? role.description() : description;
		Role updated;
		if (permissionsChange) {
			updated = roleService.updateCustomRole(rolePublicId, newName, newDescription, permissionCodes);
		}
		else {
			updated = roleService.updateCustomRoleDetails(rolePublicId, newName, newDescription);
		}
		audit.record(actor, AdminAction.ROLE_UPDATE, AuditTargetType.ROLE, rolePublicId, AuditResult.OK);
		return views(List.of(updated)).get(0);
	}

	/** Deletes an unassigned custom role; the audit row keeps the public id of the deleted role. */
	@Transactional
	public void deleteRole(UUID actorPublicId, UUID rolePublicId) {
		Long actor = audit.actorId(actorPublicId);
		roleService.deleteCustomRole(rolePublicId);
		audit.record(actor, AdminAction.ROLE_DELETE, AuditTargetType.ROLE, rolePublicId, AuditResult.OK);
	}

	private static String normalized(String text) {
		return text == null || text.isBlank() ? "" : text.trim();
	}

	/** Roles with their permission codes and tenant public ids: two statements however many roles there are. */
	private List<RoleView> views(List<Role> list) {
		Map<Long, List<String>> codes = roles.codesOf(list.stream().map(Role::id).toList());
		Map<Long, UUID> tenantIds = roles.tenantPublicIds(
				list.stream().map(Role::tenantId).filter(java.util.Objects::nonNull).distinct().toList());
		List<RoleView> views = new ArrayList<>();
		for (Role role : list) {
			views.add(new RoleView(role, role.tenantId() == null ? null : tenantIds.get(role.tenantId()),
					codes.getOrDefault(role.id(), List.of())));
		}
		return views;
	}
}
