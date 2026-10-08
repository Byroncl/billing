package com.kodicia.billing.gateways.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.gateways.dto.CreateGatewayRequest;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.dto.GatewayPageRequests;
import com.kodicia.billing.gateways.dto.GatewayResponse;
import com.kodicia.billing.gateways.dto.UpdateGatewayRequest;
import com.kodicia.billing.gateways.usecase.ActivateGateway;
import com.kodicia.billing.gateways.usecase.CreateGateway;
import com.kodicia.billing.gateways.usecase.DeactivateGateway;
import com.kodicia.billing.gateways.usecase.GetGateway;
import com.kodicia.billing.gateways.usecase.ListGateways;
import com.kodicia.billing.gateways.usecase.UpdateGateway;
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

/** Platform-level gateway catalog. There is no DELETE: deactivating is a flag. */
@Tag(name = "Gateways", description = "Payment gateways supported by the platform.")
@RestController
@RequestMapping("/api/v1/gateways")
public class GatewayController {

	private final CreateGateway createGateway;
	private final GetGateway getGateway;
	private final ListGateways listGateways;
	private final UpdateGateway updateGateway;
	private final ActivateGateway activateGateway;
	private final DeactivateGateway deactivateGateway;

	public GatewayController(CreateGateway createGateway, GetGateway getGateway, ListGateways listGateways,
			UpdateGateway updateGateway, ActivateGateway activateGateway, DeactivateGateway deactivateGateway) {
		this.createGateway = createGateway;
		this.getGateway = getGateway;
		this.listGateways = listGateways;
		this.updateGateway = updateGateway;
		this.activateGateway = activateGateway;
		this.deactivateGateway = deactivateGateway;
	}

	@PostMapping
	@RequiresPermission("gateways:write")
	@Operation(summary = "Create a gateway", description = "Creates a catalog gateway. Its `capabilities` (what the adapter can do) "
			+ "are READ-ONLY: the adapter in code is the source of truth and they are mirrored at startup, so a body that carries "
			+ "`capabilities` or `capabilitiesSyncedAt` is answered with 400. Creating the row never creates an adapter.")
	public ResponseEntity<GatewayResponse> create(@Valid @RequestBody CreateGatewayRequest request) {
		request.rejectReadOnlyFields();
		GatewayResponse body = GatewayResponse
				.from(createGateway.execute(request.code(), request.name(), request.description()));
		return ResponseEntity.created(URI.create("/api/v1/gateways/" + body.publicId())).body(body);
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("gateways:read")
	@Operation(summary = "Get a gateway")
	public GatewayResponse get(@PathVariable UUID publicId) {
		return GatewayResponse.from(getGateway.execute(publicId));
	}

	@GetMapping
	@RequiresPermission("gateways:read")
	@Operation(summary = "List gateways")
	public PageResponse<GatewayResponse> list(@RequestParam(required = false) Boolean active,
			@RequestParam(required = false) String code, @RequestParam(required = false) String name,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + GatewayPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = GatewayPageRequests.DEFAULT_SORT) String sort) {
		var result = listGateways.execute(new GatewayFilter(active, code, name),
				GatewayPageRequests.catalog(page, size, sort));
		return PageResponse.from(result, result.getContent().stream().map(GatewayResponse::from).toList());
	}

	@PatchMapping("/{publicId}")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Update a gateway", description = "Updates `name` and/or `description`. `capabilities` and "
			+ "`capabilitiesSyncedAt` are read-only (declared by the adapter in code): a body that carries either is answered with 400.")
	public GatewayResponse update(@PathVariable UUID publicId, @Valid @RequestBody UpdateGatewayRequest request) {
		request.rejectReadOnlyFields();
		return GatewayResponse.from(updateGateway.execute(publicId, request.name(), request.description()));
	}

	@PostMapping("/{publicId}/activate")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Activate a gateway")
	public GatewayResponse activate(@PathVariable UUID publicId) {
		return GatewayResponse.from(activateGateway.execute(publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@RequiresPermission("gateways:write")
	@Operation(summary = "Deactivate a gateway")
	public GatewayResponse deactivate(@PathVariable UUID publicId) {
		return GatewayResponse.from(deactivateGateway.execute(publicId));
	}
}
