package com.kodicia.billing.transactions;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The queue tests that need REAL commits (no test-managed transaction): the committed rows of every merchant a test
 * created are deleted afterwards so other tests are unaffected. The gateway rate state rows go with their tenant gateway
 * (ON DELETE CASCADE).
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public abstract class QueueCommittedSupport extends QueueTestSupport {

	private final List<Merchant> merchants = new ArrayList<>();

	@BeforeEach
	void forgetMerchants() {
		merchants.clear();
	}

	@AfterEach
	void deleteCommittedRows() {
		// Several merchants of one test share the catalog gateway: it goes last, after every tenant gateway is gone.
		Set<Long> gatewayIds = new LinkedHashSet<>();
		jdbc.update("delete from outbox_jobs");
		for (Merchant m : merchants) {
			Long tenantId = m.tenant().getId();
			gatewayIds.addAll(jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class,
					tenantId));
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_limits where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
		}
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	/** A Payphone merchant whose committed rows are removed after the test. */
	Merchant committedPayphone() {
		Merchant m = payphoneMerchant();
		merchants.add(m);
		return m;
	}
}
