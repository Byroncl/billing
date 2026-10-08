package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;

/**
 * The startup sync must never turn a database hiccup into a crash loop: a failure is logged ONCE at WARN (class name
 * only: driver text may carry a host or a credential, and no stack trace) and startup continues. An unreachable
 * database at boot is stopped, with its own message, by the datasource probe before this runner exists.
 */
@ExtendWith(OutputCaptureExtension.class)
class PermissionCatalogSyncFailureTest {

	@Test
	void aFailingRepositoryIsLoggedOnceAtWarnWithoutTheDriverTextAndWritesNothing(CapturedOutput output) {
		PermissionRepository permissions = mock(PermissionRepository.class);
		RoleRepository roles = mock(RoleRepository.class);
		when(permissions.findAll()).thenThrow(
				new DataAccessResourceFailureException("could not connect to jdbc:postgresql://db.secret:5432 password=hunter2"));
		PermissionCatalogSync sync = new PermissionCatalogSync(permissions, roles, PermissionCatalog.defaults(), Clock.systemUTC());

		assertThatCode(() -> sync.run(null)).doesNotThrowAnyException();

		List<String> warnings = output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("Roles sync")).toList();
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains("DataAccessResourceFailureException").doesNotContain("hunter2")
				.doesNotContain("db.secret").doesNotContain("jdbc");
		assertThat(output.getAll()).doesNotContain("hunter2").doesNotContain("db.secret");
		verify(permissions, never()).insert(any(), any(), any(), any());
		verify(roles, never()).grant(anyLong(), anyLong());
		verify(roles, never()).revoke(anyLong(), anyLong());
	}

	@Test
	void aFailureHalfWayAlsoEndsWithOneWarningAndNoException(CapturedOutput output) {
		PermissionRepository permissions = mock(PermissionRepository.class);
		RoleRepository roles = mock(RoleRepository.class);
		when(permissions.findAll()).thenReturn(List.of());
		when(permissions.insert(any(), any(), any(), any())).thenThrow(new DataAccessResourceFailureException("password=hunter2"));
		PermissionCatalogSync sync = new PermissionCatalogSync(permissions, roles, PermissionCatalog.defaults(), Clock.systemUTC());

		assertThatCode(() -> sync.run(null)).doesNotThrowAnyException();

		assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("Roles sync")).count()).isOne();
		assertThat(output.getAll()).doesNotContain("hunter2");
	}
}
