package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public record CreateApiKeyRequest(
		@NotBlank @Size(max = 100) String name,
		@NotEmpty Set<@NotNull ApiKeyScope> scopes,
		@Future Instant expiresAt,
		List<String> allowedIps) {
}
