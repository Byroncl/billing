package com.kodicia.billing.auth;

import java.util.UUID;

/**
 * The authenticated tenant user of the current tenant portal request, set by {@link TenantAuthenticationFilter} only after the
 * token was verified AND the user and its tenant were found live (active, not blocked) in the database for this very request.
 * The public ids identify the caller towards the outside; the internal ids stay inside the application (like
 * {@link MerchantPrincipal#tenantId()}) so the existing services can be reused: {@code tenantId} is the ONLY tenant a portal
 * handler may ever read or write, and it comes from the live user row, never from the path, a query parameter or a body.
 */
public record TenantPrincipal(UUID publicId, UUID tenantPublicId, Long userId, Long tenantId) {
}
