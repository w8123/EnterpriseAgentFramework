package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.planner.DecisionProvider;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.provider.ClaudeCodeProvider;
import com.enterprise.ai.runtime.planner.provider.CodexReadPlannerProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Explicit opt-in only. Sends two synthetic questions. No business executor, DB, live tools or platform credentials. */
class DecisionCliSmokeTest {
    @Test
    @EnabledIfSystemProperty(named = "reachai.codex.decision.smoke", matches = "true")
    void codex() {
        exercise(new CodexReadPlannerProvider(new ObjectMapper()), Map.of(
                "executable", System.getProperty("reachai.codex.executable"),
                "home", System.getProperty("reachai.codex.home"),
                "model", System.getProperty("reachai.codex.model", ""),
                "transport", System.getProperty("reachai.codex.transport", "app-server"),
                "allow-unknown-config", System.getProperty("reachai.codex.allowUnknownConfig", "false")));
    }

    @Test
    @EnabledIfSystemProperty(named = "reachai.claude.decision.smoke", matches = "true")
    void claudeCode() {
        exercise(new ClaudeCodeProvider(new ObjectMapper()), Map.of(
                "executable", System.getProperty("reachai.claude.executable"),
                "model", System.getProperty("reachai.claude.model", "")));
    }

    private void exercise(DecisionProvider provider, Map<String,String> options) {
        var profile = new DecisionSettings.Profile(provider.type(), "Smoke", List.of("demo/assistant"),
                options, PlannerSettings.Limits.defaults());
        var engines = new DecisionEngines(List.of(provider), new DecisionSettings(Map.of("test", profile)),
                new PlannerSettings(Map.of()));
        var timeout = Duration.ofSeconds(90);
        var token = RuntimeAgentExecutionCancellation.NOOP;
        try (var session = engines.open("test", "demo", "assistant", "unused", "smoke")) {
            var first = session.decide(Map.of("question", "请查询工单 T-17 的当前状态",
                    "instructions", "Use lookup with the ticket ID in arguments.ticketId. Leave answer empty."),
                    List.of("lookup"), timeout, token);
            assertTrue("lookup".equals(first.action()) && Map.of("ticketId", "T-17").equals(first.arguments()));
            var second = session.decide(Map.of("question", "请查询工单 T-17 的当前状态",
                    "observation", "工单 T-17 已关闭", "instructions", "Reply in Chinese with the current status."),
                    List.of("answer"), timeout, token);
            assertTrue("answer".equals(second.action()) && second.answer().contains("关闭"));
            var usage = session.usage();
            assertEquals(2L, usage.get("requests"));
            assertEquals(0L, usage.get("unreported"));
            assertTrue((long) usage.get("processStarts") > 0);
        }
    }
}
