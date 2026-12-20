package com.enterprise.ai.runtime.sandbox;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Pluggable SPI for executing reviewed Agent Skill scripts inside an isolated sandbox backend
 * (built-in zero-privilege Sidecar or Alibaba OpenSandbox).
 */
public interface SkillSandboxExecutor {

    String backendName();

    boolean available();

    static boolean supportsOfficeWorkspace(String backend) {
        return "SIDECAR".equals(backend) || "OPENSANDBOX".equals(backend);
    }

    ExecutionResult execute(ExecutionRequest request);

    default ExecutionResult executeCode(ExecutionRequest request, String program) {
        throw SandboxAdminException.unavailable("当前执行器不支持独立代码沙箱");
    }

    record ManifestFileSpec(String path, long size, String sha256) {
    }

    record WorkspaceFile(String name, String contentBase64, String sha256) {

        @Override
        public String toString() {
            int encodedLength = contentBase64 == null ? 0 : contentBase64.length();
            return "WorkspaceFile[name=" + name
                    + ", contentBase64=<redacted:" + encodedLength + " chars>"
                    + ", sha256=" + sha256 + "]";
        }
    }

    record WorkspaceInput(List<WorkspaceFile> inputs, List<WorkspaceFile> work) {

        public WorkspaceInput {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            work = work == null ? List.of() : List.copyOf(work);
        }
    }

    record WorkspaceOutput(List<WorkspaceFile> outputs, List<WorkspaceFile> work) {

        public WorkspaceOutput {
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
            work = work == null ? List.of() : List.copyOf(work);
        }
    }

    record ExecutionRequest(
            String skillIdentity,
            String packageSha256,
            String contentTreeSha256,
            Path materializedSkillRoot,
            List<ManifestFileSpec> manifestFiles,
            String scriptPath,
            String runtime,
            List<String> args,
            String stdin,
            Map<String, String> env,
            int timeoutMs,
            int maxOutputBytes,
            WorkspaceInput workspace,
            String imageOverride) {

        public ExecutionRequest {
            manifestFiles = manifestFiles == null ? List.of() : List.copyOf(manifestFiles);
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
            imageOverride = imageOverride == null ? "" : imageOverride.trim();
        }

        public ExecutionRequest(
                String skillIdentity,
                String packageSha256,
                String contentTreeSha256,
                Path materializedSkillRoot,
                List<ManifestFileSpec> manifestFiles,
                String scriptPath,
                String runtime,
                List<String> args,
                String stdin,
                Map<String, String> env,
                int timeoutMs,
                int maxOutputBytes,
                WorkspaceInput workspace) {
            this(
                    skillIdentity,
                    packageSha256,
                    contentTreeSha256,
                    materializedSkillRoot,
                    manifestFiles,
                    scriptPath,
                    runtime,
                    args,
                    stdin,
                    env,
                    timeoutMs,
                    maxOutputBytes,
                    workspace,
                    "");
        }

        public ExecutionRequest(
                String skillIdentity,
                String packageSha256,
                String contentTreeSha256,
                Path materializedSkillRoot,
                List<ManifestFileSpec> manifestFiles,
                String scriptPath,
                String runtime,
                List<String> args,
                String stdin,
                Map<String, String> env,
                int timeoutMs,
                int maxOutputBytes) {
            this(
                    skillIdentity,
                    packageSha256,
                    contentTreeSha256,
                    materializedSkillRoot,
                    manifestFiles,
                    scriptPath,
                    runtime,
                    args,
                    stdin,
                    env,
                    timeoutMs,
                    maxOutputBytes,
                    null,
                    "");
        }
    }

    record ExecutionResult(
            boolean ok,
            String backend,
            String runtime,
            String scriptPath,
            Integer exitCode,
            boolean timedOut,
            long durationMs,
            String stdout,
            String stderr,
            boolean stdoutTruncated,
            boolean stderrTruncated,
            String errorCode,
            String errorMessage,
            WorkspaceOutput workspace) {

        public ExecutionResult(
                boolean ok,
                String backend,
                String runtime,
                String scriptPath,
                Integer exitCode,
                boolean timedOut,
                long durationMs,
                String stdout,
                String stderr,
                boolean stdoutTruncated,
                boolean stderrTruncated,
                String errorCode,
                String errorMessage) {
            this(
                    ok,
                    backend,
                    runtime,
                    scriptPath,
                    exitCode,
                    timedOut,
                    durationMs,
                    stdout,
                    stderr,
                    stdoutTruncated,
                    stderrTruncated,
                    errorCode,
                    errorMessage,
                    null);
        }

        public static ExecutionResult failure(String backend,
                                              String runtime,
                                              String scriptPath,
                                              String errorCode,
                                              String errorMessage,
                                              long durationMs) {
            return new ExecutionResult(
                    false,
                    backend,
                    runtime,
                    scriptPath,
                    null,
                    false,
                    Math.max(0L, durationMs),
                    "",
                    "",
                    false,
                    false,
                    errorCode,
                    errorMessage,
                    null);
        }
    }
}
