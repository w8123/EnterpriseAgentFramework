package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDeletionReferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Real MyBatis and transactions exercise locking, revision checks and publication audit together. */
class RuntimeWorkflowReleasePersistenceTest {
    private com.enterprise.ai.common.testing.ClonedDevelopmentMysqlDatabase mysql;
    protected boolean useMysql() { return false; }
    private static final String REVISION = "2026-09-05T10:00:00";
    private static final String GRAPH = """
            {"nodes":[{"id":"read","type":"TOOL","ref":{"name":"orders_read","contractHash":"%s",
            "assetType":"BUSINESS_METHOD","assetId":1,"acceptedRevisionId":1,"projectCode":"orders",
            "businessContractHash":"%s","bindingHash":"%s","executionRevision":"%s"}}],"entryNodeId":"read"}
            """.formatted("a".repeat(64), "b".repeat(64), "c".repeat(64), "d".repeat(64));
    private RuntimeWorkflowDefinitionMapper workflows;
    private RuntimeWorkflowVersionMapper versions;
    private RuntimeWorkflowReleaseEventMapper events;
    private RuntimeWorkflowReferenceIndex references;
    private RuntimeWorkflowReleaseValidationService validation;
    private RuntimeWorkflowVersionService releases;
    private RuntimeWorkflowDefinitionService definitions;
    private RuntimeCapabilityContractPins pins;
    private TransactionTemplate tx;
    private JdbcTemplate jdbc;

