package com.kodicia.billing.transactions.controller;

import com.kodicia.billing.transactions.domain.CapabilityUnavailableException;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.CheckoutSessionNotFoundException;
import com.kodicia.billing.transactions.domain.GatewayUnavailableException;
import com.kodicia.billing.transactions.domain.IdempotencyKeyInProgressException;
import com.kodicia.billing.transactions.domain.IdempotencyKeyReusedException;
import com.kodicia.billing.transactions.domain.InvalidIdempotencyKeyException;
import com.kodicia.billing.transactions.domain.InvalidRefundAmountException;
import com.kodicia.billing.transactions.domain.RefundNotFoundException;
import com.kodicia.billing.transactions.domain.RefundRefusedException;
import com.kodicia.billing.transactions.domain.InvalidMetadataException;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException;
import com.kodicia.billing.transactions.domain.ProviderBusyException;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps transactions-module exceptions to RFC 7807 problem details. */
@RestControllerAdvice
public class TransactionsExceptionHandler {

	@ExceptionHandler({ CheckoutSessionNotFoundException.class, TransactionNotFoundException.class,
			RefundNotFoundException.class })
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

	/**
	 * An optional gateway feature the gateway does not support or the tenant disabled (see {@code CapabilityGuard}):
	 * 422 with ONE fixed sentence that names neither the provider nor the capability.
	 */
	@ExceptionHandler(CapabilityUnavailableException.class)
	ProblemDetail handleCapabilityUnavailable(CapabilityUnavailableException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

	/** A refund the state of the payment or of the gateway does not allow: 409 with the fixed sentence of the refusal. */
	@ExceptionHandler(RefundRefusedException.class)
	ProblemDetail handleRefundRefused(RefundRefusedException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	/** A refund amount that is not positive or has more than 2 decimals: 422 with a fixed sentence. */
	@ExceptionHandler(InvalidRefundAmountException.class)
	ProblemDetail handleInvalidRefundAmount(InvalidRefundAmountException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

	@ExceptionHandler(CheckoutSessionGoneException.class)
	ProblemDetail handleGone(CheckoutSessionGoneException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.GONE, ex.getMessage());
	}

	@ExceptionHandler(IdempotencyKeyInProgressException.class)
	ProblemDetail handleIdempotencyInProgress(IdempotencyKeyInProgressException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	/** The tenant lock could not be taken within its bounded wait: nothing was written, the request can be retried. */
	@ExceptionHandler(PessimisticLockingFailureException.class)
	ProblemDetail handleTenantBusy(PessimisticLockingFailureException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
				"The account is busy with another request, retry shortly");
	}

	/** The payment link could not be created: fixed text (no provider detail) and a hint to retry with a new session. */
	@ExceptionHandler(PaymentLinkUnavailableException.class)
	ResponseEntity<ProblemDetail> handleLinkUnavailable(PaymentLinkUnavailableException ex) {
		return ResponseEntity.status(HttpStatus.BAD_GATEWAY).header(HttpHeaders.RETRY_AFTER, "10")
				.contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, PaymentLinkUnavailableException.MESSAGE));
	}

	/**
	 * The link queue of the payment provider account is too long: fixed sentence, {@code Retry-After} with the wait rounded up (at
	 * most a documented maximum). Nothing was created and the checkout session is still open, so the customer can retry.
	 */
	@ExceptionHandler(ProviderBusyException.class)
	ResponseEntity<ProblemDetail> handleProviderBusy(ProviderBusyException ex) {
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
				.contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ProviderBusyException.MESSAGE));
	}

	@ExceptionHandler(IdempotencyKeyReusedException.class)
	ProblemDetail handleIdempotencyReused(IdempotencyKeyReusedException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
	}

	@ExceptionHandler({ InvalidMetadataException.class, InvalidIdempotencyKeyException.class })
	ProblemDetail handleInvalidMetadata(RuntimeException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}
}
