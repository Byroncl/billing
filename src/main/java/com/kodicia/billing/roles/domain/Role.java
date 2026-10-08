package com.kodicia.billing.roles.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A role. {@code tenantId} is null for global roles (every system role, and global custom roles); a tenant-owned custom
 * role has scope TENANT and its tenant's id. {@code id} is internal and never exposed; {@code publicId} is the identifier
 * for APIs.
 */
public record Role(Long id, UUID publicId, PermissionScope scope, Long tenantId, String name, String description,
		boolean system, Instant createdAt, Instant updatedAt, long version) {
}
