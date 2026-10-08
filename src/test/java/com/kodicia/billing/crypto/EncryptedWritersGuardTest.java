package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.configurations.usecase.RotateWebhookSecret;
import com.kodicia.billing.gateways.service.TenantGatewayCredentialsColumn;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import com.kodicia.billing.configurations.service.WebhookSecretColumn;
import com.kodicia.billing.transactions.service.IdempotencyTokenColumn;
import com.kodicia.billing.transactions.service.IdempotentCheckoutSessions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Architecture guard for encrypted columns (plain JUnit, like the provider-isolation guard): every production class
 * that calls an encrypt entry point is a DECLARED writer of a registered {@link EncryptedColumn}, and every declared
 * writer really encrypts. Adding an encrypted column without registering it makes this test fail. See
 * {@link EncryptedWriterScanner} for the exact rule.
 */
class EncryptedWritersGuardTest {

	private static final Path MAIN = Path.of("src/main/java");

	/** The registered columns, built without a database (the guard only reads their declared metadata). */
	private static List<EncryptedColumn> registered() {
		return List.of(new TenantGatewayCredentialsColumn(null), new WebhookSecretColumn(null),
				new IdempotencyTokenColumn(null));
	}

	private static Map<String, String> productionSources() throws IOException {
		Map<String, String> sources = new LinkedHashMap<>();
		try (Stream<Path> all = Files.walk(MAIN)) {
			for (Path file : all.filter(p -> p.toString().endsWith(".java")).toList()) {
				sources.put(MAIN.relativize(file).toString(), Files.readString(file));
			}
		}
		return sources;
	}

	private static Set<String> declaredWriters() {
		Set<String> names = new TreeSet<>();
		for (EncryptedColumn column : registered()) {
			column.writers().forEach(w -> names.add(w.getName()));
		}
		return names;
	}

	@Test
	void everyProductionEncryptCallSiteIsADeclaredWriterAndEveryDeclaredWriterReallyEncrypts() throws IOException {
		EncryptedWriterScanner.Findings findings = EncryptedWriterScanner.compare(productionSources(), declaredWriters());

		assertThat(findings.undeclared()).as("classes that encrypt without a registered EncryptedColumn").isEmpty();
		assertThat(findings.stale()).as("declared writers that no longer call encrypt").isEmpty();
	}

	@Test
	void theScannerSeesTheWholeMainTreeAndTheKnownWriters() throws IOException {
		Map<String, String> sources = productionSources();

		assertThat(sources).hasSizeGreaterThan(100);
		assertThat(EncryptedWriterScanner.writersIn(sources)).containsExactlyInAnyOrder(
				TenantGatewayService.class.getName(), RotateWebhookSecret.class.getName(),
				IdempotentCheckoutSessions.class.getName());
	}

	@Test
	void theLiveRegistryBeansAreTheSameColumnsTheGuardChecks() {
		// Guard against forgetting to add a new column class to registered() above: the Spring registry is checked
		// against it in EncryptedColumnsRegistryTest (names), here the declared writers are pinned.
		assertThat(declaredWriters()).containsExactlyInAnyOrder(TenantGatewayService.class.getName(),
				RotateWebhookSecret.class.getName(), IdempotentCheckoutSessions.class.getName());
		assertThat(registered()).extracting(EncryptedColumn::name).containsExactlyInAnyOrder(
				"tenant_gateways.credentials_encrypted", "tenant_settings.webhook_secret_encrypted",
				"idempotency_keys.token_encrypted");
	}

	@Test
	void everyEncryptedColumnClassInTheMainTreeIsInTheGuardList() throws IOException {
		// Any production class implementing EncryptedColumn (extending JdbcEncryptedColumn) must be listed in registered().
		Set<String> columnClasses = new TreeSet<>();
		for (Map.Entry<String, String> e : productionSources().entrySet()) {
			if (e.getValue().contains("extends JdbcEncryptedColumn")) {
				columnClasses.add(Path.of(e.getKey()).getFileName().toString().replace(".java", ""));
			}
		}
		assertThat(columnClasses).containsExactlyInAnyOrderElementsOf(
				registered().stream().map(c -> c.getClass().getSimpleName()).toList());
	}
}
