package com.enterprise.ai.runtime.sandbox;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Deployment-only Runtime properties for sandbox management persistence, pre-configured
 * multi-worker definitions, and read-only status projections of Workflow Python and Office storage.
 */
@Data
@Component
@ConfigurationProperties(prefix = "reachai.runtime.skill-sandbox")
public class SkillSandboxAdminProperties {

    /**
     * Dedicated Runtime directory storing the single-instance atomic sandbox admin config file.
     */
    private String adminDirectory = System.getProperty("user.home", ".") + "/.reachai/runtime-skill-sandbox-admin";

    /**
     * Optional JSON map of pre-configured extra workers for flat environment-file deployments, e.g.
     * {@code {"office":{"url":"http://reachai-sandbox-office:18608","allowedRuntimes":"python"}}}.
     */
    private String workersJson = "";

    /**
     * Deployment-configured workers keyed by worker ID. {@code default} automatically inherits
     * {@link SkillSandboxProperties} when omitted or partially specified.
     */
    private Map<String, ConfiguredWorker> workers = new LinkedHashMap<>();

    private String officeStorage = "local";

    private String workspaceRoot = "";

    @Value("${reachai.workflow.python-sandbox.mode:subprocess}")
    private String workflowPythonMode = "subprocess";

    @Value("${reachai.workflow.python-sandbox.url:}")
    private String workflowPythonUrl = "";

    public String effectiveWorkflowMode() {
        if ("disabled".equalsIgnoreCase(trimmed(workflowPythonMode))) {
            return "disabled";
        }
        if ("http".equalsIgnoreCase(trimmed(workflowPythonMode)) && StringUtils.hasText(workflowPythonUrl)) {
            return "http";
        }
        return "subprocess";
    }

    public String effectiveOfficeStorage() {
        String type = trimmed(officeStorage).toLowerCase(Locale.ROOT);
        if ("s3".equals(type)) {
            return "s3";
        }
        if (("local".equals(type) || type.isEmpty()) && StringUtils.hasText(workspaceRoot)) {
            return "local";
        }
        return "disabled";
    }

    private static String trimmed(String raw) {
        return raw == null ? "" : raw.trim();
    }

    @Data
    public static class ConfiguredWorker {
        private String url = "";
        private String sharedSecret = "";
        private String allowedRuntimes = "";
        private String image = "";
        private String profile = "";
        private String components = "";
        private String cpu = "";
        private String memory = "";
        private Integer maxTimeoutMs;
        private Integer maxOutputBytes;

        public ConfiguredWorker() {
        }

        public ConfiguredWorker(String url, String sharedSecret, String allowedRuntimes) {
            this.url = url;
            this.sharedSecret = sharedSecret;
            this.allowedRuntimes = allowedRuntimes;
        }
    }
}
