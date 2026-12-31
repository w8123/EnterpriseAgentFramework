package com.enterprise.ai.control.aicoding.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class RetrofitWorkSource implements PersonalWorkSource {
    private final AiWorkSourceMapper mapper;

    @Override public String name() { return "retrofit"; }

    @Override public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        return mapper.retrofits(actor.user().getId()).stream()
                .filter(r -> AiWorkProjection.allowed(actor, r.projectCode()))
                .map(r -> {
                    boolean planned = "PLANNED".equals(r.stage());
                    // Delivery status comes from live capability and publication checks on the source page.
                    return new AiWorkProjection(planned ? "已收到改造方案" : "已收到改造结果",
                            planned ? "请查看评估范围与改造建议。" : "AI 已回传实施记录，查看同步、接纳和开放情况。",
                            "done", "已汇报", true).item(actor, "retrofit", r.ref(), r.projectCode(),
                            Integer.toString(r.version()), r.changedAt());
                }).toList();
    }
}
