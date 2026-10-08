package com.kodicia.billing.gateways.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.dto.CreateTenantGatewayRequest;
import com.kodicia.billing.gateways.dto.GatewayPageRequests;
import com.kodicia.billing.gateways.dto.ReplaceCredentialsRequest;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.gateways.dto.TenantGatewayResponse;
import com.kodicia.billing.gateways.service.NotificationUrls;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.DisableTenantGateway;
import com.kodicia.billing.gateways.usecase.EnableTenantGateway;
import com.kodicia.billing.gateways.usecase.GetTenantGateway;
import com.kodicia.billing.gateways.usecase.ListTenantGateways;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.gateways.usecase.RotateNotificationKey;
import com.kodicia.billing.shared.PageResponse;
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

/** Per-tenant gateway enablement. Credentials are write-only; there is no DELETE (disabling is a flag). */
@Tag(name = "Tenant gateways", description = "Gateways configured for a tenant, with write-only credentials.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/gateways")
public class TenantGatewayController {

	private final CreateTenantGateway createTenantGateway;
	private final GetTenantGateway getTenantGateway;
	private final ListTenantGateways listTenantGateways;
	private final ReplaceTenantGatewayCredentials replaceCredentials;
	private final EnableTenantGateway enableTenantGateway;
	private final DisableTenantGateway disableTenantGateway;
	private final RotateNotificationKey rotateNotificationKey;
	private final NotificationUrls notificationUrls;

	public TenantGatewayController(CreateTenantGateway createTenantGateway, GetTenantGateway getTenantGateway,
			ListTenantGateways listTenantGateways, ReplaceTenantGatewayCredentials replaceCredentials,
			EnableTenantGateway enableTenantGateway, DisableTenantGateway disableTenantGateway,
			RotateNotificationKey rotateNotificationKey, NotificationUrls notificationUrls) {
		this.createTenantGateway = createTenantGateway;
		this.getTenantGateway = getTenantGateway;
		this.listTenantGateways = listTenantGateways;
		this.replaceCredentials = replaceCredentials;
		this.enableTenantGateway = enableTenantGateway;
		this.disableTenantGateway = disableTenantGateway;
		this.rotateNotificationKey = rotateNotificationKey;
		this.notificationUrls = notificationUrls;
	}

	@PostMapping
	@RequiresPermission("gateways:write")
	@Operation(summary = "Configure a gateway for a tenant", description = "Enables a catalog gateway for the tenant with its "
			+ "write-only `credentials`. `disabledCapabilities` is optional: capabilities to switch OFF for this tenant (a tenant "
			+ "can only restrict what the adapter supports, never add). The response carries `effectiveCapabilities`, the "
			+ "gateway's capability document minus the disabled ones.")
	public ResponseEntity<TenantGatewayResponse> create(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody CreateTenantGatewayRequest request) {
		TenantGateway created = request.disabledCapabilities() == null
				? createTenantGateway.execute(tenantPublicId, request.gatewayPublicId(), request.credentials())
				: createTenantGateway.execute(tenantPublicId, request.gatewayPublicId(), request.credentials(),
						request.disabledCapabilities());
		TenantGatewayResponse body = view(tenantPublicId, created);
		return ResponseEntity
				.created(URI.create("/api/v1/tenants/" + tenantPublicId + "/gateways/" + body.publicId()))
				.body(body);
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("gateways:read")
	@Operation(summary = "Get a tenant gateway")
	public TenantGatewayResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return view(tenantPublicId, getTenantGateway.execute(tenantPublicId, publicId));
	}

	@GetMapping
	@RequiresPermission("gateways:read")
	@Operation(summary = "List a tenant's gateways")
	public PageResponse<TenantGatewayResponse> list(@PathVariable UUID tenantPublicId,
			@RequestParam(required = false) Boolean enabled, @RequestParam(required = false) String gatewayCode,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + GatewayPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = GatewayPageRequests.DEFAULT_SORT) String sort) {
		var result = listTenantGateways.execute(tenantPublicId, new TenantGatewayFilter(enabled, gatewayCode),
				GatewayPageRequests.tenant(page, size, sort));
		return PageResponse.from(result,
				result.getContent().stream().map(t -> view(tenantPublicId, t)).toList());
	}

	@PatchMapping("/{publicId}")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Update a tenant gateway", description = "Replaces the write-only `credentials`, sets the "
			+ "tenant's `disabledCapabilities`, or both (at least one is required). `disabledCapabilities` is the COMPLETE new "
			+ "set of capabilities switched off for the tenant (an empty array removes every restriction); each name must be "
			+ "supported by the gateway's adapter, otherwise 400. The response shows the resulting `effectiveCapabilities`.")
	public TenantGatewayResponse replaceCredentials(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody ReplaceCredentialsRequest request) {
		TenantGateway updated = request.disabledCapabilities() == null
				? replaceCredentials.execute(tenantPublicId, publicId, request.credentials())
				: replaceCredentials.execute(tenantPublicId, publicId, request.credentials(),
						request.disabledCapabilities());
		return view(tenantPublicId, updated);
	}

	@PostMapping("/{publicId}/enable")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Enable a tenant gateway")
	public TenantGatewayResponse enable(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return view(tenantPublicId, enableTenantGateway.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/notification-key")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Generate or rotate the notification key", description = "For a gateway whose provider notifies us of payments "
			+ "(its adapter declares the external notification capability): generates the random key of the public notification URL, or "
			+ "ROTATES it. The old key stops working immediately, so the new URL must be registered in the provider's portal. The response "
			+ "is the tenant gateway view with `notificationUrl`, built from the property `kodicia.public-base-url` (an `https` address, no "
			+ "default): while it is not configured the key is still generated but the URL is not shown and `notificationUrlHint` says what "
			+ "is missing. The URL is an identifier, not a secret; it is never shown by the merchant API. 422 when the gateway sends no "
			+ "notifications for this tenant (not declared by its adapter, or switched off in `disabledCapabilities`).")
	public TenantGatewayResponse rotateNotificationKey(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return view(tenantPublicId, rotateNotificationKey.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/disable")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Disable a tenant gateway")
	public TenantGatewayResponse disable(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return view(tenantPublicId, disableTenantGateway.execute(tenantPublicId, publicId));
	}

	/** The tenant gateway view with its notification URL (or the hint saying why there is none). */
	private TenantGatewayResponse view(UUID tenantPublicId, TenantGateway tenantGateway) {
		return TenantGatewayResponse.from(tenantPublicId, tenantGateway, notificationUrls.describe(tenantGateway));
	}
}
