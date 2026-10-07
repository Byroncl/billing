package com.kodicia.billing.transactions.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.kodicia.billing.auth.CheckoutContext;
import com.kodicia.billing.transactions.dto.CheckoutResultResponse;
import com.kodicia.billing.transactions.dto.CheckoutSessionPublicView;
import com.kodicia.billing.transactions.dto.PaymentResponse;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
import com.kodicia.billing.transactions.usecase.GetCheckoutResult;
import com.kodicia.billing.transactions.usecase.GetCheckoutSession;
import com.kodicia.billing.transactions.usecase.PayCheckoutSession;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Widget API (X-Checkout-Token): the session comes from the authenticated token, never from a path or body. */
@Tag(name = "Checkout widget", description = "Operations the checkout widget performs with the one-time session token.")
@RestController
@RequestMapping("/api/v1/checkout/session")
public class CheckoutWidgetController {

	private final GetCheckoutSession getCheckoutSession;
	private final PayCheckoutSession payCheckoutSession;
	private final GetCheckoutResult getCheckoutResult;

	public CheckoutWidgetController(GetCheckoutSession getCheckoutSession, PayCheckoutSession payCheckoutSession,
			GetCheckoutResult getCheckoutResult) {
		this.getCheckoutSession = getCheckoutSession;
		this.payCheckoutSession = payCheckoutSession;
		this.getCheckoutResult = getCheckoutResult;
	}

	@GetMapping
	@Operation(summary = "Get the checkout session being paid")
	public CheckoutSessionPublicView get() {
		CheckoutSessionService.View view = getCheckoutSession.forWidget(CheckoutContext.require().id());
		return CheckoutSessionPublicView.from(view.session(), view.gateway());
	}

	@GetMapping("/result")
	@Operation(summary = "Get the outcome of the checkout session",
			description = "Read-only outcome for the customer-facing screen after the session was paid: the session status, "
					+ "the payment status (null until paid) and when it was paid. Nothing else is returned.\n\n"
					+ "Unlike the other widget operations this one also accepts the token of a COMPLETED session, but only "
					+ "for a limited time after payment (30 minutes by default); afterwards it answers 410 like the rest. "
					+ "Expired and cancelled sessions answer 410.\n\n"
					+ "**Polling:** call it every 2 seconds after paying while `paymentStatus` is `PENDING`, and stop after "
					+ "about 60 seconds showing a \"processing\" message. The tenant's signed webhook is the source of "
					+ "truth for the payment, not this endpoint.")
	public CheckoutResultResponse result() {
		return getCheckoutResult.execute(CheckoutContext.require().id());
	}

	@PostMapping("/pay")
	@Operation(summary = "Pay the checkout session")
	public PaymentResponse pay() {
		return PaymentResponse.from(payCheckoutSession.execute(CheckoutContext.require().id()));
	}
}
