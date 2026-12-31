package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAiCallRecords;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.mcp.application.port.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Setter;
import lombok.experimental.Accessors;

import static org.mockito.Mockito.mock;

/** Each test supplies its own collaborators. Unused ports get fresh, unstubbed mocks. */
@Setter
@Accessors(fluent = true, chain = true)
public final class McpPlatformProtocolFixture {
    private PlatformAiConnectionService connections;
    private McpPlatformReadPort reads;
    private McpPlatformProjectCatalogPort projects;
    private McpPlatformCapabilityReadPort capabilities;
    private McpPlatformCapabilityInvocationPort invocations;
    private McpPlatformKnowledgePort knowledge;
    private McpPlatformWorkflowAuthoringPort authoring;
    private McpPlatformWorkflowTrialPort workflowTrials;
    private McpPlatformAgentAuthoringPort agentAuthoring;
    private McpPlatformAgentReleaseService agentReleases;
    private PlatformAiApprovalService approvals;
    private ObjectMapper objectMapper;
    private PlatformAuthAuditService audit;
    private McpPlatformWorkflowReleaseService workflowReleases;
    private McpPlatformIntegrationService integration;

    public McpPlatformProtocolService build() {
        return new McpPlatformProtocolService(
                connections != null ? connections : mock(PlatformAiConnectionService.class),
                reads != null ? reads : mock(McpPlatformReadPort.class),
                projects != null ? projects : mock(McpPlatformProjectCatalogPort.class),
                capabilities != null ? capabilities : mock(McpPlatformCapabilityReadPort.class),
                invocations != null ? invocations : mock(McpPlatformCapabilityInvocationPort.class),
                knowledge != null ? knowledge : mock(McpPlatformKnowledgePort.class),
                authoring != null ? authoring : mock(McpPlatformWorkflowAuthoringPort.class),
                workflowTrials != null ? workflowTrials : mock(McpPlatformWorkflowTrialPort.class),
                agentAuthoring != null ? agentAuthoring : mock(McpPlatformAgentAuthoringPort.class),
                agentReleases != null ? agentReleases : mock(McpPlatformAgentReleaseService.class),
                approvals != null ? approvals : mock(PlatformAiApprovalService.class),
                objectMapper != null ? objectMapper : mock(ObjectMapper.class),
                audit != null ? audit : mock(PlatformAuthAuditService.class),
                workflowReleases != null ? workflowReleases : mock(McpPlatformWorkflowReleaseService.class),
                mock(McpPlatformModelCatalogPort.class),
                mock(McpPlatformSkillCatalogPort.class),
                mock(McpPlatformKnowledgeCatalogPort.class),
                mock(McpPlatformKnowledgeSettingsPort.class),
                mock(McpPlatformKnowledgeSettingsApprovalService.class),
                mock(McpPlatformPageAssistantSyncService.class),
                mock(McpPlatformWorkflowRollbackService.class),
                mock(McpPlatformKnowledgeImportService.class),
                mock(McpPlatformSkillGovernanceService.class),
                mock(McpPlatformSkillMarketPort.class),
                mock(McpPlatformBusinessSystemReadPort.class),
                mock(ControlToolAclPlatformOperations.class),
                mock(McpPlatformToolAclService.class),
                mock(McpPlatformBusinessSystemChangeService.class),
                mock(McpPlatformKnowledgeChunkService.class),
                mock(McpPlatformUploadToolsService.class),
                mock(McpPlatformSkillCapturePort.class),
                mock(McpPlatformModelWritePort.class),
                mock(McpPlatformModelChangeService.class),
                mock(McpPlatformModelAccountService.class),
                mock(McpPlatformPublicationPort.class),
                mock(McpPlatformPublicationService.class),
                mock(McpPlatformAutomationPort.class),
                mock(McpPlatformAutomationService.class),
                mock(McpPlatformRunOpsService.class),
                mock(McpPlatformAccountService.class),
                mock(McpPlatformBusinessIndexService.class),
                mock(McpPlatformA2aReadPort.class),
                mock(McpPlatformOpsReadPort.class),
                mock(McpPlatformAgentLifecycleService.class),
                mock(McpPlatformHttpConnectionService.class),
                mock(McpPlatformIdentityMappingService.class),
                mock(McpPlatformKnowledgeBaseService.class),
                mock(McpPlatformCapabilityReviewService.class),
                mock(McpPlatformMemoryPort.class),
                mock(PlatformAiCallRecords.class),
                mock(McpPlatformEmbedService.class),
                mock(McpPlatformApiMarketService.class),
                mock(McpPlatformProjectPagesService.class),
                mock(McpPlatformWorkflowCredentialService.class),
                mock(McpPlatformDebugSessionService.class),
                mock(McpPlatformHttpApiAcceptService.class),
                mock(McpPlatformSystemStatusService.class),
                mock(McpPlatformAiCodingService.class),
                mock(McpPlatformMemoryErasureService.class),
                mock(McpPlatformAgentWorkflowService.class),
                mock(McpPlatformPageWorkflowDeliveryService.class),
                mock(McpPlatformRunCandidateService.class),
                integration != null ? integration : mock(McpPlatformIntegrationService.class),
                mock(McpPlatformCapabilityRetrofitService.class),
                mock(McpPlatformOnboardingEnrollmentService.class),
                mock(ProjectOnboardingMcpService.class),
                mock(McpPlatformResourceGrantsReadPort.class),
                mock(McpPlatformActivityReadPort.class),
                mock(McpPlatformOnboardingCheckpointPort.class),
                mock(McpPlatformSemanticPort.class),
                mock(McpPlatformBusinessResourcesPort.class),
                mock(McpPlatformPromptGovernanceService.class),
                mock(McpPlatformExtendedModelSkillService.class),
                mock(McpPlatformExtendedWorkflowOpsService.class));
    }
}
