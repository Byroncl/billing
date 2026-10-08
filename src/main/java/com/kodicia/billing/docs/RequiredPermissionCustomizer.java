package com.kodicia.billing.docs;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.models.Operation;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.web.method.HandlerMethod;

/**
 * Generates, for every operation whose handler carries {@link RequiresPermission}, the {@value #EXTENSION} extension and
 * a sentence in the description. It reads the annotation of the handler, so the documentation can never drift from what
 * the platform permission filter enforces and nothing about it is maintained by hand.
 */
class RequiredPermissionCustomizer implements OperationCustomizer {

	static final String EXTENSION = "x-required-permission";

	@Override
	public Operation customize(Operation operation, HandlerMethod handlerMethod) {
		RequiresPermission required = handlerMethod.getMethodAnnotation(RequiresPermission.class);
		if (required == null) {
			return operation;
		}
		operation.addExtension(EXTENSION, required.value());
		String sentence = "**Required permission:** `" + required.value() + "` (a platform user whose roles do not grant it gets "
				+ "403 with `requiredPermission`).";
		String description = operation.getDescription();
		operation.setDescription(description == null || description.isBlank() ? sentence : description + "\n\n" + sentence);
		return operation;
	}
}
