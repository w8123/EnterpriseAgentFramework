package com.enterprise.ai.control.identity;

import com.enterprise.ai.control.identity.PlatformAiApprovalService.ApprovalView;
import com.enterprise.ai.control.identity.PlatformAiApprovalService.ReviewedItem;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The card can decide an existing request. It cannot create, claim, execute or search requests. */
@Service
@RequiredArgsConstructor
public class PlatformAiCardService {
    private final PlatformAiReviewSessionService sessions;
    private final PlatformAiApprovalService approvals;
    private final PlatformAiCardPolicy policy;

    public record Preview(String username, List<ApprovalView> items) {}

    @Transactional
    public Preview preview(String token, long connectionId, List<String> ids) {
        var actor = sessions.authenticate(token, connectionId);
        return new Preview(actor.user().getUsername(), read(actor, connectionId, ids));
    }

    @Transactional
    public List<ApprovalView> decide(String token, long connectionId, List<ReviewedItem> selected, boolean approve) {
        var actor = sessions.authenticate(token, connectionId);
        if (selected == null || selected.isEmpty() || selected.size() > 20 || selected.stream().anyMatch(item ->
                item == null || item.expectedDigest() == null || !item.expectedDigest().matches("[a-f0-9]{64}"))) {
            throw invalid();
        }
        var current = read(actor, connectionId, selected.stream().map(ReviewedItem::id).toList());
        if (current.stream().anyMatch(row -> !"PENDING".equals(row.status()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "申请状态已变更，请回读");
        }
        if (selected.size() > 1) return approvals.decideAdditions(actor, selected, approve);
        var item = selected.get(0);
        return List.of(approvals.decide(actor, item.id(), item.expectedDigest(), approve));
    }

    private List<ApprovalView> read(PlatformAuthenticatedSession actor, long connectionId, List<String> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 20 || ids.stream().distinct().count() != ids.size()) throw invalid();
        var group = new CapabilityAdditionReview();
        var result = new ArrayList<ApprovalView>();
        for (String id : ids) {
            try {
                if (id == null || !UUID.fromString(id).toString().equals(id)) throw invalid();
            } catch (IllegalArgumentException e) {
                throw invalid();
            }
            var row = approvals.review(actor, id);
            if (!Long.valueOf(connectionId).equals(row.connectionId())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            if ("PENDING".equals(row.status())) {
                policy.check(row);
                if (ids.size() > 1) group.include(row, (Map<?, ?>) row.arguments());
                result.add(row);
            } else {
                // In particular an already approved request still has a payload, but no decision is required.
                result.add(new ApprovalView(row.id(), row.connectionId(), row.action(), row.subject(), row.invocationId(),
                        row.status(), null, null, row.resultCode(), row.createdAt(), row.expiresAt(), row.decidedAt(), row.completedAt()));
            }
        }
        return result;
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对申请编号与选择");
    }
}
