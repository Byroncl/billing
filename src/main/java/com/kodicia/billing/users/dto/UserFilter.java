package com.kodicia.billing.users.dto;

import java.time.Instant;

/** Optional, combinable (AND) listing filters. Text filters are case-insensitive "contains"; name spans first or last name. */
public record UserFilter(Boolean active, Boolean blocked, String name, String email, Instant createdFrom,
		Instant createdTo) {
}
