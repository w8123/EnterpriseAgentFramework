package com.enterprise.ai.control.platform.sso;

import com.enterprise.ai.control.identity.sso.BusinessSsoProvider;
import com.enterprise.ai.control.identity.sso.BusinessSsoProviderStore;
import com.enterprise.ai.control.identity.sso.BusinessSsoSecretCipher;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmployeeBusinessTokensTest {

    private final BusinessSsoSecretCipher cipher = new BusinessSsoSecretCipher("", "test-internal-secret");

    private static BusinessSsoProvider provider(String code, String projectCode, String mode) {
        return new BusinessSsoProvider(code, "ERP", projectCode,
                "https://erp.example.com/sso", "https://erp.example.com/login",
                "https://erp.example.com/me", "client", "cipher",
                null, "data.id", "data.name", Map.of(), true,
                BusinessSsoProvider.MODE_PASSWORD,
                new BusinessSsoProvider.PasswordLogin("JSON", "{}", "data.token", "Authorization", "Bearer "),
                null, mode);
    }

    private static EmployeeBusinessTokenMapper fakeMapper(Map<String, EmployeeBusinessTokenEntity> backing) {
        EmployeeBusinessTokenMapper mapper = mock(EmployeeBusinessTokenMapper.class);
        when(mapper.selectById(anyString())).thenAnswer(inv -> backing.get(inv.getArgument(0)));
        when(mapper.insert(any(EmployeeBusinessTokenEntity.class))).thenAnswer(inv -> {
            EmployeeBusinessTokenEntity entity = inv.getArgument(0);
            backing.put(entity.getTokenKey(), entity);
            return 1;
        });
        when(mapper.updateById(any(EmployeeBusinessTokenEntity.class))).thenAnswer(inv -> {
            EmployeeBusinessTokenEntity entity = inv.getArgument(0);
            backing.put(entity.getTokenKey(), entity);
            return 1;
        });
        when(mapper.deleteById(anyString())).thenAnswer(inv -> backing.remove(inv.getArgument(0)) != null ? 1 : 0);
        when(mapper.deleteByTenantAndUser(anyString(), anyString())).thenAnswer(inv -> {
            String tenant = inv.getArgument(0);
            String user = inv.getArgument(1);
            int before = backing.size();
            backing.values().removeIf(e -> tenant.equals(e.getTenantId()) && user.equals(e.getExternalUserId()));
            return before - backing.size();
        });
        return mapper;
    }

    @Test
    void persistsEncryptedTokenAcrossReplicasAndRevokesImmediately() {
        BusinessSsoProviderStore store = mock(BusinessSsoProviderStore.class);
        BusinessSsoProvider erp = provider("erp", "yudao-erp", BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        when(store.list()).thenReturn(List.of(erp));

        Map<String, EmployeeBusinessTokenEntity> sharedDb = new ConcurrentHashMap<>();
        EmployeeBusinessTokenMapper mapper = fakeMapper(sharedDb);
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

        EmployeeBusinessTokens replicaA = new EmployeeBusinessTokens(store, clock, mapper, cipher);
        EmployeeBusinessTokens replicaB = new EmployeeBusinessTokens(store, clock, mapper, cipher);

        replicaA.signedIn(erp, "tenant-a", "emp-42", "secret-biz-token-xyz");

        // Stored encrypted at rest; never plaintext
        assertThat(sharedDb).hasSize(1);
        EmployeeBusinessTokenEntity stored = sharedDb.values().iterator().next();
        assertThat(stored.getTokenCiphertext()).startsWith(BusinessSsoSecretCipher.PREFIX)
                .doesNotContain("secret-biz-token-xyz");

        // Second Control replica reads and decrypts immediately
        EmployeeBusinessTokens.Resolution fromB = replicaB.resolve("tenant-a", "yudao-erp", "emp-42");
        assertThat(fromB.mode()).isEqualTo(BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        assertThat(fromB.token()).isEqualTo("secret-biz-token-xyz");
        assertThat(fromB.origins()).containsExactly("https://erp.example.com:443");

        // Revoking on replica B removes it for replica A too
        replicaB.revokeUser("tenant-a", "emp-42");
        assertThat(sharedDb).isEmpty();
        assertThat(replicaA.resolve("tenant-a", "yudao-erp", "emp-42").token()).isNull();
    }

    @Test
    void rejectsTamperedCiphertextSwappedBetweenUsersAndDropsCorruptedRow() {
        BusinessSsoProviderStore store = mock(BusinessSsoProviderStore.class);
        BusinessSsoProvider erp = provider("erp", "yudao-erp", BusinessSsoProvider.EMPLOYEE_TOKEN_REQUIRED);
        when(store.list()).thenReturn(List.of(erp));

        Map<String, EmployeeBusinessTokenEntity> sharedDb = new ConcurrentHashMap<>();
        EmployeeBusinessTokenMapper mapper = fakeMapper(sharedDb);
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

        EmployeeBusinessTokens tokens = new EmployeeBusinessTokens(store, clock, mapper, cipher);
        tokens.signedIn(erp, "default", "alice", "alice-token");
        EmployeeBusinessTokenEntity aliceRow = sharedDb.values().iterator().next();

        // Simulate row-swap attack: copy alice's ciphertext into bob's key
        String bobKey = EmployeeBusinessTokens.tokenKeyHash("default\nyudao-erp\nbob");
        EmployeeBusinessTokenEntity forgedBob = new EmployeeBusinessTokenEntity();
        forgedBob.setTokenKey(bobKey);
        forgedBob.setTenantId("default");
        forgedBob.setProjectCode("yudao-erp");
        forgedBob.setExternalUserId("bob");
        forgedBob.setProviderCode("erp");
        forgedBob.setTokenCiphertext(aliceRow.getTokenCiphertext());
        forgedBob.setExpiresAt(aliceRow.getExpiresAt());
        sharedDb.put(bobKey, forgedBob);

        EmployeeBusinessTokens.Resolution bobResolved = tokens.resolve("default", "yudao-erp", "bob");
        assertThat(bobResolved.token()).isNull();
        assertThat(sharedDb).doesNotContainKey(bobKey);
    }
}
