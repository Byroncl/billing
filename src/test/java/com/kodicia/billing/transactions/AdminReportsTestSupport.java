package com.kodicia.billing.transactions;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.reports.service.ReportsService;
import com.kodicia.billing.reports.service.AdminReportsService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionReportRepository;
import com.kodicia.billing.transactions.service.LimitsEnforcer;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.springframework.beans.factory.annotation.Autowired;

/** Shared fixtures of the cross-tenant (admin) report tests. */
public abstract class AdminReportsTestSupport extends ReportsTestSupport {

	/** 2026-02-15 07:00 local: the current month is February and today is Feb 15 (local midnight 05:00Z). */
	static final Instant NOW = Instant.parse("2026-02-15T12:00:00Z");
	static final int RECONCILE_AFTER_MINUTES = 10;

	@Autowired
	TransactionReportRepository reportRepository;
	@Autowired
	EntityManager em;

	AdminReportsService adminService() {
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		LimitsEnforcer enforcer = new LimitsEnforcer(transactions, limits, clock);
		ReportsService reports = new ReportsService(reportRepository, limits, enforcer, clock);
		return new AdminReportsService(reports, reportRepository, tenants, RECONCILE_AFTER_MINUTES, clock);
	}

	ReportsService merchantService() {
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		return new ReportsService(reportRepository, limits, new LimitsEnforcer(transactions, limits, clock), clock);
	}

	LimitsEnforcer enforcer() {
		return new LimitsEnforcer(transactions, limits, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	Statistics statistics() {
		Statistics s = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		s.setStatisticsEnabled(true);
		return s;
	}

	/** Like {@code merchant(...)} but the tenant gets the given name (the base helper names every tenant "Acme"). */
	Merchant namedMerchant(String name) {
		Tenant tenant = tenants.saveAndFlush(
				Tenant.create(name, "t-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		ApiKeySecrets.GeneratedSecret g = new ApiKeySecrets().generate();
		ApiKey key = keys.saveAndFlush(ApiKey.create(tenant.getId(), "key", Set.of(ApiKeyScope.TRANSACTIONS_READ), null,
				g.prefix(), g.hash(), Set.of(), new ApiKeySecrets().generatePublicKey()));
		Gateway gateway = newGateway();
		return new Merchant(tenant, g.secret(), gateway, enable(tenant, gateway), key);
	}

	/** {@code n} transactions of the same status and amount at {@code at}. */
	void seedMany(Merchant m, String prefix, int n, String amount, TransactionStatus status, Instant at) {
		for (int i = 0; i < n; i++) {
			seedTransaction(m, prefix + i, amount, status, at);
		}
	}

	/** Tenants with a row in the Feb window, with distinct names, for ranking tests. */
	record Ranking(Merchant alpha, Merchant beta, Merchant gamma, Merchant delta, Merchant epsilon) {
	}

	/**
	 * <pre>
	 * Gamma: APPROVED 70.00                                   -> rank 1
	 * Alpha: APPROVED 30.00 + 20.00, DECLINED 5.00            -> approved 50.00 (tie with Beta, name order)
	 * Beta : APPROVED 50.00, FAILED 1.00, PENDING 2.00        -> approved 50.00
	 * Delta: PENDING 10.00 only                               -> approved 0.00 (last, approvalRate null)
	 * Epsilon: only outside the period                        -> excluded
	 * </pre>
	 */
	Ranking seedRanking() {
		Merchant alpha = namedMerchant("Alpha Co");
		Merchant beta = namedMerchant("Beta Co");
		Merchant gamma = namedMerchant("Gamma Co");
		Merchant delta = namedMerchant("Delta Co");
		Merchant epsilon = namedMerchant("Epsilon Co");
		Instant in = Instant.parse("2026-02-10T15:00:00Z");
		seedTransaction(gamma, "g1", "70.00", TransactionStatus.APPROVED, in);
		seedTransaction(alpha, "a1", "30.00", TransactionStatus.APPROVED, in);
		seedTransaction(alpha, "a2", "20.00", TransactionStatus.APPROVED, in);
		seedTransaction(alpha, "a3", "5.00", TransactionStatus.DECLINED, in);
		seedTransaction(beta, "b1", "50.00", TransactionStatus.APPROVED, in);
		seedTransaction(beta, "b2", "1.00", TransactionStatus.FAILED, in);
		seedTransaction(beta, "b3", "2.00", TransactionStatus.PENDING, in);
		seedTransaction(delta, "d1", "10.00", TransactionStatus.PENDING, in);
		seedTransaction(epsilon, "e1", "500.00", TransactionStatus.APPROVED, FEB_TO);
		seedTransaction(epsilon, "e2", "500.00", TransactionStatus.APPROVED, FEB_FROM.minusSeconds(1));
		return new Ranking(alpha, beta, gamma, delta, epsilon);
	}
}
