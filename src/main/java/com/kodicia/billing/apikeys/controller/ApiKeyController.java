package com.kodicia.billing.apikeys.controller;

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

@Tag(name = "API keys", description = "Secret API keys a tenant uses on the Merchant API.")
@RestController
@RequestMapping("/api/v1/tenants/{tenantPublicId}/api-keys")
public class ApiKeyController {

	private final CreateApiKey createApiKey;
	private final GetApiKey getApiKey;
	private final ListApiKeys listApiKeys;
	private final UpdateApiKey updateApiKey;
	private final ActivateApiKey activateApiKey;
	private final DeactivateApiKey deactivateApiKey;

	public ApiKeyController(CreateApiKey createApiKey, GetApiKey getApiKey, ListApiKeys listApiKeys,
			UpdateApiKey updateApiKey, ActivateApiKey activateApiKey, DeactivateApiKey deactivateApiKey) {
		this.createApiKey = createApiKey;
		this.getApiKey = getApiKey;
		this.listApiKeys = listApiKeys;
		this.updateApiKey = updateApiKey;
		this.activateApiKey = activateApiKey;
		this.deactivateApiKey = deactivateApiKey;
	}

	@PostMapping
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
	@Operation(summary = "Get an API key")
	public ApiKeyResponse get(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, getApiKey.execute(tenantPublicId, publicId));
	}

	@GetMapping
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
	@Operation(summary = "Update an API key")
	public ApiKeyResponse update(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId,
			@Valid @RequestBody UpdateApiKeyRequest request) {
		ApiKey key = updateApiKey.execute(tenantPublicId, publicId, request.name(), request.scopes(),
				request.expiresAt(), request.allowedIps());
		return ApiKeyResponse.from(tenantPublicId, key);
	}

	@PostMapping("/{publicId}/activate")
	@Operation(summary = "Activate an API key")
	public ApiKeyResponse activate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, activateApiKey.execute(tenantPublicId, publicId));
	}

	@PostMapping("/{publicId}/deactivate")
	@Operation(summary = "Deactivate an API key")
	public ApiKeyResponse deactivate(@PathVariable UUID tenantPublicId, @PathVariable UUID publicId) {
		return ApiKeyResponse.from(tenantPublicId, deactivateApiKey.execute(tenantPublicId, publicId));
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
