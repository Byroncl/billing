package com.kodicia.billing.apikeys.controller;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.dto.ApiKeyPageRequests;
import com.kodicia.billing.apikeys.dto.ApiKeyResponse;
import com.kodicia.billing.apikeys.dto.CreateApiKeyRequest;
import com.kodicia.billing.apikeys.dto.CreatedApiKeyResponse;
import com.kodicia.billing.apikeys.dto.UpdateApiKeyRequest;
import com.kodicia.billing.apikeys.usecase.ActivateApiKey;
import com.kodicia.billing.apikeys.usecase.CreateApiKey;
import com.kodicia.billing.apikeys.usecase.DeactivateApiKey;
import com.kodicia.billing.apikeys.usecase.GetApiKey;
import com.kodicia.billing.apikeys.usecase.ListApiKeys;
import com.kodicia.billing.apikeys.usecase.RotateApiKeyPublicKey;
import com.kodicia.billing.apikeys.usecase.UpdateApiKey;
import com.kodicia.billing.shared.InvalidQueryException;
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

@Tag(name = "API keys", description = "API key pairs: the secret key (shown only once) a tenant's server uses on the Merchant API, and the "
					+ "public key its browser widget sends. Only the admin API manages them.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/api-keys")
public class ApiKeyController {

	private final CreateApiKey createApiKey;
	private final GetApiKey getApiKey;
	private final ListApiKeys listApiKeys;
	private final UpdateApiKey updateApiKey;
	private final ActivateApiKey activateApiKey;
	private final DeactivateApiKey deactivateApiKey;
	private final RotateApiKeyPublicKey rotateApiKeyPublicKey;

	public ApiKeyController(CreateApiKey createApiKey, GetApiKey getApiKey, ListApiKeys listApiKeys,
			UpdateApiKey updateApiKey, ActivateApiKey activateApiKey, DeactivateApiKey deactivateApiKey,
			RotateApiKeyPublicKey rotateApiKeyPublicKey) {
		this.rotateApiKeyPublicKey = rotateApiKeyPublicKey;
		this.createApiKey = createApiKey;
		this.getApiKey = getApiKey;
		this.listApiKeys = listApiKeys;
		this.updateApiKey = updateApiKey;
		this.activateApiKey = activateApiKey;
		this.deactivateApiKey = deactivateApiKey;
	}

	@PostMapping
	@RequiresPermission("apikeys:write")
	@Operation(summary = "Create an API key (the secret is returned only once)")
	public ResponseEntity<CreatedApiKeyResponse> create(@PathVariable UUID tenantPublicId,
			@Valid @RequestBody CreateApiKeyRequest request) {
		var created = createApiKey.execute(tenantPublicId, request.name(), request.scopes(), request.expiresAt(),
				request.allowedIps());
		CreatedApiKeyResponse body = CreatedApiKeyResponse.from(tenantPublicId, created);
		return ResponseEntity
				.created(URI.create("/api/v1/tenants/" + tenantPublicId + "/api-keys/" + body.publicId())).body(body);
	}

	@GetMapping("/{publicId}")
	@RequiresPermission("apikeys:read")
	@Operation(summary = "Get an API key")
	public ApiKeyResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, getApiKey.execute(tenantPublicId, publicId));
	}

	@GetMapping
	@RequiresPermission("apikeys:read")
	@Operation(summary = "List a tenant's API keys")
	public PageResponse<ApiKeyResponse> list(@PathVariable UUID tenantPublicId,
			@RequestParam(required = false) Boolean active, @RequestParam(required = false) String name,
			@RequestParam(required = false) String scope, @RequestParam(required = false) Boolean expired,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "" + ApiKeyPageRequests.DEFAULT_SIZE) int size,
			@RequestParam(defaultValue = ApiKeyPageRequests.DEFAULT_SORT) String sort) {
		ApiKeyScope parsedScope = parseScope(scope);
		var result = listApiKeys.execute(tenantPublicId, new ApiKeyFilter(active, name, parsedScope, expired),
				ApiKeyPageRequests.of(page, size, sort));
		return PageResponse.from(result,
				result.getContent().stream().map(k -> ApiKeyResponse.from(tenantPublicId, k)).toList());
	}

	@PatchMapping("/{publicId}")
	@RequiresPermission("apikeys:write")
	@Operation(summary = "Update an API key")
	public ApiKeyResponse update(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody UpdateApiKeyRequest request) {
		ApiKey key = updateApiKey.execute(tenantPublicId, publicId, request.name(), request.scopes(),
				request.expiresAt(), request.allowedIps());
		return ApiKeyResponse.from(tenantPublicId, key);
	}

	@PostMapping("/{publicId}/activate")
	@RequiresPermission("apikeys:write")
	@Operation(summary = "Activate an API key")
	public ApiKeyResponse activate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, activateApiKey.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@RequiresPermission("apikeys:write")
	@Operation(summary = "Deactivate an API key")
	public ApiKeyResponse deactivate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, deactivateApiKey.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/public-key")
	@RequiresPermission("apikeys:write")
	@Operation(summary = "Generate or rotate the public key of an API key",
			description = "Generates a new public (publishable) key for the API key and returns the key. A key created before "
					+ "public keys existed gets its first one. The secret and every other setting stay unchanged; the previous "
					+ "public key stops working immediately, so widget sessions that were created with this API key need the "
					+ "new public key from then on. The public key is not a secret.")
	public ApiKeyResponse rotatePublicKey(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, rotateApiKeyPublicKey.execute(tenantPublicId, publicId));
	}

	private static ApiKeyScope parseScope(String scope) {
		if (scope == null || scope.isBlank()) {
			return null;
		}
		try {
			return ApiKeyScope.fromValue(scope);
		} catch (IllegalArgumentException e) {
			throw new InvalidQueryException("scope must be one of "
					+ java.util.Arrays.stream(ApiKeyScope.values()).map(ApiKeyScope::value).toList());
		}
	}
}
