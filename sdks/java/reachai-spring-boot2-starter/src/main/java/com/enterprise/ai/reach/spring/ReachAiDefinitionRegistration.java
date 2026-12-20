package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;

/** Pending immutable Bean definitions retry independently after project connectivity recovers. */
final class ReachAiDefinitionRegistration {
    private static final Logger log = LoggerFactory.getLogger(ReachAiDefinitionRegistration.class);
    private final ReachAiRegistryProperties properties;
    private final ReachAiAgentGraphClient client;
    private final ObjectMapper json = new ObjectMapper();
    private final List<Pending> pending = new ArrayList<Pending>(2);

    ReachAiDefinitionRegistration(ReachAiRegistryProperties properties, ReachAiAgentGraphClient client) {
        this.properties = properties;
        this.client = client;
    }

    synchronized void start(List<ReachAgentGraph> workflows, List<ReachAgent> agents, ReachAiRegistryClient registry) {
        if (properties.getCapability().isScanBeans() && properties.getCapability().isSyncOnStartup()) {
            pending.add(new Pending("Capability", () -> registry.scanAndSyncCapabilities().getRegistryResponse()));
        }
        if (properties.getAgentGraph().isSyncOnStartup() && !workflows.isEmpty()) {
            pending.add(new Pending("Workflow", () -> client.sync(workflows)));
        }
        if (properties.getAgent().isSyncOnStartup() && !agents.isEmpty()) {
            HashSet<String> seen = new HashSet<String>();
            HashSet<String> duplicates = new HashSet<String>();
            for (ReachAgent agent : agents) {
                if (!seen.add(agent.getCode())) duplicates.add(agent.getCode());
            }
            for (String code : duplicates) log.error("[ReachAI Registry] duplicate Agent code {}; correct the Bean declarations", code);
            for (ReachAgent agent : agents) {
                if (!duplicates.contains(agent.getCode())) {
                    pending.add(new Pending("Agent " + agent.getCode(), () -> client.syncAgents(Collections.singletonList(agent))));
                }
            }
        }
        if (registry.registrationConfirmed()) afterHeartbeat();
    }

    synchronized void afterHeartbeat() {
        for (Iterator<Pending> jobs = pending.iterator(); jobs.hasNext();) {
            Pending job = jobs.next();
            if (job.heartbeatsToSkip > 0) {
                job.heartbeatsToSkip--;
                continue;
            }
            try {
                String receipt = job.send.get();
                jobs.remove();
                reportStaleDefinitions(receipt);
                log.info("[ReachAI Registry] {} definitions registered for project={}", job.kind, properties.getProject().getCode());
            } catch (RuntimeException failure) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                boolean retry = cause instanceof IOException;
                int maxDelay = 16;
                String diagnostic = cause.getClass().getSimpleName();
                if (cause instanceof ReachAiRegistryHttpException) {
                    ReachAiRegistryHttpException response = (ReachAiRegistryHttpException) cause;
                    int status = response.getStatus();
                    retry = status == 408 || status == 429 || status >= 500 || response.canRetryResourceGrant();
                    if (response.canRetryResourceGrant()) maxDelay = 2;
                    diagnostic = cause.getMessage();
                }
                if (retry) {
                    job.heartbeatsToSkip = Math.min(maxDelay, job.nextDelay) - 1;
                    job.nextDelay = Math.min(maxDelay, job.nextDelay * 2);
                    log.warn("[ReachAI Registry] retry {} registration after {} successful heartbeat(s), project={}, error={}",
                            job.kind, job.heartbeatsToSkip + 1, properties.getProject().getCode(), diagnostic);
                } else {
                    jobs.remove();
                    log.error("[ReachAI Registry] {} registration rejected; check the declaration and project access, project={}, error={}",
                            job.kind, properties.getProject().getCode(), diagnostic);
                }
            }
        }
    }

    private void reportStaleDefinitions(String receipt) {
        if (receipt == null || receipt.isEmpty()) return;
        try {
            JsonNode result = json.readTree(receipt);
            if (result == null) return;
            for (JsonNode item : result.path("items")) {
                String code = item.path("code").asText("");
                String status = item.path("status").asText();
                if (("STALE".equals(status) || "SUPERSEDED".equals(status)) && code.matches("[a-z0-9][a-z0-9_-]{0,95}")) {
                    log.warn("[ReachAI Registry] skipped older Agent declaration project={} code={} newerRevision={}",
                            properties.getProject().getCode(), code, item.path("revision").asLong());
                }
            }
        } catch (IOException invalidReceipt) {
            log.warn("[ReachAI Registry] definition receipt could not be read for project={}", properties.getProject().getCode());
        }
    }

    private static final class Pending {
        final String kind;
        final Supplier<String> send;
        int heartbeatsToSkip;
        int nextDelay = 1;

        Pending(String kind, Supplier<String> send) { this.kind = kind; this.send = send; }
    }
}
