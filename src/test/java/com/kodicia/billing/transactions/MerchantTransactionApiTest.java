package com.kodicia.billing.transactions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

public class MerchantTransactionApiTest extends TransactionsTestSupport {

	static final Instant T0 = Instant.parse("2026-01-10T10:00:00Z");

	private Merchant reader() {
		return merchant(ApiKeyScope.TRANSACTIONS_READ);
	}

	private ResultActions list(Merchant m, String query) throws Exception {
		return mvc.perform(get(TRANSACTIONS + query).header(KEY_HEADER, m.apiKey()));
	}

	@Test
	void getsOwnTransactionWithoutInternalIds() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "order-9", "25.50", TransactionStatus.APPROVED, T0);
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.publicId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.externalId").value("order-9")).andExpect(jsonPath("$.amount").value(25.5))
				.andExpect(jsonPath("$.currency").value("USD")).andExpect(jsonPath("$.status").value("APPROVED"))
				.andExpect(jsonPath("$.gatewayReference").value("ref-APPROVED"))
				.andExpect(jsonPath("$.gatewayCode").value(m.code())).andExpect(jsonPath("$.metadata.k").value("v"))
				.andExpect(jsonPath("$.createdAt").exists()).andExpect(jsonPath("$.checkoutSessionPublicId").exists())
				.andExpect(jsonPath("$.id").doesNotExist()).andExpect(jsonPath("$.tenantId").doesNotExist());
	}

	@Test
	void foreignOrUnknownTransactionIs404() throws Exception {
		Merchant m = reader();
		Merchant other = reader();
		Transaction t = seedTransaction(other, "o", "1.00", TransactionStatus.APPROVED, T0);
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isNotFound());
		mvc.perform(get(TRANSACTIONS + "/" + UUID.randomUUID()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isNotFound());
	}

	@Test
	void readsRequireTheReadScopeAndAKey() throws Exception {
		Merchant createOnly = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		Transaction t = seedTransaction(createOnly, "o", "1.00", TransactionStatus.APPROVED, T0);
		mvc.perform(get(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, createOnly.apiKey()))
				.andExpect(status().isForbidden());
		list(createOnly, "").andExpect(status().isForbidden());
		mvc.perform(get(TRANSACTIONS)).andExpect(status().isUnauthorized());
	}

	@Test
	void listIsTenantScopedAndSortedByCreatedAtDescByDefault() throws Exception {
		Merchant m = reader();
		Merchant other = reader();
		seedTransaction(m, "first", "1.00", TransactionStatus.APPROVED, T0);
		seedTransaction(m, "second", "2.00", TransactionStatus.PENDING, T0.plusSeconds(60));
		seedTransaction(other, "foreign", "3.00", TransactionStatus.APPROVED, T0.plusSeconds(120));
		list(m, "").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
				.andExpect(jsonPath("$.content[0].externalId").value("second"))
				.andExpect(jsonPath("$.content[1].externalId").value("first")).andExpect(jsonPath("$.page").value(0))
				.andExpect(jsonPath("$.size").value(20));
	}

	@Test
	void filtersByStatusExternalIdAndGateway() throws Exception {
		Merchant m = reader();
		var secondGateway = newGateway();
		var tg2 = enable(m.tenant(), secondGateway);
		seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, T0);
		seedTransaction(m, "b", "1.00", TransactionStatus.DECLINED, T0.plusSeconds(1));
		seedTransaction(m.tenant(), tg2, "a", "1.00", TransactionStatus.APPROVED, T0.plusSeconds(2));
		list(m, "?status=DECLINED").andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].externalId").value("b"));
		list(m, "?externalId=a").andExpect(jsonPath("$.totalElements").value(2));
		list(m, "?gatewayCode=" + secondGateway.getCode()).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].gatewayCode").value(secondGateway.getCode()));
		list(m, "?gatewayCode=" + m.code() + "&externalId=a&status=APPROVED")
				.andExpect(jsonPath("$.totalElements").value(1));
		list(m, "?gatewayCode=UNKNOWN").andExpect(jsonPath("$.totalElements").value(0));
	}

	@Test
	void createdRangeIsInclusive() throws Exception {
		Merchant m = reader();
		seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, T0);
		seedTransaction(m, "b", "1.00", TransactionStatus.APPROVED, T0.plusSeconds(60));
		seedTransaction(m, "c", "1.00", TransactionStatus.APPROVED, T0.plusSeconds(120));
		list(m, "?createdFrom=" + T0.plusSeconds(60) + "&createdTo=" + T0.plusSeconds(120))
				.andExpect(jsonPath("$.totalElements").value(2));
		list(m, "?createdFrom=" + T0 + "&createdTo=" + T0).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].externalId").value("a"));
		list(m, "?createdTo=" + T0.plusSeconds(59)).andExpect(jsonPath("$.totalElements").value(1));
	}

	@Test
	void pagingAndSortWhitelist() throws Exception {
		Merchant m = reader();
		seedTransaction(m, "a", "3.00", TransactionStatus.APPROVED, T0);
		seedTransaction(m, "b", "1.00", TransactionStatus.APPROVED, T0.plusSeconds(1));
		seedTransaction(m, "c", "2.00", TransactionStatus.APPROVED, T0.plusSeconds(2));
		list(m, "?sort=amount,asc&size=2").andExpect(jsonPath("$.content[0].externalId").value("b"))
				.andExpect(jsonPath("$.content[1].externalId").value("c")).andExpect(jsonPath("$.totalPages").value(2));
		list(m, "?sort=amount,asc&size=2&page=1").andExpect(jsonPath("$.content[0].externalId").value("a"));
		list(m, "?sort=status").andExpect(status().isOk());
		list(m, "?sort=tenantId").andExpect(status().isBadRequest());
		list(m, "?size=101").andExpect(status().isBadRequest());
		list(m, "?page=-1").andExpect(status().isBadRequest());
		list(m, "?status=BOGUS").andExpect(status().isBadRequest());
		list(m, "?createdFrom=yesterday").andExpect(status().isBadRequest());
	}

	@Test
	void transactionsCannotBeDeleted() throws Exception {
		Merchant m = reader();
		Transaction t = seedTransaction(m, "a", "1.00", TransactionStatus.APPROVED, T0);
		mvc.perform(delete(TRANSACTIONS + "/" + t.getPublicId()).header(KEY_HEADER, m.apiKey()))
				.andExpect(status().isMethodNotAllowed());
	}
}
