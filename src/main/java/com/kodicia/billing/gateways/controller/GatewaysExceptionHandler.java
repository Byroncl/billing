package com.kodicia.billing.gateways.controller;

import com.kodicia.billing.gateways.domain.DuplicateGatewayCodeException;
import com.kodicia.billing.gateways.domain.GatewayAlreadyEnabledException;
import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.GatewayNotFoundException;
import com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException;
import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.domain.NotificationUnsupportedException;
import com.kodicia.billing.gateways.domain.ReadOnlyCapabilitiesException;
import com.kodicia.billing.gateways.domain.TenantGatewayNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps gateways-module exceptions to RFC 7807 problem details (same status conventions as the global handler). */
@RestControllerAdvice
public class GatewaysExceptionHandler {

	@ExceptionHandler({ GatewayNotFoundException.class, TenantGatewayNotFoundException.class })
	ProblemDetail handleNotFound(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	/** Fixed sentences only: neither exception ever echoes the request. */
	@ExceptionHandler({ InvalidDisabledCapabilitiesException.class, ReadOnlyCapabilitiesException.class })
	ProblemDetail handleInvalidCapabilities(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	/** Fixed sentence only: the gateway does not send notifications for this tenant. */
	@ExceptionHandler(NotificationUnsupportedException.class)
	ProblemDetail handleNotificationUnsupported(NotificationUnsupportedException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

	@ExceptionHandler(InvalidGatewayCredentialsException.class)
	ProblemDetail handleInvalidCredentials(InvalidGatewayCredentialsException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	@ExceptionHandler({ DuplicateGatewayCodeException.class, GatewayAlreadyEnabledException.class,
			GatewayInactiveException.class })
	ProblemDetail handleConflict(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}
}
