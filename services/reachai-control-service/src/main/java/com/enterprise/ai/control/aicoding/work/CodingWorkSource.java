package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class CodingWorkSource implements PersonalWorkSource {
    private final AiWorkSourceMapper mapper;

    @Override public String name() { return "coding"; }

    @Override public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        return mapper.tasks(actor.user().getId()).stream()
                .filter(t -> AiWorkProjection.allowed(actor, t.projectCode()))
                .map(t -> project(actor, t)).toList();
    }

    static PersonalWorkItem project(PlatformAuthenticatedSession actor, AiWorkSourceMapper.Task task) {
        String title = switch (task.taskKind()) {
            case "PROJECT_ONBOARDING" -> "项目接入任务";
            case "PAGE_MAP_SCAN" -> "业务页面扫描";
            case "TRACE_WORKFLOW_CANDIDATE" -> "工作流候选方案";
            default -> "AI 编程任务";
        };
        String revision = task.status();
        boolean approval = "WAITING_APPROVAL".equals(task.managedStatus()) && task.interaction() != null;
        AiWorkProjection projection = switch (task.status()) {
            case "WAITING_USER" -> {
                if (approval) {
                    revision += "-" + referenceVersion(task.interaction());
                    yield new AiWorkProjection("核对托管执行请求", "托管执行已暂停，需核对本次请求和有效期。", "todo", "待授权", false);
                }
                if (task.question() != null) {
                    revision += "-" + referenceVersion(task.question());
                    yield new AiWorkProjection("回答 AI 提出的问题", title + "需要你补充信息才能继续。", "todo", "待回答", false);
                }
                yield new AiWorkProjection(title, "执行已暂停，请查看任务详情。", "follow", "等待输入", false);
            }
            case "ACCEPTANCE_READY" -> new AiWorkProjection(title, "任务已进入验收阶段，请核对交付结果与证据。", "todo", "待验收", false);
            case "RESULT_APPLIED" -> new AiWorkProjection(title, "交付结果已应用，请重新核对验收条件。", "todo", "待验证", false);
            case "RESULT_SUBMITTED" -> new AiWorkProjection(title, "执行结果已提交，尚未完成应用与验收。", "follow", "结果已提交", true);
            case "COMPLETED" -> new AiWorkProjection(title, "任务已结束，可查看交付记录。", "done", "已完成", true);
            case "CANCELLED" -> new AiWorkProjection(title, "任务已取消。", "done", "已取消", false);
            case "FAILED" -> new AiWorkProjection(title, "任务未完成，请回到原任务核对原因。", "done", "执行失败", true);
            case "READY" -> new AiWorkProjection(title, "任务已创建，等待 AI 开始处理。", "follow", "待启动", false);
            default -> new AiWorkProjection(title, "可打开任务查看最新进度。", "follow", "执行中", false);
        };
        return projection.item(actor, "coding", task.ref(), task.projectCode(), revision, task.changedAt())
                .withException("FAILED".equals(task.status()));
    }

    private static String referenceVersion(String ref) {
        return java.util.UUID.nameUUIDFromBytes(ref.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }
}
