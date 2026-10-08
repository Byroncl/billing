package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.service.GatewayCapabilitiesSync;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The startup mirror of the adapters' capability documents into {@code gateways.capabilities}: semantic comparison
 * (key order and number types never cause a write), idempotence, and the promises never to create or delete catalog
 * rows and never to publish something for a gateway without an adapter.
 */
@Import({ BankPayProvider.Config.class, AcmePayProvider.Config.class })
@ExtendWith(OutputCaptureExtension.class)
public class GatewayCapabilitiesSyncTest extends TransactionsTestSupport {

	@Autowired
	GatewayCapabilitiesSync sync;
	@Autowired
	PaymentGatewayRegistry registry;
	@Autowired
	ApplicationContext context;
	@PersistenceContext
	EntityManager em;

	private Gateway row(String code) {
		return gateways.findAll().stream().filter(g -> g.getCode().equals(code)).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create(code, code, null)));
	}

	private GatewayCapabilities declared(String code) {
		return registry.find(code).orElseThrow().capabilities();
	}

	private static long lines(CapturedOutput output, String... fragments) {
		return output.getAll().lines().filter(line -> {
			for (String fragment : fragments) {
				if (!line.contains(fragment)) {
					return false;
				}
			}
			return true;
		}).count();
	}

	private void flushAndForget() {
		em.flush();
		em.clear();
	}

	private Gateway reload(Gateway g) {
		return gateways.findById(g.getId()).orElseThrow();
	}

	@Test
	void theSyncRunsAtStartupAsAnApplicationRunner() {
		assertThat(context.getBeansOfType(ApplicationRunner.class).values()).contains((ApplicationRunner) sync);
	}

	@Test
	void writesTheAdaptersDocumentIntoTheSeededCatalogRow() {
		Gateway payphone = row("PAYPHONE");
		assertThat(payphone.capabilities()).isEmpty();
		assertThat(payphone.getCapabilitiesSyncedAt()).isNull();
		Instant before = Instant.now().minusSeconds(1);

		GatewayCapabilitiesSync.Result result = sync.sync();
		flushAndForget();

		Gateway stored = reload(payphone);
		assertThat(result.written()).isGreaterThanOrEqualTo(1);
		assertThat(stored.capabilities()).contains(declared("PAYPHONE"));
		assertThat(stored.getCapabilitiesSyncedAt()).isAfter(before);
		assertThat(stored.capabilities().orElseThrow().supports(Capability.LINK_PAYMENT)).isTrue();
		// T35a: Payphone declares its same-day reversal; what it does not do (bank catalog) is still absent.
		assertThat(stored.capabilities().orElseThrow().supports(Capability.REVERSAL)).isTrue();
		assertThat(stored.capabilities().orElseThrow().supports(Capability.BANK_CATALOG)).isFalse();
	}

	@Test
	void aSecondRunWritesNothing() {
		Gateway payphone = row("PAYPHONE");
		Gateway bank = row(BankPayProvider.CODE);
		sync.sync();
		flushAndForget();
		Long payphoneVersion = reload(payphone).getVersion();
		Long bankVersion = reload(bank).getVersion();
		Instant payphoneSyncedAt = reload(payphone).getCapabilitiesSyncedAt();
		flushAndForget();

		GatewayCapabilitiesSync.Result second = sync.sync();
		flushAndForget();

		assertThat(second.written()).isZero();
		assertThat(second.unchanged()).isGreaterThanOrEqualTo(2);
		assertThat(reload(payphone).getVersion()).isEqualTo(payphoneVersion);
		assertThat(reload(bank).getVersion()).isEqualTo(bankVersion);
		assertThat(reload(payphone).getCapabilitiesSyncedAt()).isEqualTo(payphoneSyncedAt);
	}

	@Test
	void aStoredDocumentThatDiffersOnlyInKeyOrderAndNumberTypesIsLeftAlone() {
		Gateway payphone = row("PAYPHONE");
		GatewayCapabilities mine = declared("PAYPHONE");
		// The same document written by "another version": reversed key order, Double/BigDecimal/Long numbers.
		Map<String, Object> link = new LinkedHashMap<>();
		link.put("ttlHoursMax", 24.0d);
		link.put("ttlHoursMin", new BigDecimal("1.0"));
		link.put("linksPerMinute", mine.intParameter(Capability.LINK_PAYMENT, "linksPerMinute").orElseThrow() + 0L);
		Map<String, Object> status = new LinkedHashMap<>();
		status.put("maxPerMinute", mine.intParameter(Capability.STATUS_QUERY, "maxPerMinute").orElseThrow() + 0.0d);
		// T29: Payphone also declares the external notification (reversed key order here too).
		Map<String, Object> notification = new LinkedHashMap<>();
		notification.put("pathSuffix", "NotificacionPago");
		notification.put("approvalsOnly", true);
		// T35a: and the same-day reversal (reversed key order again).
		Map<String, Object> reversal = new LinkedHashMap<>();
		reversal.put("zone", "America/Guayaquil");
		reversal.put("sameDayOnly", true);
		reversal.put("partial", false);
		reversal.put("cutoffLocalTime", "20:00");
		Map<String, Object> supported = new LinkedHashMap<>();
		supported.put("REVERSAL", reversal);
		supported.put("EXTERNAL_NOTIFICATION", notification);
		supported.put("STATUS_QUERY", status);
		supported.put("LINK_PAYMENT", link);
		Map<String, Object> variant = new LinkedHashMap<>();
		variant.put("maxAmount", null);
		variant.put("minAmount", 0.010d);
		variant.put("currencies", List.of("USD"));
		variant.put("supported", supported);
		variant.put("version", 1);
		ReflectionTestUtils.setField(payphone, "capabilities", variant);
		ReflectionTestUtils.setField(payphone, "capabilitiesSyncedAt", Instant.parse("2026-01-01T00:00:00Z"));
		gateways.saveAndFlush(payphone);
		flushAndForget();
		Long version = reload(payphone).getVersion();
		flushAndForget();

		sync.sync();
		flushAndForget();

		Gateway after = reload(payphone);
		assertThat(after.getVersion()).as("no write happened").isEqualTo(version);
		assertThat(after.getCapabilitiesSyncedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
		assertThat(after.capabilities()).contains(mine);
	}

	@Test
	void aRealDifferenceIsRewrittenOnceAndLoggedOnce(CapturedOutput output) {
		Gateway payphone = row("PAYPHONE");
		GatewayCapabilities stale = GatewayCapabilities.builder().currencies("USD")
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 3)).support(Capability.REVERSAL).build();
		payphone.replaceCapabilities(stale, Instant.parse("2026-01-01T00:00:00Z"));
		gateways.saveAndFlush(payphone);
		flushAndForget();
		long before = lines(output, "Capability mirror updated", "PAYPHONE");

		sync.sync();
		flushAndForget();
		GatewayCapabilitiesSync.Result again = sync.sync();

		assertThat(reload(payphone).capabilities()).contains(declared("PAYPHONE"));
		assertThat(reload(payphone).getCapabilitiesSyncedAt()).isAfter(Instant.parse("2026-01-02T00:00:00Z"));
		assertThat(again.written()).isZero();
		assertThat(lines(output, "Capability mirror updated", "PAYPHONE") - before).isEqualTo(1);
	}

	@Test
	void neverCreatesOrDeletesCatalogGatewaysAndNamesAnAdapterWithoutRowOnce(CapturedOutput output) {
		row("PAYPHONE");
		long rows = gateways.count();
		long before = lines(output, "ACMEPAY", "no catalog gateway");

		GatewayCapabilitiesSync.Result result = sync.sync();
		flushAndForget();

		assertThat(gateways.count()).isEqualTo(rows);
		assertThat(gateways.existsByCode(AcmePayProvider.CODE)).isFalse();
		assertThat(result.notInCatalog()).contains(AcmePayProvider.CODE, BankPayProvider.CODE)
				.doesNotContain("PAYPHONE");
		assertThat(lines(output, "ACMEPAY", "no catalog gateway") - before).isEqualTo(1);
	}

	@Test
	void aCatalogGatewayWithoutAnAdapterKeepsNullCapabilities() {
		Gateway orphan = row("NOADAPTER" + UUID.randomUUID().toString().substring(0, 6).replace("-", "").toUpperCase());
		flushAndForget();
		Long version = reload(orphan).getVersion();
		flushAndForget();

		sync.sync();
		flushAndForget();

		Gateway after = reload(orphan);
		assertThat(after.capabilities()).isEmpty();
		assertThat(after.getCapabilitiesSyncedAt()).isNull();
		assertThat(after.getVersion()).isEqualTo(version);
	}

	@Test
	void aStaleDocumentOfAGatewayWhoseAdapterIsGoneIsCleared(CapturedOutput output) {
		Gateway orphan = row("GONE" + UUID.randomUUID().toString().substring(0, 6).replace("-", "").toUpperCase());
		orphan.replaceCapabilities(GatewayCapabilities.builder().currencies("USD").support(Capability.REVERSAL).build(),
				Instant.parse("2026-01-01T00:00:00Z"));
		gateways.saveAndFlush(orphan);
		flushAndForget();

		GatewayCapabilitiesSync.Result result = sync.sync();
		flushAndForget();

		assertThat(result.cleared()).isGreaterThanOrEqualTo(1);
		assertThat(reload(orphan).capabilities()).isEmpty();
		assertThat(gateways.existsById(orphan.getId())).as("the catalog row itself is never deleted").isTrue();
		assertThat(lines(output, "Capability mirror cleared", orphan.getCode())).isEqualTo(1);
	}

	@Test
	void theLogLinesCarryNoSecretsOrDocumentsJustTheCodeAndTheSupportedNames(CapturedOutput output) {
		row(BankPayProvider.CODE);

		sync.sync();

		String line = output.getAll().lines()
				.filter(l -> l.contains("Capability mirror updated") && l.contains(BankPayProvider.CODE)).findFirst()
				.orElseThrow();
		assertThat(line).contains("BANK_CATALOG").contains("LINK_PAYMENT").doesNotContain("5000")
				.doesNotContain("apiKey").doesNotContain("merchantCode");
	}
}
