package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.service.GatewayCapabilitiesSync;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * The startup sync must never turn a database hiccup into a crash loop: a failure inside it is logged ONCE at WARN
 * (class name only: the driver text may carry a host or a credential) and startup continues. An unreachable database
 * at boot is already stopped, with its own message, by the datasource probe before this runner exists.
 */
@ExtendWith(OutputCaptureExtension.class)
class GatewayCapabilitiesSyncFailureTest {

	private static PaymentGatewayAdapter adapter(String code) {
		return new PaymentGatewayAdapter() {
			@Override
			public String code() {
				return code;
			}

			@Override
			public ChargeResult charge(ChargeRequest request) {
				throw new UnsupportedOperationException();
			}
		};
	}

	@Test
	void aFailingRepositoryIsLoggedOnceAtWarnWithoutTheDriverTextAndDoesNotPropagate(CapturedOutput output) {
		GatewayRepository repository = mock(GatewayRepository.class);
		when(repository.findAll()).thenThrow(
				new DataAccessResourceFailureException("could not connect to jdbc:postgresql://db.secret:5432 password=hunter2"));
		GatewayCapabilitiesSync sync = new GatewayCapabilitiesSync(repository,
				new PaymentGatewayRegistry(List.of(adapter("A"))), Clock.systemUTC());

		assertThatCode(() -> sync.run(null)).doesNotThrowAnyException();

		List<String> warnings = output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("capabilit"))
				.toList();
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains("DataAccessResourceFailureException").doesNotContain("hunter2")
				.doesNotContain("db.secret").doesNotContain("jdbc");
		assertThat(output.getAll()).doesNotContain("hunter2").doesNotContain("db.secret");
		verify(repository, never()).save(any());
	}

	@Test
	void aFailingWriteStopsTheSyncWithOneWarning(CapturedOutput output) {
		GatewayRepository repository = mock(GatewayRepository.class);
		Gateway a = Gateway.create("A", "A", null);
		when(repository.findAll()).thenReturn(List.of(a));
		when(repository.save(any())).thenThrow(new DataAccessResourceFailureException("password=hunter2"));
		GatewayCapabilitiesSync sync = new GatewayCapabilitiesSync(repository,
				new PaymentGatewayRegistry(List.of(adapter("A"))), Clock.systemUTC());

		assertThatCode(() -> sync.run(null)).doesNotThrowAnyException();

		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("capabilit")).count())
				.isEqualTo(1);
		assertThat(output.getAll()).doesNotContain("hunter2");
	}

	@Test
	void aLostOptimisticRaceWithAnotherInstanceIsHarmlessAndTheRestStillSyncs(CapturedOutput output) {
		GatewayRepository repository = mock(GatewayRepository.class);
		Gateway a = Gateway.create("A", "A", null);
		Gateway b = Gateway.create("B", "B", null);
		when(repository.findAll()).thenReturn(List.of(a, b));
		when(repository.save(a)).thenThrow(new OptimisticLockingFailureException("another instance wrote first"));
		when(repository.save(b)).thenAnswer(inv -> inv.getArgument(0));
		GatewayCapabilitiesSync sync = new GatewayCapabilitiesSync(repository,
				new PaymentGatewayRegistry(List.of(adapter("A"), adapter("B"))), Clock.systemUTC());

		GatewayCapabilitiesSync.Result result = sync.sync();

		assertThat(result.written()).isEqualTo(1);
		assertThat(b.capabilities()).isPresent();
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("capabilit")).count()).isZero();
	}

	@Test
	void anAdapterWhoseDocumentCannotBeBuiltIsSkippedWithOneWarningAndTheOthersSync(CapturedOutput output) {
		GatewayRepository repository = mock(GatewayRepository.class);
		Gateway bad = Gateway.create("BAD", "Bad", null);
		Gateway good = Gateway.create("GOOD", "Good", null);
		when(repository.findAll()).thenReturn(List.of(bad, good));
		when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
		PaymentGatewayAdapter broken = new PaymentGatewayAdapter() {
			@Override
			public String code() {
				return "BAD";
			}

			@Override
			public ChargeResult charge(ChargeRequest request) {
				throw new UnsupportedOperationException();
			}

			@Override
			public GatewayCapabilities capabilities() {
				throw new IllegalStateException("password=hunter2");
			}
		};
		GatewayCapabilitiesSync sync = new GatewayCapabilitiesSync(repository,
				new PaymentGatewayRegistry(List.of(broken, adapter("GOOD"))), Clock.systemUTC());

		GatewayCapabilitiesSync.Result result = sync.sync();

		assertThat(result.written()).isEqualTo(1);
		assertThat(bad.capabilities()).isEmpty();
		assertThat(good.capabilities().orElseThrow().supports(Capability.DIRECT_CHARGE)).isTrue();
		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("BAD")).count()).isEqualTo(1);
		assertThat(output.getAll()).doesNotContain("hunter2");
	}
}
