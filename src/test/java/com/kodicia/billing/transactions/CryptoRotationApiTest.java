package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.crypto.RotationRun;
import com.kodicia.billing.outbox.OutboxJob;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The three operator endpoints over the real stack (rolled back per test; the same assertions run on PostgreSQL through
 * PgCryptoRotationApiTest). The application cipher has one key (k0) active, so LEGACY rows are what is pending here.
 */
@Import(AdminTokens.class)
public class CryptoRotationApiTest extends CryptoRotationTestBase {

	static final String STATUS = "/api/v1/admin/crypto/status";
	static final String REENCRYPT = "/api/v1/admin/crypto/reencrypt";
	static final String CANCEL = "/api/v1/admin/crypto/reencrypt/cancel";

	@Autowired
	AdminTokens admin;

	private final ObjectMapper json = new ObjectMapper();

	private ResultActions adminGet(String path) throws Exception {
		return mvc.perform(get(path).header("Authorization", admin.bearer()));
	}

	private ResultActions adminPost(String path) throws Exception {
		return mvc.perform(post(path).header("Authorization", admin.bearer()));
	}

	private JsonNode statusBody() throws Exception {
		return json.readTree(adminGet(STATUS).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
	}

	private static JsonNode columnOf(JsonNode status, String name) {
		for (JsonNode c : status.get("columns")) {
			if (name.equals(c.get("name").asString())) {
				return c;
			}
		}
		throw new AssertionError("column missing: " + name);
	}

	private void assertProblem(ResultActions r, int code) throws Exception {
		r.andExpect(status().is(code)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(code));
	}

	// ---- authentication ----

	@Test
	void everyCryptoEndpointNeedsAPlatformToken() throws Exception {
		for (String path : List.of(STATUS, REENCRYPT, CANCEL)) {
			ResultActions noToken = path.equals(STATUS) ? mvc.perform(get(path)) : mvc.perform(post(path));
			noToken.andExpect(status().isUnauthorized());
			ResultActions tenant = path.equals(STATUS)
					? mvc.perform(get(path).header("Authorization", "Bearer " + admin.tenantToken()))
					: mvc.perform(post(path).header("Authorization", "Bearer " + admin.tenantToken()));
			tenant.andExpect(status().isForbidden());
		}
		assertThat(rotationRuns.count()).as("nothing was started by a refused request").isZero();
	}

	// ---- status ----

	@Test
	void statusShowsTheKeyIdsOnlyTheActiveIdAndExactCountsPerColumn() throws Exception {
		JsonNode before = statusBody();
		for (String column : COLUMNS) {
			seed(column, legacy("sentinel-a"));
			seed(column, legacy("sentinel-b"));
			seed(column, cipherK0().encrypt("sentinel-c"));
			seed(column, LegacyCiphertextsAccess.unknown("sentinel-d"));
		}

		JsonNode after = statusBody();

		assertThat(after.get("keyIds")).extracting(JsonNode::asString).containsExactly("k0");
		assertThat(after.get("activeKeyId").asString()).isEqualTo("k0");
		assertThat(after.get("columns")).extracting(c -> c.get("name").asString()).containsExactlyInAnyOrderElementsOf(COLUMNS);
		for (String column : COLUMNS) {
			JsonNode b = columnOf(before, column).get("counts");
			JsonNode a = columnOf(after, column).get("counts");
			assertThat(a.get("legacy").asLong() - b.get("legacy").asLong()).as(column).isEqualTo(2);
			// +1 sentinel-c, and the merchants created by the seeding helper hold their own k0 gateway credentials
			assertThat(a.get("k0").asLong() - b.get("k0").asLong()).as(column).isGreaterThanOrEqualTo(1);
			assertThat(a.get("unknown").asLong() - b.get("unknown").asLong()).as(column).isEqualTo(1);
		}
		// Only the id k0 is configured and it is the active one: no key can be retired.
		assertThat(after.get("retirableKeyIds")).isEmpty();
		assertThat(after.get("lastRun") == null || after.get("lastRun").isNull()).isTrue();
	}

	@Test
	void statusNeverContainsKeyMaterialCiphertextOrInternalIds() throws Exception {
		seed(GATEWAYS, legacy("SENTINEL-PLAINTEXT-1"));
		String stored = stored(GATEWAYS, jdbc.queryForObject("select max(id) from tenant_gateways", Long.class));

		String body = adminGet(STATUS).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain(KEY0).doesNotContain(KEY1).doesNotContain(stored).doesNotContain("SENTINEL")
				.doesNotContain("\"id\"").doesNotContain("ciphertext").doesNotContain("plaintext");
	}

	// ---- start ----

	@Test
	void reencryptWithBadParametersIs400() throws Exception {
		seed(GATEWAYS, legacy("x"));
		for (String query : List.of("?batchSize=0", "?batchSize=1001", "?batchSize=-5", "?batchSize=abc", "?dryRun=maybe")) {
			assertProblem(adminPost(REENCRYPT + query), 400);
		}
		assertThat(rotationRuns.count()).isZero();
	}

	@Test
	void reencryptWithNothingPendingIs422() throws Exception {
		assertProblem(adminPost(REENCRYPT), 422);
		assertProblem(adminPost(REENCRYPT + "?dryRun=true"), 422);
		assertThat(rotationRuns.count()).isZero();
	}

	@Test
	void reencryptStartsARunAnswers202AndEnqueuesTheJobAtomically() throws Exception {
		seed(GATEWAYS, legacy("x"));

		String body = adminPost(REENCRYPT).andExpect(status().isAccepted())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)).andExpect(jsonPath("$.status").value("RUNNING"))
				.andExpect(jsonPath("$.dryRun").value(false)).andExpect(jsonPath("$.activeKeyId").value("k0"))
				.andExpect(jsonPath("$.batchSize").value(200)).andExpect(jsonPath("$.cancelRequested").value(false))
				.andExpect(jsonPath("$.startedAt").exists()).andExpect(jsonPath("$.id").doesNotExist())
				.andReturn().getResponse().getContentAsString();

