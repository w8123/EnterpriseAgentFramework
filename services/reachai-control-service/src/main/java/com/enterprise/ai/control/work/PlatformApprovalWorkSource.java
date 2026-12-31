package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAiApprovalService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.List;

@Component
@RequiredArgsConstructor
public class PlatformApprovalWorkSource implements PersonalWorkSource {
    private final PlatformAiApprovalService approvals;

    public String name() { return "platform"; }

    private static String summary(PlatformAiApprovalService.ApprovalView a) {
        String action = switch (a.action()) {
            case "REGISTRY_ENROLLMENT" -> "首次注册授权";
            case "AGENT_PUBLISH", "AGENT_WORKFLOW_PUBLISH" -> "发布智能体";
            case "WORKFLOW_PUBLISH" -> "发布工作流";
            case "WORKFLOW_ROLLBACK" -> "回滚工作流";
            case "WORKFLOW_CREDENTIAL_CHANGE" -> "变更工作流凭据";
            case "WORKFLOW_EXTERNAL_API_KEY_REVOKE" -> "吊销工作流密钥";
            case "KNOWLEDGE_SETTINGS_WRITE" -> "修改知识库设置";
            case "KNOWLEDGE_IMPORT_COMMIT" -> "确认入库";
            case "KNOWLEDGE_IMPORT_CANCEL" -> "取消入库";
            case "KNOWLEDGE_CHUNK_CHANGE" -> "修改知识切片";
            case "KNOWLEDGE_DELETE" -> "删除知识库或文件";
            case "SKILL_VERSION_GOVERNANCE" -> "管理技能版本";
            case "TOOL_ACL_CHANGE" -> "修改调用权限";
            case "BUSINESS_SYSTEM_CHANGE" -> "修改业务系统";
            case "MODEL_INSTANCE_CHANGE" -> "修改模型实例";
            case "MODEL_PROVIDER_ACCOUNT_CHANGE" -> "修改提供商账号";
            case "MCP_PUBLICATION_CHANGE" -> "变更 MCP 发布";
            case "AUTOMATION_CHANGE" -> "修改自动化任务";
            case "RUN_REPLAY" -> "重放运行";
            case "ACCOUNT_CHANGE" -> "修改账号或角色";
            case "BUSINESS_INDEX_CHANGE" -> "变更业务数据索引";
            case "AGENT_LIFECYCLE_CHANGE" -> "管理智能体";
            case "HTTP_API_CONNECTION_CHANGE" -> "修改 API 连接";
            case "IDENTITY_MAPPING_CHANGE", "BUSINESS_USER_CHANGE" -> "变更人员身份";
            case "CAPABILITY_CHANGE_REVIEW" -> "审核业务能力变更";
            case "EMBED_CHANGE" -> "修改嵌入配置";
            case "MEMORY_ERASURE_REQUEST" -> "跨域记忆删除";
            case "PAGE_ASSISTANT_SYNC", "PAGE_COPILOT_PROVISION", "PAGE_WORKFLOW_DELIVERY" -> "变更页面助手";
            case "PROMPT_REGISTRY_CHANGE" -> "变更提示词";
            case "ACTIVITY_INSIGHT_GENERATE" -> "生成使用洞察";
            default -> "业务写入";
        };
        String target = a.subject().replaceFirst("^[A-Z_]+:", "");
        return action + " · " + ("NEW".equals(target) ? "新建" : target);
    }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        return approvals.workQueue(actor).stream().map(a -> {
            String label = switch (a.status()) {
                case "PENDING" -> "待我审核";
                case "APPROVED" -> "已批准，等原连接执行";
                case "EXECUTING" -> "执行中";
                case "REJECTED" -> "已驳回";
                case "EXPIRED" -> "已过期";
                case "SUCCEEDED" -> "执行成功";
                case "FAILED" -> "执行失败";
                default -> "执行结果待核对";
            };
            String state = switch (a.status()) {
                case "PENDING" -> "todo";
                case "APPROVED", "EXECUTING", "UNKNOWN" -> "follow";
                default -> "done";
            };
            var time = a.completedAt() != null ? a.completedAt() : "EXPIRED".equals(a.status()) && a.expiresAt() != null
                    && a.expiresAt().isBefore(java.time.LocalDateTime.now()) ? a.expiresAt()
                    : a.decidedAt() != null ? a.decidedAt() : a.createdAt();
            return new PersonalWorkItem(name(), a.id(), a.frozenProjectCode(), summary(a), "我的平台 AI · 连接 #" + a.connectionId(),
                    state, label, "done".equals(state) || "UNKNOWN".equals(a.status()), a.status(),
                    time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), null, null)
                    .withException("FAILED".equals(a.status()) || "UNKNOWN".equals(a.status()) || "EXPIRED".equals(a.status()));
        }).toList();
    }
}
