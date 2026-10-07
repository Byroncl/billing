package com.kodicia.billing.auth;

import com.kodicia.billing.login.LoginKind;
import java.util.UUID;

/** Identity carried by a verified access token. {@code tenantPublicId} is set for tenant tokens only. */
public record VerifiedAccessToken(LoginKind kind, UUID subject, UUID tenantPublicId) {
}
