package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.planner.DecisionProvider;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.provider.CodexReadPlannerProvider;
import com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowInputProtectionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformEngineConfigurationTest {
    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = CodexReadPlannerProvider.class)
    static class Providers {}

    private static ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withUserConfiguration(Providers.class, PlatformEngineConfiguration.class,
                        AgentScopeSupervisorRuntimeAdapter.class, DecisionEngines.class, InteractiveSupervisorRoutes.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withInitializer(ctx -> {
                    // Register external stubs as ready instances so their own @Autowired methods never run.
                    for (var type : externalDependencies()) {
                        ctx.getBeanFactory().registerSingleton(type.getName(), mock(type));
                    }
                });
    }

    private static List<Class<?>> externalDependencies() {
        return List.of(RuntimeModelServiceClient.class, RuntimeModelStreamHttpClient.class,
                RuntimeControlCatalogClient.class, RuntimeWorkflowExecutionQuery.class, RuntimeGraphSpecExecutor.class,
                RuntimeWorkflowInteractionSessionService.class, RuntimeSessionMemoryService.class,
                SupervisorToolPolicyService.class, SupervisorExecutionTraceService.class, RuntimeContextEngineeringService.class,
                RuntimeAgentSkillRepositoryFactory.class, PluginToolExecutionPort.class, SupervisorBusinessContext.class,
                SupervisorMiddlewarePipeline.class, SupervisorWorkspaceToolbox.class,
                SupervisorRepeatableReadPolicy.class, SupervisorBusinessMethodRiskGuard.class,
                RuntimeWorkflowInputProtectionService.class, RuntimeModelUsageRecorder.class);
    }

    private static SupervisorPlatform singleHost(AssertableApplicationContext ctx) {
        assertThat(ctx).hasNotFailed().hasSingleBean(SupervisorPlatform.class)
                .hasSingleBean(SupervisorRuntimeAdapter.class).hasSingleBean(SupervisorReadTurn.Host.class)
                .hasSingleBean(DecisionEngines.class).hasSingleBean(PlannerSettings.class)
                .hasSingleBean(InteractiveSupervisorRoutes.class);
        var platform = ctx.getBean(SupervisorPlatform.class);
        assertThat(ctx.getBean(SupervisorRuntimeAdapter.class)).isSameAs(platform);
        assertThat(ctx.getBean(SupervisorReadTurn.Host.class)).isSameAs(platform);
        assertThat(platform.engines).isSameAs(ctx.getBean(DecisionEngines.class));
        assertThat(platform.workspaceToolbox).isSameAs(ctx.getBean(SupervisorWorkspaceToolbox.class));
        assertThat(platform.middlewarePipeline).isSameAs(ctx.getBean(SupervisorMiddlewarePipeline.class));
        return platform;
    }

    @Test void defaultConfigurationHasOnlyTheAgentScopeAdapter() {
        context().run(ctx -> {
            var platform = singleHost(ctx);
            assertThat(ctx).doesNotHaveBean(PlatformEngineConfiguration.class);
            assertThat(platform).isExactlyInstanceOf(AgentScopeSupervisorRuntimeAdapter.class);
            assertThat(platform.interactiveEngine()).isEqualTo("AGENTSCOPE");
            assertThat(platform.engines.choices("orders", "assistant")).isEmpty();
        });
    }

    @Test void disablingAgentScopeKeepsThePlatformAndSharesCapacityWithReadOnlyRoutes() {
        context().withPropertyValues("eaf.agent.agentscope.enabled=false",
                "eaf.agent.decision.profiles.main.provider=platform-model",
                "eaf.agent.decision.profiles.main.label=main",
                "eaf.agent.decision.profiles.main.agents[0]=orders/assistant",
                "eaf.a2ui.planning.profiles.read.provider=platform-model",
                "eaf.a2ui.planning.profiles.read.label=read",
                "eaf.a2ui.planning.profiles.read.agents[0]=orders/assistant",
                "eaf.a2ui.planning.profiles.read.limits.concurrency=1",
                "eaf.a2ui.planning.provider-concurrency.platform-model=1",
                "eaf.a2ui.planning.provider-concurrency.claude-code=1").run(ctx -> {
            var platform = singleHost(ctx);
            assertThat(ctx).hasSingleBean(PlatformEngineConfiguration.class)
                    .doesNotHaveBean(AgentScopeSupervisorRuntimeAdapter.class);
            assertThat(platform).isExactlyInstanceOf(SupervisorPlatform.class);
            assertThat(ctx.getBeansOfType(DecisionProvider.class).values()).extracting(DecisionProvider::type)
                    .contains("codex", "platform-model", "claude-code");
            assertThat(ctx.getBeansOfType(ReadPlanner.Provider.class).values()).extracting(ReadPlanner.Provider::type)
                    .contains("codex", "platform-model").doesNotContain("claude-code");
            var agent = mock(RuntimeAgentView.class);
            when(agent.projectCode()).thenReturn("orders");
            when(agent.keySlug()).thenReturn("assistant");
            var routes = ctx.getBean(InteractiveSupervisorRoutes.class);
            var route = (ConfiguredReadAdapter) routes.select(agent, "{\"interactivePlanner\":\"read\"}", platform);
            assertThat(route.host()).isSameAs(platform);
            assertThat(route.interactiveEngine()).isEqualTo("PLATFORM_MODEL");
            var capacity = route.gate().allocation;
            var active = ctx.getBean(SimpleMeterRegistry.class).get("reachai.planner.active")
                    .tag("name", "decision:main").gauge();
            try (var decision = platform.engines.open("main", "orders", "assistant", "model", "trace")) {
                assertThat(decision.option().engine()).isEqualTo("PLATFORM_MODEL");
                assertThat(active.value()).isEqualTo(1);
                assertThat(capacity.acquire()).isFalse();
            }
            assertThat(active.value()).isZero();
            assertThat(capacity.acquire()).isTrue();
            capacity.release();
            verifyNoInteractions(ctx.getBean(RuntimeModelServiceClient.class));
        });
    }
}
