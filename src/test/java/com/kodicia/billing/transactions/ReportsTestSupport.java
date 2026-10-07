package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;

/**
 * Fixture shared by the reports tests (it lives in this package because the seeding support is package-private).
 * Guayaquil is UTC-5 all year, so local midnight is 05:00Z.
 */
public abstract class ReportsTestSupport extends TransactionsTestSupport {

	/** February 2026 in Guayaquil: {@code [2026-02-01T00:00-05:00, 2026-03-01T00:00-05:00)}. */
	static final Instant FEB_FROM = Instant.parse("2026-02-01T05:00:00Z");
	static final Instant FEB_TO = Instant.parse("2026-03-01T05:00:00Z");

	/** The merchant (gateway 1 plus the enabled second gateway) and an unrelated tenant with one big approved row. */
	record Fixture(Merchant m, Gateway second, TenantGateway secondTenantGateway, Merchant other) {

		String code1() {
			return m.code();
		}

		String code2() {
			return second.getCode();
		}
	}

	/**
	 * <pre>
	 * gateway 1: APPROVED 10.00 (Feb 10 10:00 local), APPROVED 5.50 (Feb 10 11:00), DECLINED 7.00 (Feb 10 21:00 local,
	 *            02:00Z of the 11th), PENDING 3.00 (Feb 11 05:00 local)
	 * gateway 2: FAILED 2.00 (Feb 20), APPROVED 20.00 at 2026-03-01T03:30Z (Feb 28 22:30 local: still February)
	 * outside:   APPROVED 99.00 at FEB_TO (Mar 1 00:00 local), APPROVED 98.00 one second before FEB_FROM (Jan 31 local)
	 * other tenant: APPROVED 1000.00 on Feb 10
	 * </pre>
	 */
	Fixture seedFebruary() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Merchant other = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Gateway second = newGateway();
		TenantGateway tg2 = enable(m.tenant(), second);
		seedTransaction(m, "a1", "10.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
		seedTransaction(m, "a2", "5.50", TransactionStatus.APPROVED, Instant.parse("2026-02-10T16:00:00Z"));
		seedTransaction(m, "d1", "7.00", TransactionStatus.DECLINED, Instant.parse("2026-02-11T02:00:00Z"));
		seedTransaction(m, "p1", "3.00", TransactionStatus.PENDING, Instant.parse("2026-02-11T10:00:00Z"));
		seedTransaction(m.tenant(), tg2, "f1", "2.00", TransactionStatus.FAILED, Instant.parse("2026-02-20T12:00:00Z"));
		seedTransaction(m.tenant(), tg2, "a3", "20.00", TransactionStatus.APPROVED,
				Instant.parse("2026-03-01T03:30:00Z"));
		seedTransaction(m, "out1", "99.00", TransactionStatus.APPROVED, FEB_TO);
		seedTransaction(m, "out2", "98.00", TransactionStatus.APPROVED, FEB_FROM.minusSeconds(1));
		seedTransaction(other, "x1", "1000.00", TransactionStatus.APPROVED, Instant.parse("2026-02-10T15:00:00Z"));
		return new Fixture(m, second, tg2, other);
	}
}
