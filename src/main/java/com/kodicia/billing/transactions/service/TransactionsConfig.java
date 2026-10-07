package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.webhook.PinnedHttpsWebhookSender;
import com.kodicia.billing.transactions.webhook.TlsSocketConnector;
import com.kodicia.billing.transactions.webhook.WebhookProperties;
import com.kodicia.billing.transactions.webhook.WebhookSender;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ WebhookProperties.class, IdempotencyProperties.class,
		com.kodicia.billing.transactions.payphone.PayphoneProperties.class })
class TransactionsConfig {

	/** Single time source for expiry and monthly-window computation. */
	@Bean
	@ConditionalOnMissingBean
	Clock clock() {
		return Clock.systemUTC();
	}

	/** HTTPS delivery to the validated, pinned address (tests replace this port with a fake). */
	@Bean
	@ConditionalOnMissingBean
	WebhookSender webhookSender(WebhookProperties properties) {
		return new PinnedHttpsWebhookSender(properties, new TlsSocketConnector());
	}
}
