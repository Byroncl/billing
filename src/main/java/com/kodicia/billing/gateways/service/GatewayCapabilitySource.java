package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Port through which the gateways module asks what a gateway's adapter can do, without depending on the module that
 * owns the adapters (the transactions module implements it; the dependency direction stays transactions -&gt;
 * gateways). It answers from the adapter in code, the source of truth, never from the mirror column.
 */
public interface GatewayCapabilitySource {

	/** Knows no adapter at all: every gateway is "without a capability declaration". */
	GatewayCapabilitySource NONE = code -> Optional.empty();

	/** The document the adapter registered for {@code gatewayCode} declares, or empty when there is no adapter. */
	Optional<GatewayCapabilities> capabilitiesOf(String gatewayCode);

	/**
	 * Parses and validates the names a tenant wants to disable on a gateway.
	 *
	 * @throws InvalidDisabledCapabilitiesException for an unknown name, a capability the adapter does not support, or a
	 *         gateway without an adapter (unless nothing is being disabled)
	 */
	default Set<Capability> validateDisabled(String gatewayCode, Collection<String> names) {
		Set<Capability> requested = EnumSet.noneOf(Capability.class);
		for (String name : names) {
			try {
				requested.add(Capability.valueOf(name == null ? "" : name));
			}
			catch (IllegalArgumentException e) {
				throw InvalidDisabledCapabilitiesException.unknown();
			}
		}
		if (requested.isEmpty()) {
			return requested;
		}
		GatewayCapabilities declared = capabilitiesOf(gatewayCode)
				.orElseThrow(InvalidDisabledCapabilitiesException::noDeclaration);
		if (!declared.supported().keySet().containsAll(requested)) {
			throw InvalidDisabledCapabilitiesException.unsupported();
		}
		return requested;
	}
}
