package com.kodicia.billing.transactions;

import com.kodicia.billing.transactions.webhook.HostResolver;
import com.kodicia.billing.transactions.webhook.WebhookRequest;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import com.kodicia.billing.transactions.webhook.WebhookSender;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Fakes for the two network seams (DNS and HTTPS) so no test ever touches the network. */
class FakeWebhookInfra {

	static InetAddress ip(String literal) {
		try {
			return InetAddress.getByName(literal);
		}
		catch (UnknownHostException e) {
			throw new IllegalStateException(e);
		}
	}

	static final class FakeHostResolver implements HostResolver {

		static final InetAddress PUBLIC = ip("93.184.216.34");

		Function<String, List<InetAddress>> behaviour = host -> List.of(PUBLIC);
		final List<String> calls = new ArrayList<>();

		@Override
		public List<InetAddress> resolve(String host) throws UnknownHostException {
			calls.add(host);
			List<InetAddress> answer = behaviour.apply(host);
			if (answer == null) {
				throw new UnknownHostException("unknown host");
			}
			return answer;
		}

		void reset() {
			behaviour = host -> List.of(PUBLIC);
			calls.clear();
		}
	}

	static final class FakeWebhookSender implements WebhookSender {

		Function<WebhookRequest, WebhookSendResult> behaviour = r -> WebhookSendResult.response(200);
		final List<WebhookRequest> requests = new ArrayList<>();
		/** Whether a database transaction was active at each send. */
		final List<Boolean> transactionActive = new ArrayList<>();

		@Override
		public WebhookSendResult send(WebhookRequest request) {
			requests.add(request);
			transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
			return behaviour.apply(request);
		}

		void reset() {
			behaviour = r -> WebhookSendResult.response(200);
			requests.clear();
			transactionActive.clear();
		}
	}

	@TestConfiguration
	static class Fakes {

		@Bean
		@Primary
		FakeHostResolver fakeHostResolver() {
			return new FakeHostResolver();
		}

		@Bean
		@Primary
		FakeWebhookSender fakeWebhookSender() {
			return new FakeWebhookSender();
		}
	}
}
