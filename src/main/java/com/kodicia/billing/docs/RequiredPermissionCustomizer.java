package com.kodicia.billing.docs;

import com.kodicia.billing.roles.AuthenticatedOnly;
import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.models.Operation;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.web.method.HandlerMethod;

/**
 * Generates, for every operation whose handler carries {@link RequiresPermission}, the {@value #EXTENSION} extension and
 * a sentence in the description. It reads the annotation of the handler, so the documentation can never drift from what
 * the permission filters enforce and nothing about it is maintained by hand. In the tenant group a handler that carries the
 * explicit {@link AuthenticatedOnly} marker gets the extension {@value #AUTHENTICATED_ONLY} (true) and its own sentence, so
 * every operation of that group states either its permission or that none is needed.
 */
class RequiredPermissionCustomizer implements OperationCustomizer {

	static final String EXTENSION = "x-required-permission";
	static final String AUTHENTICATED_ONLY = "x-authenticated-only";
	static final String TENANT_GROUP = "tenant";

	private final boolean tenant;

	/** The admin flavour (platform users). */
	RequiredPermissionCustomizer() {
		this("admin");
	}

	RequiredPermissionCustomizer(String group) {
		this.tenant = TENANT_GROUP.equals(group);
	}

	@Override
	public Operation customize(Operation operation, HandlerMethod handlerMethod) {
		RequiresPermission required = handlerMethod.getMethodAnnotation(RequiresPermission.class);
		if (required == null) {
			if (tenant && handlerMethod.hasMethodAnnotation(AuthenticatedOnly.class)) {
				operation.addExtension(AUTHENTICATED_ONLY, true);
				append(operation, "**Authenticated only:** any authenticated tenant user may call this operation; no permission is "
						+ "needed (the user, its tenant and the token are still checked on every request).");
			}
			return operation;
		}
		operation.addExtension(EXTENSION, required.value());
		String who = tenant ? "a tenant user" : "a platform user";
		append(operation, "**Required permission:** `" + required.value() + "` (" + who + " whose roles do not grant it gets "
				+ "403 with `requiredPermission`).");
		return operation;
	}

	private static void append(Operation operation, String sentence) {
		String description = operation.getDescription();
		operation.setDescription(description == null || description.isBlank() ? sentence : description + "\n\n" + sentence);
	}
}
