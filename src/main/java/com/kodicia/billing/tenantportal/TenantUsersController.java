package com.kodicia.billing.tenantportal;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.roles.dto.ReplaceRolesRequest;
import com.kodicia.billing.roles.dto.RoleRef;
import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.users.dto.UpdateUserRequest;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.dto.UserPageRequests;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant portal: the users of the caller's own tenant and their roles. Same use cases as the staff API; the tenant is always the
 * caller's (there is no tenant parameter anywhere and another tenant's user is a 404). The last ACTIVE OWNER of the tenant cannot
 * lose the role, be deactivated or be blocked (409); only an OWNER can change an OWNER or give or remove the OWNER role (403).
 * See {@link TenantUserManagement}.
 */
@Tag(name = "Users", description = "Manage the users of the tenant and their roles.")
@RestController
@RequestMapping("/api/v1/tenant/users")
public class TenantUsersController {

	private static final String OWNER_RULES = " The last ACTIVE (active and not blocked) OWNER of the tenant is refused with 409; "
			+ "an operation on an OWNER by a caller that is not an OWNER is refused with 403. Every change and every refused "
			+ "attempt is logged and counted (there is no audit row for a tenant actor yet).";

	private final TenantUserManagement management;

	public TenantUsersController(TenantUserManagement management) {
		this.management = management;
	}

	@RequiresPermission("users:read")
	@GetMapping
	@Operation(summary = "List the users of the tenant", description = "Paginated, only the caller's own tenant. Filters combine with "
			+ "AND; `createdFrom` and `createdTo` are ISO-8601 instants. Sort by firstName, lastName, email, createdAt or updatedAt.")
	public PageResponse<PortalUserResponse> list(@RequestParam(required = false) Boolean active,
			@RequestParam(required = false) Boolean blocked, @RequestParam(required = false) String name,
			@RequestParam(required = false) String email, @RequestParam(required = false) Instant createdFrom,
			@RequestParam(required = false) Instant createdTo, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + UserPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = UserPageRequests.DEFAULT_SORT) String sort) {
		return management.list(TenantContext.require(), new UserFilter(active, blocked, name, email, createdFrom, createdTo), page,
				size, sort);
	}

	@RequiresPermission("users:read")
	@GetMapping("/{publicId}")
	@Operation(summary = "Get a user of the tenant", description = "Another tenant's user is a 404, exactly like a missing one.")
	public PortalUserResponse get(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.get(TenantContext.require(), publicId);
	}

	@RequiresPermission("users:write")
	@PostMapping
	@Operation(summary = "Create a user", description = "The user belongs to the caller's tenant, is active and gets the default "
			+ "role `VIEWER`. Give it other roles with `PUT /api/v1/tenant/users/{publicId}/roles` (needs `roles:write`). The "
			+ "e-mail must be unique across the platform (409 otherwise).")
	public ResponseEntity<PortalUserResponse> create(@Valid @RequestBody CreatePortalUserRequest request) {
		PortalUserResponse created = management.create(TenantContext.require(), request);
		return ResponseEntity.created(URI.create("/api/v1/tenant/users/" + created.publicId())).body(created);
	}

	@RequiresPermission("users:write")
	@PatchMapping("/{publicId}")
	@Operation(summary = "Update a user", description = "Partial update: only the given fields change." + OWNER_RULES)
	public PortalUserResponse update(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId,
			@Valid @RequestBody UpdateUserRequest request) {
		return management.update(TenantContext.require(), publicId, request.firstName(), request.lastName(), request.phone(),
				request.profilePhotoUrl(), request.email());
	}

	@RequiresPermission("users:write")
	@PostMapping("/{publicId}/activate")
	@Operation(summary = "Activate a user", description = "Idempotent." + OWNER_RULES)
	public PortalUserResponse activate(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.activate(TenantContext.require(), publicId);
	}

	@RequiresPermission("users:write")
	@PostMapping("/{publicId}/deactivate")
	@Operation(summary = "Deactivate a user", description = "Idempotent. The user's tokens stop working on their next request."
			+ OWNER_RULES)
	public PortalUserResponse deactivate(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.deactivate(TenantContext.require(), publicId);
	}

	@RequiresPermission("users:write")
	@PostMapping("/{publicId}/block")
	@Operation(summary = "Block a user", description = "Idempotent. The user's tokens stop working on their next request."
			+ OWNER_RULES)
	public PortalUserResponse block(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.block(TenantContext.require(), publicId);
	}

	@RequiresPermission("users:write")
	@PostMapping("/{publicId}/unblock")
	@Operation(summary = "Unblock a user", description = "Idempotent." + OWNER_RULES)
	public PortalUserResponse unblock(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.unblock(TenantContext.require(), publicId);
	}

	@RequiresPermission("users:read")
	@GetMapping("/{publicId}/roles")
	@Operation(summary = "List the roles of a user", description = "The roles the user holds now. Another tenant's user is a 404.")
	public List<RoleRef> roles(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId) {
		return management.rolesOf(TenantContext.require(), publicId).stream().map(RoleRef::from).toList();
	}

	@RequiresPermission("roles:write")
	@PutMapping("/{publicId}/roles")
	@Operation(summary = "Replace the roles of a user", description = "The body is the WHOLE set of roles the user must hold "
			+ "afterwards: missing ones are removed, new ones added; the same set is a no-op. Only TENANT roles that are global (the "
			+ "system roles) or owned by the caller's tenant are allowed: a PLATFORM role or another tenant's role is a 422, an "
			+ "unknown role a 404. Needs `roles:write`, which a system `ADMIN` does not hold." + OWNER_RULES)
	public List<RoleRef> replaceRoles(@Parameter(description = "Public id of the user.") @PathVariable UUID publicId,
			@Valid @RequestBody ReplaceRolesRequest request) {
		return management.replaceRoles(TenantContext.require(), publicId, request.roleIds()).stream().map(RoleRef::from).toList();
	}
}
