package com.kodicia.billing.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;

/** Mapping against the real V12 migration (ddl-auto=validate), constraints and the per-request liveness query. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class PlatformUserRepositoryTest {

	@Autowired
	PlatformUserRepository repository;
	@Autowired
	EntityManager em;

	private PlatformUser save(String email) {
		return repository.saveAndFlush(PlatformUser.create(email, "HASH", "Pat", "Staff"));
	}

	@Test
	void savesAndReadsEveryColumn() {
		PlatformUser saved = save("pat@kodicia.com");
		em.clear();

		PlatformUser found = repository.findByPublicId(saved.getPublicId()).orElseThrow();

		assertThat(found.getId()).isNotNull();
		assertThat(found.getEmail()).isEqualTo("pat@kodicia.com");
		assertThat(found.getPasswordHash()).isEqualTo("HASH");
		assertThat(found.getFirstName()).isEqualTo("Pat");
		assertThat(found.getLastName()).isEqualTo("Staff");
		assertThat(found.isActive()).isTrue();
		assertThat(found.isBlocked()).isFalse();
		assertThat(found.getLastLoginAt()).isNull();
		assertThat(found.getCreatedAt()).isNotNull();
		assertThat(found.getUpdatedAt()).isNotNull();
		assertThat(found.getVersion()).isZero();
		assertThat(repository.findByEmail("pat@kodicia.com")).isPresent();
		assertThat(repository.findByEmail("other@kodicia.com")).isEmpty();
	}

	@Test
	void emailIsUnique() {
		save("dup@kodicia.com");
		assertThatThrownBy(() -> save("dup@kodicia.com")).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void livenessQueryRequiresActiveAndNotBlocked() {
		PlatformUser user = save("live@kodicia.com");
		UUID id = user.getPublicId();
		assertThat(repository.existsByPublicIdAndActiveTrueAndBlockedFalse(id)).isTrue();
		assertThat(repository.existsByPublicIdAndActiveTrueAndBlockedFalse(UUID.randomUUID())).isFalse();

		user.deactivate();
		repository.saveAndFlush(user);
		assertThat(repository.existsByPublicIdAndActiveTrueAndBlockedFalse(id)).isFalse();

		user.activate();
		user.block();
		repository.saveAndFlush(user);
		assertThat(repository.existsByPublicIdAndActiveTrueAndBlockedFalse(id)).isFalse();

		user.unblock();
		repository.saveAndFlush(user);
		assertThat(repository.existsByPublicIdAndActiveTrueAndBlockedFalse(id)).isTrue();
	}

	@Test
	void recordLoginSetsTheTimestampWithoutBumpingTheVersion() {
		PlatformUser user = save("login@kodicia.com");
		Instant at = Instant.parse("2026-05-01T12:00:00Z");

		repository.recordLogin(user.getId(), at);

		PlatformUser reloaded = repository.findById(user.getId()).orElseThrow();
		assertThat(reloaded.getLastLoginAt()).isEqualTo(at);
		assertThat(reloaded.getVersion()).isZero();
	}

	@Test
	void stateTransitionsAreIdempotentAndOnlyTouchOnChange() {
		PlatformUser user = PlatformUser.create("t@kodicia.com", "HASH", "Pat", "Staff");
		Instant created = user.getUpdatedAt();

		assertThat(user.activate()).isFalse();
		assertThat(user.unblock()).isFalse();
		assertThat(user.getUpdatedAt()).isEqualTo(created);
		assertThat(user.deactivate()).isTrue();
		assertThat(user.deactivate()).isFalse();
		assertThat(user.block()).isTrue();
		assertThat(user.block()).isFalse();
		assertThat(user.isActive()).isFalse();
		assertThat(user.isBlocked()).isTrue();
	}

	@Test
	void toStringNeverPrintsTheHash() {
		assertThat(PlatformUser.create("t@kodicia.com", "SUPER-SECRET-HASH", "Pat", "Staff").toString())
				.doesNotContain("SUPER-SECRET-HASH");
	}
}
