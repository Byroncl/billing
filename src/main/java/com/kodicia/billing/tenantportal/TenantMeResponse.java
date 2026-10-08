package com.kodicia.billing.tenantportal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * The tenant user's own profile. NEVER carries the password hash, an internal numeric id, the version or the state flags
 * (the user is live by definition, or the request would not have got here).
 */
@Schema(description = "The authenticated tenant user: its profile, its tenant, the names of its roles and the codes of the "
		+ "TENANT permissions those roles grant right now (read on every request, never cached).")
public record TenantMeResponse(
		@Schema(description = "Public id of the user.", example = "9c5b94b1-35ad-49bb-b118-8e8fc24abf80") UUID publicId,
		@Schema(example = "ana@acme.example") String email, @Schema(example = "Ana") String firstName,
		@Schema(example = "Lopez") String lastName, @Schema(nullable = true, example = "+593999999999") String phone,
		@Schema(nullable = true) String profilePhotoUrl, TenantRef tenant,
		@Schema(description = "Names of the roles the user holds, sorted. Empty when it holds none.", example = "[\"VIEWER\"]") List<String> roles,
		@Schema(description = "Codes of the active TENANT permissions the user's roles grant, sorted. Empty when it holds none.",
				example = "[\"reports:read\", \"transactions:read\"]") List<String> permissions) {

	/** The tenant of the user: public id and name only. */
	@Schema(description = "The tenant the user belongs to.")
	public record TenantRef(@Schema(description = "Public id of the tenant.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID publicId,
			@Schema(example = "Acme") String name) {
	}
}
