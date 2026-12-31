package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.aicoding.provider.AiCodingContractResourceLoader;
import com.enterprise.ai.control.aicoding.provider.AiCodingTaskKindProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class PageWorkbenchTaskProviderConfiguration {
    private final PageCatalogApplicationService pageCatalog;
    private final PageAnalysisApplicationService pageAnalysis;
    private final PageWorkbenchProjectPort capabilityClient;
    private final PageWorkbenchModelPort modelCatalogClient;
    private final PageWorkbenchRuntimePort runtimeClient;
    private final PageWorkbenchBrowserReadinessApplicationService browserReadiness;
    private final PageWorkbenchAgentModelReadinessApplicationService modelReadiness;
    private final PageWorkbenchWorkflowTraceReadinessApplicationService workflowTraceReadiness;
    private final PageWorkbenchReleaseReadinessApplicationService releaseReadiness;
    private final ObjectMapper objectMapper;
    private final AiCodingContractResourceLoader resources;

    @Bean
    public AiCodingTaskKindProvider pageReadonlyAnalysisTaskProvider() {
        return provider(
                PageWorkbenchTaskProvider.PAGE_ANALYSIS,
                "READ_ONLY",
                "reachai.page-analysis-report",
                "page-analysis-report-v1");
    }

    @Bean
    public AiCodingTaskKindProvider workflowEngineeringTaskProvider() {
        return provider(
                PageWorkbenchTaskProvider.WORKFLOW_ENGINEERING,
                "READ_ONLY",
                "reachai.workflow-engineering-report",
                "workflow-engineering-report-v1");
    }

    @Bean
    public AiCodingTaskKindProvider codeImplementationTaskProvider() {
        return provider(
                PageWorkbenchTaskProvider.CODE_IMPLEMENTATION,
                "READ_WRITE",
                "reachai.code-implementation-report",
                "code-implementation-report-v1");
    }

    @Bean
    public AiCodingTaskKindProvider browserAcceptanceTaskProvider() {
        return provider(
                PageWorkbenchTaskProvider.BROWSER_ACCEPTANCE,
                "READ_WRITE",
                "reachai.browser-acceptance-report",
                "browser-acceptance-report-v1");
    }

    @Bean
    public AiCodingTaskKindProvider preReleaseCheckTaskProvider() {
        return provider(
                PageWorkbenchTaskProvider.PRE_RELEASE_CHECK,
                "READ_ONLY",
                "reachai.pre-release-report",
                "pre-release-report-v1");
    }

    private AiCodingTaskKindProvider provider(
            String taskKind,
            String accessMode,
            String contractKey,
            String resourcePrefix) {
        return new PageWorkbenchTaskProvider(
                taskKind,
                accessMode,
                contractKey,
                resources.load(resourcePrefix + ".schema.json"),
                resources.load(resourcePrefix + ".example.json"),
                pageCatalog,
                pageAnalysis,
                capabilityClient,
                modelCatalogClient,
                runtimeClient,
                browserReadiness,
                modelReadiness,
                workflowTraceReadiness,
                releaseReadiness,
                objectMapper);
    }
}
