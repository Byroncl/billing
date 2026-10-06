package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Partial update: every field is optional; only non-null fields are applied. Scopes, when sent, must be non-empty.
 * {@code allowedIps}: absent or null = unchanged, empty array = remove the restriction. */
public record UpdateApiKeyRequest(
		@Size(max = 100) @Pattern(regexp = ".*\\S.*", message = "must not be blank") String name,
		@Size(min = 1, message = "must contain at least one scope") Set<@jakarta.validation.constraints.NotNull ApiKeyScope> scopes,
		@Future Instant expiresAt,
		List<String> allowedIps) {
}
