package com.kodicia.billing.users.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.dto.UserFilter;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class UserRepositoryTest {

	@Autowired
	UserRepository repository;
	@Autowired
	TenantRepository tenantRepository;

	Long tenantA;
	Long tenantB;

	@BeforeEach
	void tenants() {
		tenantA = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com")).getId();
		tenantB = tenantRepository.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com")).getId();
	}

	private static User user(Long tenantId, String email, String first, String last) {
		return User.create(tenantId, email, "HASH", first, last, "555", "http://p/x.png");
	}

	private User seed(Long tenantId, String email, String first, String last, boolean active, boolean blocked,
			String createdAt) {
		User u = user(tenantId, email, first, last);
		if (!active) {
			u.deactivate();
		}
		if (blocked) {
			u.block();
		}
		ReflectionTestUtils.setField(u, "createdAt", Instant.parse(createdAt));
		return repository.saveAndFlush(u);
	}

	@Test
	void savesAndFindsByPublicIdScopedToTenant() {
		User saved = repository.saveAndFlush(user(tenantA, "ana@example.com", "Ana", "Lopez"));

		User found = repository.findByPublicIdAndTenantId(saved.getPublicId(), tenantA).orElseThrow();

		assertThat(found.getId()).isNotNull();
		assertThat(found.getTenantId()).isEqualTo(tenantA);
		assertThat(found.getEmail()).isEqualTo("ana@example.com");
		assertThat(found.getPasswordHash()).isEqualTo("HASH");
		assertThat(found.getFirstName()).isEqualTo("Ana");
		assertThat(found.getLastName()).isEqualTo("Lopez");
		assertThat(found.getPhone()).isEqualTo("555");
		assertThat(found.getProfilePhotoUrl()).isEqualTo("http://p/x.png");
		assertThat(found.isActive()).isTrue();
		assertThat(found.isBlocked()).isFalse();
		assertThat(found.getEmailVerifiedAt()).isNull();
		assertThat(found.getLastLoginAt()).isNull();
		assertThat(found.getCreatedAt()).isNotNull();
		assertThat(found.getVersion()).isZero();
	}

	@Test
	void doesNotFindUserThroughAnotherTenant() {
		User saved = repository.saveAndFlush(user(tenantA, "ana@example.com", "Ana", "Lopez"));

		assertThat(repository.findByPublicIdAndTenantId(saved.getPublicId(), tenantB)).isEmpty();
		assertThat(repository.findByPublicIdAndTenantId(UUID.randomUUID(), tenantA)).isEmpty();
	}

	@Test
	void emailIsUniqueGloballyAcrossTenants() {
		repository.saveAndFlush(user(tenantA, "ana@example.com", "Ana", "Lopez"));

		assertThat(repository.existsByEmail("ana@example.com")).isTrue();
		assertThat(repository.existsByEmail("none@example.com")).isFalse();
		assertThatThrownBy(() -> repository.saveAndFlush(user(tenantB, "ana@example.com", "Other", "Person")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void existsByEmailAndPublicIdNotExcludesItself() {
		User ana = repository.saveAndFlush(user(tenantA, "ana@example.com", "Ana", "Lopez"));
		User bob = repository.saveAndFlush(user(tenantB, "bob@example.com", "Bob", "Ray"));

		assertThat(repository.existsByEmailAndPublicIdNot("ana@example.com", ana.getPublicId())).isFalse();
		assertThat(repository.existsByEmailAndPublicIdNot("ana@example.com", bob.getPublicId())).isTrue();
	}

	@Test
	void rejectsUnknownTenantForeignKey() {
		assertThatThrownBy(() -> repository.saveAndFlush(user(987654L, "ghost@example.com", "G", "H")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void versionIncrementsOnUpdate() {
		User saved = repository.saveAndFlush(user(tenantA, "ana@example.com", "Ana", "Lopez"));
		saved.update("Anna", null, null, null, null);

		assertThat(repository.saveAndFlush(saved).getVersion()).isEqualTo(1L);
	}

	// ---- filtering, pagination and sorting ----

	private static final Pageable FIRST = PageRequest.of(0, 50, Sort.by("email"));

	private void seedSet() {
		seed(tenantA, "ana@acme.com", "Ana", "Lopez", true, false, "2026-01-01T00:00:00Z");
		seed(tenantA, "bob@beta.io", "Bob", "Analyst", false, false, "2026-01-02T00:00:00Z");
		seed(tenantA, "carl@gamma.com", "Carl", "Sagan", true, true, "2026-01-03T00:00:00Z");
		seed(tenantA, "dina@delta.org", "Dina", "Ray", false, true, "2026-01-04T00:00:00Z");
		seed(tenantB, "zed@other.com", "Zed", "Other", true, false, "2026-01-05T00:00:00Z");
	}

	private List<String> emails(Long tenant, UserFilter filter) {
		return repository.findAll(UserSpecifications.from(tenant, filter), FIRST).map(User::getEmail).getContent();
	}

	private static UserFilter f(Boolean active, Boolean blocked, String name, String email, String from, String to) {
		return new UserFilter(active, blocked, name, email, from == null ? null : Instant.parse(from),
				to == null ? null : Instant.parse(to));
	}

	@Test
	void emptyFilterReturnsOnlyTenantUsers() {
		seedSet();

		assertThat(emails(tenantA, f(null, null, null, null, null, null)))
				.containsExactly("ana@acme.com", "bob@beta.io", "carl@gamma.com", "dina@delta.org");
		assertThat(emails(tenantB, f(null, null, null, null, null, null))).containsExactly("zed@other.com");
	}

	@Test
	void filtersByActiveAndBlocked() {
		seedSet();

		assertThat(emails(tenantA, f(true, null, null, null, null, null))).containsExactly("ana@acme.com", "carl@gamma.com");
		assertThat(emails(tenantA, f(false, null, null, null, null, null))).containsExactly("bob@beta.io", "dina@delta.org");
		assertThat(emails(tenantA, f(null, true, null, null, null, null))).containsExactly("carl@gamma.com", "dina@delta.org");
		assertThat(emails(tenantA, f(true, false, null, null, null, null))).containsExactly("ana@acme.com");
	}

	@Test
	void nameFilterMatchesFirstOrLastNameCaseInsensitively() {
		seedSet();

		assertThat(emails(tenantA, f(null, null, "ANA", null, null, null))).containsExactly("ana@acme.com", "bob@beta.io");
		assertThat(emails(tenantA, f(null, null, "sag", null, null, null))).containsExactly("carl@gamma.com");
		assertThat(emails(tenantA, f(null, null, "nobody", null, null, null))).isEmpty();
	}

	@Test
	void emailFilterIsCaseInsensitiveContains() {
		seedSet();

		assertThat(emails(tenantA, f(null, null, null, "GAMMA", null, null))).containsExactly("carl@gamma.com");
		assertThat(emails(tenantA, f(null, null, null, ".com", null, null))).containsExactly("ana@acme.com", "carl@gamma.com");
	}

	@Test
	void createdRangeIsInclusive() {
		seedSet();

		assertThat(emails(tenantA, f(null, null, null, null, "2026-01-02T00:00:00Z", "2026-01-03T00:00:00Z")))
				.containsExactly("bob@beta.io", "carl@gamma.com");
		assertThat(emails(tenantA, f(null, null, null, null, "2026-01-04T00:00:00Z", null))).containsExactly("dina@delta.org");
		assertThat(emails(tenantA, f(null, null, null, null, null, "2026-01-01T00:00:00Z"))).containsExactly("ana@acme.com");
	}

	@Test
	void filtersCombineWithAnd() {
		seedSet();

		assertThat(emails(tenantA, f(true, null, "a", ".com", null, null))).containsExactly("ana@acme.com", "carl@gamma.com");
		assertThat(emails(tenantA, f(false, true, null, null, null, null))).containsExactly("dina@delta.org");
	}

	@Test
	void likeWildcardsInFiltersAreEscaped() {
		seed(tenantA, "plain@x.com", "Plain", "User", true, false, "2026-01-01T00:00:00Z");
		seed(tenantA, "pct@x.com", "100%", "Sure", true, false, "2026-01-02T00:00:00Z");
		seed(tenantA, "und@x.com", "a_b", "Und", true, false, "2026-01-03T00:00:00Z");

		assertThat(emails(tenantA, f(null, null, "%", null, null, null))).containsExactly("pct@x.com");
		assertThat(emails(tenantA, f(null, null, "_", null, null, null))).containsExactly("und@x.com");
		assertThat(emails(tenantA, f(null, null, "a_b", null, null, null))).containsExactly("und@x.com");
	}

	@Test
	void sortsAndPaginatesWithStableTieBreaker() {
		seedSet();
		Pageable byFirstDesc = PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "firstName").and(Sort.by("id")));
		var page = repository.findAll(UserSpecifications.from(tenantA, f(null, null, null, null, null, null)),
				byFirstDesc);

		assertThat(page.getContent()).extracting(User::getFirstName).containsExactly("Dina", "Carl");
		assertThat(page.getTotalElements()).isEqualTo(4);
		assertThat(page.getTotalPages()).isEqualTo(2);
	}
}
