package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.dto.TransactionPageRequests;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.service.TransactionViewService;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The exact number of JDBC statements of each view, and that it does not grow with the number of tenants or rows: the admin
 * list is one data statement plus one count statement (a join and a projection, no N+1), the filtered list adds the lookup
 * of the tenant, the detail and the merchant timeline are two statements each.
 */
public class TransactionViewStatementsTest extends ViewsTestSupport {

	static final Instant T0 = Instant.parse("2026-01-10T10:00:00Z");
	static final TransactionFilter NONE = new TransactionFilter(null, null, null, null, null);

	@Autowired
	TransactionViewService views;

	private long statements(Supplier<?> call) {
		Statistics stats = statistics();
		em.flush();
		em.clear();
		stats.clear();
		call.get();
		return stats.getPrepareStatementCount();
	}

	private void addTenants(int n) {
		for (int i = 0; i < n; i++) {
			Merchant m = namedMerchant("Bulk " + i);
			seedTransaction(m, "bulk-" + i, "1.00", TransactionStatus.APPROVED, T0.plusSeconds(i));
			seedTransaction(m, "bulk-b" + i, "1.00", TransactionStatus.PENDING, T0.plusSeconds(100 + i));
		}
	}

	@Test
	void everyViewRunsAFixedNumberOfStatementsRegardlessOfTheDataSize() {
		Merchant first = namedMerchant("First");
		Merchant second = namedMerchant("Second");
		Transaction tx = seedLinked(first, "link-1", "9.00", T0);
		TimelineSeeds.approvedViaLink(events, tx, T0);
		seedTransaction(second, "s-1", "2.00", TransactionStatus.APPROVED, T0);
		UUID firstTenant = first.tenant().getPublicId();
		var page = TransactionPageRequests.of(0, 100, "createdAt,desc");

		long list = statements(() -> views.adminList(null, NONE, page));
		long filtered = statements(() -> views.adminList(firstTenant, NONE, page));
		long byEverything = statements(() -> views.adminList(firstTenant,
				new TransactionFilter(TransactionStatus.AWAITING_PAYMENT, "link-1", first.code(), T0, T0.plusSeconds(5)),
				page));
		long detail = statements(() -> views.adminDetail(tx.getPublicId()));
		long timeline = statements(() -> views.events(first.tenant().getId(), tx.getPublicId()));
		assertThat(views.adminList(null, NONE, page).getTotalElements()).isEqualTo(2);

		addTenants(18);

		assertThat(views.adminList(null, NONE, page).getTotalElements()).isEqualTo(2 + 36);
		assertThat(statements(() -> views.adminList(null, NONE, page))).as("list").isEqualTo(list);
		assertThat(statements(() -> views.adminList(firstTenant, NONE, page))).as("filtered by tenant").isEqualTo(filtered);
		assertThat(statements(() -> views.adminList(firstTenant,
				new TransactionFilter(TransactionStatus.AWAITING_PAYMENT, "link-1", first.code(), T0, T0.plusSeconds(5)),
				page))).as("every filter").isEqualTo(byEverything);
		assertThat(statements(() -> views.adminDetail(tx.getPublicId()))).as("detail").isEqualTo(detail);
		assertThat(statements(() -> views.events(first.tenant().getId(), tx.getPublicId()))).as("timeline")
				.isEqualTo(timeline);

		// The absolute numbers: data + count; plus the tenant lookup; data + timeline; transaction + timeline.
		assertThat(list).as("list = data + count").isEqualTo(2);
		assertThat(filtered).as("tenant filter = tenant lookup + data + count").isEqualTo(3);
		assertThat(byEverything).isEqualTo(3);
		assertThat(detail).as("detail = row + events").isEqualTo(2);
		assertThat(timeline).as("timeline = transaction + events").isEqualTo(2);
	}
}
