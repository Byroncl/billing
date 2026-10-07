package com.kodicia.billing.login;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The property wiring itself: a missing or weak {@code JWT_SECRET} stops the application from starting. */
class JwtSecretStartupTest {

	@Configuration(proxyBeanMethods = false)
	static class Wiring {

		@Bean
		Clock clock() {
			return Clock.systemUTC();
		}

	}

	/** The real production component with its real {@code @Value} wiring (Boot's converters for the Duration). */
	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withInitializer(ctx -> ctx.getBeanFactory()
					.setConversionService(org.springframework.boot.convert.ApplicationConversionService.getSharedInstance()))
			.withUserConfiguration(Wiring.class, AccessTokenService.class);

	@Test
	void aMissingSecretFailsStartup() {
		runner.run(context -> {
			assertThat(context).hasFailed();
			assertThat(rootMessage(context.getStartupFailure())).contains("JWT_SECRET");
		});
	}

	@Test
	void aBlankOrShortSecretFailsStartupAndIsNeverEchoed() {
		String shortSecret = Base64.getEncoder().encodeToString("only-31-bytes-only-31-bytes-123".getBytes());
		runner.withPropertyValues("kodicia.auth.jwt-secret=" + shortSecret).run(context -> {
			assertThat(context).hasFailed();
			assertThat(rootMessage(context.getStartupFailure())).contains("JWT_SECRET").doesNotContain(shortSecret);
		});
		runner.withPropertyValues("kodicia.auth.jwt-secret=").run(context -> assertThat(context).hasFailed());
	}

	@Test
	void aStrongSecretStartsAndTheDefaultTtlIsSixtyMinutes() {
		runner.withPropertyValues("kodicia.auth.jwt-secret=" + TestJwts.TEST_SECRET_BASE64).run(context -> {
			assertThat(context).hasNotFailed();
			IssuedAccessToken token = context.getBean(AccessTokenService.class)
					.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, java.util.UUID.randomUUID(), null));
			assertThat(token.expiresInSeconds()).isEqualTo(3600);
		});
	}

	@Test
	void ttlIsConfigurable() {
		runner.withPropertyValues("kodicia.auth.jwt-secret=" + TestJwts.TEST_SECRET_BASE64,
				"kodicia.auth.access-token-ttl=15m").run(context -> {
					IssuedAccessToken token = context.getBean(AccessTokenService.class)
							.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, java.util.UUID.randomUUID(), null));
					assertThat(token.expiresInSeconds()).isEqualTo(900);
				});
	}

	private static String rootMessage(Throwable t) {
		Throwable root = t;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		return String.valueOf(root.getMessage());
	}
}