    @BeforeEach
    void database() throws Exception {
        javax.sql.DataSource source;
        if (useMysql()) {
            mysql = new com.enterprise.ai.common.testing.ClonedDevelopmentMysqlDatabase(
                    "reachai.mysql.workflowReleaseVerification", "audit_release", "runtime_",
                    List.of("runtime_workflow", "runtime_workflow_version", "runtime_workflow_release_event",
                            "runtime_workflow_capability_reference"));
            source = mysql;
            try (var connection = source.getConnection()) {
                assertEquals(java.sql.Connection.TRANSACTION_REPEATABLE_READ, connection.getTransactionIsolation());
            }
        } else {
            source = new DriverManagerDataSource("jdbc:h2:mem:releases_" + UUID.randomUUID()
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
        }
        jdbc = new JdbcTemplate(source);
        if (!useMysql()) {
            String baseline = Files.readString(Path.of("../../sql/initV2.sql"));
            for (String table : List.of("runtime_workflow", "runtime_workflow_version", "runtime_workflow_release_event",
                    "runtime_workflow_capability_reference")) {
                var match = Pattern.compile("(?is)CREATE TABLE IF NOT EXISTS `" + table + "`\\s*\\(.*?;").matcher(baseline);
                assertTrue(match.find());
                jdbc.execute(match.group().replaceAll("(?is)\\) ENGINE=.*?;", ");")
                        .replaceAll("(?i)COLLATE \\w+", "")
                        .replaceAll("`reference_key`\\(191\\)", "`reference_key`")
                        .replaceAll("(?i)(KEY\\s+)`([^`]+)`", "$1`" + table + "_$2`"));
            }
        }
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        for (Class<?> type : List.of(RuntimeWorkflowDefinitionMapper.class, RuntimeWorkflowVersionMapper.class,
                RuntimeWorkflowReleaseEventMapper.class, RuntimeWorkflowReferenceMapper.class)) config.addMapper(type);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        workflows = session.getMapper(RuntimeWorkflowDefinitionMapper.class);
        versions = session.getMapper(RuntimeWorkflowVersionMapper.class);
        events = session.getMapper(RuntimeWorkflowReleaseEventMapper.class);
        references = new RuntimeWorkflowReferenceIndex(session.getMapper(RuntimeWorkflowReferenceMapper.class),
                workflows, versions, new ObjectMapper());
        definitions = new RuntimeWorkflowDefinitionService(workflows, versions,
                mock(RuntimeWorkflowDeletionReferences.class), mock(RuntimeWorkflowDocumentCanonicalizer.class),
                mock(RuntimeWorkflowResourceBindingService.class), references);
        validation = mock(RuntimeWorkflowReleaseValidationService.class);
        when(validation.validate(any())).thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
        when(validation.validateProposed(any(), any())).thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
        when(validation.readGraph(anyString(), any())).thenAnswer(call ->
                new ObjectMapper().readValue((String) call.getArgument(0), com.enterprise.ai.agent.graph.GraphSpec.class));
        pins = mock(RuntimeCapabilityContractPins.class);
        when(pins.pin(anyString(), any())).thenAnswer(call -> call.getArgument(0));
        releases = new RuntimeWorkflowVersionService(versions, definitions, validation, new ObjectMapper(), pins, events, references, mock(RuntimeWorkflowImprovementReview.class));
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-orders");
        workflow.setKeySlug("orders-query");
        workflow.setName("Orders");
        workflow.setGraphSpecJson(GRAPH);
        workflow.setDefaultModelInstanceId("published-model");
        workflow.setUpdatedAt(LocalDateTime.parse(REVISION));
        tx.execute(status -> { workflows.insert(workflow); references.indexDraft(workflow); return null; });
    }

    @AfterEach void cleanup() {
        if (mysql != null) mysql.close();
        else if (jdbc != null) jdbc.execute("SHUTDOWN");
    }

    @Test void reviewedPublicationRejectsUnchangedTimestampEditsAndChangedContractPins() {
        var request = publicationRequest(REVISION, null);
        var preview = tx.execute(status -> releases.previewPublication(request));
        assertNotNull(preview);
        assertEquals(0L, versions.selectCount(null));
        assertEquals(0, events.selectCount(null));
        var approved = publicationRequest(REVISION, preview.publicationDigest());
        jdbc.update("UPDATE runtime_workflow SET default_model_instance_id='changed-model', updated_at=? WHERE id='wf-orders'", LocalDateTime.parse(REVISION));
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(approved, "platform:42")));
        jdbc.update("UPDATE runtime_workflow SET default_model_instance_id='published-model', updated_at=? WHERE id='wf-orders'", LocalDateTime.parse(REVISION));
        when(pins.pin(anyString(), any())).thenReturn(GRAPH + " ");
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(approved, "platform:42")));
        assertEquals(0, versions.selectCount(null));
        assertEquals(0, events.selectCount(null));
        var refreshed = tx.execute(status -> releases.previewPublication(request));
        var published = tx.execute(status -> releases.publishApproved(publicationRequest(REVISION, refreshed.publicationDigest()), "platform:42"));
        assertEquals(refreshed.publishedGraph(), published.getGraphSpecSnapshotJson());
        assertEquals("platform:42", published.getPublishedBy());
        assertEquals(1, events.selectCount(null));
        assertThrows(RuntimeWorkflowRevisionConflictException.class, () -> tx.execute(status ->
                releases.publishApproved(publicationRequest(REVISION, refreshed.publicationDigest()), "platform:42")));
    }

    @Test void reviewedPublicationBindsOwnerParametersAndTheActiveRelease() {
        var initial = tx.execute(status -> releases.publish("wf-orders", "initial", null, "platform:42", REVISION));
        String revision = workflows.selectById("wf-orders").getUpdatedAt().toString();
        var preview = tx.execute(status -> releases.previewPublication(publicationRequest(revision, null)));
        var approved = publicationRequest(revision, preview.publicationDigest());
        var changedVersion = new RuntimeWorkflowVersionService.PublicationRequest(1, "wf-orders", null, null, revision,
                "different-version", null, preview.publicationDigest());
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(changedVersion, "platform:42")));
        jdbc.update("UPDATE runtime_workflow_version SET id=999 WHERE id=?", initial.getId());
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(approved, "platform:42")));
        jdbc.update("UPDATE runtime_workflow SET project_id=1, project_code='other', updated_at=? WHERE id='wf-orders'", LocalDateTime.parse(revision));
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(approved, "platform:42")));
        assertEquals(1, versions.selectCount(null));
        assertEquals(1, events.selectCount(null));
    }

    private static RuntimeWorkflowVersionService.PublicationRequest publicationRequest(String revision, String digest) {
        return new RuntimeWorkflowVersionService.PublicationRequest(1, "wf-orders", null, null, revision, "reviewed-v1", null, digest);
    }

    @Test void publicationPersistsTheRiskFloorThatWasComparedWithTheReview() {
        when(pins.httpApiRiskFloor(anyString())).thenReturn("WRITE", "WRITE", null);
        var preview = tx.execute(status -> releases.previewPublication(publicationRequest(REVISION, null)));
        var published = tx.execute(status -> releases.publishApproved(publicationRequest(REVISION, preview.publicationDigest()), "platform:42"));
        assertTrue(published.getSnapshotJson().contains("\"httpApiRiskFloor\":\"WRITE\""));
        assertTrue(published.getSnapshotJson().contains("\"httpApiRiskClassified\":true"));
        verify(pins, times(2)).httpApiRiskFloor(anyString());
    }

    @Test void publicationIncludesBusinessMethodRiskInTheReviewedSnapshot() {
        when(pins.businessMethodRiskFloor(anyString())).thenReturn("WRITE");
        var preview = tx.execute(status -> releases.previewPublication(publicationRequest(REVISION, null)));
        var published = tx.execute(status -> releases.publishApproved(publicationRequest(REVISION, preview.publicationDigest()), "platform:42"));
        assertTrue(published.getSnapshotJson().contains("\"businessMethodRiskFloor\":\"WRITE\""));
        assertTrue(published.getSnapshotJson().contains("\"riskLevel\":\"WRITE\""));
    }

    @Test void changedBusinessMethodRiskInvalidatesThePublicationReview() {
        when(pins.businessMethodRiskFloor(anyString())).thenReturn("READ", "WRITE");
        var preview = tx.execute(status -> releases.previewPublication(publicationRequest(REVISION, null)));
        assertThrows(RuntimeWorkflowVersionService.PublicationChanged.class,
                () -> tx.execute(status -> releases.publishApproved(publicationRequest(REVISION, preview.publicationDigest()), "platform:42")));
        assertEquals(0, versions.selectCount(null));
    }

    @Test
    void concurrentPublishCommandsForOneRevisionCommitOneActiveReleaseAndOneEvent() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var gate = new CountDownLatch(1);
        try {
            Callable<Boolean> command = () -> {
                gate.await();
                try {
                    tx.execute(status -> releases.publish("wf-orders", UUID.randomUUID().toString().substring(0, 8),
                            null, "platform:42", REVISION));
                    return true;
                } catch (RuntimeWorkflowRevisionConflictException conflict) { return false; }
            };
            var first = pool.submit(command);
            var second = pool.submit(command);
            gate.countDown();
            assertNotEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertEquals(1, versions.selectCount(null));
            assertEquals(1, versions.listActive("wf-orders").size());
            assertEquals(1, events.selectCount(null));
            assertEquals("PUBLISH", events.selectList(null).get(0).getAction());
            var evidence = references.inspect(Set.of("orders_read"));
            assertTrue(evidence.warnings().isEmpty());
            assertEquals(2, evidence.hits().size());
        } finally { pool.shutdownNow(); }
    }

    @Test
    void rollbackPreservesWorkingCopyAndOriginalPublisherAndAppendsSeparateEvent() {
        var original = publish("v1", "platform:42", REVISION);
        var originallyStored = versions.selectById(original.getId());
        var latest = publish("v2", "platform:55", revision());
        jdbc.update("UPDATE runtime_workflow SET graph_spec_json = ?, default_model_instance_id = ? WHERE id = ?",
                "{\"nodes\":[]}", "new-draft-model", "wf-orders");
        String draft = workflows.selectById("wf-orders").getGraphSpecJson();
        tx.execute(status -> releases.rollback("wf-orders", original.getId(), "platform:77", revision()));
        var restored = versions.selectById(original.getId());
        assertEquals("platform:42", restored.getPublishedBy());
        assertEquals(originallyStored.getPublishedAt(), restored.getPublishedAt());
        assertEquals(original.getSnapshotJson(), restored.getSnapshotJson());
        assertEquals(draft, workflows.selectById("wf-orders").getGraphSpecJson());
        assertEquals("new-draft-model", workflows.selectById("wf-orders").getDefaultModelInstanceId());
        var event = events.selectOne(Wrappers.<RuntimeWorkflowReleaseEventEntity>lambdaQuery()
                .eq(RuntimeWorkflowReleaseEventEntity::getAction, "ROLLBACK"));
        assertEquals("platform:77", event.getActor());
        assertEquals(latest.getId(), event.getPreviousVersionId());
        assertEquals(original.getId(), event.getTargetVersionId());
        verify(validation).validateProposed(argThat(value -> "published-model".equals(value.getDefaultModelInstanceId())), any());
        assertEquals(1, versions.listActive("wf-orders").size());
        var evidence = references.inspect(Set.of("orders_read"));
        assertTrue(evidence.warnings().isEmpty());
        assertEquals(2, evidence.hits().size());
        assertTrue(evidence.hits().stream().allMatch(hit -> hit.versionId() != null));
    }

    @Test
    void missingOrStaleRevisionCannotMutatePublicationHistory() {
        assertThrows(IllegalArgumentException.class, () -> publish("v1", "platform:42", null));
        var original = publish("v1", "platform:42", REVISION);
        assertThrows(RuntimeWorkflowRevisionConflictException.class,
                () -> tx.execute(status -> releases.rollback("wf-orders", original.getId(), "platform:77", REVISION)));
        assertEquals(1, events.selectCount(null));
        assertEquals(1, versions.selectCount(null));
    }

    @Test
    void failedAuditWriteRollsBackActivationAndRevision() {
        var failingEvents = mock(RuntimeWorkflowReleaseEventMapper.class);
        when(failingEvents.insert(any(RuntimeWorkflowReleaseEventEntity.class))).thenThrow(new IllegalStateException("audit unavailable"));
        var service = new RuntimeWorkflowVersionService(versions, definitions, validation, new ObjectMapper(), pins, failingEvents, references, mock(RuntimeWorkflowImprovementReview.class));
        assertThrows(IllegalStateException.class, () -> tx.execute(status ->
                service.publish("wf-orders", "v1", null, "platform:42", REVISION)));
        assertEquals(0, versions.selectCount(null));
        assertEquals(LocalDateTime.parse(REVISION), workflows.selectById("wf-orders").getUpdatedAt());
        var evidence = references.inspect(Set.of("orders_read"));
        assertTrue(evidence.warnings().isEmpty());
        assertEquals(1, evidence.hits().size());
        assertNull(evidence.hits().get(0).versionId());
    }

    @Test
    void failedReferenceWriteRollsBackNewReleaseAndPreviousActivation() {
        var first = publish("v1", "platform:42", REVISION);
        String baseRevision = revision();
        var failingIndex = spy(references);
        doThrow(new IllegalStateException("reference store unavailable")).when(failingIndex).indexVersion(any());
        var service = new RuntimeWorkflowVersionService(versions, definitions, validation, new ObjectMapper(), pins,
                events, failingIndex, mock(RuntimeWorkflowImprovementReview.class));
        assertThrows(IllegalStateException.class, () -> tx.execute(status ->
                service.publish("wf-orders", "v2", null, "platform:55", baseRevision)));
        assertEquals(1, versions.selectCount(null));
        assertEquals(first.getId(), versions.listActive("wf-orders").get(0).getId());
        assertEquals(1, events.selectCount(null));
        assertEquals(baseRevision, revision());
        var evidence = references.inspect(Set.of("orders_read"));
        assertTrue(evidence.warnings().isEmpty());
        assertEquals(2, evidence.hits().size());
    }

    private RuntimeWorkflowVersionEntity publish(String version, String actor, String baseRevision) {
        return tx.execute(status -> releases.publish("wf-orders", version, null, actor, baseRevision));
    }

    private String revision() { return workflows.selectById("wf-orders").getUpdatedAt().toString(); }
}
