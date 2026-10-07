package com.kodicia.billing.shared;

import com.kodicia.billing.configurations.domain.InvalidLimitsException;
import com.kodicia.billing.tenants.domain.DuplicateEmailException;
import com.kodicia.billing.tenants.domain.DuplicateSlugException;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.users.domain.DuplicateUserEmailException;
import com.kodicia.billing.users.domain.UserNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Global error mapping to RFC 7807 problem details. Extends the Spring base handler so
 * validation and malformed-request errors (400) are also rendered as ProblemDetail.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	@ExceptionHandler(TenantNotFoundException.class)
	ProblemDetail handleNotFound(TenantNotFoundException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(DuplicateSlugException.class)
	ProblemDetail handleDuplicateSlug(DuplicateSlugException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(DuplicateEmailException.class)
	ProblemDetail handleDuplicateEmail(DuplicateEmailException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(UserNotFoundException.class)
	ProblemDetail handleUserNotFound(UserNotFoundException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(DuplicateUserEmailException.class)
	ProblemDetail handleDuplicateUserEmail(DuplicateUserEmailException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.apikeys.domain.ApiKeyNotFoundException.class)
	ProblemDetail handleApiKeyNotFound(com.kodicia.billing.apikeys.domain.ApiKeyNotFoundException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(InvalidQueryException.class)
	ProblemDetail handleInvalidQuery(InvalidQueryException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	@ExceptionHandler(InvalidLimitsException.class)
	ProblemDetail handleInvalidLimits(InvalidLimitsException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.apikeys.domain.InvalidAllowedIpException.class)
	ProblemDetail handleInvalidAllowedIp(com.kodicia.billing.apikeys.domain.InvalidAllowedIpException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.configurations.domain.InvalidAllowedOriginException.class)
	ProblemDetail handleInvalidAllowedOrigin(
			com.kodicia.billing.configurations.domain.InvalidAllowedOriginException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	/** Every login failure is this one fixed response: the cause is never reported. */
	@ExceptionHandler(com.kodicia.billing.login.InvalidCredentialsException.class)
	ProblemDetail handleInvalidCredentials(com.kodicia.billing.login.InvalidCredentialsException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
				com.kodicia.billing.login.InvalidCredentialsException.DETAIL);
	}

	@ExceptionHandler(com.kodicia.billing.platform.domain.PlatformUserNotFoundException.class)
	ProblemDetail handlePlatformUserNotFound(com.kodicia.billing.platform.domain.PlatformUserNotFoundException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.platform.domain.DuplicatePlatformUserEmailException.class)
	ProblemDetail handleDuplicatePlatformUserEmail(
			com.kodicia.billing.platform.domain.DuplicatePlatformUserEmailException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.platform.domain.SelfLockoutException.class)
	ProblemDetail handleSelfLockout(com.kodicia.billing.platform.domain.SelfLockoutException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.auth.MissingScopeException.class)
	ProblemDetail handleMissingScope(com.kodicia.billing.auth.MissingScopeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
	}
}
