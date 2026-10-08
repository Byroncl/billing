package com.kodicia.billing.gateways.domain;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a payment gateway can do, as ONE versioned, validated, immutable document. The adapter is the source of truth
 * (it builds this document in code); the {@code gateways.capabilities} column is a mirror of it, written at startup.
 * A tenant can only restrict a document ({@link #without(Collection)}), never add to it.
 *
 * <p>Equality is SEMANTIC: parameters are canonicalised on construction (integral numbers of any Java type become
 * {@code Long}, other numbers a stripped {@code BigDecimal}, keys are sorted), so a document read back from JSON with
 * another key order or number types equals the one the adapter builds and never causes a needless write.
 *
 * <p>Parameter conventions per capability (all optional, any other key is rejected; counts are 0 = unlimited):
 * <ul>
 * <li>{@link Capability#STATUS_QUERY}: {@code maxPerMinute} (integer &gt;= 0);</li>
 * <li>{@link Capability#LINK_PAYMENT}: {@code linksPerMinute} (integer &gt;= 0), {@code ttlHoursMin} and
 * {@code ttlHoursMax} (integers &gt;= 1, min &lt;= max);</li>
 * <li>{@link Capability#REVERSAL}: {@code partial} (boolean), {@code sameDayOnly} (boolean), {@code cutoffLocalTime}
 * ({@code HH:mm}, needs {@code zone}) and {@code zone} (an IANA zone id);</li>
 * <li>{@link Capability#EXTERNAL_NOTIFICATION}: {@code approvalsOnly} (boolean: the provider notifies approved payments only) and
 * {@code pathSuffix} (one URL path segment without slash, for example the method name the provider requires at the end of the
 * notification URL);</li>
 * <li>every other capability, {@link Capability#BANK_CATALOG} included: no parameters.</li>
 * </ul>
 *
 * @param version schema version of the document, {@value #CURRENT_VERSION} today; any other value is refused
 * @param supported the supported capabilities with their parameters, in vocabulary order
 * @param currencies ISO 4217 codes the gateway handles, at least one
 * @param minAmount smallest payable amount, or null when the provider declares none
 * @param maxAmount largest payable amount, or null when the provider declares none
 */
public record GatewayCapabilities(int version, Map<Capability, Map<String, Object>> supported, Set<String> currencies,
		BigDecimal minAmount, BigDecimal maxAmount) {

	public static final int CURRENT_VERSION = 1;

	private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
	private static final Pattern SEGMENT_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");
	private static final DateTimeFormatter CUTOFF = DateTimeFormatter.ofPattern("HH:mm");
	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private enum ParamType {
		/** Integer &gt;= 0. */
		COUNT,
		/** Integer &gt;= 1. */
		POSITIVE,
		FLAG,
		/** {@code HH:mm}. */
		TIME,
		/** IANA zone id. */
		ZONE,
		/** One URL path segment: 1 to 64 letters, digits, {@code _} or {@code -} (no slash, dot, whitespace or escape). */
		SEGMENT
	}

	private static final Map<Capability, Map<String, ParamType>> CONVENTIONS = conventions();

	private static Map<Capability, Map<String, ParamType>> conventions() {
		Map<Capability, Map<String, ParamType>> map = new EnumMap<>(Capability.class);
		map.put(Capability.STATUS_QUERY, Map.of("maxPerMinute", ParamType.COUNT));
		map.put(Capability.LINK_PAYMENT,
				Map.of("linksPerMinute", ParamType.COUNT, "ttlHoursMin", ParamType.POSITIVE, "ttlHoursMax",
						ParamType.POSITIVE));
		map.put(Capability.REVERSAL, Map.of("partial", ParamType.FLAG, "sameDayOnly", ParamType.FLAG,
				"cutoffLocalTime", ParamType.TIME, "zone", ParamType.ZONE));
		map.put(Capability.EXTERNAL_NOTIFICATION, Map.of("approvalsOnly", ParamType.FLAG, "pathSuffix", ParamType.SEGMENT));
		return map;
	}

	/** @throws IllegalArgumentException when the document breaks the vocabulary, a parameter convention or a range */
	public GatewayCapabilities {
		if (version != CURRENT_VERSION) {
			throw new IllegalArgumentException("Unsupported capability document version " + version);
		}
		supported = canonicalSupported(supported);
		currencies = canonicalCurrencies(currencies);
		minAmount = canonicalAmount(minAmount);
		maxAmount = canonicalAmount(maxAmount);
		if (minAmount != null && minAmount.signum() < 0) {
			throw new IllegalArgumentException("minAmount must not be negative");
		}
		if (maxAmount != null && maxAmount.signum() <= 0) {
			throw new IllegalArgumentException("maxAmount must be positive");
		}
		if (minAmount != null && maxAmount != null && minAmount.compareTo(maxAmount) > 0) {
			throw new IllegalArgumentException("minAmount must not exceed maxAmount");
		}
	}

	public static Builder builder() {
		return new Builder();
	}

	public boolean supports(Capability capability) {
		return supported.containsKey(capability);
	}

	/** The declared parameters of a capability; empty when it is unsupported or declares none. */
	public Map<String, Object> parameters(Capability capability) {
		return supported.getOrDefault(capability, Map.of());
	}

	/** An integer parameter of a supported capability, when declared. */
	public OptionalInt intParameter(Capability capability, String name) {
		return parameters(capability).get(name) instanceof Long value ? OptionalInt.of(Math.toIntExact(value))
				: OptionalInt.empty();
	}

	/** This document minus the given capabilities (a tenant's restriction); the original is untouched. */
	public GatewayCapabilities without(Collection<Capability> removed) {
		Map<Capability, Map<String, Object>> kept = new EnumMap<>(Capability.class);
		kept.putAll(supported);
		kept.keySet().removeAll(removed);
		return new GatewayCapabilities(version, kept, currencies, minAmount, maxAmount);
	}

	/**
	 * The document as plain maps in a stable order (vocabulary order, sorted parameter keys, sorted currencies): what
	 * is stored in the JSON column and returned by the API.
	 */
	public Map<String, Object> toDocument() {
		Map<String, Object> document = new LinkedHashMap<>();
		document.put("version", version);
		Map<String, Object> entries = new LinkedHashMap<>();
		supported.forEach((capability, params) -> entries.put(capability.name(), new LinkedHashMap<>(params)));
		document.put("supported", entries);
		document.put("currencies", new ArrayList<>(currencies));
		document.put("minAmount", minAmount);
		document.put("maxAmount", maxAmount);
		return document;
	}

	/**
	 * The document exactly as a JSON column hands it back (plain maps, numbers as Integer or Double). Entities keep THIS
	 * form so Hibernate's dirty check, which compares with a JSON round-tripped snapshot, never sees a phantom change
	 * (Long versus Integer) and never issues a needless UPDATE.
	 */
	public Map<String, Object> toStoredDocument() {
		return MAPPER.readValue(toJson(), new TypeReference<Map<String, Object>>() {
		});
	}

	/** The stable JSON text of {@link #toDocument()}. */
	public String toJson() {
		return MAPPER.writeValueAsString(toDocument());
	}

	/**
	 * Parses a stored document (as read back from a JSON column: numbers may be Integer, Long, Double or BigDecimal and
	 * keys in any order).
	 *
	 * @throws IllegalArgumentException when it is malformed, names an unknown capability or has another version
	 */
	public static GatewayCapabilities fromDocument(Map<String, ?> document) {
		if (document == null) {
			throw new IllegalArgumentException("No capability document");
		}
		if (!(document.get("version") instanceof Number number)) {
			throw new IllegalArgumentException("The capability document has no version");
		}
		Object canonicalVersion = canonicalNumber(number);
		if (!(canonicalVersion instanceof Long version)) {
			throw new IllegalArgumentException("The capability document version is not an integer");
		}
		Map<Capability, Map<String, Object>> supported = new EnumMap<>(Capability.class);
		if (document.get("supported") instanceof Map<?, ?> entries) {
			for (Map.Entry<?, ?> entry : entries.entrySet()) {
				Capability capability = Capability.valueOf(String.valueOf(entry.getKey()));
				supported.put(capability, parameterMap(entry.getValue()));
			}
		}
		else if (document.get("supported") != null) {
			throw new IllegalArgumentException("'supported' must be an object");
		}
		Set<String> currencies = new TreeSet<>();
		if (document.get("currencies") instanceof Collection<?> values) {
			values.forEach(value -> currencies.add(String.valueOf(value)));
		}
		return new GatewayCapabilities(Math.toIntExact(version), supported, currencies,
				amount(document.get("minAmount")), amount(document.get("maxAmount")));
	}

	private static Map<String, Object> parameterMap(Object value) {
		Map<String, Object> params = new LinkedHashMap<>();
		if (value instanceof Map<?, ?> map) {
			map.forEach((key, param) -> params.put(String.valueOf(key), param));
		}
		else if (value != null) {
			throw new IllegalArgumentException("Capability parameters must be an object");
		}
		return params;
	}

	private static BigDecimal amount(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof BigDecimal decimal) {
			return decimal;
		}
		if (value instanceof Number || value instanceof String) {
			return new BigDecimal(value.toString());
		}
		throw new IllegalArgumentException("An amount must be a number");
	}

	// ---- canonical form and validation ----

	private static Map<Capability, Map<String, Object>> canonicalSupported(
			Map<Capability, Map<String, Object>> supported) {
		Map<Capability, Map<String, Object>> result = new EnumMap<>(Capability.class);
		if (supported != null) {
			supported.forEach((capability, params) -> {
				if (capability == null) {
					throw new IllegalArgumentException("A capability must not be null");
				}
				result.put(capability, canonicalParameters(capability, params));
			});
		}
		return Collections.unmodifiableMap(result);
	}

	private static Map<String, Object> canonicalParameters(Capability capability, Map<String, ?> params) {
		Map<String, ParamType> convention = CONVENTIONS.getOrDefault(capability, Map.of());
		Map<String, Object> result = new TreeMap<>();
		if (params != null) {
			params.forEach((name, raw) -> {
				ParamType type = convention.get(name);
				if (type == null) {
					throw new IllegalArgumentException(capability + " has no parameter '" + name + "'");
				}
				result.put(name, checked(capability, name, type, canonicalValue(capability, name, raw)));
			});
		}
		crossChecks(capability, result);
		return Collections.unmodifiableMap(result);
	}

	private static Object canonicalValue(Capability capability, String name, Object raw) {
		if (raw instanceof Boolean || raw instanceof String) {
			return raw;
		}
		if (raw instanceof Number number) {
			return canonicalNumber(number);
		}
		throw new IllegalArgumentException(capability + "." + name + " must be a boolean, a number or a text");
	}

	private static Object checked(Capability capability, String name, ParamType type, Object value) {
		boolean valid = switch (type) {
			case COUNT -> value instanceof Long count && count >= 0;
			case POSITIVE -> value instanceof Long count && count >= 1;
			case FLAG -> value instanceof Boolean;
			case TIME -> value instanceof String text && isCutoff(text);
			case ZONE -> value instanceof String text && isZone(text);
			case SEGMENT -> value instanceof String text && SEGMENT_PATTERN.matcher(text).matches();
		};
		if (!valid) {
			throw new IllegalArgumentException(capability + "." + name + " is not a valid " + type.name().toLowerCase());
		}
		return value;
	}

	private static void crossChecks(Capability capability, Map<String, Object> params) {
		if (capability == Capability.LINK_PAYMENT && params.get("ttlHoursMin") instanceof Long min
				&& params.get("ttlHoursMax") instanceof Long max && min > max) {
			throw new IllegalArgumentException("LINK_PAYMENT.ttlHoursMin must not exceed ttlHoursMax");
		}
		if (capability == Capability.REVERSAL && params.containsKey("cutoffLocalTime") && !params.containsKey("zone")) {
			throw new IllegalArgumentException("REVERSAL.cutoffLocalTime needs a zone");
		}
	}

	private static boolean isCutoff(String text) {
		try {
			LocalTime.parse(text, CUTOFF);
			return true;
		}
		catch (DateTimeException e) {
			return false;
		}
	}

	private static boolean isZone(String text) {
		try {
			ZoneId.of(text);
			return true;
		}
		catch (DateTimeException e) {
			return false;
		}
	}

	/** Integral numbers of any type become a Long; other finite numbers a stripped BigDecimal. */
	private static Object canonicalNumber(Number number) {
		try {
			if (number instanceof Long || number instanceof Integer || number instanceof Short
					|| number instanceof Byte) {
				return number.longValue();
			}
			BigDecimal decimal;
			if (number instanceof BigInteger integer) {
				decimal = new BigDecimal(integer);
			}
			else if (number instanceof BigDecimal big) {
				decimal = big;
			}
			else if (number instanceof Double || number instanceof Float) {
				decimal = new BigDecimal(number.toString());
			}
			else {
				throw new IllegalArgumentException("Unsupported number type " + number.getClass().getSimpleName());
			}
			decimal = decimal.stripTrailingZeros();
			return decimal.scale() <= 0 ? (Object) decimal.longValueExact() : decimal;
		}
		catch (ArithmeticException e) {
			throw new IllegalArgumentException("The number is out of range", e);
		}
	}

	private static Set<String> canonicalCurrencies(Set<String> currencies) {
		Set<String> result = new TreeSet<>();
		if (currencies != null) {
			for (String code : currencies) {
				if (code == null || !CURRENCY.matcher(code).matches()) {
					throw new IllegalArgumentException("Currencies are three uppercase letters (ISO 4217)");
				}
				result.add(code);
			}
		}
		if (result.isEmpty()) {
			throw new IllegalArgumentException("A gateway must declare at least one currency");
		}
		return Collections.unmodifiableSet(result);
	}

	private static BigDecimal canonicalAmount(BigDecimal amount) {
		if (amount == null) {
			return null;
		}
		BigDecimal stripped = amount.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	/** Fluent construction; {@link #build()} validates. */
	public static final class Builder {

		private final Map<Capability, Map<String, Object>> supported = new EnumMap<>(Capability.class);
		private final List<String> currencies = new ArrayList<>();
		private BigDecimal minAmount;
		private BigDecimal maxAmount;

		private Builder() {
		}

		public Builder support(Capability capability) {
			return support(capability, Map.of());
		}

		public Builder support(Capability capability, Map<String, ?> parameters) {
			supported.put(capability, new LinkedHashMap<>(parameters));
			return this;
		}

		public Builder currencies(String... codes) {
			currencies.addAll(Arrays.asList(codes));
			return this;
		}

		public Builder minAmount(BigDecimal amount) {
			this.minAmount = amount;
			return this;
		}

		public Builder maxAmount(BigDecimal amount) {
			this.maxAmount = amount;
			return this;
		}

		/** @throws IllegalArgumentException when the document is invalid */
		public GatewayCapabilities build() {
			return new GatewayCapabilities(CURRENT_VERSION, supported, new TreeSet<>(currencies), minAmount,
					maxAmount);
		}
	}
}
