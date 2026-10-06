package com.kodicia.billing.users.controller;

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

	public UserController(CreateUser createUser, GetUser getUser, ListUsers listUsers, UpdateUser updateUser,
			ActivateUser activateUser, DeactivateUser deactivateUser, BlockUser blockUser,
			UnblockUser unblockUser) {
		this.createUser = createUser;
		this.getUser = getUser;
		this.listUsers = listUsers;
		this.updateUser = updateUser;
		this.activateUser = activateUser;
		this.deactivateUser = deactivateUser;
		this.blockUser = blockUser;
		this.unblockUser = unblockUser;
	}

	@PostMapping
	@Operation(summary = "Create a user")
	public ResponseEntity<UserResponse> create(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody CreateUserRequest request) {
		User user = createUser.execute(tenantPublicId, request.email(), request.password(), request.firstName(),
				request.lastName(), request.phone(), request.profilePhotoUrl());
		UserResponse body = UserResponse.from(tenantPublicId, user);
		return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantPublicId + "/users/" + body.publicId()))
				.body(body);
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a user")
	public UserResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return UserResponse.from(tenantPublicId, getUser.execute(tenantPublicId, publicId));
	}

	@GetMapping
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
		return PageResponse.from(result,
				result.getContent().stream().map(u -> UserResponse.from(tenantPublicId, u)).toList());
	}

	@PatchMapping("/{publicId}")
	@Operation(summary = "Update a user")
	public UserResponse update(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody UpdateUserRequest request) {
		return UserResponse.from(tenantPublicId, updateUser.execute(tenantPublicId, publicId, request.firstName(),
				request.lastName(), request.phone(), request.profilePhotoUrl(), request.email()));
	}

	@PostMapping("/{publicId}/activate")
	@Operation(summary = "Activate a user")
	public UserResponse activate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return UserResponse.from(tenantPublicId, activateUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@Operation(summary = "Deactivate a user")
	public UserResponse deactivate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return UserResponse.from(tenantPublicId, deactivateUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/block")
	@Operation(summary = "Block a user")
	public UserResponse block(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return UserResponse.from(tenantPublicId, blockUser.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/unblock")
	@Operation(summary = "Unblock a user")
	public UserResponse unblock(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return UserResponse.from(tenantPublicId, unblockUser.execute(tenantPublicId, publicId));
	}
}
