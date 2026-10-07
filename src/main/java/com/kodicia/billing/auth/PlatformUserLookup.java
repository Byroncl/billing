package com.kodicia.billing.auth;

import java.util.UUID;

/**
 * Port implemented by the platform module: whether a platform user still exists, is active and is not blocked.
 * Queried on EVERY protected request, so deactivating or blocking a user takes effect immediately even though the
 * user's tokens are still valid. When no implementation is registered every request is rejected (fail closed).
 */
public interface PlatformUserLookup {

	boolean isActiveAndNotBlocked(UUID publicId);
}
