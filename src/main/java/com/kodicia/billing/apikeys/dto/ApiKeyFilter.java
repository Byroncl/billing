package com.kodicia.billing.apikeys.dto;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;

/** Optional, combinable (AND) listing filters. {@code name} is a case-insensitive "contains"; {@code scope} matches keys carrying it. */
public record ApiKeyFilter(Boolean active, String name, ApiKeyScope scope, Boolean expired) {
}
