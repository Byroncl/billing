package com.kodicia.billing.apikeys.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.dto.ApiKeyPageRequests;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class ApiKeyRepositoryTest {

	@Autowired
	ApiKeyRepository repository;
	@Autowired
	TenantRepository tenantRepository;
	@Autowired
	JdbcTemplate jdbc;

	Long tenantA;
	Long tenantB;
	int seq;

	@BeforeEach
	void tenants() {
		tenantA = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com")).getId();
		tenantB = tenantRepository.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com")).getId();
	}

	private ApiKey seed(Long tenantId, String name, Set<ApiKeyScope> scopes, Instant expiresAt, boolean active,
			String createdAt) {
		seq++;
		ApiKey k = ApiKey.create(tenantId, name, scopes, expiresAt, "kod_pre" + seq, "hash-" + seq + "-" + name, Set.of(),
				"kod_pk_seed" + seq);
		if (!active) {
			k.deactivate();
		}
		ReflectionTestUtils.setField(k, "createdAt", Instant.parse(createdAt));
		return repository.saveAndFlush(k);
	}

	private List<String> names(Long tenantId, ApiKeyFilter filter, String sort) {
		return repository.findAll(ApiKeySpecifications.from(tenantId, filter), ApiKeyPageRequests.of(0, 50, sort))
				.map(ApiKey::getName).getContent();
	}

	private static final ApiKeyFilter NONE = new ApiKeyFilter(null, null, null, null);

	@Test
	void savesPersistsScopesAndFindsScopedToTenant() {
		ApiKey saved = seed(tenantA, "ci", Set.of(ApiKeyScope.USERS_READ, ApiKeyScope.TRANSACTIONS_CREATE), null, true,
				"2026-01-01T00:00:00Z");

		ApiKey found = repository.findByPublicIdAndTenantId(saved.getPublicId(), tenantA).orElseThrow();

		assertThat(found.getId()).isNotNull();
		assertThat(found.getTenantId()).isEqualTo(tenantA);
		assertThat(found.getKeyPrefix()).startsWith("kod_pre");
		assertThat(found.getScopes()).containsExactlyInAnyOrder(ApiKeyScope.USERS_READ,
				ApiKeyScope.TRANSACTIONS_CREATE);
		assertThat(found.isActive()).isTrue();
		assertThat(found.getVersion()).isNotNull();
		assertThat(jdbc.queryForList("select scope from api_key_scopes where api_key_id = ?", String.class,
				found.getId())).containsExactlyInAnyOrder("USERS_READ", "TRANSACTIONS_CREATE");
	}

	@Test
	void otherTenantCannotFindKey() {
		ApiKey saved = seed(tenantA, "ci", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");

		assertThat(repository.findByPublicIdAndTenantId(saved.getPublicId(), tenantB)).isEmpty();
	}

	@Test
	void keyHashIsUnique() {
		repository.saveAndFlush(ApiKey.create(tenantA, "a", Set.of(ApiKeyScope.USERS_READ), null, "kod_aaaaaaaa", "H", Set.of(),
				"kod_pk_aaaaaaaa"));

		assertThatThrownBy(() -> repository.saveAndFlush(
				ApiKey.create(tenantA, "b", Set.of(ApiKeyScope.USERS_READ), null, "kod_bbbbbbbb", "H", Set.of(), "kod_pk_bbbbbbbb")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void updatingScopesReplacesRows() {
		ApiKey saved = seed(tenantA, "ci", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		saved.update(null, Set.of(ApiKeyScope.GATEWAYS_WRITE), null);
		repository.saveAndFlush(saved);

		assertThat(jdbc.queryForList("select scope from api_key_scopes where api_key_id = ?", String.class,
				saved.getId())).containsExactly("GATEWAYS_WRITE");
	}

	@Test
	void listIsScopedToTenant() {
		seed(tenantA, "a1", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		seed(tenantB, "b1", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-02T00:00:00Z");

		assertThat(names(tenantA, NONE, "createdAt,asc")).containsExactly("a1");
	}

	@Test
	void filtersByActive() {
		seed(tenantA, "on", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		seed(tenantA, "off", Set.of(ApiKeyScope.USERS_READ), null, false, "2026-01-02T00:00:00Z");

		assertThat(names(tenantA, new ApiKeyFilter(true, null, null, null), "createdAt,asc")).containsExactly("on");
		assertThat(names(tenantA, new ApiKeyFilter(false, null, null, null), "createdAt,asc")).containsExactly("off");
	}

	@Test
	void filtersByNameContainsCaseInsensitiveAndLiteralWildcards() {
		seed(tenantA, "Billing Prod", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		seed(tenantA, "100%_done", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-02T00:00:00Z");
		seed(tenantA, "other", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-03T00:00:00Z");

		assertThat(names(tenantA, new ApiKeyFilter(null, "billing", null, null), "createdAt,asc"))
				.containsExactly("Billing Prod");
		assertThat(names(tenantA, new ApiKeyFilter(null, "%_", null, null), "createdAt,asc"))
				.containsExactly("100%_done");
	}

	@Test
	void filtersByScopeWithoutDuplicates() {
		seed(tenantA, "multi", Set.of(ApiKeyScope.USERS_READ, ApiKeyScope.USERS_WRITE), null, true,
				"2026-01-01T00:00:00Z");
		seed(tenantA, "gw", Set.of(ApiKeyScope.GATEWAYS_READ), null, true, "2026-01-02T00:00:00Z");

		assertThat(names(tenantA, new ApiKeyFilter(null, null, ApiKeyScope.USERS_READ, null), "createdAt,asc"))
				.containsExactly("multi");
		assertThat(names(tenantA, new ApiKeyFilter(null, null, ApiKeyScope.GATEWAYS_READ, null), "createdAt,asc"))
				.containsExactly("gw");
	}

	@Test
	void filtersByExpired() {
		Instant now = Instant.now();
		seed(tenantA, "past", Set.of(ApiKeyScope.USERS_READ), now.minus(1, ChronoUnit.DAYS), true,
				"2026-01-01T00:00:00Z");
		seed(tenantA, "future", Set.of(ApiKeyScope.USERS_READ), now.plus(1, ChronoUnit.DAYS), true,
				"2026-01-02T00:00:00Z");
		seed(tenantA, "never", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-03T00:00:00Z");

		assertThat(names(tenantA, new ApiKeyFilter(null, null, null, true), "createdAt,asc")).containsExactly("past");
		assertThat(names(tenantA, new ApiKeyFilter(null, null, null, false), "createdAt,asc"))
				.containsExactly("future", "never");
	}

	@Test
	void combinesFiltersWithAnd() {
		seed(tenantA, "x", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		seed(tenantA, "x2", Set.of(ApiKeyScope.USERS_READ), null, false, "2026-01-02T00:00:00Z");

		assertThat(names(tenantA, new ApiKeyFilter(true, "x", ApiKeyScope.USERS_READ, false), "createdAt,asc"))
				.containsExactly("x");
	}

	@Test
	void sortsByWhitelistedFieldsAndPaginates() {
		seed(tenantA, "b", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-01T00:00:00Z");
		seed(tenantA, "a", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-02T00:00:00Z");
		seed(tenantA, "c", Set.of(ApiKeyScope.USERS_READ), null, true, "2026-01-03T00:00:00Z");

		assertThat(names(tenantA, NONE, "name,asc")).containsExactly("a", "b", "c");
		assertThat(names(tenantA, NONE, "createdAt,desc")).containsExactly("c", "a", "b");
		Pageable p = ApiKeyPageRequests.of(1, 2, "name,asc");
		var page = repository.findAll(ApiKeySpecifications.from(tenantA, NONE), p);
		assertThat(page.getTotalElements()).isEqualTo(3);
		assertThat(page.map(ApiKey::getName).getContent()).containsExactly("c");
	}

	// ---- public key ----

	private ApiKey seedWithPublicKey(Long tenantId, String publicKey) {
		seq++;
		ApiKey k = ApiKey.create(tenantId, "pk" + seq, Set.of(ApiKeyScope.USERS_READ), null, "kod_pre" + seq,
				"hash-pk-" + seq, Set.of(), publicKey == null ? "kod_pk_placeholder" + seq : publicKey);
		if (publicKey == null) {
			// Simulates a row created before V15: the factory no longer allows a key without a public key.
			ReflectionTestUtils.setField(k, "publicKey", null);
		}
		return repository.saveAndFlush(k);
	}

	@Test
	void findsByExactPublicKeyOnly() {
		ApiKey a = seedWithPublicKey(tenantA, "kod_pk_AbCdEfGhIjKlMnOpQrStUvWx");
		seedWithPublicKey(tenantB, "kod_pk_ZyXwVuTsRqPoNmLkJiHgFeDc");

		assertThat(repository.findByPublicKey("kod_pk_AbCdEfGhIjKlMnOpQrStUvWx").orElseThrow().getId())
				.isEqualTo(a.getId());
		assertThat(repository.findByPublicKey("kod_pk_abcdefghijklmnopqrstuvwx")).isEmpty();
		assertThat(repository.findByPublicKey("KOD_PK_ABCDEFGHIJKLMNOPQRSTUVWX")).isEmpty();
		assertThat(repository.findByPublicKey("kod_pk_AbCdEfGhIjKlMnOpQrStUvW")).isEmpty();
		assertThat(repository.findByPublicKey("kod_pk_AbCdEfGhIjKlMnOpQrStUvWx ")).isEmpty();
		assertThat(repository.findByPublicKey("")).isEmpty();
	}

	@Test
	void publicKeyIsUniqueAcrossKeysAndTenants() {
		seedWithPublicKey(tenantA, "kod_pk_DuplicateDuplicateDupl1");

		assertThatThrownBy(() -> seedWithPublicKey(tenantB, "kod_pk_DuplicateDuplicateDupl1"))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void manyKeysWithoutPublicKeyCoexist() {
		ApiKey one = seedWithPublicKey(tenantA, null);
		ApiKey two = seedWithPublicKey(tenantA, null);

		assertThat(one.getPublicKey()).isNull();
		assertThat(two.getPublicKey()).isNull();
		assertThat(repository.findByPublicKey("kod_pk_nothingnothingnothing01")).isEmpty();
	}

	@Test
	void rotationPersistsTheNewPublicKeyKeepingTheSecretHashAndBumpingTheVersion() {
		ApiKey saved = seedWithPublicKey(tenantA, "kod_pk_BeforeBeforeBeforeBef1");
		Long version = saved.getVersion();
		String hash = saved.getKeyHash();

		saved.rotatePublicKey("kod_pk_AfterAfterAfterAfterAft1");
		repository.saveAndFlush(saved);

		ApiKey reloaded = repository.findById(saved.getId()).orElseThrow();
		assertThat(reloaded.getPublicKey()).isEqualTo("kod_pk_AfterAfterAfterAfterAft1");
		assertThat(reloaded.getKeyHash()).isEqualTo(hash);
		assertThat(reloaded.getScopes()).containsExactly(ApiKeyScope.USERS_READ);
		assertThat(reloaded.getVersion()).isGreaterThan(version);
		assertThat(repository.findByPublicKey("kod_pk_BeforeBeforeBeforeBef1")).isEmpty();
		assertThat(repository.findByPublicKey("kod_pk_AfterAfterAfterAfterAft1")).isPresent();
	}
}
