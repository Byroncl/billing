package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;

/**
 * The time window of a reversal, computed from the REVERSAL capability a gateway declares (provider-neutral: no provider is
 * named here). Parameters read: {@code sameDayOnly} (without it there is no window at all, whatever else is declared),
 * {@code cutoffLocalTime} ({@code HH:mm}) and {@code zone} (an IANA id). The day is the LOCAL day, in that zone, of the moment the
 * payment was approved; the window ends at that day's cutoff, or at the end of the day when no cutoff is declared, or when
 * {@code sameDayOnly} comes without a zone, in UTC. The deadline is EXCLUSIVE: a refund requested at 19:59:59 is inside a 20:00
 * window, one at 20:00:00 or on the next day is outside.
 */
public final class RefundWindow {

	private RefundWindow() {
	}

	/**
	 * The first instant at which a payment approved at {@code approvedAt} can no longer be reversed; empty when the capability
	 * declares no same-day limit (or no reversal).
	 */
	public static Optional<Instant> deadline(GatewayCapabilities capabilities, Instant approvedAt) {
		Map<String, Object> parameters = capabilities.parameters(Capability.REVERSAL);
		if (!Boolean.TRUE.equals(parameters.get("sameDayOnly"))) {
			return Optional.empty();
		}
		ZoneId zone = parameters.get("zone") instanceof String id ? ZoneId.of(id) : ZoneOffset.UTC;
		LocalDate day = approvedAt.atZone(zone).toLocalDate();
		ZonedDateTime end = parameters.get("cutoffLocalTime") instanceof String cutoff
				? ZonedDateTime.of(day, LocalTime.parse(cutoff), zone)
				: day.plusDays(1).atStartOfDay(zone);
		return Optional.of(end.toInstant());
	}
}
