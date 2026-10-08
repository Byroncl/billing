package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.adapter.GatewayRateLimits;
import com.kodicia.billing.transactions.domain.GatewayRateState;
import com.kodicia.billing.transactions.domain.StatusBucket;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The status-query budget of a provider account: a token bucket per tenant gateway ({@link StatusBucket}), kept in that
 * gateway's {@code gateway_rate_state} row, generic for any adapter that declares a {@code statusQueriesPerMinute} through
 * {@link com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter#rateLimits()} (0 = unlimited: nothing is touched, today's
 * behaviour exactly). Nothing here knows a provider.
 *
 * <p><b>Three ways to ask.</b>
 * <ul>
 * <li>{@link #tryTake}, for the best-effort ON-DEMAND check of the result endpoint: takes a token only when one is really
 * available and otherwise owes nothing (the check is simply skipped), so it can never push the bucket into debt.</li>
 * <li>{@link #reserve}, for the VERIFY job: takes a token when one is available; otherwise it PROMISES a future token by letting
 * the bucket go into debt and returns the time to wait. The first denied job waits one refill interval, the next one interval
 * more, and so on, oldest first, so a crowd of denied jobs never wakes up together (no stampede). The promise is bounded: it is
 * only made when the wait is at most {@code maxWait} (never more than {@link #MAX_WAIT}, and never past the job's deadline), so
 * a long outage cannot create hour-long delays; beyond that the caller gets the cap and nothing is promised.</li>
 * <li>{@link #penalize}, after the provider itself answered "too many requests": the bucket goes into debt of
 * {@link #RATE_LIMIT_PENALTY} worth of refill so the next checks of that gateway wait.</li>
 * </ul>
 *
 * <p><b>Transactions and locks.</b> Each call runs its own SHORT database transaction that takes the gateway's state row with
 * the usual pessimistic lock (JPQL with the lock-timeout hint, created lazily) and COMMITS before the caller makes the provider
 * call: the row lock is never held while the provider is called. It takes ONLY the row, never the tenant lock, so it can never
 * take part in a cycle with the pay (tenant lock first, then the row). A lock timeout surfaces as a
 * {@link org.springframework.dao.PessimisticLockingFailureException} for the caller to turn into "try later".
 */
@Component
public class StatusBudget {

	/** The longest a status check is promised to wait for its token: 5 minutes, which fits 125 pending checks at 25 per minute; at most that much refill is ever owed to all takers together. */
	public static final Duration MAX_WAIT = Duration.ofMinutes(5);

	/** How long of refill a provider rate limit owes: the next checks of that gateway wait at least this long. */
	public static final Duration RATE_LIMIT_PENALTY = Duration.ofSeconds(30);

	/**
	 * What a take decided. {@code granted}: go ahead and call the provider. Otherwise {@code delay} is how long to wait and
	 * {@code reserved} says whether a token was promised for that moment (the caller then runs WITHOUT taking another one).
	 */
	public record Decision(boolean granted, boolean reserved, Duration delay) {

		static final Decision GRANTED = new Decision(true, false, Duration.ZERO);

		static Decision denied(Duration delay) {
			return new Decision(false, false, delay);
		}

		static Decision promised(Duration delay) {
			return new Decision(false, true, delay);
		}
	}

	private final GatewayRateStateLock stateLock;
	private final TransactionTemplate transaction;

	public StatusBudget(GatewayRateStateLock stateLock, PlatformTransactionManager transactionManager) {
		this.stateLock = stateLock;
		this.transaction = new TransactionTemplate(transactionManager);
	}

	/** Takes a token if one is available; never promises one. For the on-demand check. */
	public Decision tryTake(Long tenantGatewayId, GatewayRateLimits limits, Instant now) {
		int perMinute = limits.statusQueriesPerMinute();
		if (perMinute <= 0) {
			return Decision.GRANTED;
		}
		return transaction.execute(status -> {
			GatewayRateState state = stateLock.acquire(tenantGatewayId);
			StatusBucket bucket = state.statusBucket(perMinute, now);
			if (bucket.hasToken()) {
				state.storeStatusBucket(bucket.withdraw());
				return Decision.GRANTED;
			}
			state.storeStatusBucket(bucket);
			return Decision.denied(bucket.waitForToken(perMinute));
		});
	}

	/**
	 * Takes a token if one is available; otherwise promises a future one when it comes within {@code maxWait} (the bucket goes
	 * into debt by that token and the decision is {@link Decision#reserved}), otherwise promises nothing and answers with
	 * {@code maxWait}. For the VERIFY job.
	 */
	public Decision reserve(Long tenantGatewayId, GatewayRateLimits limits, Instant now, Duration maxWait) {
		int perMinute = limits.statusQueriesPerMinute();
		if (perMinute <= 0) {
			return Decision.GRANTED;
		}
		Duration cap = maxWait.compareTo(MAX_WAIT) < 0 ? maxWait : MAX_WAIT;
		return transaction.execute(status -> {
			GatewayRateState state = stateLock.acquire(tenantGatewayId);
			StatusBucket bucket = state.statusBucket(perMinute, now);
			Duration wait = bucket.waitForToken(perMinute);
			if (wait.isZero()) {
				state.storeStatusBucket(bucket.withdraw());
				return Decision.GRANTED;
			}
			if (wait.compareTo(cap) <= 0) {
				state.storeStatusBucket(bucket.withdraw());
				return Decision.promised(wait);
			}
			state.storeStatusBucket(bucket);
			return Decision.denied(cap);
		});
	}

	/** The provider rate limited us: the bucket owes {@link #RATE_LIMIT_PENALTY} of refill (an existing deeper debt is kept). */
	public void penalize(Long tenantGatewayId, GatewayRateLimits limits, Instant now) {
		int perMinute = limits.statusQueriesPerMinute();
		if (perMinute <= 0) {
			return;
		}
		transaction.executeWithoutResult(status -> {
			GatewayRateState state = stateLock.acquire(tenantGatewayId);
			state.storeStatusBucket(state.statusBucket(perMinute, now).penalized(perMinute, now, RATE_LIMIT_PENALTY));
		});
	}
}
