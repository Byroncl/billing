package com.kodicia.billing.login;

import java.util.UUID;

/** Result of a successful credential check. Public ids only; {@code tenantPublicId} is set for tenant users. */
public record AuthenticatedPrincipal(LoginKind kind, UUID subject, UUID tenantPublicId) {
}
