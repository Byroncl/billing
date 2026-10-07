package com.kodicia.billing.gateways;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.service.GatewayCredentialsRule;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The validator applies the rule registered for the gateway code, and nothing else. */
class GatewayCredentialsValidatorTest {

	private static GatewayCredentialsRule rule(String code, List<String> calls) {
		return new GatewayCredentialsRule() {
			@Override
			public String gatewayCode() {
				return code;
			}

			@Override
			public void validate(Map<String, Object> credentials) {
				calls.add(code);
				if (!credentials.containsKey("needed")) {
					throw new InvalidGatewayCredentialsException(code, "the value 'needed'");
				}
			}
		};
	}

	@Test
	void aGatewayWithoutARuleAcceptsAnyCredentials() {
		GatewayCredentialsValidator validator = new GatewayCredentialsValidator(List.of());
		assertThatCode(() -> validator.validate("ANYTHING", Map.of())).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate("ANYTHING", null)).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(null, Map.of("a", 1))).doesNotThrowAnyException();
	}

	@Test
	void onlyTheRuleOfTheMatchingCodeIsApplied() {
		List<String> calls = new ArrayList<>();
		GatewayCredentialsValidator validator = new GatewayCredentialsValidator(
				List.of(rule("ONE", calls), rule("TWO", calls)));

		assertThatThrownBy(() -> validator.validate("TWO", Map.of())).isInstanceOf(InvalidGatewayCredentialsException.class)
				.hasMessage("The credentials for gateway TWO must include the value 'needed'");
		assertThat(calls).containsExactly("TWO");
		assertThatCode(() -> validator.validate("THREE", Map.of())).doesNotThrowAnyException();
		assertThat(calls).containsExactly("TWO");
	}

	@Test
	void codesAreMatchedCaseInsensitively() {
		GatewayCredentialsValidator validator = new GatewayCredentialsValidator(List.of(rule("Mixed", new ArrayList<>())));
		assertThatThrownBy(() -> validator.validate("mIXED", Map.of())).isInstanceOf(InvalidGatewayCredentialsException.class);
		assertThatCode(() -> validator.validate("mixed", Map.of("needed", 1))).doesNotThrowAnyException();
	}

	@Test
	void twoRulesForTheSameCodeFailAtStartup() {
		assertThatThrownBy(() -> new GatewayCredentialsValidator(
				List.of(rule("DUP", new ArrayList<>()), rule("dup", new ArrayList<>()))))
						.isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate")
						.hasMessageContaining("DUP");
	}
}
