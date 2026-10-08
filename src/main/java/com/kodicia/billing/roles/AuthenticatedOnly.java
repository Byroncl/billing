package com.kodicia.billing.roles;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The explicit declaration "any AUTHENTICATED tenant user may call this handler; no permission is needed". It exists so that
 * a tenant portal handler can never be open by accident: under {@code /api/v1/tenant} every handler must carry exactly one of
 * {@link RequiresPermission} (a TENANT catalog code) or this marker, otherwise it is denied by default (403) and
 * {@code TenantPermissionGuardTest} fails the build.
 *
 * <p>Use it only for what a user may always see about itself ({@code GET /api/v1/tenant/me}). The user is still
 * authenticated and live (token, user and tenant are checked on every request by {@code TenantAuthenticationFilter}); only the
 * permission lookup is skipped. It means nothing under an admin prefix (the platform filter denies such a handler) and the
 * OpenAPI document shows it as the extension {@code x-authenticated-only} with a sentence in the description.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuthenticatedOnly {
}
