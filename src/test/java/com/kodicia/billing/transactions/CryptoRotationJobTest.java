package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.crypto.CryptoStatusResponse;
import com.kodicia.billing.crypto.CryptoStatusService;
import com.kodicia.billing.crypto.EncryptedColumn;
import com.kodicia.billing.crypto.EncryptedColumns;
import com.kodicia.billing.crypto.EncryptedRow;
import com.kodicia.billing.crypto.ReencryptJobHandler;
import com.kodicia.billing.crypto.ReencryptionExecutor;
import com.kodicia.billing.crypto.RotationAlreadyRunningException;
import com.kodicia.billing.crypto.RotationProgress;
import com.kodicia.billing.crypto.RotationRun;
import com.kodicia.billing.crypto.RotationRunService;
import com.kodicia.billing.crypto.RotationStatus;
import com.kodicia.billing.crypto.StepOutcome;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.webhook.WebhookSigner;
import java.sql.SQLTransientConnectionException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The re-encryption job against the real tables with REAL commits (no test-managed transaction): every registered column,
 * permanent failures, conflicts, claims, two instances, a crash in the middle, cancel, dry run, the single active run,
 * a database outage and the leak scan. Rotation to key k1 is driven with a hand-built executor and service over the real
 * columns, repositories and transaction manager (the application context itself has only k0, so no new Spring context);
 * the application's own beans run the legacy -> {@code k0.} migration through the outbox worker.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(AdminTokens.class)
public class CryptoRotationJobTest extends CryptoRotationTestBase {

	static final String HOOK_URL = "https://hooks.example.com/in/private-token-xyz";
	static final String HOOK_SECRET = "whsec_rotation_flow_secret";
	static final int MAX_STEPS = 400;

	@Autowired
	AdminTokens admin;
	@Autowired
	FakeGatewayAdapter adapter;
	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;

	ListAppender<ILoggingEvent> logs;
	Level appLevel;

	/** Captures every event of the application's own loggers at ALL levels (TRACE included), plus whatever the root logs. */
	@BeforeEach
	void captureLogs() {
		logs = new ListAppender<>();
		logs.start();
		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		Logger app = (Logger) LoggerFactory.getLogger("com.kodicia.billing");
		appLevel = app.getLevel();
		app.setLevel(Level.TRACE);
		root.addAppender(logs);
		adapter.reset();
		resolver.reset();
		sender.reset();
	}

	@AfterEach
	void releaseLogs() {
		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		root.detachAppender(logs);
		((Logger) LoggerFactory.getLogger("com.kodicia.billing")).setLevel(appLevel);
	}

	private String allLogs() {
		StringBuilder sb = new StringBuilder();
		for (ILoggingEvent e : new ArrayList<>(logs.list)) {
			sb.append(e.getFormattedMessage()).append('\n');
			if (e.getThrowableProxy() != null) {
				sb.append(e.getThrowableProxy().getMessage()).append('\n');
			}
		}
		return sb.toString();
	}

	// ---- helpers ----

	private RotationRun reload(RotationRun run) {
		return rotationRuns.findById(run.getId()).orElseThrow();
	}

	/** Steps until the run finishes (never BUSY here: a single instance). Returns the number of steps. */
	private int finish(ReencryptionExecutor executor, RotationRun run) {
		for (int i = 1; i <= MAX_STEPS; i++) {
			StepOutcome outcome = executor.step(run.getId());
			assertThat(outcome).isNotEqualTo(StepOutcome.BUSY);
			if (outcome == StepOutcome.FINISHED) {
				return i;
			}
		}
		throw new AssertionError("the run did not finish within " + MAX_STEPS + " steps (infinite re-scan?)");
	}

	private void stepUntil(ReencryptionExecutor executor, RotationRun run, Predicate<RotationRun> done) {
		for (int i = 0; i < MAX_STEPS; i++) {
			if (done.test(reload(run))) {
				return;
			}
			if (executor.step(run.getId()) == StepOutcome.FINISHED) {
				return;
			}
		}
		throw new AssertionError("condition not reached");
	}

	private RotationProgress.ColumnProgress progress(RotationRun run, String column) {
		return reload(run).getProgress().column(column);
	}

	private void drainThroughTheWorker(RotationRun run) {
		for (int i = 0; i < MAX_STEPS; i++) {
			makeReencryptDue();
			worker.runOnce();
			if (reload(run).getStatus() != RotationStatus.RUNNING) {
				return;
			}
		}
		throw new AssertionError("the job did not finish");
	}

	private void assertUnderKey(CredentialsCipher cipher, String columnName, long id, String keyId, String plaintext) {
		String value = stored(columnName, id);
		assertThat(cipher.keyIdOf(value)).as(columnName + " " + id).contains(keyId);
		assertThat(cipher.decrypt(value)).isEqualTo(plaintext);
	}

	// ---- every registered column ----

