package com.kodicia.billing.platform.dto;

/** Optional, combinable (AND) listing filters. Text filters are case-insensitive "contains"; name spans first or last name. */
public record PlatformUserFilter(Boolean active, Boolean blocked, String name, String email) {
}
