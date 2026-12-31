package com.enterprise.ai.model.instance;

import lombok.Builder;
import lombok.Data;

import java.util.Map;

@Data
@Builder(toBuilder = true)
public class ModelInstanceRuntime {
    private com.enterprise.ai.model.service.ModelMeter.Call call;
    private String revision;
    private String id;
    private String projectCode;
    private java.util.Set<String> capabilities;
    private java.util.Set<String> failedChecks;
    private String name;
    private String provider;
    private String modelType;
    private String modelName;
    private String protocol;
    /** 明文连接配置，仅供运行时内部使用 */
    private Map<String, Object> connectionConfig;
    private Map<String, Object> defaultOptions;
}
