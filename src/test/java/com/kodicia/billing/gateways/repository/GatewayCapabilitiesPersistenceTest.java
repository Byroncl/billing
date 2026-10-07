package com.kodicia.billing.gateways.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * V19 columns and their JSON mapping ({@code @JdbcTypeCode(SqlTypes.JSON)}, like {@code metadata}); the PostgreSQL
 * subclass runs the same assertions on a real server.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class GatewayCapabilitiesPersistenceTest {

	@Autowired
	GatewayRepository gateways;
	@Autowired
	TenantGatewayRepository tenantGateways;
	@Autowired
	TenantRepository tenants;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	EntityManager em;

	private static GatewayCapabilities sample() {
		return GatewayCapabilities.builder().currencies("USD", "EUR")
				.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", 25, "ttlHoursMin", 1, "ttlHoursMax", 24))
				.support(Capability.STATUS_QUERY, Map.of("maxPerMinute", 30)).support(Capability.BANK_CATALOG)
				.support(Capability.REVERSAL,
						Map.of("partial", false, "sameDayOnly", true, "cutoffLocalTime", "20:00", "zone",
								"America/Guayaquil"))
				.minAmount(new BigDecimal("0.01")).maxAmount(new BigDecimal("5000.50")).build();
	}

	private void flushAndForget() {
		em.flush();
		em.clear();
	}

	private String text(String sql, Object... args) {
		return jdbc.queryForObject(sql, String.class, args);
	}

	@Test
	void newColumnsAreNullByDefaultAndExistingRowsStayValid() {
		Gateway g = gateways.saveAndFlush(Gateway.create("PLAIN", "Plain", null));
		Tenant t = tenants.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com"));
		TenantGateway tg = tenantGateways.saveAndFlush(TenantGateway.create(t.getId(), g, "ENC"));
		flushAndForget();

		assertThat(gateways.findById(g.getId()).orElseThrow().capabilities()).isEmpty();
		assertThat(gateways.findById(g.getId()).orElseThrow().getCapabilitiesSyncedAt()).isNull();
		assertThat(tenantGateways.findById(tg.getId()).orElseThrow().disabledCapabilities()).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from gateways where capabilities is null and id = ?",
				Long.class, g.getId())).isEqualTo(1L);
		assertThat(jdbc.queryForObject(
				"select count(*) from tenant_gateways where disabled_capabilities is null and id = ?", Long.class,
				tg.getId())).isEqualTo(1L);
	}

	@Test
	void theCapabilityDocumentRoundTripsThroughTheJsonColumn() {
		Gateway g = Gateway.create("BANKY", "Banky", null);
		Instant syncedAt = Instant.parse("2026-03-04T05:06:07Z");
		g.replaceCapabilities(sample(), syncedAt);
		gateways.saveAndFlush(g);
		flushAndForget();

		Gateway read = gateways.findById(g.getId()).orElseThrow();

		assertThat(read.capabilities()).contains(sample());
		assertThat(read.getCapabilitiesSyncedAt()).isEqualTo(syncedAt);
		String raw = text("select cast(capabilities as varchar(4000)) from gateways where id = ?", g.getId());
		assertThat(raw).contains("\"version\"").contains("LINK_PAYMENT").contains("America/Guayaquil")
				.contains("BANK_CATALOG");
	}

	@Test
	void aSemanticallyEqualDocumentWrittenInAnotherShapeReadsBackEqual() {
		Gateway g = Gateway.create("SHAPE", "Shape", null);
		Map<String, Object> link = new LinkedHashMap<>();
		link.put("ttlHoursMax", 24.0d);
		link.put("linksPerMinute", 25L);
		link.put("ttlHoursMin", new BigDecimal("1.0"));
		Map<String, Object> supported = new LinkedHashMap<>();
		supported.put("LINK_PAYMENT", link);
		Map<String, Object> variant = new LinkedHashMap<>();
		variant.put("supported", supported);
		variant.put("maxAmount", new BigDecimal("12.50"));
		variant.put("currencies", List.of("USD"));
		variant.put("version", 1);
		variant.put("minAmount", null);
		ReflectionTestUtils.setField(g, "capabilities", variant);
		gateways.saveAndFlush(g);
		flushAndForget();

		GatewayCapabilities expected = GatewayCapabilities.builder().currencies("USD")
				.support(Capability.LINK_PAYMENT, Map.of("linksPerMinute", 25, "ttlHoursMin", 1, "ttlHoursMax", 24))
				.maxAmount(new BigDecimal("12.5")).build();
		assertThat(gateways.findById(g.getId()).orElseThrow().capabilities()).contains(expected);
	}

	@Test
	void anUnreadableStoredDocumentReadsAsUnknownInsteadOfFailing() {
		Gateway g = Gateway.create("ODD", "Odd", null);
		ReflectionTestUtils.setField(g, "capabilities",
				Map.of("version", 9, "supported", Map.of("TELEPORT", Map.of()), "currencies", List.of("USD")));
		gateways.saveAndFlush(g);
		flushAndForget();

		assertThat(gateways.findById(g.getId()).orElseThrow().capabilities()).isEmpty();
	}

	@Test
	void disabledCapabilitiesRoundTripAsASortedArrayOfNames() {
		Gateway g = gateways.saveAndFlush(Gateway.create("TG", "Tg", null));
		Tenant t = tenants.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com"));
		TenantGateway tg = TenantGateway.create(t.getId(), g, "ENC");
		tg.replaceDisabledCapabilities(Set.of(Capability.STATUS_QUERY, Capability.LINK_PAYMENT));
		tenantGateways.saveAndFlush(tg);
		flushAndForget();

		TenantGateway read = tenantGateways.findById(tg.getId()).orElseThrow();

		assertThat(read.disabledCapabilities()).containsExactlyInAnyOrder(Capability.LINK_PAYMENT,
				Capability.STATUS_QUERY);
		String raw = text("select cast(disabled_capabilities as varchar(500)) from tenant_gateways where id = ?",
				tg.getId());
		assertThat(raw.replace(" ", "")).isEqualTo("[\"LINK_PAYMENT\",\"STATUS_QUERY\"]");

		read.replaceDisabledCapabilities(Set.of());
		tenantGateways.saveAndFlush(read);
		flushAndForget();
		assertThat(tenantGateways.findById(tg.getId()).orElseThrow().disabledCapabilities()).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from tenant_gateways where disabled_capabilities is null "
				+ "and id = ?", Long.class, tg.getId())).as("an empty set is stored as NULL").isEqualTo(1L);
	}

	@Test
	void replacingTheMirrorBumpsTheVersionAndClearingStoresNull() {
		Gateway g = gateways.saveAndFlush(Gateway.create("CLR", "Clr", null));
		flushAndForget();
		Long created = gateways.findById(g.getId()).orElseThrow().getVersion();
		flushAndForget();
		Gateway fresh = gateways.findById(g.getId()).orElseThrow();
		fresh.replaceCapabilities(sample(), Instant.parse("2026-03-04T05:06:07Z"));
		gateways.saveAndFlush(fresh);
		flushAndForget();
		Gateway read = gateways.findById(g.getId()).orElseThrow();
		assertThat(read.getVersion()).isEqualTo(created + 1);

		read.clearCapabilities(Instant.parse("2026-04-01T00:00:00Z"));
		gateways.saveAndFlush(read);
		flushAndForget();

		assertThat(gateways.findById(g.getId()).orElseThrow().capabilities()).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from gateways where capabilities is null and id = ?",
				Long.class, g.getId())).isEqualTo(1L);
	}
}