	@Test
	void everyRegisteredColumnMovesToTheNewKeyAndTheSecretsRoundTrip() {
		CredentialsCipher k1 = cipherK1();
		CredentialsCipher k0 = cipherK0();
		Map<String, long[]> ids = new LinkedHashMap<>();
		Map<String, long[]> versions = new LinkedHashMap<>();
		Map<String, String> alreadyNew = new LinkedHashMap<>();
		for (String column : COLUMNS) {
			long a = seed(column, legacy("P-" + column + "-a"));
			long b = seed(column, k0.encrypt("P-" + column + "-b"));
			String underK1 = k1.encrypt("P-" + column + "-c");
			long c = seed(column, underK1);
			ids.put(column, new long[] { a, b, c });
			versions.put(column, new long[] { versionOf(column, a), versionOf(column, b), versionOf(column, c) });
			alreadyNew.put(column, underK1);
		}
		Map<String, Long> pendingBefore = new LinkedHashMap<>();
		COLUMNS.forEach(c -> pendingBefore.put(c, pending(c, "k1", k1.keyIds())));

		RotationRun run = service(k1).start(false, 2);
		finish(executor(k1), run);

		for (String column : COLUMNS) {
			long[] id = ids.get(column);
			assertUnderKey(k1, column, id[0], "k1", "P-" + column + "-a");
			assertUnderKey(k1, column, id[1], "k1", "P-" + column + "-b");
			assertThat(stored(column, id[2])).as("a row already under the active key is not rewritten")
					.isEqualTo(alreadyNew.get(column));
			if (column(column).versioned()) {
				assertThat(versionOf(column, id[0])).isEqualTo(versions.get(column)[0] + 1);
				assertThat(versionOf(column, id[1])).isEqualTo(versions.get(column)[1] + 1);
				assertThat(versionOf(column, id[2])).isEqualTo(versions.get(column)[2]);
			}
			RotationProgress.ColumnProgress p = progress(run, column);
			assertThat(p.state().name()).isEqualTo("DONE");
			assertThat(p.processed()).as(column).isEqualTo(pendingBefore.get(column));
			assertThat(p.unknownKey()).isZero();
			assertThat(p.corrupt()).isZero();
			assertThat(p.conflict()).isZero();
			assertThat(pending(column, "k1", k1.keyIds())).as(column + " has nothing pending").isZero();
		}
		RotationRun done = reload(run);
		assertThat(done.getStatus()).isEqualTo(RotationStatus.COMPLETED);
		assertThat(done.getFinishedAt()).isNotNull();
		assertThat(done.isActive()).as("the active marker is released").isFalse();
	}

	@Test
	void theWholeFlowThroughTheOutboxWorkerKeepsTheGatewayCallAndTheWebhookSignatureWorking() throws Exception {
		Merchant m = trackedWithAdapter();
		String credentials = "{\"apiKey\":\"gw-secret\"}";
		jdbc.update("update tenant_gateways set credentials_encrypted = ? where id = ?", legacy(credentials),
				m.tenantGateway().getId());
		webhookSettings(m, HOOK_URL, HOOK_SECRET);
		jdbc.update("update tenant_settings set webhook_secret_encrypted = ? where tenant_id = ?", legacy(HOOK_SECRET),
				m.tenant().getId());
		long gatewayRow = m.tenantGateway().getId();
		long settingsRow = jdbc.queryForObject("select id from tenant_settings where tenant_id = ?", Long.class,
				m.tenant().getId());
		assertThat(stored(GATEWAYS, gatewayRow)).doesNotContain(".");

		RotationRun run = rotation.start(false, 100);
		drainThroughTheWorker(run);

		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
		assertUnderKey(cipher, GATEWAYS, gatewayRow, "k0", credentials);
		assertUnderKey(cipher, WEBHOOKS, settingsRow, "k0", HOOK_SECRET);
		assertThat(outboxJobs.findByTypeAndAggregateId("REENCRYPT", run.getId()).orElseThrow().getStatus())
				.isEqualTo(OutboxStatus.DONE);

		// a gateway call with the re-encrypted credentials
		Seeded s = seedOpenSession(m, "15.00");
		mvc.perform(post("/api/v1/checkout/session/pay").headers(widgetHeaders(s.token()))).andExpect(status().isOk());
		worker.runOnce();
		assertThat(adapter.calls).hasSize(1);
		assertThat(adapter.calls.get(0).credentials()).isEqualTo(credentials);
		// and a signed webhook with the re-encrypted secret
		worker.runOnce();
		assertThat(sender.requests).hasSize(1);
		var request = sender.requests.get(0);
		assertThat(WebhookSigner.verify(HOOK_SECRET, request.headers().get("Kodicia-Signature"), request.body())).isTrue();
	}

	// ---- permanent failures ----

	@Test
	void corruptAndUnknownKeyRowsAreCountedLeftUntouchedAndTheRunStillTerminates() {
		CredentialsCipher k1 = cipherK1();
		long good = seed(GATEWAYS, legacy("good"));
		String flipped = cipherK0().encrypt("bad");
		int at = flipped.length() - 6;
		String corrupted = flipped.substring(0, at) + (flipped.charAt(at) == 'A' ? 'B' : 'A') + flipped.substring(at + 1);
		long corruptRow = seed(GATEWAYS, corrupted);
		long malformed = seed(GATEWAYS, "k0.not!!base64");
		String unknownValue = com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("secret-of-k7");
		long unknownRow = seed(GATEWAYS, unknownValue);
		long pendingBefore = pending(GATEWAYS, "k1", k1.keyIds());

		RotationRun run = service(k1).start(false, 2);
		int steps = finish(executor(k1), run);

		RotationProgress.ColumnProgress p = progress(run, GATEWAYS);
		assertThat(p.corrupt()).isEqualTo(2);
		assertThat(p.unknownKey()).isEqualTo(1);
		assertThat(p.processed()).isEqualTo(pendingBefore - 3);
		assertThat(steps).as("a single forward pass: permanent failures are never re-scanned forever").isLessThan(60);
		assertUnderKey(k1, GATEWAYS, good, "k1", "good");
		assertThat(stored(GATEWAYS, corruptRow)).isEqualTo(corrupted);
		assertThat(stored(GATEWAYS, malformed)).isEqualTo("k0.not!!base64");
		assertThat(stored(GATEWAYS, unknownRow)).isEqualTo(unknownValue);
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
		assertThat(allLogs()).doesNotContain(corrupted).doesNotContain(unknownValue);
	}

