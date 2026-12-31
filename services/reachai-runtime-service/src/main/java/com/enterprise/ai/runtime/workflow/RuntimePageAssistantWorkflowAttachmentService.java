package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.AttachmentResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.PageAssistantAttachRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Page Assistant-specific facade over the generic Supervisor Workflow-as-Tool attach service.
 */
@Service
@RequiredArgsConstructor
public class RuntimePageAssistantWorkflowAttachmentService {

    private final RuntimeWorkflowAgentAttachmentPort attachmentService;

    @Transactional
    public RuntimePageAssistantWorkflowAttachment attachPublishedPageWorkflow(
            String workflowId,
            RuntimePageAssistantWorkflowAttachRequest request) {
        return view(attachmentService.attachPageAssistantOnly(
                workflowId,
                new PageAssistantAttachRequest(
                        request == null ? null : request.projectId(),
                        request == null ? null : request.projectCode(),
                        request == null ? null : request.agentId(),
                        request == null ? null : request.modelInstanceId(),
                        request == null ? null : request.publishedBy(),
                        request == null ? null : request.replaceWorkflowId(), null, false)));
    }

    /** People and AI share this path; the publisher comes from the signed actor, never from the body. */
    @Transactional
    public RuntimePageAssistantWorkflowAttachment attachReviewed(String workflowId, PageAssistantAttachRequest request) {
        return view(attachmentService.attachPageAssistantReviewed(workflowId, request));
    }

    public RuntimeWorkflowAgentAttachmentPort.PageAssistantContext context(String workflowId, Long projectId, String projectCode) {
        return attachmentService.pageAssistantContext(workflowId, projectId, projectCode);
    }

    private RuntimePageAssistantWorkflowAttachment view(AttachmentResult result) {
        String toolName = StringUtils.hasText(result.toolName())
                ? result.toolName().trim()
                : RuntimeWorkflowAgentAttachmentPort.fallbackToolName(result.workflow().keySlug());
        return new RuntimePageAssistantWorkflowAttachment(
                result.agent().id(),
                result.agent().keySlug(),
                result.workflow().id(),
                result.workflow().keySlug(),
                toolName,
                result.activeConfig().id(),
                result.activeConfig().version(),
                result.activeConfig().status(),
                "ACTIVE".equalsIgnoreCase(result.activeConfig().status()),
                result.replacedWorkflowId());
    }
}
