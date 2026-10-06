package com.kodicia.billing.transactions.controller;

import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.CheckoutSessionNotFoundException;
import com.kodicia.billing.transactions.domain.GatewayUnavailableException;
import com.kodicia.billing.transactions.domain.InvalidMetadataException;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps transactions-module exceptions to RFC 7807 problem details. */
@RestControllerAdvice
public class TransactionsExceptionHandler {

	@ExceptionHandler({ CheckoutSessionNotFoundException.class, TransactionNotFoundException.class })
	ProblemDetail handleNotFound(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
	}

	@ExceptionHandler(GatewayUnavailableException.class)
	ProblemDetail handleGatewayUnavailable(GatewayUnavailableException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	@ExceptionHandler(LimitExceededException.class)
	ProblemDetail handleLimitExceeded(LimitExceededException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

	@ExceptionHandler(CheckoutSessionGoneException.class)
	ProblemDetail handleGone(CheckoutSessionGoneException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.GONE, ex.getMessage());
	}

	@ExceptionHandler(InvalidMetadataException.class)
	ProblemDetail handleInvalidMetadata(InvalidMetadataException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}
}
