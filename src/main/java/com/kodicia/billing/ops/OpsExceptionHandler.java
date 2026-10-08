package com.kodicia.billing.ops;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps the admin ops exceptions to RFC 7807 problem details. */
@RestControllerAdvice(basePackageClasses = OpsExceptionHandler.class)
class OpsExceptionHandler {

	@ExceptionHandler(OutboxJobNotFoundException.class)
	ProblemDetail handleNotFound(OutboxJobNotFoundException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(OpsConflictException.class)
	ProblemDetail handleConflict(OpsConflictException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}
}
