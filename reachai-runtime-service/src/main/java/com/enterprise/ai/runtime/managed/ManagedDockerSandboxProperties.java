package com.enterprise.ai.runtime.managed;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Docker sandbox backend settings for lightweight private deployments
 * ({@code reachai.runtime.managed-executor.sandbox-backend=docker}).
 */
@Data
@Component
@ConfigurationProperties(prefix = "reachai.runtime.managed-executor.docker")
public class ManagedDockerSandboxProperties {

    /**
     * Docker Engine API endpoint: either {@code unix:///var/run/docker.sock}
     * or a restricted Docker Socket Proxy URL ({@code http://docker-proxy:2375}).
     */
    private String apiEndpoint = "unix:///var/run/docker.sock";

    /** Docker API version prefix. */
    private String apiVersion = "v1.43";

    /** Worker container image executing Codex or OpenCode inside the isolated container. */
    private String workerImage = "";

    /** Dedicated isolated Docker bridge network; {@code host} is strictly forbidden. */
    private String isolatedNetwork = "reachai-sandbox-net";

    /** Base URL that the sandboxed worker container uses to call back into ReachAI Runtime. */
    private String runtimeBaseUrl = "";

    /** Optional controlled Model Relay / Model Gateway base URL injected for OpenCode / Codex. */
    private String modelRelayBaseUrl = "";

    /** Allow HTTP loopback/internal runtimeBaseUrl in single-host Docker Compose private deployments. */
    private boolean allowPlaintextInternalUrl = false;

    /** CPU quota per sandbox container (in cores, e.g. 1.0 = 1 vCPU). */
    private double cpus = 1.0D;

    /** Hard memory limit per sandbox container in MiB. */
    private int memoryMb = 2048;

    /** Maximum process/thread count inside the container to prevent fork bombs. */
    private int pidsLimit = 256;

    /** Ephemeral /workspace tmpfs ceiling in MiB. */
    private int workspaceTmpfsMb = 2048;
}
