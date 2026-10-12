package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.tenantportal.TenantUserAction;
import com.kodicia.billing.tenantportal.TenantUserResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The pre-registered series of {@code kodicia.tenant.user.actions} are exactly the closed sets of the portal (plain unit test). */
class TenantUserActionMetersTest {

	@Test
	void theRegisteredActionsAndResultsAreTheNamesOfTheEnums() {
		assertThat(HookMeters.TENANT_USER_ACTIONS).containsExactlyElementsOf(Arrays.stream(TenantUserAction.values()).map(Enum::name).toList());
		assertThat(HookMeters.TENANT_USER_RESULTS).containsExactlyElementsOf(Arrays.stream(TenantUserResult.values()).map(Enum::name).toList());
	}

	@Test
	void everyCombinationExistsAtZeroFromTheFirstScrapeAndCarriesOnlyTwoClosedLabels() {
		SimpleMeterRegistry registry = new SimpleMeterRegistry();
		new HookMeters().bindTo(registry);

		var counters = registry.find(KodiciaMetrics.TENANT_USER_ACTIONS).counters();
		assertThat(counters).hasSize(TenantUserAction.values().length * TenantUserResult.values().length);
		assertThat(counters).allSatisfy(c -> {
			assertThat(c.count()).isZero();
			assertThat(c.getId().getTags()).extracting(t -> t.getKey()).containsExactlyInAnyOrder("action", "result");
		});
	}
}
