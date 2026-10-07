package com.kodicia.billing.apikeys.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.apikeys.domain.ApiKey;
import com.kodicia.billing.apikeys.domain.ApiKeyNotFoundException;
import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.apikeys.domain.InvalidAllowedIpException;
import com.kodicia.billing.apikeys.domain.CreatedApiKey;
import com.kodicia.billing.apikeys.dto.ApiKeyFilter;
import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.apikeys.service.ApiKeyService;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ApiKeyUseCasesTest {

	static final UUID TENANT = UUID.randomUUID();

	@Mock
	ApiKeyService apiKeyService;
	@Mock
	ApiKeySecrets secrets;

	private static ApiKey key() {
		return ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), null, "kod_abcdefgh", "HASH", Set.of(),
				"kod_pk_AbCdEfGhIjKlMnOpQrStUvWx");
	}

	@Test
	void createStoresOnlyHashAndReturnsSecretOnce() {
		when(apiKeyService.resolveTenantId(TENANT)).thenReturn(7L);
		when(secrets.generatePublicKey()).thenReturn("kod_pk_PUBLICKEYPUBLICKEY0001");
		when(secrets.generate()).thenReturn(new ApiKeySecrets.GeneratedSecret("kod_RAWSECRET", "kod_RAWSECRE", "HASHED"));
		when(apiKeyService.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));
		Instant expires = Instant.now().plus(1, ChronoUnit.DAYS);

		CreatedApiKey created = new CreateApiKey(apiKeyService, secrets).execute(TENANT, "ci",
				Set.of(ApiKeyScope.TRANSACTIONS_CREATE), expires, null);

		assertThat(created.secret()).isEqualTo("kod_RAWSECRET");
		ApiKey key = created.apiKey();
		assertThat(key.getTenantId()).isEqualTo(7L);
		assertThat(key.getName()).isEqualTo("ci");
		assertThat(key.getKeyPrefix()).isEqualTo("kod_RAWSECRE");
		assertThat(key.getKeyHash()).isEqualTo("HASHED").isNotEqualTo("kod_RAWSECRET");
		assertThat(key.getScopes()).containsExactly(ApiKeyScope.TRANSACTIONS_CREATE);
		assertThat(key.getExpiresAt()).isEqualTo(expires);
		assertThat(key.isActive()).isTrue();
		assertThat(key.getLastUsedAt()).isNull();
		assertThat(key.getPublicId()).isNotNull();
		assertThat(key.getPublicKey()).isEqualTo("kod_pk_PUBLICKEYPUBLICKEY0001");
		assertThat(key.toString()).doesNotContain("RAWSECRET").doesNotContain("HASHED");
	}

	@Test
	void createNormalizesAndStoresAllowedIps() {
		when(apiKeyService.resolveTenantId(TENANT)).thenReturn(7L);
		when(secrets.generate()).thenReturn(new ApiKeySecrets.GeneratedSecret("kod_RAWSECRET", "kod_RAWSECRE", "HASHED"));
		when(secrets.generatePublicKey()).thenReturn("kod_pk_PUBLICKEYPUBLICKEY0001");
		when(apiKeyService.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));

		CreatedApiKey created = new CreateApiKey(apiKeyService, secrets).execute(TENANT, "ci",
				Set.of(ApiKeyScope.USERS_READ), null, List.of("203.0.113.7", "10.1.2.3/8", "10.0.0.0/8"));

		assertThat(created.apiKey().getAllowedIps()).containsExactly("10.0.0.0/8", "203.0.113.7/32");
	}

	@Test
	void createWithoutAllowedIpsMeansNoRestriction() {
		when(apiKeyService.resolveTenantId(TENANT)).thenReturn(7L);
		when(secrets.generate()).thenReturn(new ApiKeySecrets.GeneratedSecret("kod_RAWSECRET", "kod_RAWSECRE", "HASHED"));
		when(secrets.generatePublicKey()).thenReturn("kod_pk_PUBLICKEYPUBLICKEY0001");
		when(apiKeyService.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));

		CreatedApiKey created = new CreateApiKey(apiKeyService, secrets).execute(TENANT, "ci",
				Set.of(ApiKeyScope.USERS_READ), null, null);

		assertThat(created.apiKey().getAllowedIps()).isEmpty();
	}

	@Test
	void createWithInvalidAllowedIpFailsBeforeSaving() {
		when(apiKeyService.resolveTenantId(TENANT)).thenReturn(7L);

		assertThatThrownBy(() -> new CreateApiKey(apiKeyService, secrets).execute(TENANT, "ci",
				Set.of(ApiKeyScope.USERS_READ), null, List.of("not-an-ip")))
				.isInstanceOf(InvalidAllowedIpException.class).hasMessageContaining("not-an-ip");

		verify(apiKeyService, never()).save(any());
	}

	@Test
	void updateAllowedIpsAbsentOrNullKeepsTheListEmptyClearsIt() {
		ApiKey key = ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), null, "kod_abcdefgh", "HASH",
				Set.of("10.0.0.0/8"), "kod_pk_AbCdEfGhIjKlMnOpQrStUvWx");
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);
		when(apiKeyService.save(key)).thenReturn(key);
		UpdateApiKey update = new UpdateApiKey(apiKeyService);

		update.execute(TENANT, key.getPublicId(), "renamed", null, null, null);
		assertThat(key.getAllowedIps()).containsExactly("10.0.0.0/8");

		update.execute(TENANT, key.getPublicId(), null, null, null, List.of("203.0.113.7", "2001:db8::/32"));
		assertThat(key.getAllowedIps()).containsExactly("2001:db8::/32", "203.0.113.7/32");

		update.execute(TENANT, key.getPublicId(), null, null, null, List.of());
		assertThat(key.getAllowedIps()).isEmpty();
	}

	@Test
	void updateWithInvalidAllowedIpLeavesTheKeyUnchangedAndUnsaved() {
		ApiKey key = ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), null, "kod_abcdefgh", "HASH",
				Set.of("10.0.0.0/8"), "kod_pk_AbCdEfGhIjKlMnOpQrStUvWx");
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);

		assertThatThrownBy(() -> new UpdateApiKey(apiKeyService).execute(TENANT, key.getPublicId(), "renamed", null,
				null, List.of("10.0.0.1", "999.1.1.1"))).isInstanceOf(InvalidAllowedIpException.class);

		assertThat(key.getName()).isEqualTo("ci");
		assertThat(key.getAllowedIps()).containsExactly("10.0.0.0/8");
		verify(apiKeyService, never()).save(any());
	}

	@Test
	void createWithUnknownTenantFailsBeforeGeneratingOrSaving() {
		when(apiKeyService.resolveTenantId(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new CreateApiKey(apiKeyService, secrets).execute(TENANT, "ci",
				Set.of(ApiKeyScope.USERS_READ), null, null)).isInstanceOf(TenantNotFoundException.class);

		verify(apiKeyService, never()).save(any());
	}

	@Test
	void getReturnsKeyOfTenant() {
		ApiKey key = key();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);

		assertThat(new GetApiKey(apiKeyService).execute(TENANT, key.getPublicId())).isSameAs(key);
	}

	@Test
	void getPropagatesNotFound() {
		UUID id = UUID.randomUUID();
		when(apiKeyService.findOrThrow(TENANT, id)).thenThrow(new ApiKeyNotFoundException(id));

		assertThatThrownBy(() -> new GetApiKey(apiKeyService).execute(TENANT, id))
				.isInstanceOf(ApiKeyNotFoundException.class);
	}

	@Test
	void listDelegatesFilterAndPageable() {
		ApiKeyFilter filter = new ApiKeyFilter(true, "ci", ApiKeyScope.USERS_READ, false);
		Pageable pageable = PageRequest.of(0, 20);
		Page<ApiKey> page = new PageImpl<>(List.of(key()), pageable, 1);
		when(apiKeyService.search(TENANT, filter, pageable)).thenReturn(page);

		assertThat(new ListApiKeys(apiKeyService).execute(TENANT, filter, pageable)).isSameAs(page);
	}

	@Test
	void updateAppliesOnlyProvidedFieldsAndSaves() {
		ApiKey key = key();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);
		when(apiKeyService.save(key)).thenReturn(key);
		Instant expires = Instant.now().plus(2, ChronoUnit.DAYS);

		ApiKey updated = new UpdateApiKey(apiKeyService).execute(TENANT, key.getPublicId(), null,
				Set.of(ApiKeyScope.GATEWAYS_READ, ApiKeyScope.GATEWAYS_WRITE), expires, null);

		assertThat(updated.getName()).isEqualTo("ci");
		assertThat(updated.getScopes()).containsExactlyInAnyOrder(ApiKeyScope.GATEWAYS_READ, ApiKeyScope.GATEWAYS_WRITE);
		assertThat(updated.getExpiresAt()).isEqualTo(expires);
		assertThat(updated.getKeyHash()).isEqualTo("HASH");
	}

	@Test
	void updateRenamesKey() {
		ApiKey key = key();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);
		when(apiKeyService.save(key)).thenReturn(key);

		ApiKey updated = new UpdateApiKey(apiKeyService).execute(TENANT, key.getPublicId(), "new", null, null, null);

		assertThat(updated.getName()).isEqualTo("new");
		assertThat(updated.getScopes()).containsExactly(ApiKeyScope.USERS_READ);
	}

	@Test
	void deactivateThenActivateSavesOnlyOnChange() {
		ApiKey key = key();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);

		new DeactivateApiKey(apiKeyService).execute(TENANT, key.getPublicId());
		assertThat(key.isActive()).isFalse();
		verify(apiKeyService).save(key);

		new ActivateApiKey(apiKeyService).execute(TENANT, key.getPublicId());
		assertThat(key.isActive()).isTrue();
	}

	@Test
	void noOpActivateDoesNotSaveNorTouchUpdatedAt() {
		ApiKey key = key();
		Instant before = key.getUpdatedAt();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);

		new ActivateApiKey(apiKeyService).execute(TENANT, key.getPublicId());

		verify(apiKeyService, never()).save(any());
		assertThat(key.getUpdatedAt()).isEqualTo(before);
	}

	@Test
	void noOpDeactivateDoesNotSave() {
		ApiKey key = key();
		key.deactivate();
		Instant before = key.getUpdatedAt();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);

		new DeactivateApiKey(apiKeyService).execute(TENANT, key.getPublicId());

		verify(apiKeyService, never()).save(any());
		assertThat(key.getUpdatedAt()).isEqualTo(before);
	}

	// ---- public key rotation ----

	@Test
	void rotateReplacesOnlyThePublicKeyAndSaves() {
		ApiKey key = ApiKey.create(7L, "ci", Set.of(ApiKeyScope.USERS_READ), Instant.now().plus(1, ChronoUnit.DAYS),
				"kod_abcdefgh", "HASH", Set.of("10.0.0.0/8"), "kod_pk_OLDOLDOLDOLDOLDOLDOLD01");
		Set<ApiKeyScope> scopes = key.getScopes();
		Instant expires = key.getExpiresAt();
		when(apiKeyService.findOrThrow(TENANT, key.getPublicId())).thenReturn(key);
		when(secrets.generatePublicKey()).thenReturn("kod_pk_NEWNEWNEWNEWNEWNEWNEW01");
		when(apiKeyService.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));

		ApiKey rotated = new RotateApiKeyPublicKey(apiKeyService, secrets).execute(TENANT, key.getPublicId());

		assertThat(rotated.getPublicKey()).isEqualTo("kod_pk_NEWNEWNEWNEWNEWNEWNEW01");
		assertThat(rotated.getKeyHash()).isEqualTo("HASH");
		assertThat(rotated.getKeyPrefix()).isEqualTo("kod_abcdefgh");
		assertThat(rotated.getScopes()).isEqualTo(scopes);
		assertThat(rotated.getAllowedIps()).containsExactly("10.0.0.0/8");
		assertThat(rotated.getExpiresAt()).isEqualTo(expires);
		assertThat(rotated.isActive()).isTrue();
		assertThat(rotated.getName()).isEqualTo("ci");
		verify(apiKeyService).save(key);
	}

	@Test
	void rotateGivesAKeyWithoutPublicKeyItsFirstOne() {
		ApiKey legacy = key();
		// Simulates a row created before V15: the factory no longer allows a key without a public key.
		ReflectionTestUtils.setField(legacy, "publicKey", null);
		assertThat(legacy.getPublicKey()).isNull();
		when(apiKeyService.findOrThrow(TENANT, legacy.getPublicId())).thenReturn(legacy);
		when(secrets.generatePublicKey()).thenReturn("kod_pk_FIRSTFIRSTFIRSTFIRST001");
		when(apiKeyService.save(any(ApiKey.class))).thenAnswer(inv -> inv.getArgument(0));

		assertThat(new RotateApiKeyPublicKey(apiKeyService, secrets).execute(TENANT, legacy.getPublicId())
				.getPublicKey()).isEqualTo("kod_pk_FIRSTFIRSTFIRSTFIRST001");
	}

	@Test
	void rotateOfAnUnknownKeyOrTenantFailsWithoutSavingOrGenerating() {
		UUID unknown = UUID.randomUUID();
		when(apiKeyService.findOrThrow(TENANT, unknown)).thenThrow(new ApiKeyNotFoundException(unknown));
		UUID otherTenant = UUID.randomUUID();
		when(apiKeyService.findOrThrow(otherTenant, unknown)).thenThrow(new TenantNotFoundException(otherTenant));

		assertThatThrownBy(() -> new RotateApiKeyPublicKey(apiKeyService, secrets).execute(TENANT, unknown))
				.isInstanceOf(ApiKeyNotFoundException.class);
		assertThatThrownBy(() -> new RotateApiKeyPublicKey(apiKeyService, secrets).execute(otherTenant, unknown))
				.isInstanceOf(TenantNotFoundException.class);

		verify(apiKeyService, never()).save(any());
		verify(secrets, never()).generatePublicKey();
	}
}