	// ---- conflicts ----

	/** A column whose replace first lets a NORMAL REQUEST rewrite the row (what would race in production). */
	private final class RacingColumn extends DelegatingColumn {

		final long target;
		final int times;
		final AtomicInteger fired = new AtomicInteger();

		RacingColumn(EncryptedColumn delegate, long target, int times) {
			super(delegate);
			this.target = target;
			this.times = times;
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			if (expected.id() == target && fired.get() < times) {
				normalUpdate(GATEWAYS, target, legacy("newer-" + fired.incrementAndGet()));
			}
			return super.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	@Test
	void aConcurrentNormalChangeWinsAndTheFollowUpPassReencryptsTheNewerValue() {
		CredentialsCipher k1 = cipherK1();
		seed(GATEWAYS, legacy("other"));
		long raced = seed(GATEWAYS, legacy("older"));
		RacingColumn racing = new RacingColumn(column(GATEWAYS), raced, 1);

		RotationRun run = service(k1).start(false, 100);
		finish(executor(k1, registryWith(racing)), run);

		assertThat(racing.fired.get()).isEqualTo(1);
		assertUnderKey(k1, GATEWAYS, raced, "k1", "newer-1");
		assertThat(progress(run, GATEWAYS).conflict()).as("the conflict was resolved by the follow-up pass").isZero();
		assertThat(progress(run, GATEWAYS).pass()).isEqualTo(2);
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	@Test
	void aConflictThatNeverGoesAwayIsReportedAfterTheBoundedPassesAndNeverLoopsForever() {
		CredentialsCipher k1 = cipherK1();
		long raced = seed(GATEWAYS, legacy("older"));
		RacingColumn racing = new RacingColumn(column(GATEWAYS), raced, 1000);

		RotationRun run = service(k1).start(false, 100);
		finish(executor(k1, registryWith(racing)), run);

		assertThat(racing.fired.get()).as("exactly three passes tried the row").isEqualTo(3);
		RotationProgress.ColumnProgress p = progress(run, GATEWAYS);
		assertThat(p.conflict()).isEqualTo(1);
		assertThat(p.pass()).isEqualTo(3);
		assertThat(p.state().name()).isEqualTo("DONE");
		assertThat(cipherK0().decrypt(stored(GATEWAYS, raced))).as("the newer value was never overwritten")
				.isEqualTo("newer-3");
		assertThat(cipherK0().keyIdOf(stored(GATEWAYS, raced))).as("legacy: untouched").isEmpty();
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	@Test
	void aRowLockedByARequestIsSkippedWithoutBlockingAndPickedUpByTheNextPass() throws Exception {
		CredentialsCipher k1 = cipherK1();
		long locked = seed(GATEWAYS, legacy("locked-old"));
		long free = seed(GATEWAYS, legacy("free"));
		ExecutorService pool = Executors.newSingleThreadExecutor();
		CountDownLatch held = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		TransactionTemplate tx = new TransactionTemplate(txManager);
		Future<?> request = pool.submit(() -> tx.executeWithoutResult(s -> {
			normalUpdate(GATEWAYS, locked, legacy("locked-new"));
			held.countDown();
			try {
				release.await(60, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		try {
			assertThat(held.await(20, TimeUnit.SECONDS)).isTrue();
			ReencryptionExecutor executor = executor(k1);
			RotationRun run = service(k1).start(false, 100);

			// every step must return promptly even though a request holds a row lock (SKIP LOCKED, never a wait)
			for (int i = 0; i < MAX_STEPS && !progress(run, GATEWAYS).state().name().equals("RUNNING"); i++) {
				assertTimeoutPreemptively(Duration.ofSeconds(30), () -> executor.step(run.getId()));
			}

			assertUnderKey(k1, GATEWAYS, free, "k1", "free");
			assertThat(progress(run, GATEWAYS).conflict()).as("the locked row is a conflict, not a wait").isEqualTo(1);
			assertThat(cipherK0().keyIdOf(stored(GATEWAYS, locked))).as("untouched while locked").isEmpty();

			release.countDown();
			request.get(20, TimeUnit.SECONDS);
			finish(executor, run);

			assertUnderKey(k1, GATEWAYS, locked, "k1", "locked-new");
			assertThat(progress(run, GATEWAYS).conflict()).isZero();
			assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	// ---- two instances ----

	/** Counts every replace attempt per row id: with disjoint batches no id is ever attempted twice. */
	private final class CountingColumn extends DelegatingColumn {

		final Map<Long, AtomicInteger> attempts = new ConcurrentHashMap<>();

		CountingColumn(EncryptedColumn delegate) {
			super(delegate);
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			attempts.computeIfAbsent(expected.id(), k -> new AtomicInteger()).incrementAndGet();
			return super.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	@Test
	void twoInstancesRunningTheSameRunNeverDoubleProcessARow() throws Exception {
		CredentialsCipher k1 = cipherK1();
		List<CountingColumn> counting = new ArrayList<>();
		List<EncryptedColumn> wrapped = new ArrayList<>();
		for (EncryptedColumn c : registry.all()) {
			CountingColumn cc = new CountingColumn(c);
			counting.add(cc);
			wrapped.add(cc);
		}
		EncryptedColumns columns = new EncryptedColumns(wrapped);
		Map<String, List<Long>> seeded = new LinkedHashMap<>();
		Map<String, Map<Long, Long>> versions = new LinkedHashMap<>();
		for (String column : COLUMNS) {
			List<Long> rows = new ArrayList<>();
			Map<Long, Long> before = new LinkedHashMap<>();
			for (int i = 0; i < 10; i++) {
				long id = seed(column, legacy("two-" + column + "-" + i));
				rows.add(id);
				before.put(id, versionOf(column, id));
			}
			seeded.put(column, rows);
			versions.put(column, before);
		}
		Map<String, Long> pendingBefore = new LinkedHashMap<>();
		COLUMNS.forEach(c -> pendingBefore.put(c, pending(c, "k1", k1.keyIds())));
		RotationRun run = service(k1).start(false, 3);
		ReencryptionExecutor a = executor(k1, columns);
		ReencryptionExecutor b = executor(k1, columns);
		CyclicBarrier barrier = new CyclicBarrier(2);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			List<Future<Integer>> workers = new ArrayList<>();
			for (ReencryptionExecutor instance : List.of(a, b)) {
				workers.add(pool.submit(() -> {
					barrier.await(20, TimeUnit.SECONDS);
					int busy = 0;
					for (int i = 0; i < MAX_STEPS * 4; i++) {
						StepOutcome outcome = instance.step(run.getId());
						if (outcome == StepOutcome.FINISHED) {
							return busy;
						}
						if (outcome == StepOutcome.BUSY) {
							busy++;
							Thread.sleep(2);
						}
					}
					throw new AssertionError("instance did not finish");
				}));
			}
			for (Future<Integer> w : workers) {
				w.get(120, TimeUnit.SECONDS);
			}
		}
		finally {
			pool.shutdownNow();
		}

		for (String column : COLUMNS) {
			for (long id : seeded.get(column)) {
				assertThat(cipherK1().keyIdOf(stored(column, id))).contains("k1");
				if (column(column).versioned()) {
					assertThat(versionOf(column, id)).as(column + " " + id + " rewritten exactly once")
							.isEqualTo(versions.get(column).get(id) + 1);
				}
			}
			assertThat(progress(run, column).processed()).as(column + " counts are exact").isEqualTo(pendingBefore.get(column));
			assertThat(progress(run, column).conflict()).isZero();
		}
		for (CountingColumn cc : counting) {
			assertThat(cc.attempts.values()).as(cc.name() + ": no row was attempted twice").allSatisfy(n -> assertThat(n.get()).isEqualTo(1));
		}
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	/** Blocks inside the first replace so a second instance can try the same run while a batch is in flight. */
	private final class GatedColumn extends DelegatingColumn {

		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch gate = new CountDownLatch(1);
		final AtomicInteger calls = new AtomicInteger();
		volatile boolean armed;

		GatedColumn(EncryptedColumn delegate) {
			super(delegate);
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			if (armed && calls.incrementAndGet() == 1) {
				entered.countDown();
				try {
					gate.await(60, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			return super.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	@Test
	void aSecondInstanceFindsTheBatchInFlightBusyAndDoesNotWaitOrProcess() throws Exception {
		CredentialsCipher k1 = cipherK1();
		List<Long> rows = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			rows.add(seed(GATEWAYS, legacy("busy-" + i)));
		}
		GatedColumn gated = new GatedColumn(column(GATEWAYS));
		RotationRun run = service(k1).start(false, 4);
		ReencryptionExecutor a = executor(k1, registryWith(gated));
		ReencryptionExecutor b = executor(k1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			// get to the gateways column first (empty columns before it cost a step each)
			stepUntil(a, run, r -> r.getProgress().column(GATEWAYS).state().name().equals("RUNNING"));
			gated.armed = true;
			Future<StepOutcome> inFlight = pool.submit(() -> a.step(run.getId()));
			assertThat(gated.entered.await(20, TimeUnit.SECONDS)).isTrue();

			StepOutcome other = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> b.step(run.getId()));

			assertThat(other).isEqualTo(StepOutcome.BUSY);
			gated.gate.countDown();
			assertThat(inFlight.get(30, TimeUnit.SECONDS)).isEqualTo(StepOutcome.MORE);
			finish(b, run);
		}
		finally {
			gated.gate.countDown();
			pool.shutdownNow();
		}

		for (int i = 0; i < rows.size(); i++) {
			assertUnderKey(k1, GATEWAYS, rows.get(i), "k1", "busy-" + i);
			assertThat(versionOf(GATEWAYS, rows.get(i))).isEqualTo(1);
		}
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	// ---- crash and resume ----

	/** Throws on the n-th replace of this column, as if the process died in the middle of a batch. */
	private final class CrashingColumn extends DelegatingColumn {

		final AtomicInteger replaces = new AtomicInteger();
		volatile int crashAt = -1;

		CrashingColumn(EncryptedColumn delegate) {
			super(delegate);
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			if (replaces.incrementAndGet() == crashAt) {
				throw new IllegalStateException("simulated crash");
			}
			return super.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	@Test
	void aCrashInTheMiddleOfABatchRollsTheBatchBackAndTheRunResumesFromTheStoredLastId() {
		CredentialsCipher k1 = cipherK1();
		List<Long> rows = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			rows.add(seed(GATEWAYS, legacy("resume-" + i)));
		}
		List<Long> pendingIds = column(GATEWAYS).nextBatch("k1", 0, 1000).stream().map(EncryptedRow::id).toList();
		CrashingColumn crashing = new CrashingColumn(column(GATEWAYS));
		RotationRun run = service(k1).start(false, 2);
		ReencryptionExecutor first = executor(k1, registryWith(crashing));

		stepUntil(first, run, r -> r.getProgress().column(GATEWAYS).processed() >= 4);

		long storedLastId = progress(run, GATEWAYS).lastId();
		assertThat(storedLastId).isEqualTo(pendingIds.get(3));
		for (int i = 0; i < pendingIds.size(); i++) {
			java.util.Optional<String> keyId = cipherK1().keyIdOf(stored(GATEWAYS, pendingIds.get(i)));
			if (i < 4) {
				assertThat(keyId).as("row " + i).contains("k1");
			}
			else {
				assertThat(keyId).as("row " + i).isNotEqualTo(java.util.Optional.of("k1"));
			}
		}

		// the process dies after re-encrypting ONE row of the next batch: its transaction never commits
		crashing.crashAt = crashing.replaces.get() + 2;
		assertThatThrownBy(() -> first.step(run.getId())).isInstanceOf(IllegalStateException.class);

		assertThat(progress(run, GATEWAYS).lastId()).as("the cursor did not move").isEqualTo(storedLastId);
		assertThat(progress(run, GATEWAYS).processed()).isEqualTo(4);
		assertThat(cipherK1().keyIdOf(stored(GATEWAYS, pendingIds.get(4)))).as("rolled back with its batch")
				.isNotEqualTo(java.util.Optional.of("k1"));
		assertThat(cipherK1().keyIdOf(stored(GATEWAYS, pendingIds.get(5)))).isNotEqualTo(java.util.Optional.of("k1"));
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.RUNNING);

		// a new process (a new executor) resumes and finishes; every row was rewritten exactly once
		finish(executor(k1), run);

		for (int i = 0; i < rows.size(); i++) {
			assertUnderKey(k1, GATEWAYS, rows.get(i), "k1", "resume-" + i);
			assertThat(versionOf(GATEWAYS, rows.get(i))).isEqualTo(1);
		}
		assertThat(progress(run, GATEWAYS).processed()).isEqualTo(pendingIds.size());
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	@Test
	void aWorkerThatDiedHoldingTheJobIsRecoveredByTheStaleLockAndTheRunCompletes() {
		List<Long> rows = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			rows.add(seed(GATEWAYS, legacy("stale-" + i)));
		}
		RotationRun run = rotation.start(false, 2);
		makeReencryptDue();
		assertThat(worker.runOnce()).isEqualTo(1);
		OutboxJob job = outboxJobs.findByTypeAndAggregateId("REENCRYPT", run.getId()).orElseThrow();
		assertThat(job.getStatus()).as("one batch per execution, then deferred").isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).as("a deferral is not a failed attempt").isZero();

		// the worker that claimed the job next dies without settling it
		jdbc.update("update outbox_jobs set status = 'PROCESSING', locked_at = ? where id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(30))), job.getId());
		assertThat(outbox.requeueStale()).isEqualTo(1);

		drainThroughTheWorker(run);

		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
		for (int i = 0; i < rows.size(); i++) {
			assertUnderKey(cipher, GATEWAYS, rows.get(i), "k0", "stale-" + i);
			assertThat(versionOf(GATEWAYS, rows.get(i))).isEqualTo(1);
		}
	}

	// ---- dry run ----

	private Map<String, String> snapshot() {
		Map<String, String> all = new LinkedHashMap<>();
		for (String name : COLUMNS) {
			EncryptedColumn c = column(name);
			String sql = "select " + c.idColumn() + ", " + c.column() + (c.versioned() ? ", version" : ", 0") + " from "
					+ c.table() + " order by " + c.idColumn();
			jdbc.query(sql, rs -> {
				all.put(name + "#" + rs.getLong(1), rs.getString(2) + "|" + rs.getLong(3));
			});
		}
		return all;
	}

	@Test
	void aDryRunWritesNothingToTheEncryptedColumnsAndReportsWhatWouldHappen() {
		CredentialsCipher k1 = cipherK1();
		for (String column : COLUMNS) {
			seed(column, legacy("dry-" + column));
			seed(column, cipherK0().encrypt("dry2-" + column));
		}
		seed(GATEWAYS, com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("x"));
		Map<String, String> before = snapshot();
		Map<String, Long> pendingBefore = new LinkedHashMap<>();
		COLUMNS.forEach(c -> pendingBefore.put(c, pending(c, "k1", k1.keyIds())));
		Map<String, Map<String, Long>> countsBefore = new LinkedHashMap<>();
		COLUMNS.forEach(c -> countsBefore.put(c, column(c).countByKeyId(k1.keyIds())));

		RotationRun run = service(k1).start(true, 2);
		finish(executor(k1), run);

		assertThat(snapshot()).as("not one stored byte or version changed").isEqualTo(before);
		COLUMNS.forEach(c -> assertThat(column(c).countByKeyId(k1.keyIds())).isEqualTo(countsBefore.get(c)));
		RotationRun done = reload(run);
		assertThat(done.isDryRun()).isTrue();
		assertThat(done.getStatus()).isEqualTo(RotationStatus.COMPLETED);
		assertThat(progress(run, GATEWAYS).unknownKey()).isEqualTo(1);
		for (String column : COLUMNS) {
			long unknown = progress(run, column).unknownKey();
			assertThat(progress(run, column).processed() + unknown).as(column + ": would-be counts").isEqualTo(pendingBefore.get(column));
		}
	}

	// ---- cancel ----

	@Test
	void cancelStopsAfterTheCurrentBatchLeavesTheRestUntouchedAndANewRunCanStart() {
		CredentialsCipher k1 = cipherK1();
		for (int i = 0; i < 6; i++) {
			seed(GATEWAYS, legacy("cancel-" + i));
		}
		long pendingBefore = pending(GATEWAYS, "k1", k1.keyIds());
		RotationRunService service = service(k1);
		ReencryptionExecutor executor = executor(k1);
		RotationRun run = service.start(false, 2);
		stepUntil(executor, run, r -> r.getProgress().column(GATEWAYS).processed() >= 2);

		RotationRun requested = service.cancel();
		assertThat(requested.isCancelRequested()).isTrue();
		assertThat(requested.getStatus()).as("it stops at the next batch boundary, not at once").isEqualTo(RotationStatus.RUNNING);
		assertThat(executor.step(run.getId())).isEqualTo(StepOutcome.FINISHED);

		RotationRun canceled = reload(run);
		assertThat(canceled.getStatus()).isEqualTo(RotationStatus.CANCELED);
		assertThat(canceled.getFinishedAt()).isNotNull();
		assertThat(canceled.isActive()).isFalse();
		assertThat(progress(run, GATEWAYS).processed()).isEqualTo(2);
		assertThat(pending(GATEWAYS, "k1", k1.keyIds())).as("the remaining rows are untouched").isEqualTo(pendingBefore - 2);
		assertThat(executor.step(run.getId())).as("a finished run does nothing more").isEqualTo(StepOutcome.FINISHED);

		RotationRun next = service.start(false, 100);
		assertThat(next.getId()).isNotEqualTo(run.getId());
		finish(executor, next);
		assertThat(pending(GATEWAYS, "k1", k1.keyIds())).isZero();
		assertThat(reload(next).getStatus()).isEqualTo(RotationStatus.COMPLETED);
	}

	@Test
	void cancelWithoutAnActiveRunIsRefused() {
		assertThatThrownBy(() -> service(cipherK1()).cancel())
				.isInstanceOf(com.kodicia.billing.crypto.NoActiveRotationException.class);
	}

	// ---- the single active run ----

	@Test
	void twoStartsAtTheSameInstantYieldExactlyOneRunAndOneConflict() throws Exception {
		CredentialsCipher k1 = cipherK1();
		seed(GATEWAYS, legacy("race"));
		RotationRunService service = service(k1);
		ReencryptionExecutor executor = executor(k1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			for (int round = 0; round < 5; round++) {
				CyclicBarrier barrier = new CyclicBarrier(2);
				List<Future<Object>> attempts = new ArrayList<>();
				for (int i = 0; i < 2; i++) {
					attempts.add(pool.submit(() -> {
						barrier.await(20, TimeUnit.SECONDS);
						try {
							return service.start(false, 10);
						}
						catch (RotationAlreadyRunningException e) {
							return e;
						}
					}));
				}
				int runs = 0;
				int conflicts = 0;
				RotationRun started = null;
				for (Future<Object> attempt : attempts) {
					Object result = attempt.get(60, TimeUnit.SECONDS);
					if (result instanceof RotationRun r) {
						runs++;
						started = r;
					}
					else if (result instanceof RotationAlreadyRunningException) {
						conflicts++;
					}
				}
				assertThat(runs).as("round " + round).isEqualTo(1);
				assertThat(conflicts).as("round " + round).isEqualTo(1);
				assertThat(jdbc.queryForObject("select count(*) from crypto_rotation_runs where status = 'RUNNING'", Long.class))
						.isEqualTo(1);
				assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REENCRYPT' and aggregate_id = ?",
						Long.class, started.getId())).as("the loser left no job").isEqualTo(1);
				assertThat(jdbc.queryForObject("select count(*) from outbox_jobs where type = 'REENCRYPT'", Long.class))
						.as("one job per started run").isEqualTo(round + 1L);
				// stop the run so the next round can start again
				service.cancel();
				assertThat(executor.step(started.getId())).isEqualTo(StepOutcome.FINISHED);
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	// ---- database outage ----

	/** Fails like a lost database connection on the n-th call of one operation. */
	private final class OutageColumn extends DelegatingColumn {

		volatile boolean failClaim;
		volatile int failReplaceAt = -1;
		final AtomicInteger replaces = new AtomicInteger();

		OutageColumn(EncryptedColumn delegate) {
			super(delegate);
		}

		@Override
		public List<EncryptedRow> nextBatchClaimed(String activeKeyId, long afterId, int limit) {
			if (failClaim) {
				failClaim = false;
				throw new CannotGetJdbcConnectionException("down jdbc:postgresql://secret-host:5432/db",
						new SQLTransientConnectionException("down"));
			}
			return super.nextBatchClaimed(activeKeyId, afterId, limit);
		}

		@Override
		public boolean replaceIfUnchanged(EncryptedRow expected, String newCiphertext) {
			if (replaces.incrementAndGet() == failReplaceAt) {
				throw new CannotGetJdbcConnectionException("down jdbc:postgresql://secret-host:5432/db",
						new SQLTransientConnectionException("down"));
			}
			return super.replaceIfUnchanged(expected, newCiphertext);
		}
	}

	@Test
	void aDatabaseOutageDuringABatchRollsBackDefersTheJobAndTheRunResumesWithNoWrongState() {
		CredentialsCipher k1 = cipherK1();
		List<Long> rows = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			rows.add(seed(GATEWAYS, legacy("outage-" + i)));
		}
		OutageColumn outage = new OutageColumn(column(GATEWAYS));
		RotationRunService service = service(k1);
		RotationRun run = service.start(false, 3);
		ReencryptJobHandler handler = new ReencryptJobHandler(executor(k1, registryWith(outage)), service);
		OutboxJob job = outboxJobs.findByTypeAndAggregateId("REENCRYPT", run.getId()).orElseThrow();
		stepUntil(executor(k1, registryWith(outage)), run, r -> r.getProgress().column(GATEWAYS).state().name().equals("RUNNING"));

		Map<String, String> stateBefore = snapshot();
		long processedBefore = progress(run, GATEWAYS).processed();
		long lastIdBefore = progress(run, GATEWAYS).lastId();

		// 1) the claim fails
		outage.failClaim = true;
		JobOutcome claimFailed = handler.handle(job);
		// 2) the connection drops after the first row of the next batch was re-encrypted
		outage.failReplaceAt = outage.replaces.get() + 2;
		JobOutcome midBatch = handler.handle(job);

		assertThat(claimFailed.deferral()).isTrue();
		assertThat(midBatch.deferral()).isTrue();
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.RUNNING);
		assertThat(progress(run, GATEWAYS).processed()).as("nothing was counted for the failed batches")
				.isEqualTo(processedBefore);
		assertThat(progress(run, GATEWAYS).lastId()).isEqualTo(lastIdBefore);
		assertThat(snapshot()).as("rolled back: no row changed").isEqualTo(stateBefore);
		assertThat(logs.list).filteredOn(e -> e.getThrowableProxy() != null && e.getLoggerName().contains("billing"))
				.as("no stack trace is logged for an outage").isEmpty();
		assertThat(allLogs()).doesNotContain("secret-host");

		// the database is back: the same handler finishes the run
		JobOutcome outcome = JobOutcome.defer("x", Duration.ofSeconds(1));
		for (int i = 0; i < MAX_STEPS && outcome.deferral(); i++) {
			outcome = handler.handle(job);
		}
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(reload(run).getStatus()).isEqualTo(RotationStatus.COMPLETED);
		for (int i = 0; i < rows.size(); i++) {
			assertUnderKey(k1, GATEWAYS, rows.get(i), "k1", "outage-" + i);
			assertThat(versionOf(GATEWAYS, rows.get(i))).isEqualTo(1);
		}
	}

	// ---- status ----

	@Test
	void theStatusCountsAreExactAndAKeyIsRetirableOnlyWhenEveryColumnIsEmptyOfIt() {
		CredentialsCipher k1 = cipherK1();
		CryptoStatusService statusService = new CryptoStatusService(k1, registry, rotationRuns);
		for (String column : COLUMNS) {
			seed(column, legacy("status-" + column));
			seed(column, k1.encrypt("status2-" + column));
		}
		seed(TOKENS, com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("u"));

		CryptoStatusResponse before = statusService.status();

		assertThat(before.keyIds()).containsExactly("k0", "k1");
		assertThat(before.activeKeyId()).isEqualTo("k1");
		for (var c : before.columns()) {
			assertThat(c.counts().keySet()).containsExactly("k0", "k1", "legacy", "unknown");
			assertThat(c.counts().get("legacy")).as(c.name()).isGreaterThanOrEqualTo(1);
			assertThat(c.counts().get("k1")).as(c.name()).isGreaterThanOrEqualTo(1);
		}
		assertThat(before.retirableKeyIds()).as("k0 still protects legacy rows").doesNotContain("k0");

		finish(executor(k1), service(k1).start(false, 50));

		CryptoStatusResponse after = statusService.status();
		for (var c : after.columns()) {
			assertThat(c.counts().get("legacy")).isZero();
			assertThat(c.counts().get("k0")).as(c.name()).isZero();
		}
		assertThat(after.retirableKeyIds()).as("the unknown row does not hold k0").containsExactly("k0");
		assertThat(after.lastRun()).isNotNull();
		assertThat(after.lastRun().status()).isEqualTo("COMPLETED");

		// with k1 configured but k0 active, k1 holds nothing: it is retirable
		CryptoStatusService reversed = new CryptoStatusService(new CredentialsCipher(KEY0, "k1:" + KEY1, "k0"), registry,
				rotationRuns);
		assertThat(reversed.status().retirableKeyIds()).doesNotContain("k0");
	}

	// ---- storage ----

	@Test
	void theProgressDocumentIsStoredInTheCanonicalFormSoReadingAndRewritingItNeverDirtiesTheRow() {
		CredentialsCipher k1 = cipherK1();
		seed(GATEWAYS, legacy("canonical"));
		RotationRun run = service(k1).start(false, 1);
		ReencryptionExecutor executor = executor(k1);
		stepUntil(executor, run, r -> r.getProgress().column(GATEWAYS).processed() >= 1);
		long version = reload(run).getVersion();

		new TransactionTemplate(txManager).executeWithoutResult(s -> {
			RotationRun r = rotationRuns.findById(run.getId()).orElseThrow();
			r.setProgress(RotationProgress.fromMap(r.getProgress().toMap()));
			rotationRuns.saveAndFlush(r);
		});

		assertThat(reload(run).getVersion()).as("an identical document is not a change").isEqualTo(version);
		finish(executor, run);
		assertThat(reload(run).getVersion()).isGreaterThan(version);
	}

	// ---- leaks ----

	@Test
	void noKeyMaterialPlaintextOrCiphertextAppearsInLogsResponsesEventsJobsOrRunRecords() throws Exception {
		List<String> sentinels = new ArrayList<>();
		for (String column : COLUMNS) {
			String plain = "SENTINEL-" + column.replace('.', '-') + "-" + System.nanoTime();
			sentinels.add(plain);
			seed(column, legacy(plain));
		}
		List<String> bodies = new ArrayList<>();
		String auth = admin.bearer();
		// phase 1: the application's own beans, over HTTP, legacy -> k0.
		bodies.add(mvc.perform(get("/api/v1/admin/crypto/status").header("Authorization", auth)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
		String started = mvc.perform(post("/api/v1/admin/crypto/reencrypt").header("Authorization", auth))
				.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		bodies.add(started);
		RotationRun run = rotationRuns.findAll().get(0);
		drainThroughTheWorker(run);
		bodies.add(mvc.perform(get("/api/v1/admin/crypto/status").header("Authorization", auth)).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
		// phase 2: a second key, hand-built beans
		CredentialsCipher k1 = cipherK1();
		for (String column : COLUMNS) {
			String plain = "SENTINEL-K1-" + column.replace('.', '-') + "-" + System.nanoTime();
			sentinels.add(plain);
			seed(column, legacy(plain));
		}
		RotationRun second = service(k1).start(false, 2);
		finish(executor(k1), second);
		bodies.add(new CryptoStatusService(k1, registry, rotationRuns).status().toString());

		List<String> newCiphertexts = new ArrayList<>();
		for (String name : COLUMNS) {
			EncryptedColumn c = column(name);
			newCiphertexts.addAll(jdbc.queryForList("select " + c.column() + " from " + c.table() + " where " + c.column()
					+ " is not null and " + c.column() + " like 'k%.%'", String.class));
		}
		assertThat(newCiphertexts).isNotEmpty();
		List<String> secrets = new ArrayList<>(sentinels);
		secrets.addAll(newCiphertexts);
		secrets.add(KEY0);
		secrets.add(KEY1);

		String haystack = allLogs() + "\n" + String.join("\n", bodies);
		for (String secret : secrets) {
			assertThat(haystack).as("logs and responses").doesNotContain(secret);
		}
		// every table except the three encrypted columns themselves
		List<String> tables = jdbc.queryForList("select table_name from information_schema.tables where table_schema in "
				+ "(select current_schema()) and table_type = 'BASE TABLE'", String.class);
		for (String table : tables) {
			List<String> textColumns = jdbc.queryForList("select column_name from information_schema.columns where "
					+ "table_name = ? and table_schema = current_schema() and data_type in ('character varying', 'text', "
					+ "'character', 'json', 'jsonb', 'CHARACTER VARYING', 'CHARACTER LARGE OBJECT', 'JSON')", String.class, table);
			for (String col : textColumns) {
				boolean encrypted = COLUMNS.contains(table + "." + col);
				for (String secret : secrets) {
					if (encrypted && !secret.startsWith("SENTINEL") && !secret.equals(KEY0) && !secret.equals(KEY1)) {
						continue; // the new ciphertexts legitimately live in their own column
					}
					Long hits = jdbc.queryForObject("select count(*) from " + table + " where cast(" + col + " as varchar) like ?",
							Long.class, "%" + secret + "%");
					assertThat(hits).as(table + "." + col + " must not contain a secret").isZero();
				}
			}
		}
		// the job rows and the run record in particular
		assertThat(jdbc.queryForList("select payload from outbox_jobs where type = 'REENCRYPT'", String.class))
				.allSatisfy(p -> assertThat(p).isNull());
	}
}
