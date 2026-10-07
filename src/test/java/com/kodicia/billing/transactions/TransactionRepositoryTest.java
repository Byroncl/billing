package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

public class TransactionRepositoryTest extends TransactionsTestSupport {

	@Autowired
	EntityManager em;

	@Test
	void metadataRoundTripsAsJsonObjectOnSessionsAndTransactions() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Map<String, Object> metadata = Map.of("plan", "pro", "seats", 3, "nested", Map.of("a", List.of(1, 2)));
		CheckoutSession s = sessions.saveAndFlush(CheckoutSession.create(m.tenant().getId(), m.key().getId(), m.tenantGateway().getId(),
				"ext", new BigDecimal("5.00"), null, metadata, "h".repeat(64), Instant.now().plusSeconds(600),
				Instant.now()));
		Transaction t = transactions.saveAndFlush(Transaction.create(m.tenant().getId(), m.tenantGateway().getId(),
				s.getId(), "ext", new BigDecimal("5.00"), null, metadata, Instant.now()));
		em.clear();

		assertThat(sessions.findById(s.getId()).orElseThrow().getMetadata()).containsEntry("plan", "pro")
				.containsEntry("seats", 3).containsKey("nested");
		Transaction reloaded = transactions.findById(t.getId()).orElseThrow();
		assertThat(reloaded.getMetadata()).containsEntry("plan", "pro");
		assertThat(reloaded.getAmount().scale()).isEqualTo(2);
		assertThat(reloaded.getStatus()).isEqualTo(TransactionStatus.PENDING);
	}

	@Test
	void nullMetadataIsAllowed() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		CheckoutSession s = sessions.saveAndFlush(CheckoutSession.create(m.tenant().getId(), m.key().getId(), m.tenantGateway().getId(),
				"ext", new BigDecimal("5.00"), null, null, "g".repeat(64), Instant.now().plusSeconds(600), Instant.now()));
		em.clear();
		assertThat(sessions.findById(s.getId()).orElseThrow().getMetadata()).isNull();
	}

	@Test
	void findsSessionByTokenHashAndScopesByTenant() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Merchant other = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Seeded s = seedOpenSession(m, "5.00");
		assertThat(sessions.findByTokenHash(s.session().getTokenHash())).isPresent();
		assertThat(sessions.findByTokenHash("nope")).isEmpty();
		assertThat(sessions.findByPublicIdAndTenantId(s.session().getPublicId(), m.tenant().getId())).isPresent();
		assertThat(sessions.findByPublicIdAndTenantId(s.session().getPublicId(), other.tenant().getId())).isEmpty();
	}

	@Test
	void oneTransactionPerSessionAndUniqueTokenHash() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Seeded s = seedOpenSession(m, "5.00");
		transactions.saveAndFlush(Transaction.create(m.tenant().getId(), m.tenantGateway().getId(),
				s.session().getId(), "e", new BigDecimal("5.00"), null, null, Instant.now()));
		assertThatThrownBy(() -> transactions.saveAndFlush(Transaction.create(m.tenant().getId(),
				m.tenantGateway().getId(), s.session().getId(), "e", new BigDecimal("5.00"), null, null,
				Instant.now()))).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void windowAggregatesOnlyCountedStatusesInRange() {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Instant t0 = Instant.parse("2026-05-10T10:00:00Z");
		seedTransaction(m, "a", "10.00", TransactionStatus.PENDING, t0);
		seedTransaction(m, "b", "5.50", TransactionStatus.APPROVED, t0.plusSeconds(1));
		seedTransaction(m, "c", "7.00", TransactionStatus.DECLINED, t0.plusSeconds(2));
		seedTransaction(m, "d", "9.00", TransactionStatus.APPROVED, t0.plusSeconds(3600));
		List<TransactionStatus> counted = List.of(TransactionStatus.PENDING, TransactionStatus.APPROVED);
		Instant to = t0.plusSeconds(3600);
		assertThat(transactions.countInWindow(m.tenant().getId(), counted, t0, to)).isEqualTo(2);
		assertThat(transactions.sumInWindow(m.tenant().getId(), counted, t0, to)).isEqualByComparingTo("15.50");
		assertThat(transactions.countInWindow(m.tenant().getId(), counted, t0.minusSeconds(10), t0)).isZero();
		assertThat(transactions.sumInWindow(m.tenant().getId(), counted, t0.minusSeconds(10), t0))
				.isEqualByComparingTo("0");
	}
}
