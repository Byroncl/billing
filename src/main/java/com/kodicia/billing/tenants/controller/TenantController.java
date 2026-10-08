package com.kodicia.billing.tenants.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.tenants.dto.CreateTenantRequest;
import com.kodicia.billing.tenants.dto.TenantFilter;
import com.kodicia.billing.tenants.dto.TenantPageRequests;
import com.kodicia.billing.tenants.dto.TenantPageResponse;
import com.kodicia.billing.tenants.dto.TenantResponse;
import com.kodicia.billing.tenants.dto.UpdateTenantRequest;
import com.kodicia.billing.tenants.usecase.ActivateTenant;
import com.kodicia.billing.tenants.usecase.CreateTenant;
import com.kodicia.billing.tenants.usecase.DeactivateTenant;
import com.kodicia.billing.tenants.usecase.BlockTenant;
import com.kodicia.billing.tenants.usecase.UnblockTenant;
import com.kodicia.billing.tenants.usecase.GetTenant;
import com.kodicia.billing.tenants.usecase.ListTenants;
import com.kodicia.billing.tenants.usecase.UpdateTenant;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Tenants", description = "Tenant (merchant) accounts.")
@RestController
@RequestMapping("/api/v1/tenants")
public class TenantController {

	private final CreateTenant createTenant;
	private final GetTenant getTenant;
	private final ListTenants listTenants;
	private final UpdateTenant updateTenant;
	private final ActivateTenant activateTenant;
	private final DeactivateTenant deactivateTenant;
	private final BlockTenant blockTenant;
	private final UnblockTenant unblockTenant;

	public TenantController(CreateTenant createTenant, GetTenant getTenant, ListTenants listTenants,
			UpdateTenant updateTenant, ActivateTenant activateTenant, DeactivateTenant deactivateTenant,
			BlockTenant blockTenant, UnblockTenant unblockTenant) {
		this.createTenant = createTenant;
		this.getTenant = getTenant;
		this.listTenants = listTenants;
		this.updateTenant = updateTenant;
		this.activateTenant = activateTenant;
		this.deactivateTenant = deactivateTenant;
		this.blockTenant = blockTenant;
		this.unblockTenant = unblockTenant;
	}

	@PostMapping
	@RequiresPermission("tenants:write")
	@Operation(summary = "Create a tenant")
	public ResponseEntity<TenantResponse> create(@Valid @RequestBody CreateTenantRequest request) {
		TenantResponse body = TenantResponse.from(createTenant.execute(request.name(), request.slug(),
				request.description(), request.profilePhotoUrl(), request.email()));
		return ResponseEntity.created(URI.create("/api/v1/tenants/" + body.publicId())).body(body);
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("tenants:read")
	@Operation(summary = "Get a tenant")
	public TenantResponse get(@PathVariable UUID publicId) {
		return TenantResponse.from(getTenant.execute(publicId));
	}

	@GetMapping
	@RequiresPermission("tenants:read")
	@Operation(summary = "List tenants")
	public TenantPageResponse list(@RequestParam(required = false) Boolean active,
			@RequestParam(required = false) Boolean blocked, @RequestParam(required = false) String name,
			@RequestParam(required = false) String email, @RequestParam(required = false) String slug,
			@RequestParam(required = false) Instant createdFrom, @RequestParam(required = false) Instant createdTo,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + TenantPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = TenantPageRequests.DEFAULT_SORT) String sort) {
		var result = listTenants.execute(new TenantFilter(active, blocked, name, email, slug, createdFrom, createdTo),
				TenantPageRequests.of(page, size, sort));
		return TenantPageResponse.from(result, result.getContent().stream().map(TenantResponse::from).toList());
	}

	@PatchMapping("/{publicId}")
	@RequiresPermission("tenants:write")
	@Operation(summary = "Update a tenant")
	public TenantResponse update(@PathVariable UUID publicId, @Valid @RequestBody UpdateTenantRequest request) {
		return TenantResponse.from(updateTenant.execute(publicId, request.name(), request.description(),
				request.profilePhotoUrl(), request.email()));
	}

	@PostMapping("/{publicId}/activate")
	@RequiresPermission("tenants:write")
	@Operation(summary = "Activate a tenant")
	public TenantResponse activate(@PathVariable UUID publicId) {
		return TenantResponse.from(activateTenant.execute(publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@RequiresPermission("tenants:write")
	@Operation(summary = "Deactivate a tenant")
	public TenantResponse deactivate(@PathVariable UUID publicId) {
		return TenantResponse.from(deactivateTenant.execute(publicId));
	}

	@PostMapping("/{publicId}/block")
	@RequiresPermission("tenants:write")
	@Operation(summary = "Block a tenant")
	public TenantResponse block(@PathVariable UUID publicId) {
		return TenantResponse.from(blockTenant.execute(publicId));
	}

	@PostMapping("/{publicId}/unblock")
	@RequiresPermission("tenants:write")
	@Operation(summary = "Unblock a tenant")
	public TenantResponse unblock(@PathVariable UUID publicId) {
		return TenantResponse.from(unblockTenant.execute(publicId));
	}
}
