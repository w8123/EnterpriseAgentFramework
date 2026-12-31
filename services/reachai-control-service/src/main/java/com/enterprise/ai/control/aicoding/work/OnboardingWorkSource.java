package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class OnboardingWorkSource implements PersonalWorkSource {
    private final AiWorkSourceMapper mapper;

    @Override public String name() { return "onboarding"; }

    @Override public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        LocalDateTime now = LocalDateTime.now();
        return mapper.batches(actor.user().getId()).stream()
                .filter(b -> AiWorkProjection.allowed(actor, b.projectCode()))
                .map(b -> project(actor, b, now)).toList();
    }

    static PersonalWorkItem project(PlatformAuthenticatedSession actor, AiWorkSourceMapper.Batch b, LocalDateTime now) {
        String phase = b.phase();
        boolean disconnected = b.heartbeat() != null && !b.heartbeat().plusMinutes(5).isAfter(now)
                && Set.of("CONNECTING", "RETROFITTING", "HALFWAY").contains(phase);
        String title = b.batchRound() > 0 ? "业务资源增量接入 · 第 " + b.batchRound() + " 批" : "业务资源首次接入";
        AiWorkProjection p = switch (disconnected ? "OFFLINE" : phase) {
            case "OFFLINE" -> new AiWorkProjection(title, "超过 5 分钟没有收到进度，请检查连接或从断点接续。", "follow", "连接中断", true);
            case "SELECTING_MODULES" -> new AiWorkProjection("选择本次接入模块", "扫描已完成，请核对本次要接入的范围。", "todo", "待选择", false);
            case "AWAITING_RISK_CONFIRM" -> new AiWorkProjection("核对敏感写操作", "请决定跳过接口，或保留并要求审批。", "todo", "待决定", false);
            case "READY_TO_OPEN" -> new AiWorkProjection("核对接入模块的开放范围", "请核对员工 MCP 发布范围与提交规则。尚未确认本次开放。", "todo", "待确认开放", false);
            case "OPENED" -> new AiWorkProjection(title, "本批次已确认开放。员工权限和页面助手授权需单独核对。", "done", "已开放", true);
            case "HALFWAY" -> new AiWorkProjection(title, "本批至少一半模块已完成改造，还需核对接入自检。", "follow", "改造过半", true);
            case "RETROFITTING" -> new AiWorkProjection(title, "正在按已选模块接入页面操作和业务接口。", "follow", "自动接入中", false);
            default -> new AiWorkProjection(title, "正在核对已有资源并识别业务模块。", "follow", "盘点中", false);
        };
        return p.item(actor, "onboarding", b.ref(), b.projectCode(),
                phase + "-" + b.version() + (disconnected ? "-offline" : ""),
                disconnected ? b.heartbeat().plusMinutes(5) : b.changedAt()).withProgress(b.completedModules(), b.selectedModules()).withException(disconnected);
    }
}
