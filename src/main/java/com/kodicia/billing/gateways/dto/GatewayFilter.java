package com.kodicia.billing.gateways.dto;

/** Optional, combinable (AND) catalog filters. Text filters are case-insensitive "contains". */
public record GatewayFilter(Boolean active, String code, String name) {
}
