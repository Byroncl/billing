package com.kodicia.billing.transactions;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import java.time.Instant;

/** Writes status-history rows straight through the repository (the way the recorder does) for the view tests. */
final class TimelineSeeds {

	private TimelineSeeds() {
	}

	static TransactionEvent add(TransactionEventRepository events, Transaction t, TransactionStatus from, EventType type,
			ReasonCode reason, Source source, String providerStatus, Instant at) {
		return events.save(TransactionEvent.record(t.getId(), from, type, reason, source, providerStatus, at));
	}

	static TransactionEvent created(TransactionEventRepository events, Transaction t, Instant at) {
		return events.save(TransactionEvent.created(t.getId(), Source.WIDGET, at));
	}

	/** CREATED (WIDGET) -> LINK_CREATED (WIDGET) -> APPROVED (PROVIDER_APPROVED, WORKER, provider status "3"), 10 s apart. */
	static void approvedViaLink(TransactionEventRepository events, Transaction t, Instant start) {
		created(events, t, start);
		add(events, t, TransactionStatus.PENDING, EventType.LINK_CREATED, null, Source.WIDGET, null, start.plusSeconds(10));
		add(events, t, TransactionStatus.AWAITING_PAYMENT, EventType.APPROVED, ReasonCode.PROVIDER_APPROVED, Source.WORKER,
				"3", start.plusSeconds(20));
	}
}
