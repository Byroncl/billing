package com.kodicia.billing.transactions;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.transactions.domain.Refund;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Base of the refund webhook tests that need REAL commits: the delivery log is written in its own {@code REQUIRES_NEW}
 * transaction, which cannot see a refund that only exists inside an uncommitted test transaction. Not transactional itself;
 * {@link #cleanUp} removes everything the test created (merchants and their refunds, jobs, log rows, audit rows, staff users).
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
abstract class RefundWebhookCommittedSupport extends RefundTestSupport {

	static final String SECRET = "whsec_refund_committed_secret_value";
	static final String URL = "https://hooks.example.com/in/very-private-token?k=also-private";
	static final String TYPE = "REFUND_WEBHOOK";

	final List<Merchant> merchants = new ArrayList<>();
	final List<PlatformUser> users = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		jdbc.update("delete from admin_audit_log");
		jdbc.update("delete from refund_webhook_deliveries");
		jdbc.update("delete from outbox_jobs");
		List<Long> gatewayIds = new ArrayList<>();
		for (Merchant m : merchants) {
			Long tenantId = m.tenant().getId();
			gatewayIds.addAll(jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class, tenantId));
			jdbc.update("delete from refunds where tenant_id = ?", tenantId);
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_settings where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
		}
		gatewayIds.stream().distinct().forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		for (PlatformUser user : users) {
			jdbc.update("delete from platform_user_roles where platform_user_id = ?", user.getId());
			jdbc.update("delete from platform_users where id = ?", user.getId());
		}
	}

	/** A Payphone merchant with a webhook URL and secret configured. */
	Merchant configured() {
		Merchant m = payphoneMerchant();
		merchants.add(m);
		webhookSettings(m, URL, SECRET);
		return m;
	}

	/** A Payphone merchant with no webhook configuration at all. */
	Merchant unconfigured() {
		Merchant m = payphoneMerchant();
		merchants.add(m);
		return m;
	}

	/** A full refund of a fresh approved transaction; its webhook job is enqueued by the settlement when the worker runs. */
	Refund refundOf(Merchant m) {
		return refunds.create(request(m, approved(m, "25.00"), null)).refund();
	}
}
