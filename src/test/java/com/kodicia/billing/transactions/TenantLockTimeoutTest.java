package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** The tenant lock wait is bounded: a request that cannot get it answers 503 and writes nothing. */
@TestPropertySource(properties = "kodicia.limits.lock-timeout-ms=500")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TenantLockTimeoutTest extends TransactionsTestSupport {

	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;

	@AfterEach
	void cleanUp() {
		if (merchant == null) {
			return;
		}
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?",
				Long.class, tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_limits where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	@Test
	void aRequestThatCannotGetTheTenantLockInTimeAnswers503AndLeavesNoSession() throws Exception {
		merchant = merchant(ApiKeyScope.TRANSACTIONS_CREATE);
		setLimits(merchant, null, 10, null);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
			jdbc.queryForList("select id from tenant_limits where tenant_id = ? for update",
					merchant.tenant().getId());
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

		long started = System.nanoTime();
		MvcResult result = mvc.perform(post(SESSIONS).header(KEY_HEADER, merchant.apiKey())
				.contentType(MediaType.APPLICATION_JSON).content("{\"externalId\":\"o\",\"amount\":10.00,"
						+ "\"gatewayCode\":\"" + merchant.code() + "\"}"))
				.andReturn();
		long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
		release.countDown();
		holder.get(10, TimeUnit.SECONDS);
		pool.shutdown();

		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(result.getResponse().getContentType()).contains("problem+json");
		assertThat(elapsedMs).as("bounded wait").isLessThan(8000);
		assertThat(jdbc.queryForObject("select count(*) from checkout_sessions where tenant_id = ?", Long.class,
				merchant.tenant().getId())).isZero();
	}
}
