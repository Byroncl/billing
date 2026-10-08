package com.kodicia.billing.roles;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The PLATFORM permission a handler method needs, as a catalog code such as {@code "tenants:write"}. It is REQUIRED on
 * every handler method under an admin prefix ({@code PlatformAuthenticationFilter.PROTECTED_PREFIXES}):
 * <ul>
 * <li>{@link PermissionEnforcementFilter} answers 403 when the authenticated platform user does not hold the code, and
 * ALSO answers 403 for a handler that lacks the annotation (deny by default);</li>
 * <li>{@code AdminPermissionGuardTest} fails the build when a handler under an admin prefix has no annotation or uses a
 * code that is not in the PLATFORM catalog ({@code PermissionCatalog});</li>
 * <li>the OpenAPI document of the admin group lists the code on every operation ({@code x-required-permission}),
 * generated from this annotation.</li>
 * </ul>
 * To add an admin endpoint: annotate it with the right code (add the code to {@code PermissionCatalog.defaults()} when none
 * fits; {@code SUPER_ADMIN} receives it automatically, and so do the system roles whose rule matches).
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresPermission {

	/** A PLATFORM catalog code: {@code resource:action}, lower-case. */
	String value();
}