		JsonNode run = json.readTree(body);
		assertThat(UUID.fromString(run.get("runId").asString())).isNotNull();
		assertThat(run.get("finishedAt") == null || run.get("finishedAt").isNull()).isTrue();
		assertThat(run.get("columns")).extracting(c -> c.get("name").asString()).containsExactlyInAnyOrderElementsOf(COLUMNS);
		for (JsonNode c : run.get("columns")) {
			assertThat(c.get("state").asString()).isEqualTo("PENDING");
			assertThat(c.get("processed").asLong()).isZero();
			assertThat(c.get("failed").get("UNKNOWN_KEY").asLong()).isZero();
			assertThat(c.get("failed").get("CORRUPT").asLong()).isZero();
			assertThat(c.get("failed").get("CONFLICT").asLong()).isZero();
			assertThat(c.has("lastId")).as("no internal row id is exposed").isFalse();
		}
		RotationRun stored = rotationRuns.findAll().get(0);
		assertThat(stored.getStatus().name()).isEqualTo("RUNNING");
		OutboxJob job = outboxJobs.findByTypeAndAggregateId("REENCRYPT", stored.getId()).orElseThrow();
		assertThat(job.getStatus().name()).isEqualTo("PENDING");
		assertThat(job.getPayload()).as("the job carries no data at all").isNullOrEmpty();
		assertThat(job.getDeadlineAt()).as("a deadline instead of an attempts limit").isNotNull();
	}

	@Test
	void dryRunAndBatchSizeAreAcceptedWithinBounds() throws Exception {
		seed(GATEWAYS, legacy("x"));

		adminPost(REENCRYPT + "?dryRun=true&batchSize=50").andExpect(status().isAccepted()).andExpect(jsonPath("$.dryRun").value(true))
				.andExpect(jsonPath("$.batchSize").value(50));
	}

	@Test
	void aSecondStartWhileARunIsActiveIs409AndTheStatusShowsTheRunningRun() throws Exception {
		seed(GATEWAYS, legacy("x"));
		adminPost(REENCRYPT).andExpect(status().isAccepted());

		assertProblem(adminPost(REENCRYPT), 409);

		assertThat(rotationRuns.count()).isEqualTo(1);
		JsonNode status = statusBody();
		assertThat(status.get("lastRun").get("status").asString()).isEqualTo("RUNNING");
	}

	// ---- cancel ----

	@Test
	void cancelWithNoActiveRunIs409() throws Exception {
		assertProblem(adminPost(CANCEL), 409);
	}

	@Test
	void cancelMarksTheActiveRunAndIsIdempotentUntilItStops() throws Exception {
		seed(GATEWAYS, legacy("x"));
		adminPost(REENCRYPT).andExpect(status().isAccepted());

		adminPost(CANCEL).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"))
				.andExpect(jsonPath("$.cancelRequested").value(true));
		adminPost(CANCEL).andExpect(status().isOk()).andExpect(jsonPath("$.cancelRequested").value(true));

		assertThat(rotationRuns.findAll()).singleElement().satisfies(r -> assertThat(r.isCancelRequested()).isTrue());
	}

	/** Test-only access to a value under a key id no keyring of the tests contains. */
	static final class LegacyCiphertextsAccess {

		static String unknown(String plaintext) {
			return com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey(plaintext);
		}
	}
}
