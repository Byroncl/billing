package com.kodicia.billing.auth;

import java.util.UUID;

/** The authenticated platform user of the current admin request (public id only). */
public record PlatformPrincipal(UUID publicId) {
}
