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

	/**
	 * A stored secret names a key id that is not in the keyring (a retired key still protects it). Never a 500: the same
	 * fixed 503 as a temporary outage, with no id, no value and no hint of the cause; the background paths already
	 * retry such secrets with a fixed reason.
	 */
	@ExceptionHandler(com.kodicia.billing.crypto.UnknownKeyIdException.class)
	org.springframework.http.ResponseEntity<ProblemDetail> handleUnknownKeyId(
			com.kodicia.billing.crypto.UnknownKeyIdException ex) {
		return org.springframework.http.ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.header("Retry-After", String.valueOf(DatabaseFailures.RETRY_AFTER_SECONDS))
				.body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, DatabaseFailures.DETAIL));
	}

	/** A re-encryption run is already active, or cancel was asked with none active: the state does not allow it. */
	@ExceptionHandler({ com.kodicia.billing.crypto.RotationAlreadyRunningException.class,
			com.kodicia.billing.crypto.NoActiveRotationException.class })
	ProblemDetail handleRotationState(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	/** Every stored secret is already under the active key. */
	@ExceptionHandler(com.kodicia.billing.crypto.NothingToReencryptException.class)
	ProblemDetail handleNothingToReencrypt(com.kodicia.billing.crypto.NothingToReencryptException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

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

	/** Every refresh failure is this one fixed response: the cause is never reported. */
	@ExceptionHandler(com.kodicia.billing.login.InvalidRefreshTokenException.class)
	ProblemDetail handleInvalidRefreshToken(com.kodicia.billing.login.InvalidRefreshTokenException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
				com.kodicia.billing.login.InvalidRefreshTokenException.DETAIL);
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

	/**
	 * The roles domain (T40b2), coordinator-approved table: not found (role, user) 404; an invalid role definition or an
	 * assignment that is not allowed 422; a name that is taken, a role in use, a system role and the last active SUPER_ADMIN
	 * 409. The detail is the fixed text of each exception (a constant or one of the fixed rule texts of {@code RoleService}
	 * and {@code UserRoleAdminService}): never the input, never an internal id.
	 */
	@ExceptionHandler(com.kodicia.billing.roles.domain.RoleDomainException.class)
	ProblemDetail handleRoleDomain(com.kodicia.billing.roles.domain.RoleDomainException ex) {
		HttpStatus status;
		if (ex instanceof com.kodicia.billing.roles.domain.RoleNotFoundException
				|| ex instanceof com.kodicia.billing.roles.domain.RoleUserNotFoundException) {
			status = HttpStatus.NOT_FOUND;
		}
		else if (ex instanceof com.kodicia.billing.roles.domain.InvalidRoleException
				|| ex instanceof com.kodicia.billing.roles.domain.RoleAssignmentNotAllowedException) {
			status = HttpStatus.UNPROCESSABLE_ENTITY;
		}
		else if (ex instanceof com.kodicia.billing.roles.domain.OwnerProtectedException) {
			status = HttpStatus.FORBIDDEN; // a tenant portal caller that is not an OWNER touching an OWNER
		}
		else {
			status = HttpStatus.CONFLICT; // name taken, role in use, system role, last active SUPER_ADMIN or tenant OWNER
		}
		return ProblemDetail.forStatusAndDetail(status, ex.getMessage());
	}

	@ExceptionHandler(com.kodicia.billing.auth.MissingScopeException.class)
	ProblemDetail handleMissingScope(com.kodicia.billing.auth.MissingScopeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
	}
}
