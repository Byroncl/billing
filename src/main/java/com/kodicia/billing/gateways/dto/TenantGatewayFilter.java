package com.kodicia.billing.gateways.dto;

/** Optional, combinable (AND) filters; gatewayCode is a case-insensitive "contains" on the catalog code. */
public record TenantGatewayFilter(Boolean enabled, String gatewayCode) {
}
