package com.kodicia.billing.users.controller;

import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.roles.service.RoleNameLookup;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.shared.PageResponse;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.dto.CreateUserRequest;
import com.kodicia.billing.users.dto.UpdateUserRequest;
import com.kodicia.billing.users.dto.UserFilter;
import com.kodicia.billing.users.dto.UserPageRequests;
import com.kodicia.billing.users.dto.UserResponse;
import com.kodicia.billing.users.usecase.ActivateUser;
import com.kodicia.billing.users.usecase.BlockUser;
import com.kodicia.billing.users.usecase.CreateUser;
import com.kodicia.billing.users.usecase.DeactivateUser;
import com.kodicia.billing.users.usecase.GetUser;
import com.kodicia.billing.users.usecase.ListUsers;
import com.kodicia.billing.users.usecase.UnblockUser;
import com.kodicia.billing.users.usecase.UpdateUser;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Users", description = "Users of a tenant.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/users")
public class UserController {

	private final CreateUser createUser;
	private final GetUser getUser;
	private final ListUsers listUsers;
	private final UpdateUser updateUser;
	private final ActivateUser activateUser;
	private final DeactivateUser deactivateUser;
	private final BlockUser blockUser;
	private final UnblockUser unblockUser;
	private final RoleNameLookup roleNames;

	public UserController(CreateUser createUser, GetUser getUser, ListUsers listUsers, UpdateUser updateUser,
			ActivateUser activateUser, DeactivateUser deactivateUser, BlockUser blockUser,
			UnblockUser unblockUser, RoleNameLookup roleNames) {
		this.roleNames = roleNames;
		this.createUser = createUser;
		this.getUser = getUser;
		this.listUsers = listUsers;
		this.updateUser = updateUser;
		this.activateUser = activateUser;
		this.deactivateUser = deactivateUser;
		this.blockUser = blockUser;
		this.unblockUser = unblockUser;
	}

	private UserResponse respond(UUID tenantPublicId, User user) {
		return respond(tenantPublicId, user, roleNames.tenantUserRoleNames(java.util.Collections.singletonList(user.getId())));
	}

	private static UserResponse respond(UUID tenantPublicId, User user, Map<Long, List<String>> names) {
		return UserResponse.from(tenantPublicId, user, names.getOrDefault(user.getId(), List.of()));
	}

	@PostMapping
	@RequiresPermission("users:write")
	@Operation(summary = "Create a user",
			description = "The optional `roleIds` are the TENANT roles to give (global roles or custom roles of this tenant): absent "
					+ "means `VIEWER`, `[]` means none; an invalid id (unknown, a PLATFORM role, another tenant's role) rejects the "
					+ "whole creation with 422 and creates nothing. The roles are assigned in the same transaction as the user.")
	public ResponseEntity<UserResponse> create(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody CreateUserRequest request) {
		User user = createUser.execute(tenantPublicId, request.email(), request.password(), request.firstName(),
				request.lastName(), request.phone(), request.profilePhotoUrl(), request.roleIds());
		UserResponse body = respond(tenantPublicId, user);
		return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantPublicId + "/users/" + body.publicId()))
				.body(body);
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("users:read")
	@Operation(summary = "Get a user")
	public UserResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return respond(tenantPublicId, getUser.execute(tenantPublicId, publicId));
	}

	@GetMapping
	@RequiresPermission("users:read")
	@Operation(summary = "List a tenant's users")
	public PageResponse<UserResponse> list(@PathVariable UUID tenantPublicId,
			@RequestParam(required = false) Boolean active, @RequestParam(required = false) Boolean blocked,
			@RequestParam(required = false) String name, @RequestParam(required = false) String email,
			@RequestParam(required = false) Instant createdFrom, @RequestParam(required = false) Instant createdTo,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + UserPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = UserPageRequests.DEFAULT_SORT) String sort) {
		var result = listUsers.execute(tenantPublicId,
				new UserFilter(active, blocked, name, email, createdFrom, createdTo),
				UserPageRequests.of(page, size, sort));
		var names = roleNames.tenantUserRoleNames(result.getContent().stream().map(User::getId).toList());
		return PageResponse.from(result,
				result.getContent().stream().map(u -> respond(tenantPublicId, u, names)).toList());
	}

	@PatchMapping("/{publicId}")
	@RequiresPermission("users:write")
	@Operation(summary = "Update a user")
	public UserResponse update(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody UpdateUserRequest request) {
		return respond(tenantPublicId, updateUser.execute(tenantPublicId, publicId, request.firstName(),
				request.lastName(), request.phone(), request.profilePhotoUrl(), request.email()));
	}

	@PostMapping("/{publicId}/activate")
	@RequiresPermission("users:write")
	@Operation(summary = "Activate a user")
	public UserResponse activate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return respond(tenantPublicId, activateUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@RequiresPermission("users:write")
	@Operation(summary = "Deactivate a user")
	public UserResponse deactivate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return respond(tenantPublicId, deactivateUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/block")
	@RequiresPermission("users:write")
	@Operation(summary = "Block a user")
	public UserResponse block(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return respond(tenantPublicId, blockUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/unblock")
	@RequiresPermission("users:write")
	@Operation(summary = "Unblock a user")
	public UserResponse unblock(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return respond(tenantPublicId, unblockUser.execute(tenantPublicId, publicId));
	}
}
