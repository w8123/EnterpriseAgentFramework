package com.enterprise.ai.common.agent;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Exact-byte signed Control to Runtime calls. Only transport the verified employee in the signed headers. */
public final class BusinessWriteContract {
    private BusinessWriteContract() {}

    public static final String SOURCE = "BUSINESS_APPLICATION_WRITE";
    public static final String CHECK = "/internal/runtime/business-writes/preflight";
    public static final String EXECUTE = "/internal/runtime/business-writes/execute";
    public static final String MARKET_SOURCE = "BUSINESS_WRITE_MARKET_CONDITION";
    public static final String MARKET_PIN = "/internal/runtime/business-writes/market-pin";
    public static final String MARKET_READ = "/internal/runtime/business-writes/market-read";
    public static final String MARKET_REVIEW = "binding-review";

    /** Fixed connections only. No request arguments, project data or configurable destination. */
    public record MarketCondition(String agentId, String agentVersion, long connectionId,
                                  String resultPath, String expectedVersion) {
        public MarketCondition {
            if (agentId == null || !agentId.matches("[A-Za-z0-9_-]{1,64}")
                    || agentVersion == null || !agentVersion.matches("[1-9][0-9]{0,18}")
                    || Long.parseLong(agentVersion) <= 0 || connectionId <= 0 || resultPath == null
                    || resultPath.length() > 160
                    || !resultPath.matches("[A-Za-z][A-Za-z0-9_]{0,63}(\\.[A-Za-z][A-Za-z0-9_]{0,63}){0,4}")
                    || expectedVersion != null && !expectedVersion.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("市场条件无效");
        }
    }
    public record MarketEvidence(String version, java.math.BigDecimal value) {
        public MarketEvidence {
            if (version == null || !version.matches("[0-9a-f]{64}")
                    || value != null && (value.precision() > 38 || value.scale() < -18 || value.scale() > 18))
                throw new IllegalArgumentException("市场条件结果无效");
        }
    }

    public static String traceId(String executionId) {
        return InternalServiceHmac.bodySha256Hex(("business-write:" + executionId).getBytes(StandardCharsets.UTF_8));
    }

    public record Command(long projectId, String projectCode, String sourceKind, String sourceRef,
                          String name, String contractHash, List<String> roles, Map<String, Object> arguments,
                          String agentId, String agentVersion, String executionId, String runtimeVersion) {
        public Command dispatch(String executionId, String runtimeVersion) {
            return new Command(projectId, projectCode, sourceKind, sourceRef, name, contractHash,
                    roles, arguments, agentId, agentVersion, executionId, runtimeVersion);
        }
    }

    public record Reply(String status, String code, String runtimeVersion, String runId, String traceId) {}
}
