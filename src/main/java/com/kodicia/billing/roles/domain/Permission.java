package com.kodicia.billing.roles.domain;

import java.time.Instant;

/** A row of the permission catalog. {@code id} is internal and never exposed in an API. */
public record Permission(Long id, String code, PermissionScope scope, String description, boolean active,
		Instant createdAt, Instant updatedAt) {
}
