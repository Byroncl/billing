package com.kodicia.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The lock order argument of the gateway rate state row, checked on the sources (plain JUnit): the pay takes the TENANT lock
 * first and the rate state row second; every other path (the status-query budget, the 429 rescheduling) takes ONLY the row, and
 * nothing that takes the row ever touches the tenant lock. A cycle between the two is therefore impossible: a thread holding the
 * row never waits for the tenant lock.
 */
public class LockOrderArchitectureTest {

	private static final Path MAIN = Path.of("src/main/java");
	private static final String SERVICE = "com/kodicia/billing/transactions/service/";

	private static String code(String relative) throws IOException {
		return ProviderIsolationArchitectureTest.stripComments(Files.readString(MAIN.resolve(relative)));
	}

	private static List<Path> sources() throws IOException {
		try (Stream<Path> all = Files.walk(MAIN)) {
			return all.filter(p -> p.toString().endsWith(".java")).toList();
		}
	}

	private static String name(Path p) {
		return MAIN.relativize(p).toString().replace('\\', '/');
	}

	@Test
	void noCodeThatTakesTheRateStateRowTouchesTheTenantLock() throws IOException {
		List<String> takers = new ArrayList<>();
		for (Path file : sources()) {
			String code = ProviderIsolationArchitectureTest.stripComments(Files.readString(file));
			if (code.contains("GatewayRateStateLock") && !name(file).endsWith("GatewayRateStateLock.java")) {
				takers.add(name(file));
				assertThat(code).as(name(file) + " takes the rate state row and must not take the tenant lock")
						.doesNotContain("TenantLimitLock").doesNotContain("tenantLock");
			}
		}
		assertThat(takers).as("the only classes that take the row").containsExactlyInAnyOrder(SERVICE + "LinkQueue.java",
				SERVICE + "StatusBudget.java");
	}

	@Test
	void thePayTakesTheTenantLockBeforeItReservesTheSlot() throws IOException {
		String pay = code(SERVICE + "PaymentService.java");

		int tenant = pay.indexOf("tenantLock.acquire");
		int row = pay.indexOf("queue.reserve");
		assertThat(tenant).isPositive();
		assertThat(row).as("the slot (the row) is reserved after the tenant lock").isGreaterThan(tenant);
	}

	@Test
	void theStatusQueryPathsRunNoDatabaseTransactionOfTheirOwnAroundTheBudgetOrTheProviderCall() throws IOException {
		for (String file : List.of("LinkPaymentVerifier.java", "PaymentVerifyJobHandler.java", "LinkInitiationJobHandler.java",
				"LinkInitiator.java")) {
			assertThat(code(SERVICE + file)).as(file + " is not transactional: the row lock is never held while the provider is called")
					.doesNotContain("@Transactional");
		}
		assertThat(code("com/kodicia/billing/transactions/usecase/GetCheckoutResult.java")).doesNotContain("@Transactional");
	}
}
