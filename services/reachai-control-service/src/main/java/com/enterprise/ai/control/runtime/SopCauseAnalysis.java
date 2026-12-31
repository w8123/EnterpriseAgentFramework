package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient.ProjectChatMessage;
import com.enterprise.ai.control.client.model.ControlModelChatClient.ProjectChatRequest;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient.SopSample;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.ResourceAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

/** Opt-in analysis. Only measured counters and fixed hypotheses leave Control.
 * The selected hypothesis is advisory and never feeds the graph builder. */
@Service
@RequiredArgsConstructor
public class SopCauseAnalysis {
    public record Result(String source, String reason, String advice) {}
    private final RuntimeProxyClient runtime;
    private final ControlModelCatalogClient catalog;
    private final ResourceAccessService resources;
    private final ControlModelChatClient chat;
    private final Semaphore slots = new Semaphore(3);

    Result analyze(PlatformAuthenticatedSession actor, String project, String agentId, Long version,
                   String action, List<SopSample> history) {
        long changed = history.stream().filter(SopSample::changed).count();
        long completed = history.stream().filter(s -> s.changed() && "COMPLETED".equals(s.status())).count();
        String facts = "总运行数=" + history.size() + "，采纳该调整=" + changed + "，其中完成=" + completed
                + "，其中失败=" + (changed - completed);
        var fallback = new Result("RULES", facts + "。", "暂未获得可核验的模型归因，请按历史案例核对调整前后的差异。");
        if (version == null || !slots.tryAcquire()) return fallback;
        try {
            var detail = runtime.agentVersion(agentId, version);
            if (detail == null || !detail.getStatusCode().is2xxSuccessful() || !(detail.getBody() instanceof Map<?,?> cfg)
                    || !agentId.equals(cfg.get("agentId")) || !(cfg.get("id") instanceof Number id)
                    || id.longValue() != version || !"ACTIVE".equals(cfg.get("status"))
                    || !(cfg.get("modelInstanceId") instanceof String model) || model.isBlank()) return fallback;
            var response = catalog.get(model);
            if (response == null || !response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                    || !(response.getBody().get("data") instanceof Map<?,?> owner)
                    || !model.equals(owner.get("id"))) return fallback;
            if (owner.get("projectCode") == null ? !resources.allows(actor, "MODEL", model, "USE")
                    : !project.equals(owner.get("projectCode"))) {
                return new Result("RULES", facts + "。", "当前账号无法在此业务系统中使用智能体的模型，已保留统计结果。请核对模型授权。");
            }
            var options = new LinkedHashMap<String,Result>();
            options.put("LIMITED", new Result("MODEL", "现有样本不足以判断调整原因。",
                    "关注更多正常运行和调整记录，暂不依据单次变化改动流程。"));
            if (changed < history.size()) options.put("MIXED", new Result("MODEL",
                    "调整只发生在部分运行中，可能与请求条件或执行模式有关。",
                    "分别核对采纳与未采纳调整的案例，再决定是否设置条件分支。"));
            if (completed < changed) options.put("FAILURE", new Result("MODEL",
                    "部分运行在调整后仍未完成，单靠本次调整可能无法解决问题。",
                    "先查看失败运行的具体节点，检查调整是否影响后续依赖。"));
            if (completed > 0) {
                switch (action) {
                    case "SKIP" -> options.put("OPTIONAL", new Result("MODEL", "该步骤可能只适用于部分请求，跳过后仍有运行完成。",
                            "核对模板的展示条件和下游引用，确认所有调用是否都不再需要它。"));
                    case "ADJUST" -> options.put("DEFAULTS", new Result("MODEL", "默认参数可能与部分用户的实际请求不一致。",
                            "对照成功运行的参数分布，同时检查沿用原默认值的请求。"));
                    case "ADVANCE" -> options.put("ORDER", new Result("MODEL", "当前步骤顺序可能包含不必要的等待。",
                            "先比对依赖和耗时，再在 Studio 验证提前执行的结果。"));
                    case "READ" -> options.put("CONTEXT", new Result("MODEL", "原流程提供的查询条件或上下文可能不完整。",
                            "核对补充查询的用途和范围，保留原有身份与调用权限。"));
                    default -> options.put("RECOVERY", new Result("MODEL", "异常或补偿路径可能只在特定输入下触发。",
                            "检查相关节点的失败条件和结果完整性，单独验证恢复路径。"));
                }
            }
            StringBuilder prompt = new StringBuilder(facts);
            options.forEach((code, option) -> prompt.append('\n').append(code).append(' ').append(option.reason()));
            var answer = chat.chatForProject(new ProjectChatRequest(project, model, List.of(
                    ProjectChatMessage.of("system", "你是流程分析员。根据统计证据选择最值得优先核对的原因。"
                            + "样本少或证据互相矛盾时选 LIMITED。仅输出一个给定的大写英文代码，不要解释。"),
                    ProjectChatMessage.of("user", prompt.toString())), null, null, 256, Map.of()));
            if (answer == null || answer.getCode() != 200 || answer.getData() == null) return fallback;
            var result = answer.getData();
            if (result.content() == null || result.content().length() > 64
                    || result.toolCalls() != null && !result.toolCalls().isEmpty()
                    || result.finishReason() != null && !"stop".equalsIgnoreCase(result.finishReason())) return fallback;
            return options.getOrDefault(result.content().strip(), fallback);
        } catch (RuntimeException unavailable) {
            return fallback;
        } finally {
            slots.release();
        }
    }
}
