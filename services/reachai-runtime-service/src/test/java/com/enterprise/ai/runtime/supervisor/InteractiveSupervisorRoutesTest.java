package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.provider.CodexReadPlannerProvider;

import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InteractiveSupervisorRoutesTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ReadPlanner.Provider provider = new ReadPlanner.Provider() {
        public String type() { return "custom"; }
        public String engine() { return "OTHER_ENGINE"; }
        public ReadPlanner create(Map<String,String> options) { return context -> { throw new AssertionError(); }; }
    };
    private final SupervisorRuntimeAdapter builtin = mock(SupervisorRuntimeAdapter.class);

    private RuntimeAgentView agent(String project) {
        var agent = mock(RuntimeAgentView.class);
        when(agent.projectCode()).thenReturn(project);
        when(agent.keySlug()).thenReturn("assistant");
        return agent;
    }

    private InteractiveSupervisorRoutes routes(Map<String,PlannerSettings.Profile> profiles) {
        return new InteractiveSupervisorRoutes(null, mapper, List.of(provider), new PlannerSettings(profiles));
    }

    private PlannerSettings.Profile profile(boolean defaultRoute, String tag) {
        return new PlannerSettings.Profile("custom", "查询", List.of("finance/assistant"), defaultRoute,
                Map.of("tag",tag), PlannerSettings.Limits.defaults());
    }

    @Test void springRegistersOnlyConfiguredProfilesAndPreservesDefaultRoute() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(SupervisorReadTurn.Host.class, () -> mock(SupervisorReadTurn.Host.class))
                .withBean(ReadPlanner.Provider.class, () -> provider)
                .withUserConfiguration(InteractiveSupervisorRoutes.class, CodexReadPlannerProvider.class);
        runner.run(context -> {
            var routes = context.getBean(InteractiveSupervisorRoutes.class);
            assertSame(builtin, routes.select(agent("finance"), null, builtin));
            assertTrue(routes.choices("finance", "assistant").isEmpty());
        });
        for (String value : List.of("true", "false", "invalid")) {
            runner.withPropertyValues("eaf.a2ui.codex.enabled=" + value).run(context -> {
                assertNotNull(context.getStartupFailure());
                assertTrue(org.springframework.core.NestedExceptionUtils.getMostSpecificCause(
                        context.getStartupFailure()).getMessage().contains("eaf.a2ui.codex.enabled"));
            });
        }
        runner.withPropertyValues("eaf.a2ui.planning.profiles.demo.provider=custom",
                        "eaf.a2ui.planning.profiles.demo.agents[0]=finance/assistant",
                        "eaf.a2ui.planning.profiles.demo.label=demo",
                        "eaf.a2ui.planning.profiles.demo.default-route=true")
                .run(context -> {
                    var routes = context.getBean(InteractiveSupervisorRoutes.class);
                    assertEquals(8, routes.choices("finance", "assistant").get(0).maxRequests());
                    assertEquals("OTHER_ENGINE", routes.select(agent("finance"), null, builtin).interactiveEngine());
                });
    }

    @Test void bindsAdminConfigAndHidesAllProviderOptions() throws Exception {
        String prefix = "eaf.a2ui.planning.profiles.standard.";
        var props = new MapConfigurationPropertySource(Map.of(prefix + "provider", "custom", prefix + "label", "工作台",
                prefix + "agents[0]", "finance/assistant", prefix + "options.home", "/private",
                prefix + "limits.max-requests", "4"));
        var settings = new Binder(props).bind("eaf.a2ui.planning", PlannerSettings.class).get();
        var routes = routes(settings.profiles());
        var options = routes.choices("finance", "assistant");
        assertEquals(1, options.size());
        assertEquals(4, options.get(0).maxRequests());
        assertEquals(90000, options.get(0).timeoutMs());
        assertFalse(mapper.writeValueAsString(options).contains("private"));
        assertTrue(routes.choices("other", "assistant").isEmpty());
        assertSame(builtin, routes.select(agent("finance"), "{}", builtin));
        String selected = "{\"interactivePlanner\":\"standard\"}";
        assertEquals("OTHER_ENGINE", routes.select(agent("finance"), selected, builtin).interactiveEngine());
        assertEquals("INTERACTIVE_PROFILE_UNAVAILABLE", routes.select(agent("other"), selected, builtin).execute(null).code());
        assertEquals("INTERACTIVE_PROFILE_UNAVAILABLE", routes(Map.of()).select(agent("finance"), selected, builtin).execute(null).code());
        assertEquals("UNAVAILABLE", routes.select(agent("finance"), "{\"interactivePlanner\":{}}", builtin).interactiveEngine());
        verifyNoInteractions(builtin);
    }

    @Test void sameEngineDoesNotResumeAfterProfileOrModelChanges() {
        var agent = agent("finance");
        var first = routes(Map.of("one", profile(true, "a"))).select(agent, null, builtin);
        var saved = Map.<String,Object>of("engine", first.interactiveEngine(), "plannerBinding", first.interactiveBinding());
        assertTrue(ConfiguredReadAdapter.matches(routes(Map.of("one", profile(true, "a"))).select(agent, null, builtin), saved));
        assertFalse(ConfiguredReadAdapter.matches(routes(Map.of("one", profile(true, "b"))).select(agent, null, builtin), saved));
        assertFalse(ConfiguredReadAdapter.matches(routes(Map.of("two", profile(true, "a"))).select(agent, null, builtin), saved));
        assertFalse(ConfiguredReadAdapter.matches(first, Map.of("engine", first.interactiveEngine())));
    }

    @Test void refusesAmbiguousDefaultsUnknownProvidersWildcardGrantsOrInvalidLimits() {
        var a = profile(true, "a");
        assertThrows(IllegalArgumentException.class, () -> routes(Map.of("a", a, "b", a)));
        assertThrows(IllegalArgumentException.class, () -> routes(Map.of("a", new PlannerSettings.Profile(
                "absent", "x", a.agents(), false, Map.of(), a.limits()))));
        assertThrows(IllegalArgumentException.class, () -> routes(Map.of("a", new PlannerSettings.Profile(
                "custom", "x", List.of("*/assistant"), false, Map.of(), a.limits()))));
        assertThrows(IllegalArgumentException.class, () -> new PlannerSettings.Limits(0, 1, 1, 1, 1, 1, 1));
    }
}
