package com.enterprise.ai.agent.graph;

import java.util.Map;
import java.util.Set;

/** An editor's exact choice. Only the publisher can issue the INTERNAL_READ reference. */
public record BusinessReadBinding(long projectId, String projectCode, String key, String version) {
    public static final String FIELD = "businessBinding";
    public static final String TYPE = "INTERNAL_READ";

    public static boolean present(GraphSpec.Node node) {
        return node != null && ((node.getConfig() != null && node.getConfig().containsKey(FIELD))
                || node.getRef() != null && TYPE.equals(node.getRef().getAssetType()));
    }

    public String reference() { return "internal-read:" + projectCode + ":" + key; }

    public static BusinessReadBinding read(GraphSpec.Node node) {
        var config = node.getConfig();
        if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType())) || config == null
                || !Set.of(FIELD, "inputMapping", "outputAlias").containsAll(config.keySet())
                || config.containsKey("outputAlias")
                    && (!(config.get("outputAlias") instanceof String alias) || alias.isBlank() || !alias.equals(alias.trim()))
                || !(config.get("inputMapping") instanceof Map<?,?> args) || args.size() > 64
                || !(config.get(FIELD) instanceof Map<?,?> map)
                || !map.keySet().equals(Set.of("projectId", "projectCode", "key", "version"))
                || !(map.get("projectId") instanceof Integer || map.get("projectId") instanceof Long)
                || ((Number)map.get("projectId")).longValue() <= 0
                || !(map.get("projectCode") instanceof String code) || !code.matches("[a-zA-Z0-9_.-]{1,96}")
                || !(map.get("key") instanceof String key) || !key.matches("(CAPABILITY|HTTP_API):\\S{1,255}")
                || !(map.get("version") instanceof String version) || !version.matches("[0-9a-f]{64}")) throw invalid();
        var selected = new BusinessReadBinding(((Number)map.get("projectId")).longValue(), code, key, version);
        var ref = node.getRef();
        if (ref == null || !"TOOL".equals(ref.getKind()) || !code.equals(ref.getProjectCode())
                || !selected.reference().equals(ref.getQualifiedName())
                || ref.getName() != null && !selected.reference().equals(ref.getName())
                || ref.getAssetType() != null && !TYPE.equals(ref.getAssetType())
                || ref.getContractHash() != null && !version.equals(ref.getContractHash())
                || ref.getDefinitionId() != null || ref.getAssetId() != null || ref.getAcceptedRevisionId() != null
                || ref.getBusinessContractHash() != null || ref.getBindingHash() != null || ref.getExecutionRevision() != null)
            throw invalid();
        return selected;
    }

    public static BusinessReadBinding published(GraphSpec.Node node) {
        var selected = read(node);
        if (!TYPE.equals(node.getRef().getAssetType()) || !selected.version().equals(node.getRef().getContractHash())) throw invalid();
        return selected;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请重新选择业务系统、只读操作和版本，不能混用项目凭据或其他来源");
    }
}
