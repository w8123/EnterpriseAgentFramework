package com.enterprise.ai.runtime.execution.kernel;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Binds Spring configuration properties into {@link RuntimePythonCodeSandbox}. */
@Component
public class RuntimePythonCodeSandboxConfigBinder {

    @Value("${reachai.workflow.python-sandbox.mode:subprocess}")
    private String mode;

    @Value("${reachai.workflow.python-sandbox.executable:}")
    private String executable;

    @Value("${reachai.workflow.python-sandbox.url:}")
    private String httpUrl;

    @Value("${reachai.workflow.python-sandbox.max-concurrency:8}")
    private int maxConcurrency = RuntimePythonCodeSandbox.DEFAULT_MAX_CONCURRENCY;

    @Value("${reachai.workflow.python-sandbox.secret:${reachai.runtime.skill-sandbox.shared-secret:}}")
    private String secret;

    @PostConstruct
    void bind() {
        RuntimePythonCodeSandbox.configure(
                new RuntimePythonCodeSandbox.Config(mode, executable, httpUrl, maxConcurrency, secret));
    }
}
