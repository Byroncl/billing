package com.kodicia.billing.transactions.controller;

import com.kodicia.billing.auth.CheckoutContext;
import com.kodicia.billing.transactions.dto.CheckoutSessionPublicView;
import com.kodicia.billing.transactions.dto.PaymentResponse;
import com.kodicia.billing.transactions.service.CheckoutSessionService;
import com.kodicia.billing.transactions.usecase.GetCheckoutSession;
import com.kodicia.billing.transactions.usecase.PayCheckoutSession;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Widget API (X-Checkout-Token): the session comes from the authenticated token, never from a path or body. */
@RestController
@RequestMapping("/api/v1/checkout/session")
public class CheckoutWidgetController {

	private final GetCheckoutSession getCheckoutSession;
	private final PayCheckoutSession payCheckoutSession;

	public CheckoutWidgetController(GetCheckoutSession getCheckoutSession, PayCheckoutSession payCheckoutSession) {
		this.getCheckoutSession = getCheckoutSession;
		this.payCheckoutSession = payCheckoutSession;
	}

	@GetMapping
	public CheckoutSessionPublicView get() {
		CheckoutSessionService.View view = getCheckoutSession.forWidget(CheckoutContext.require().id());
		return CheckoutSessionPublicView.from(view.session(), view.gateway());
	}

	@PostMapping("/pay")
	public PaymentResponse pay() {
		return PaymentResponse.from(payCheckoutSession.execute(CheckoutContext.require().id()));
	}
}
