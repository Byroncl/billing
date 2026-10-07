package com.kodicia.billing.transactions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.OutboxWorker;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.payphone.FakePayphoneServer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Shared set-up for the Payphone tests: the real {@code PayphoneGatewayAdapter} is pointed (through the base-url
 * property) at a loopback fake server, so the real Payphone API is never reached. Subclasses share one Spring context.
 */
@Import(FakeLinkAdapter.Adapters.class)
public abstract class PayphoneTestSupport extends TransactionsTestSupport {

	static final String TOKEN = "tok-SUPER-SECRET-123";
	static final String STORE = "store-SECRET-456";
	static final String PAY = "/api/v1/checkout/session/pay";
	static final String RESULT = "/api/v1/checkout/session/result";
	static final FakePayphoneServer PAYPHONE = FakePayphoneServer.shared();

	@DynamicPropertySource
	static void payphoneProperties(DynamicPropertyRegistry registry) {
		registry.add("kodicia.gateways.payphone.base-url", PAYPHONE::baseUrl);
	}

	@Autowired
	OutboxWorker worker;
	@Autowired
	FakeLinkAdapter linkAdapter;

	private ListAppender<ILoggingEvent> logs;

	@BeforeEach
	void resetPayphone() {
		PAYPHONE.reset();
		linkAdapter.reset();
		logs = new ListAppender<>();
		logs.start();
		((Logger) LoggerFactory.getLogger("com.kodicia")).addAppender(logs);
	}

	@AfterEach
	void detachLogs() {
		((Logger) LoggerFactory.getLogger("com.kodicia")).detachAppender(logs);
	}

	/** Every log line formatted (with the stack trace, if any) while the test ran. */
	String capturedLogs() {
		StringBuilder sb = new StringBuilder();
		for (ILoggingEvent e : List.copyOf(logs.list)) {
			sb.append(e.getFormattedMessage()).append('\n');
			if (e.getThrowableProxy() != null) {
				sb.append(e.getThrowableProxy().getMessage()).append('\n');
			}
		}
		return sb.toString();
	}

	/** A merchant whose enabled gateway is the real PAYPHONE catalog entry with the test token and store id. */
	Merchant payphoneMerchant() {
		return merchantWithGateway("PAYPHONE", "{\"token\":\"" + TOKEN + "\",\"storeId\":\"" + STORE + "\"}");
	}

	Merchant fakeLinkMerchant() {
		return merchantWithGateway(FakeLinkAdapter.CODE, "{\"token\":\"t\",\"storeId\":\"s\"}");
	}

	private Merchant merchantWithGateway(String code, String credentialsJson) {
		Merchant base = merchant(ApiKeyScope.TRANSACTIONS_READ);
		Gateway gateway = gateways.findAll().stream().filter(g -> g.getCode().equals(code)).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create(code, code, null)));
		TenantGateway tg = tenantGateways.saveAndFlush(
				TenantGateway.create(base.tenant().getId(), gateway, cipher.encrypt(credentialsJson)));
		return new Merchant(base.tenant(), base.apiKey(), gateway, tg, base.key());
	}

	ResultActions pay(String token) throws Exception {
		return mvc.perform(post(PAY).headers(widgetHeaders(token)));
	}

	ResultActions result(String token) throws Exception {
		return mvc.perform(get(RESULT).headers(widgetHeaders(token)));
	}

	void makeJobDue(String type, Transaction t) {
		jdbc.update("update outbox_jobs set next_attempt_at = ? where type = ? and aggregate_id = ?",
				Timestamp.from(Instant.now().minusSeconds(1)), type, t.getId());
	}

	Transaction onlyTransactionOf(Merchant m) {
		return transactions.findAll().stream().filter(t -> t.getTenantId().equals(m.tenant().getId())).findFirst()
				.orElseThrow();
	}

	String jobStatus(String type, Long aggregateId) {
		List<String> s = jdbc.queryForList("select status from outbox_jobs where type = ? and aggregate_id = ?",
				String.class, type, aggregateId);
		return s.isEmpty() ? null : s.get(0);
	}

	long jobCount(String type, Long aggregateId) {
		return jdbc.queryForObject("select count(*) from outbox_jobs where type = ? and aggregate_id = ?", Long.class,
				type, aggregateId);
	}

	String statusOf(Transaction t) {
		return jdbc.queryForObject("select status from transactions where id = ?", String.class, t.getId());
	}
}
