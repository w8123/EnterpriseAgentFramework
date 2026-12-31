package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class PersonalMemoryIdentityLinkLookupTest {
    private JdbcTemplate jdbc;
    private PersonalMemoryIdentityLinkLookup lookup;
    private final PersonalMemoryPrincipal source = PersonalMemoryPrincipal.business("tenant", "Alice", "erp");

    public static void installDirectory(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE control_platform_user (id BIGINT PRIMARY KEY, username VARCHAR(96), status VARCHAR(24), source_provider VARCHAR(32))");
        jdbc.execute("CREATE TABLE control_runtime_user_mapping(tenant_id VARCHAR(96), platform_user_id BIGINT, runtime_user_id VARCHAR(128), status VARCHAR(24), active_marker TINYINT)");
        jdbc.execute("CREATE TABLE control_personnel_identity (business_user_id BIGINT PRIMARY KEY, user_id BIGINT)");
    }

    public static void installSettings(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE control_memory_settings (tenant_id VARCHAR(96), owner_domain VARCHAR(128), "
                + "owner_id VARCHAR(128), read_enabled TINYINT, write_enabled TINYINT, sharing_enabled TINYINT)");
    }

    @BeforeEach void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:memory_link_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE control_business_user (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), status VARCHAR(24))");
        jdbc.execute("CREATE TABLE control_external_user_binding (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), business_user_id BIGINT, app_id VARCHAR_IGNORECASE(96), external_user_id VARCHAR_IGNORECASE(128), status VARCHAR(24))");
        jdbc.execute("CREATE TABLE control_personal_memory_identity_link (id BIGINT PRIMARY KEY, tenant_id VARCHAR_IGNORECASE(96), left_binding_id BIGINT, right_binding_id BIGINT, left_business_user_id BIGINT, right_business_user_id BIGINT, left_app_id VARCHAR(96), left_external_user_id VARCHAR(128), right_app_id VARCHAR(96), right_external_user_id VARCHAR(128), state VARCHAR_IGNORECASE(16), active_marker TINYINT, UNIQUE(left_binding_id,right_binding_id,active_marker))");
        jdbc.update("INSERT INTO control_business_user VALUES (1,'tenant','ACTIVE'),(2,'tenant','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_binding VALUES (11,'tenant',1,'erp','Alice','ACTIVE'),(12,'tenant',2,'crm','bob','ACTIVE')");
        jdbc.update("INSERT INTO control_personal_memory_identity_link VALUES (5,'tenant',11,12,1,2,'erp','Alice','crm','bob','ACTIVE',1)");
        installDirectory(jdbc);
        installSettings(jdbc);
        lookup = new PersonalMemoryIdentityLinkLookup(jdbc, new PersonalMemorySettingsService(jdbc, null), "default");
    }

    @Test void confirmedLinkIsBidirectionalButDoesNotLinkLegacyOrCaseDistinctOwners() {
        var peers = lookup.linkedOwners(source);
        assertEquals(1, peers.size());
        assertEquals(PersonalMemoryPrincipal.business("tenant", "bob", "crm"), peers.get(0).owner());
        assertEquals(source, lookup.linkedOwners(peers.get(0).owner()).get(0).owner());
        assertTrue(lookup.linkedOwners(PersonalMemoryPrincipal.business("tenant", "alice", "erp")).isEmpty());
        assertTrue(lookup.linkedOwners(new PersonalMemoryPrincipal("tenant", "Alice", null, null, null)).isEmpty());
    }

    @Test void sharingMustRemainEnabledOnBothOwners() {
        var peer = lookup.linkedOwners(source).get(0).owner();
        var settings = org.mockito.Mockito.mock(PersonalMemorySettingsService.class);
        lookup = new PersonalMemoryIdentityLinkLookup(jdbc, settings, "default");
        var disabled = new PersonalMemorySettingsService.Settings(true, true, false);
        var enabled = PersonalMemorySettingsService.Settings.INHERIT;
        org.mockito.Mockito.when(settings.get(source)).thenReturn(enabled);
        org.mockito.Mockito.when(settings.get(peer)).thenReturn(disabled);
        assertTrue(lookup.linkedOwners(source).isEmpty());
        assertTrue(lookup.linkedOwners(peer).isEmpty());
        org.mockito.Mockito.when(settings.get(peer)).thenReturn(enabled);
        assertEquals(1, lookup.linkedOwners(source).size());
        org.mockito.Mockito.when(settings.get(source)).thenReturn(disabled);
        assertTrue(lookup.linkedOwnerForUpdate(source, 5L).isEmpty());
    }

    @Test void batchSharingChecksPreserveCaseDistinctOwnersAndHonorNewOptOuts() {
        jdbc.update("INSERT INTO control_business_user VALUES (3,'tenant','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_binding VALUES (13,'tenant',3,'third','Bob','ACTIVE')");
        jdbc.update("INSERT INTO control_personal_memory_identity_link VALUES "
                + "(6,'tenant',11,13,1,3,'erp','Alice','third','Bob','ACTIVE',1)");
        assertEquals(2, lookup.linkedOwners(source).size());
        jdbc.update("INSERT INTO control_memory_settings VALUES ('tenant','BUSINESS:crm','bob',1,1,0),"
                + "('tenant','BUSINESS:third','bob',1,1,0)");
        assertEquals(List.of(6L), lookup.linkedOwners(source).stream()
                .map(PersonalMemoryIdentityLinkLookup.LinkedOwner::linkId).toList());
        jdbc.update("INSERT INTO control_memory_settings VALUES ('tenant','BUSINESS:third','Bob',1,1,0)");
        assertTrue(lookup.linkedOwners(source).isEmpty());
        jdbc.update("UPDATE control_memory_settings SET sharing_enabled=1");
        assertEquals(2, lookup.linkedOwners(source).size());
    }

    @Test void revocationAndIdentityOrOwnerChangesImmediatelyInvalidateLink() {
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='REVOKED' WHERE id=5");
        assertTrue(lookup.linkedOwners(source).isEmpty());
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='ACTIVE' WHERE id=5");
        jdbc.update("UPDATE control_external_user_binding SET external_user_id='BOB' WHERE id=12");
        assertTrue(lookup.linkedOwners(source).isEmpty());
        jdbc.update("UPDATE control_external_user_binding SET external_user_id='bob', business_user_id=1 WHERE id=12");
        assertTrue(lookup.linkedOwners(source).isEmpty());
        jdbc.update("UPDATE control_external_user_binding SET business_user_id=2 WHERE id=12");
        jdbc.update("UPDATE control_business_user SET status='DISABLED' WHERE id=2");
        assertTrue(lookup.linkedOwners(source).isEmpty());
    }

    @Test void tenantMismatchAndCaseInsensitiveStateCannotGrantAccess() {
        jdbc.update("UPDATE control_business_user SET tenant_id='TENANT' WHERE id=2");
        assertTrue(lookup.linkedOwners(source).isEmpty());
        jdbc.update("UPDATE control_business_user SET tenant_id='tenant' WHERE id=2");
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='active' WHERE id=5");
        assertTrue(lookup.linkedOwners(source).isEmpty());
    }

    @Test void reverifiedLinkPreservesOldSnapshotAndOnlyOneActivePair() {
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> jdbc.update(
                "INSERT INTO control_personal_memory_identity_link VALUES (6,'tenant',11,12,1,2,'erp','Alice','crm','bob','ACTIVE',1)"));
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='REVOKED', active_marker=NULL WHERE id=5");
        jdbc.update("INSERT INTO control_personal_memory_identity_link VALUES (6,'tenant',11,12,1,2,'erp','Alice','crm','bob','ACTIVE',1)");
        assertEquals(6, lookup.linkedOwners(source).get(0).linkId());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM control_personal_memory_identity_link", Integer.class));
    }

    @Test void caseVariantsOfSameSystemCannotBeUsedAsCrossSystemLink() {
        jdbc.update("UPDATE control_external_user_binding SET app_id='ERP' WHERE id=12");
        jdbc.update("UPDATE control_personal_memory_identity_link SET right_app_id='ERP' WHERE id=5");
        assertTrue(lookup.linkedOwners(source).isEmpty());
    }

    @Test void nonDefaultTenantNeedsAnExactMappingAndFailuresCannotGrantSharing() {
        jdbc.update("INSERT INTO control_platform_user VALUES (100,'alice','ACTIVE','LOCAL')");
        jdbc.update("INSERT INTO control_personnel_identity VALUES (1,100)");
        assertTrue(lookup.linkedOwners(source).stream().noneMatch(p -> p.owner().platformUserId() != null));
        jdbc.update("INSERT INTO control_runtime_user_mapping VALUES ('tenant',100,'mapped-1','ACTIVE',1)");
        assertTrue(lookup.linkedOwners(source).stream().anyMatch(p -> "mapped-1".equals(p.owner().runtimeUserId())));
        jdbc.update("INSERT INTO control_runtime_user_mapping VALUES ('tenant',100,'mapped-2','ACTIVE',1)");
        assertTrue(lookup.linkedOwners(source).stream().noneMatch(p -> p.owner().platformUserId() != null));
        jdbc.execute("DROP TABLE control_personnel_identity");
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class,
                () -> lookup.linkedOwners(source));
    }

    @Test void enterprisePersonnelDirectoryUnitesActivePlatformAndBusinessAccountsBidirectionally() {
        jdbc.update("INSERT INTO control_platform_user VALUES (100,'zhangsan','ACTIVE','LOCAL')");
        jdbc.update("INSERT INTO control_business_user VALUES (3,'default','ACTIVE'),(4,'default','ACTIVE')");
        jdbc.update("INSERT INTO control_external_user_binding VALUES (31,'default',3,'erp','emp_zs','ACTIVE'),(32,'default',4,'wms','wms_zs','ACTIVE')");
        jdbc.update("INSERT INTO control_personnel_identity VALUES (3,100),(4,100)");

        PersonalMemoryPrincipal erpOwner = PersonalMemoryPrincipal.business("default", "emp_zs", "erp");
        PersonalMemoryPrincipal wmsOwner = PersonalMemoryPrincipal.business("default", "wms_zs", "wms");
        PersonalMemoryPrincipal platformOwner = new PersonalMemoryPrincipal("default", "100", 100L, "zhangsan", null);

        var fromErp = lookup.linkedOwners(erpOwner).stream().map(PersonalMemoryIdentityLinkLookup.LinkedOwner::owner).toList();
        assertEquals(2, fromErp.size());
        assertTrue(fromErp.contains(wmsOwner));
        assertTrue(fromErp.stream().anyMatch(p -> "PLATFORM".equals(p.ownerDomain()) && "100".equals(p.runtimeUserId())));

        var fromPlatform = lookup.linkedOwners(platformOwner).stream().map(PersonalMemoryIdentityLinkLookup.LinkedOwner::owner).toList();
        assertEquals(List.of(erpOwner, wmsOwner), fromPlatform);

        jdbc.update("INSERT INTO control_personal_memory_identity_link VALUES(9,'default',31,32,3,4,'erp','emp_zs','wms','wms_zs','ACTIVE',1)");
        var shared = new PersonalMemorySharedManagementService(lookup,null);
        var source = shared.systems(erpOwner).stream().filter(x -> x.projectCode().equals("wms")).findFirst().orElseThrow();
        assertTrue(source.explicit() && source.directory());
        assertEquals(2,lookup.linkedOwners(erpOwner).size());
        jdbc.update("UPDATE control_personal_memory_identity_link SET state='REVOKED',active_marker=NULL WHERE id=9");
        var remaining = shared.systems(erpOwner).stream().filter(x -> x.projectCode().equals("wms")).findFirst().orElseThrow();
        assertTrue(remaining.directory());
        assertFalse(remaining.explicit());

        // Disabling the enterprise person immediately revokes cross-domain personal memory sharing
        jdbc.update("UPDATE control_platform_user SET status='DISABLED' WHERE id=100");
        assertTrue(lookup.linkedOwners(erpOwner).isEmpty());
        assertTrue(lookup.linkedOwners(platformOwner).isEmpty());
    }
}
