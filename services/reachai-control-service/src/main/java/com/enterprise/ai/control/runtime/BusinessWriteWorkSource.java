package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.runtime.BusinessWriteStore.Plan;
import com.enterprise.ai.control.runtime.BusinessWriteStore.State;
import com.enterprise.ai.control.work.PersonalWorkItem;
import com.enterprise.ai.control.work.PersonalWorkSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/** The owner can see their own application progress. Hosted writes still require their original entry. */
@Component
@RequiredArgsConstructor
class BusinessWriteWorkSource implements PersonalWorkSource {
    private final BusinessWriteStore store;
    private final BusinessApplicationDirectory applications;

    public String name() { return "business"; }

    public List<PersonalWorkItem> load(PlatformAuthenticatedSession actor) {
        long user = actor.user().getId();
        long now = System.currentTimeMillis();
        var allowed = new HashMap<String,Boolean>();
        return store.ownerQueue(user).stream().filter(p -> p.owner() == user).map(p -> {
            boolean personal = p.data().entry() == null && !p.terminal()
                    && allowed.computeIfAbsent(p.data().agent(), id -> applications.mayUse(user, new Application("AGENT", id)));
            return item(p, personal, now);
        }).toList();
    }

    private PersonalWorkItem item(Plan p, boolean personal, long now) {
        var steps = p.data().steps();
        var entry = p.data().entry();
        String project = entry != null ? entry.projectCode()
                : steps.stream().map(s -> s.step().projectCode()).distinct().count() == 1 ? steps.get(0).step().projectCode() : null;
        boolean expired = p.state() == State.EXPIRED
                || Set.of(State.DRAFT, State.REVIEW, State.READY).contains(p.state()) && p.data().expiresAt() <= now;
        boolean waitingOwner = expired || p.state() == State.BLOCKED || BusinessWriteService.nextAction(p) != null;
        String status = expired ? "已过期，需重新预检" : switch (p.state()) {
            case DRAFT -> switch (BusinessWriteService.nextAction(p)) {
                case "CONFIRM" -> "待本人确认";
                case "SUBMIT" -> "待提交审批";
                default -> "待本人办理";
            };
            case REVIEW -> "等待目标系统审批";
            case READY -> "待本人继续执行";
            case SENDING -> "派发中";
            case UNKNOWN -> "等待核对回执";
            case EXPIRED -> "已过期，需重新预检";
            case BLOCKED -> "已暂停，需复查";
            case COMPLETED -> "办理完成";
            case CANCELLED -> "已取消后续步骤";
            case DENIED -> "已驳回";
        };
        String description = entry != null ? "回到原应用会话继续办理" : "我的应用办理单";
        if (steps.size() > 1) description += " · 共 " + steps.size() + " 步";
        return new PersonalWorkItem(name(), p.id(), project, steps.get(0).label(), description,
                p.terminal() ? "done" : personal && waitingOwner ? "todo" : "follow", status,
                p.terminal() || expired || Set.of(State.READY, State.BLOCKED, State.UNKNOWN).contains(p.state()),
                p.revision() + (expired ? "-expired" : ""), expired ? p.data().expiresAt() : p.updated(),
                entry == null ? null : entry.sessionId(), null)
                .withException(expired || p.state() == State.UNKNOWN || p.state() == State.BLOCKED);
    }
}
