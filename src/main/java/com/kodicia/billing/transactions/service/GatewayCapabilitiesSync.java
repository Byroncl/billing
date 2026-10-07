package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Mirrors the capability document of every registered adapter into {@code gateways.capabilities} at startup (after
 * Flyway: an {@link ApplicationRunner} runs once the context is up). The adapter is the source of truth, so the mirror
 * can never claim something the code cannot do:
 * <ul>
 * <li>a catalog gateway whose code matches an adapter is written ONLY when the stored document differs SEMANTICALLY
 * (key order and number types never count), and {@code capabilities_synced_at} is set when it is written; so a second
 * run, or a second instance starting at the same time, writes nothing (a lost optimistic race is harmless: both write
 * the same value);</li>
 * <li>catalog gateways are NEVER created or deleted: an adapter without a catalog row is only named once at INFO;</li>
 * <li>a catalog gateway without an adapter keeps NULL; a stale document left by an adapter that no longer exists is
 * cleared (the row stays);</li>
 * <li>one INFO line per change, naming only the gateway code and the supported capability names.</li>
 * </ul>
 * A failure never prevents startup: it is logged ONCE at WARN with the exception class only (driver text can carry a
 * host or a credential). An unreachable database at boot is stopped, with its own message, by the datasource probe
 * before this runner exists, so this adds no crash path.
 */
@Component
public class GatewayCapabilitiesSync implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(GatewayCapabilitiesSync.class);

	private final GatewayRepository gateways;
	private final PaymentGatewayRegistry registry;
	private final Clock clock;

	public GatewayCapabilitiesSync(GatewayRepository gateways, PaymentGatewayRegistry registry, Clock clock) {
		this.gateways = gateways;
		this.registry = registry;
		this.clock = clock;
	}

	/**
	 * What one run did.
	 *
	 * @param written catalog gateways whose mirror was written
	 * @param unchanged catalog gateways whose stored document already equalled the adapter's
	 * @param cleared catalog gateways whose stale document was removed because no adapter exists any more
	 * @param notInCatalog codes of adapters that have no catalog gateway (nothing was created)
	 */
	public record Result(int written, int unchanged, int cleared, List<String> notInCatalog) {
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			Result result = sync();
			log.info("Gateway capability sync finished: {} written, {} unchanged, {} cleared", result.written(),
					result.unchanged(), result.cleared());
		}
		catch (RuntimeException e) {
			log.warn("Gateway capability sync failed ({}); startup continues and the next start tries again",
					e.getClass().getSimpleName());
		}
	}

	/** One idempotent pass; exceptions other than an optimistic-lock race and a broken adapter document propagate. */
	public Result sync() {
		Map<String, Gateway> catalog = new HashMap<>();
		for (Gateway gateway : gateways.findAll()) {
			catalog.put(gateway.getCode(), gateway);
		}
		int written = 0;
		int unchanged = 0;
		int cleared = 0;
		List<String> notInCatalog = new ArrayList<>();
		Instant now = clock.instant();
		for (PaymentGatewayAdapter adapter : registry.adapters()) {
			Gateway gateway = catalog.remove(adapter.code());
			if (gateway == null) {
				notInCatalog.add(adapter.code());
				log.info("Payment gateway adapter {} has no catalog gateway: its capabilities are not mirrored "
						+ "(nothing is created automatically)", adapter.code());
				continue;
			}
			GatewayCapabilities declared = declaredBy(adapter);
			if (declared == null) {
				continue;
			}
			if (gateway.capabilities().filter(declared::equals).isPresent()) {
				unchanged++;
				continue;
			}
			gateway.replaceCapabilities(declared, now);
			if (save(gateway)) {
				written++;
				log.info("Capability mirror updated for gateway {} (supported: {})", gateway.getCode(),
						names(declared));
			}
		}
		// What is left in the catalog has no adapter: it must not keep claiming anything.
		for (Gateway orphan : catalog.values()) {
			if (orphan.hasStoredCapabilities()) {
				orphan.clearCapabilities(now);
				if (save(orphan)) {
					cleared++;
					log.info("Capability mirror cleared for gateway {}: no adapter is registered for it", orphan.getCode());
				}
			}
		}
		return new Result(written, unchanged, cleared, List.copyOf(notInCatalog));
	}

	/** The adapter's document, or null (logged once at WARN, class name only) when the adapter cannot build one. */
	private GatewayCapabilities declaredBy(PaymentGatewayAdapter adapter) {
		try {
			return adapter.capabilities();
		}
		catch (RuntimeException e) {
			log.warn("Payment gateway adapter {} could not declare its capabilities ({}): its mirror is left as it is",
					adapter.code(), e.getClass().getSimpleName());
			return null;
		}
	}

	/** False when another instance wrote the row first: it writes the same value, so there is nothing to do. */
	private boolean save(Gateway gateway) {
		try {
			gateways.save(gateway);
			return true;
		}
		catch (OptimisticLockingFailureException e) {
			log.info("Capability mirror of gateway {} was updated concurrently by another instance", gateway.getCode());
			return false;
		}
	}

	private static String names(GatewayCapabilities document) {
		return document.supported().keySet().stream().map(Capability::name).collect(Collectors.joining(", "));
	}
}
