package com.kodicia.billing.platform.controller;

import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.dto.ChangePlatformUserPasswordRequest;
import com.kodicia.billing.platform.dto.CreatePlatformUserRequest;
import com.kodicia.billing.platform.dto.PlatformUserFilter;
import com.kodicia.billing.platform.dto.PlatformUserPageRequests;
import com.kodicia.billing.platform.dto.PlatformUserResponse;
import com.kodicia.billing.platform.dto.UpdatePlatformUserRequest;
import com.kodicia.billing.platform.usecase.ActivatePlatformUser;
import com.kodicia.billing.platform.usecase.BlockPlatformUser;
import com.kodicia.billing.platform.usecase.ChangePlatformUserPassword;
import com.kodicia.billing.platform.usecase.CreatePlatformUser;
import com.kodicia.billing.platform.usecase.DeactivatePlatformUser;
import com.kodicia.billing.platform.usecase.GetPlatformUser;
import com.kodicia.billing.platform.usecase.ListPlatformUsers;
import com.kodicia.billing.platform.usecase.UnblockPlatformUser;
import com.kodicia.billing.platform.usecase.UpdatePlatformUser;
import com.kodicia.billing.shared.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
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

/** Kodicia staff accounts. Protected by the platform access token; every active platform user has full access. */
@Tag(name = "Platform users", description = "Kodicia staff accounts that can use the admin API.")
@RestController
@RequestMapping("/api/v1/platform-users")
public class PlatformUserController {

	private final CreatePlatformUser createUser;
	private final GetPlatformUser getUser;
	private final ListPlatformUsers listUsers;
	private final UpdatePlatformUser updateUser;
	private final ActivatePlatformUser activateUser;
	private final DeactivatePlatformUser deactivateUser;
	private final BlockPlatformUser blockUser;
	private final UnblockPlatformUser unblockUser;
	private final ChangePlatformUserPassword changePassword;

	public PlatformUserController(CreatePlatformUser createUser, GetPlatformUser getUser, ListPlatformUsers listUsers,
			UpdatePlatformUser updateUser, ActivatePlatformUser activateUser, DeactivatePlatformUser deactivateUser,
			BlockPlatformUser blockUser, UnblockPlatformUser unblockUser, ChangePlatformUserPassword changePassword) {
		this.createUser = createUser;
		this.getUser = getUser;
		this.listUsers = listUsers;
		this.updateUser = updateUser;
		this.activateUser = activateUser;
		this.deactivateUser = deactivateUser;
		this.blockUser = blockUser;
		this.unblockUser = unblockUser;
		this.changePassword = changePassword;
	}

	@PostMapping
	@Operation(summary = "Create a platform user",
			description = "The password needs at least 12 characters and at most 72 bytes. The email is stored lowercase.")
	public ResponseEntity<PlatformUserResponse> create(@Valid @RequestBody CreatePlatformUserRequest request) {
		PlatformUser user = createUser.execute(request.email(), request.password(), request.firstName(),
				request.lastName());
		PlatformUserResponse body = PlatformUserResponse.from(user);
		return ResponseEntity.created(URI.create("/api/v1/platform-users/" + body.publicId())).body(body);
	}

	@GetMapping("/{publicId}")
	@Operation(summary = "Get a platform user")
	public PlatformUserResponse get(@PathVariable UUID publicId) {
		return PlatformUserResponse.from(getUser.execute(publicId));
	}

	@GetMapping
	@Operation(summary = "List platform users")
	public PageResponse<PlatformUserResponse> list(@RequestParam(required = false) Boolean active,
			@RequestParam(required = false) Boolean blocked, @RequestParam(required = false) String name,
			@RequestParam(required = false) String email, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + PlatformUserPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = PlatformUserPageRequests.DEFAULT_SORT) String sort) {
		var result = listUsers.execute(new PlatformUserFilter(active, blocked, name, email),
				PlatformUserPageRequests.of(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(PlatformUserResponse::from).toList());
	}

	@PatchMapping("/{publicId}")
	@Operation(summary = "Update a platform user's names")
	public PlatformUserResponse update(@PathVariable UUID publicId, @Valid @RequestBody UpdatePlatformUserRequest request) {
		return PlatformUserResponse.from(updateUser.execute(publicId, request.firstName(), request.lastName()));
	}

	@PostMapping("/{publicId}/activate")
	@Operation(summary = "Activate a platform user")
	public PlatformUserResponse activate(@PathVariable UUID publicId) {
		return PlatformUserResponse.from(activateUser.execute(publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@Operation(summary = "Deactivate a platform user",
			description = "Takes effect immediately, even for tokens that have not expired. A user cannot deactivate itself (409).")
	public PlatformUserResponse deactivate(@PathVariable UUID publicId) {
		return PlatformUserResponse.from(deactivateUser.execute(PlatformContext.require().publicId(), publicId));
	}

	@PostMapping("/{publicId}/block")
	@Operation(summary = "Block a platform user",
			description = "Takes effect immediately, even for tokens that have not expired. A user cannot block itself (409).")
	public PlatformUserResponse block(@PathVariable UUID publicId) {
		return PlatformUserResponse.from(blockUser.execute(PlatformContext.require().publicId(), publicId));
	}

	@PostMapping("/{publicId}/unblock")
	@Operation(summary = "Unblock a platform user")
	public PlatformUserResponse unblock(@PathVariable UUID publicId) {
		return PlatformUserResponse.from(unblockUser.execute(publicId));
	}

	@PostMapping("/{publicId}/password")
	@Operation(summary = "Change a platform user's password",
			description = "Any platform user may reset any password; only the new password is needed. Tokens already "
					+ "issued stay valid until they expire (deactivate or block the user to cut them off at once).")
	public ResponseEntity<Void> changePassword(@PathVariable UUID publicId,
			@Valid @RequestBody ChangePlatformUserPasswordRequest request) {
		changePassword.execute(publicId, request.newPassword());
		return ResponseEntity.noContent().build();
	}
}
