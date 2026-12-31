package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Only new methods from one synchronization can share a human decision. */
final class CapabilityAdditionReview {
    private record Scope(Long connection, String project, long snapshot, String sync) {}
    private Scope scope;
    private final Set<Long> items = new HashSet<>();

    void include(ApprovalView request, Map<?, ?> args) {
        if (!PlatformAiApprovalService.CAPABILITY_CHANGE_REVIEW.equals(request.action())
                || !Integer.valueOf(1).equals(args.get("contractVersion"))
                || !"APPLY".equals(args.get("action"))
                || !(args.get("projectCode") instanceof String project) || project.isBlank()
                || !(args.get("diffItemId") instanceof Number item) || item.longValue() <= 0
                || !("CAPABILITY_CHANGE:" + project + ":" + item).equals(request.subject())
                || !(args.get("change") instanceof Map<?, ?> change) || !item.equals(change.get("id"))
                || !project.equals(change.get("projectCode")) || !"ADDED".equals(change.get("changeType"))
                || !"PENDING".equals(change.get("reviewStatus"))
                || !(change.get("qualifiedName") instanceof String name) || name.isBlank()
                || !(change.get("snapshotId") instanceof Number snapshot) || snapshot.longValue() <= 0
                || !(change.get("syncId") instanceof String sync) || sync.isBlank()
                || !items.add(item.longValue())) throw conflict();
        var current = new Scope(request.connectionId(), project, snapshot.longValue(), sync);
        if (scope != null && !scope.equals(current)) throw conflict();
        scope = current;
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "只可集中处理同一连接、同一项目、同次同步的新增能力接纳申请");
    }
}
