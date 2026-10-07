package com.kodicia.billing.tenants.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.dto.TenantFilter;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class TenantRepositoryTest {

	@Autowired
	TenantRepository repository;

	private static Tenant tenant(String name, String slug, String email) {
		return Tenant.create(name, slug, "About " + name, "http://p/" + slug + ".png", email);
	}

	@Test
	void savesAndFindsBySlug() {
		repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));

		Tenant found = repository.findBySlug("acme").orElseThrow();

		assertThat(found.getId()).isNotNull();
		assertThat(found.getPublicId()).isNotNull();
		assertThat(found.getName()).isEqualTo("Acme");
		assertThat(found.getDescription()).isEqualTo("About Acme");
		assertThat(found.getProfilePhotoUrl()).isEqualTo("http://p/acme.png");
		assertThat(found.getEmail()).isEqualTo("acme@example.com");
		assertThat(found.isActive()).isTrue();
		assertThat(found.isBlocked()).isFalse();
		assertThat(found.getCreatedAt()).isNotNull();
		assertThat(repository.existsBySlug("acme")).isTrue();
		assertThat(repository.existsBySlug("other")).isFalse();
	}

	@Test
	void rejectsDuplicateSlug() {
		repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));

		assertThatThrownBy(() -> repository.saveAndFlush(tenant("Acme 2", "acme", "other@example.com")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void rejectsDuplicateEmail() {
		repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));

		assertThatThrownBy(() -> repository.saveAndFlush(tenant("Acme 2", "acme-2", "acme@example.com")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void findsByPublicIdAndChecksEmailExistence() {
		Tenant saved = repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));

		assertThat(repository.findByPublicId(saved.getPublicId())).isPresent();
		assertThat(repository.existsByEmail("acme@example.com")).isTrue();
		assertThat(repository.existsByEmailAndPublicIdNot("acme@example.com", saved.getPublicId())).isFalse();
		assertThat(repository.existsByEmailAndPublicIdNot("acme@example.com", java.util.UUID.randomUUID())).isTrue();
	}

	@Test
	void persistsBlockedIndependentlyFromActive() {
		Tenant t = tenant("Acme", "acme", "acme@example.com");
		t.block();
		t.deactivate();
		repository.saveAndFlush(t);

		Tenant found = repository.findByPublicId(t.getPublicId()).orElseThrow();
		assertThat(found.isBlocked()).isTrue();
		assertThat(found.isActive()).isFalse();
	}

	@Test
	void noOpStateCallsDoNotBumpVersion() {
		Tenant saved = repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));

		assertThat(saved.activate()).isFalse();
		assertThat(saved.unblock()).isFalse();
		Tenant again = repository.saveAndFlush(saved);

		assertThat(again.getVersion()).isZero();
	}

	@Test
	void versionStartsAtZeroAndIncrementsOnUpdate() {
		Tenant saved = repository.saveAndFlush(tenant("Acme", "acme", "acme@example.com"));
		assertThat(saved.getVersion()).isZero();

		saved.update("Acme Renamed", null, null, null);
		Tenant updated = repository.saveAndFlush(saved);

		assertThat(updated.getVersion()).isEqualTo(1L);
	}

	// ---- filtering, pagination and sorting ----

	private static final Pageable FIRST = PageRequest.of(0, 50, Sort.by("slug"));

	private Tenant seed(String name, String slug, String email, boolean active, boolean blocked, String createdAt) {
		Tenant t = tenant(name, slug, email);
		if (!active) {
			t.deactivate();
		}
		if (blocked) {
			t.block();
		}
		ReflectionTestUtils.setField(t, "createdAt", Instant.parse(createdAt));
		return repository.saveAndFlush(t);
	}

	private void seedSet() {
		seed("Acme Corp", "acme", "ops@acme.com", true, false, "2026-01-01T00:00:00Z");
		seed("Beta Labs", "beta", "hello@beta.io", false, false, "2026-01-02T00:00:00Z");
		seed("Gamma", "gamma-co", "sales@gamma.com", true, true, "2026-01-03T00:00:00Z");
		seed("Delta", "delta", "x@delta.org", false, true, "2026-01-04T00:00:00Z");
	}

	private List<String> slugs(TenantFilter filter) {
		return repository.findAll(TenantSpecifications.from(filter), FIRST).map(Tenant::getSlug).getContent();
	}

	private static TenantFilter f(Boolean active, Boolean blocked, String name, String email, String slug,
			String from, String to) {
		return new TenantFilter(active, blocked, name, email, slug, from == null ? null : Instant.parse(from),
				to == null ? null : Instant.parse(to));
	}

	@Test
	void emptyFilterReturnsEverything() {
		seedSet();
		assertThat(slugs(f(null, null, null, null, null, null, null))).containsExactly("acme", "beta", "delta",
				"gamma-co");
	}

	@Test
	void filtersByActiveAlone() {
		seedSet();
		assertThat(slugs(f(true, null, null, null, null, null, null))).containsExactly("acme", "gamma-co");
		assertThat(slugs(f(false, null, null, null, null, null, null))).containsExactly("beta", "delta");
	}

	@Test
	void filtersByBlockedAlone() {
		seedSet();
		assertThat(slugs(f(null, true, null, null, null, null, null))).containsExactly("delta", "gamma-co");
		assertThat(slugs(f(null, false, null, null, null, null, null))).containsExactly("acme", "beta");
	}

	@Test
	void filtersByNameEmailAndSlugCaseInsensitiveContains() {
		seedSet();
		assertThat(slugs(f(null, null, "ACME", null, null, null, null))).containsExactly("acme");
		assertThat(slugs(f(null, null, "labs", null, null, null, null))).containsExactly("beta");
		assertThat(slugs(f(null, null, null, "@GAMMA.", null, null, null))).containsExactly("gamma-co");
		assertThat(slugs(f(null, null, null, null, "CO", null, null))).containsExactly("gamma-co");
	}

	@Test
	void combinesFiltersWithAnd() {
		seedSet();
		assertThat(slugs(f(true, false, null, null, null, null, null))).containsExactly("acme");
		assertThat(slugs(f(false, true, "delta", null, null, null, null))).containsExactly("delta");
		assertThat(slugs(f(true, true, "acme", null, null, null, null))).isEmpty();
		assertThat(slugs(f(true, null, null, ".com", "a", null, null))).containsExactly("acme", "gamma-co");
	}

	@Test
	void createdRangeIsInclusive() {
		seedSet();
		assertThat(slugs(f(null, null, null, null, null, "2026-01-02T00:00:00Z", "2026-01-03T00:00:00Z")))
				.containsExactly("beta", "gamma-co");
		assertThat(slugs(f(null, null, null, null, null, "2026-01-03T00:00:00Z", null)))
				.containsExactly("delta", "gamma-co");
		assertThat(slugs(f(null, null, null, null, null, null, "2026-01-01T00:00:00Z"))).containsExactly("acme");
		assertThat(slugs(f(null, null, null, null, null, "2026-01-01T00:00:00.001Z", "2026-01-01T23:59:59Z")))
				.isEmpty();
	}

	@Test
	void likeWildcardsAndEscapeCharAreTreatedLiterally() {
		seed("100% Pure", "pure", "a@x.com", true, false, "2026-01-01T00:00:00Z");
		seed("100 Percent", "percent", "b@x.com", true, false, "2026-01-01T00:00:00Z");
		seed("a_b", "under", "c@x.com", true, false, "2026-01-01T00:00:00Z");
		seed("aXb", "plain", "d@x.com", true, false, "2026-01-01T00:00:00Z");
		seed("back\\slash", "bs", "e@x.com", true, false, "2026-01-01T00:00:00Z");

		assertThat(slugs(f(null, null, "%", null, null, null, null))).containsExactly("pure");
		assertThat(slugs(f(null, null, "a_b", null, null, null, null))).containsExactly("under");
		assertThat(slugs(f(null, null, "\\", null, null, null, null))).containsExactly("bs");
		assertThat(slugs(f(null, null, "_", null, null, null, null))).containsExactly("under");
		assertThat(slugs(f(null, null, null, "%", null, null, null))).isEmpty();
	}

	@Test
	void blankTextFiltersAreIgnored() {
		seedSet();
		assertThat(slugs(f(null, null, "  ", "", null, null, null))).hasSize(4);
	}

	@Test
	void paginatesWithMetadata() {
		seedSet();
		var page = repository.findAll(TenantSpecifications.from(f(null, null, null, null, null, null, null)),
				PageRequest.of(1, 3, Sort.by("slug")));

		assertThat(page.getContent()).extracting(Tenant::getSlug).containsExactly("gamma-co");
		assertThat(page.getTotalElements()).isEqualTo(4);
		assertThat(page.getTotalPages()).isEqualTo(2);
		assertThat(page.getNumber()).isEqualTo(1);
		assertThat(page.getSize()).isEqualTo(3);
	}

	@Test
	void sortsAscendingAndDescending() {
		seedSet();
		var all = TenantSpecifications.from(f(null, null, null, null, null, null, null));

		assertThat(repository.findAll(all, PageRequest.of(0, 10, Sort.by("name").ascending())).map(Tenant::getName))
				.containsExactly("Acme Corp", "Beta Labs", "Delta", "Gamma");
		assertThat(repository.findAll(all, PageRequest.of(0, 10, Sort.by("createdAt").descending()))
				.map(Tenant::getSlug)).containsExactly("delta", "gamma-co", "beta", "acme");
	}
}
