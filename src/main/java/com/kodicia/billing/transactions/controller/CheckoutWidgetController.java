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
	@Operation(summary = "Get the checkout session being paid",
			description = "What the customer-facing screen needs: amount, currency, description, gateway code and name, status, expiry "
					+ "and `features`, a few safe booleans about what the session's gateway offers this tenant (`bankSelection`, `linkPayment`, "
					+ "`directCharge`; false for a gateway that declares nothing). They are derived from the tenant's effective capabilities; "
					+ "no tenant data, limits or parameters are exposed.")
	public CheckoutSessionPublicView get() {
		CheckoutSessionService.View view = getCheckoutSession.forWidget(CheckoutContext.require().id());
		return CheckoutSessionPublicView.from(view.session(), view.gateway());
	}

	@GetMapping("/result")
	@Operation(summary = "Get the outcome of the checkout session",
			description = "Read-only outcome for the customer-facing screen after the session was paid: the session status, "
					+ "the payment status (null until paid) and when it was paid, plus `action` only for link gateways (see below). Nothing else is returned.\n\n"
					+ "**`action` (link gateways such as Payphone):** while the payment is `AWAITING_PAYMENT` (link ready) and its link has not expired the response "
					+ "carries `action` = `{type: OPEN_URL, url, expiresAt}` so the widget can reopen the payment page in a new window "
					+ "(never in an iframe); it is absent otherwise. While `AWAITING_PAYMENT`, this call also checks the payment with the provider "
					+ "server to server (at most once every 3 seconds per payment), so the outcome shows up quickly. That check is best effort: when the provider's status-query budget for the merchant's account "
					+ "is exhausted (or the provider answers that it is being asked too often) the check is skipped, there is no error and the answer is unchanged; the server verifies the payment in the background anyway.\n\n"
					+ "**`phase` and `queue` (link gateways with a rate budget, such as Payphone):** while the payment waits for its turn to create the payment link the payment status is `QUEUED`, "
					+ "`phase` is `QUEUED`, `action` is absent and `queue` = `{position, estimatedWaitSeconds}` (`position` 1 is next; the estimate is the seconds until the link is created, rounded up). "
					+ "Keep polling: once the link is created `phase` is `AWAITING_PAYMENT` and `action` appears. `phase` and `queue` are absent in every other state, so a widget that ignores them keeps working. "
					+ "A queued payment is not checked with the provider (there is no link yet).\n\n"
					+ "Unlike the other widget operations this one also accepts the token of a COMPLETED session, but only "
					+ "for a limited time after payment (30 minutes by default); afterwards it answers 410 like the rest. "
					+ "Expired and cancelled sessions answer 410.\n\n"
					+ "**Polling:** call it every 2 seconds after paying while `paymentStatus` is in flight (`PENDING`, `QUEUED` or `AWAITING_PAYMENT`), stop on a final status (`APPROVED`, `DECLINED`, `CANCELED`, `EXPIRED`, `FAILED`: `CANCELED` is a payment the customer or the provider canceled, `EXPIRED` one whose link ran out unpaid), and stop after "
					+ "about 60 seconds showing a \"processing\" message (for link gateways keep polling while `action` is present: the customer may take minutes to pay). The tenant's signed webhook is the source of "
					+ "truth for the payment, not this endpoint.")
	public CheckoutResultResponse result() {
		return getCheckoutResult.execute(CheckoutContext.require().id());
	}

	@PostMapping("/pay")
	@Operation(summary = "Pay the checkout session", description = "Pays the session. The answer is always `PENDING` (the initial status; a link gateway moves to `AWAITING_PAYMENT` once its link exists); the final result is learned afterwards "
			+ "(poll `/result`; the tenant webhook is the source of truth).\n\n"
			+ "**Link gateways (for example Payphone):** the response also carries `action` = `{type: OPEN_URL, url, expiresAt}`. "
			+ "The widget must open `url` in a NEW window or tab (the payment page cannot be shown inside an iframe) and show a "
			+ "waiting screen while it polls `/result`. If the provider cannot create the link the transaction is failed, the "
			+ "tenant webhook `transaction.failed` is sent and this operation answers 502 with `Retry-After`: the tenant creates a "
			+ "new session to retry. Server-charged gateways return no `action`.\n\n"
			+ "**Queue (gateways with a rate budget, such as Payphone):** when the provider account is at its per-minute budget the link is not created right away: "
			+ "the answer is still `PENDING` but carries `phase` = `QUEUED` and `queue` = `{position, estimatedWaitSeconds}` and no `action`; "
			+ "show \"queued, N ahead, about X seconds\" and keep polling `/result`, which shows `action` once the link is created. "
			+ "If the queue is too long (the wait would exceed the provider maximum) this operation answers 503 with a fixed message and `Retry-After`; nothing is created and the "
			+ "checkout session stays open, so the same session can be paid again after that many seconds. "
			+ "If the provider itself answers the link request with a rate limit (HTTP 429) the payment is queued the same way (`phase` = `QUEUED`, about 30 seconds, retried with a growing wait) instead of failing: "
			+ "a provider rate limit never produces the 502 above and never fails the payment by itself.")
	public PaymentResponse pay() {
		PayCheckoutSession.Result result = payCheckoutSession.execute(CheckoutContext.require().id());
		if (result.queue() != null) {
			return PaymentResponse.queued(result.transaction(), result.queue());
		}
		return PaymentResponse.from(result.transaction(), result.action());
	}
}
