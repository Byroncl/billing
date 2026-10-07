package com.kodicia.billing.transactions;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

/** Shared fixtures of the transaction view tests (merchant timeline and admin transactions). */
public abstract class ViewsTestSupport extends AdminReportsTestSupport {

	static final String LINK_URL = "https://pay.example.test/secret-link-123";
	static final String CLIENT_REF = "CREF";
	static final String SECRET_METADATA = "secret-metadata-value";

	@Autowired
	TransactionEventRepository events;

	/**
	 * A PENDING-looking link transaction that really carries what must never leave the platform: a payment URL, a
	 * gateway client reference and metadata. It is AWAITING_PAYMENT after the LINK_CREATED transition.
	 */
	Transaction seedLinked(Merchant m, String externalId, String amount, Instant createdAt) {
		Seeded s = seedSession(m.tenant(), m.tenantGateway(), amount, createdAt.plus(15, ChronoUnit.MINUTES));
		Transaction t = Transaction.create(m.tenant().getId(), m.tenantGateway().getId(), s.session().getId(), externalId,
				new BigDecimal(amount), "desc", Map.of("note", SECRET_METADATA), createdAt);
		t.assignGatewayClientRef(CLIENT_REF + String.format("%06d", Math.abs(externalId.hashCode() % 1000000)));
		t.recordLink(LINK_URL, createdAt.plusSeconds(900));
		t.transitionTo(EventType.LINK_CREATED, null, Source.WIDGET, null, null, createdAt);
		return transactions.saveAndFlush(t);
	}
}
