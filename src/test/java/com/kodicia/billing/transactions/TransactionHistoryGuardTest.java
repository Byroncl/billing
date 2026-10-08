package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;

/**
 * Guards of the append-only history (plain JUnit): the repository only saves and reads, the entity has no setters, and the
 * status of a transaction changes in ONE place (the domain method) that is only called by ONE service (the recorder), so a
 * status can never change without its event.
 */
class TransactionHistoryGuardTest {

	private static final Path MAIN = Path.of("src/main/java");
	private static final String RECORDER = "com/kodicia/billing/transactions/service/TransactionRecorder.java";
	private static final String TRANSACTION = "com/kodicia/billing/transactions/domain/Transaction.java";
	private static final Pattern COMMENTS = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\n]*");

	// ---------------- the repository ----------------

	@Test
	void theRepositoryOffersOnlySaveAndReadQueries() {
		assertThat(Repository.class.isAssignableFrom(TransactionEventRepository.class)).isTrue();
		assertThat(CrudRepository.class.isAssignableFrom(TransactionEventRepository.class))
				.as("CrudRepository would bring delete and deleteAll").isFalse();
		for (Method m : TransactionEventRepository.class.getMethods()) {
			String name = m.getName().toLowerCase();
			assertThat(name).as(m.toString()).matches("save|saveandflush|find.*|get.*|count.*|exists.*|timeline.*");
			assertThat(m.isAnnotationPresent(Modifying.class)).as(m + " is @Modifying").isFalse();
			Query query = m.getAnnotation(Query.class);
			if (query != null) {
				assertThat(query.value().toLowerCase()).as(m.toString()).doesNotContain("update ")
						.doesNotContain("delete ").doesNotContain("insert ").doesNotContain("merge ");
			}
		}
		assertThat(Arrays.stream(TransactionEventRepository.class.getMethods()).map(Method::getName))
				.contains("save", "findByTransactionIdOrderByOccurredAtAscIdAsc");
	}

	@Test
	void theRepositorySourceHasNoUpdateOrDeleteQuery() throws IOException {
		String code = stripComments(Files.readString(MAIN.resolve(
				"com/kodicia/billing/transactions/repository/TransactionEventRepository.java")));
		assertThat(code).doesNotContain("@Modifying").doesNotContainIgnoringCase("update ")
				.doesNotContainIgnoringCase("delete ").doesNotContain("JpaRepository").doesNotContain("CrudRepository");
	}

	// ---------------- the entity ----------------

	@Test
	void theEventEntityIsImmutable() {
		for (Method m : TransactionEvent.class.getMethods()) {
			assertThat(m.getName()).as(m.toString()).doesNotStartWith("set");
		}
		assertThat(Arrays.stream(TransactionEvent.class.getConstructors()).toList()).as("no public constructor")
				.isEmpty();
		assertThat(TransactionEvent.class.isAnnotationPresent(org.hibernate.annotations.Immutable.class)).isTrue();
	}

	@Test
	void theTransactionHasOneStatusMutationAndNoSetter() {
		List<String> mutators = new ArrayList<>();
		for (Method m : Transaction.class.getDeclaredMethods()) {
			if (Modifier.isPublic(m.getModifiers()) && !Modifier.isStatic(m.getModifiers())
					&& !m.getName().startsWith("get")) {
				mutators.add(m.getName());
			}
		}
		assertThat(mutators).as("public non-getter methods of Transaction")
				.containsExactlyInAnyOrder("transitionTo", "assignGatewayClientRef", "recordLink", "addRefunded");
	}

	// ---------------- the choke point ----------------

	@Test
	void onlyTheRecorderCallsTheDomainTransitionAndBuildsEvents() throws IOException {
		List<String> transitionCallers = new ArrayList<>();
		List<String> eventBuilders = new ArrayList<>();
		for (Path file : sources()) {
			String relative = MAIN.relativize(file).toString().replace('\\', '/');
			String code = stripComments(Files.readString(file));
			if (code.contains(".transitionTo(")) {
				transitionCallers.add(relative);
			}
			if (code.contains("TransactionEvent.record(") || code.contains("TransactionEvent.created(")) {
				eventBuilders.add(relative);
			}
		}
		assertThat(transitionCallers).containsExactly(RECORDER);
		assertThat(eventBuilders).containsExactlyInAnyOrder(RECORDER, TRANSACTION);
	}

	@Test
	void onlyTheRecorderSavesEvents() throws IOException {
		List<String> savers = new ArrayList<>();
		for (Path file : sources()) {
			String code = stripComments(Files.readString(file));
			if (code.contains("TransactionEventRepository") && code.matches("(?s).*\\bevents\\.save\\(.*")) {
				savers.add(MAIN.relativize(file).toString().replace('\\', '/'));
			}
		}
		assertThat(savers).containsExactly(RECORDER);
	}

	@Test
	void noSourceAssignsATransactionStatusOutsideTheEntity() throws IOException {
		Pattern assignment = Pattern.compile("\\.status\\s*=[^=]|\\bsetStatus\\(");
		List<String> offenders = new ArrayList<>();
		for (Path file : sources()) {
			String relative = MAIN.relativize(file).toString().replace('\\', '/');
			boolean inScope = relative.contains("/transactions/") || relative.contains("/reports/");
			// A refund has its own small status (REQUESTED..FAILED), like a checkout session: it is not a transaction status.
			if (!inScope || relative.contains("/repository/") || relative.equals(TRANSACTION)
					|| relative.contains("CheckoutSession") || relative.endsWith("/domain/Refund.java")) {
				continue;
			}
			if (assignment.matcher(stripComments(Files.readString(file))).find()) {
				offenders.add(relative);
			}
		}
		assertThat(offenders).isEmpty();
	}

	private static List<Path> sources() throws IOException {
		try (Stream<Path> all = Files.walk(MAIN)) {
			return all.filter(p -> p.toString().endsWith(".java")).toList();
		}
	}

	private static String stripComments(String source) {
		return COMMENTS.matcher(source).replaceAll("");
	}
}
