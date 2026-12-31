package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Item;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.ReleaseSummary;
import com.enterprise.ai.control.businessresources.InternalToolReleaseService.Operation;
import com.enterprise.ai.control.businessresources.InternalToolReleaseService.View;
import com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.ReviewedPage;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.Status;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.Verification;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves supply-side resource readiness into three actionable stages (PENDING -> CLOSED -> OPEN),
 * keeping irreversible writes separated as RESTRICTED and completely decoupled from consumer Agents.
 */
@Service
@RequiredArgsConstructor
public class BusinessResourceGovernance {
    public static final String STAGE_PENDING = "PENDING";
    public static final String STAGE_CLOSED = "CLOSED";
    public static final String STAGE_OPEN = "OPEN";
    public static final String STAGE_RESTRICTED = "RESTRICTED";
    public static final Set<String> STAGES = Set.of(STAGE_PENDING, STAGE_CLOSED, STAGE_OPEN, STAGE_RESTRICTED);

    private static final Set<String> KNOWN_RISKS = Set.of("READ", "WRITE", "IRREVERSIBLE");

    private final InternalToolReleaseService releases;
    private final PageCatalogApplicationService pageCatalog;
    private final PageReviewStatusPort pageReviews;

    public Directory enrich(Directory directory) {
        if (directory == null) return null;
        View release = currentRelease(directory);
        Map<String, Operation> operations = indexOperations(release);
        Map<Long, ReviewedPage> pages = loadReviewedPages(directory);

        List<Item> enriched = new ArrayList<>(directory.resources().size());
        for (Item item : directory.resources()) {
            enriched.add("PAGE".equals(item.subjectType())
                    ? classifyPage(item, pages.get(item.subjectId()), release)
                    : classifyCapability(item, operations, release));
        }
        ReleaseSummary summary = new ReleaseSummary(
                release.revision(),
                release.enabled(),
                release.allowProject(),
                release.pagesEnabled());
        return directory.withGovernance(summary, enriched);
    }

    private View currentRelease(Directory directory) {
        View view = releases.get(directory.projectCode());
        if (view != null) return view;
        return new View(directory.projectId(), directory.projectCode(), 0, false, false, true,
                List.of(), false, List.of(), List.of());
    }

    private static Map<String, Operation> indexOperations(View release) {
        if (release.operations() == null || release.operations().isEmpty()) return Map.of();
        Map<String, Operation> index = new HashMap<>(release.operations().size());
        for (Operation op : release.operations()) {
            if (op != null && op.sourceKind() != null && op.sourceRef() != null) {
                index.put(op.sourceKind() + ":" + op.sourceRef(), op);
            }
        }
        return index;
    }

    private Map<Long, ReviewedPage> loadReviewedPages(Directory directory) {
        boolean hasPages = directory.resources().stream().anyMatch(item -> "PAGE".equals(item.subjectType()));
        if (!hasPages) return Map.of();
        List<PageView> raw = pageCatalog.listPages(directory.projectCode(), false);
        if (raw == null || raw.isEmpty()) return Map.of();
        List<ReviewedPage> reviewed = pageReviews.withReviewStatuses(directory.projectCode(), raw);
        if (reviewed == null || reviewed.isEmpty()) return Map.of();
        Map<Long, ReviewedPage> byId = new HashMap<>(reviewed.size());
        for (ReviewedPage item : reviewed) {
            if (item != null && item.page() != null && item.page().id() != null
                    && directory.projectCode().equals(item.page().projectCode())) {
                byId.put(item.page().id(), item);
            }
        }
        return byId;
    }

    private static Item classifyCapability(Item item, Map<String, Operation> operations, View release) {
        boolean method = "BUSINESS_METHOD".equals(item.subjectType());
        Operation op = operations.get((method ? "CAPABILITY:" : "HTTP_API:") + item.qualifiedName());

        if (!"ACCEPTED".equals(item.status())) {
            return item.withStage(STAGE_PENDING, pendingStatusLabel(item.status()));
        }
        if (method) {
            if (Boolean.FALSE.equals(item.methodEnabled()) || "DISABLED".equals(item.sourceAvailability())) {
                return item.withStage(STAGE_PENDING, "方法已停用");
            }
            if (!Boolean.TRUE.equals(item.methodEnabled()) || !"READY".equals(item.sourceAvailability())) {
                return item.withStage(STAGE_PENDING, methodAvailabilityLabel(item.sourceAvailability()));
            }
        }
        if (item.riskLevel() == null || !KNOWN_RISKS.contains(item.riskLevel())) {
            return item.withStage(STAGE_PENDING, "风险待核实");
        }
        if ("IRREVERSIBLE".equals(item.riskLevel())) {
            return item.withStage(STAGE_RESTRICTED, "不可开放");
        }
        if (op != null && (!op.available() || !item.riskLevel().equals(op.riskLevel()))) {
            return item.withStage(STAGE_PENDING, "授权版本待核对");
        }
        if (release.enabled() && release.allowProject() && op != null) {
            return item.withStage(STAGE_OPEN, "已开放");
        }
        return item.withStage(STAGE_CLOSED, "未开放");
    }

    private static Item classifyPage(Item item, ReviewedPage reviewed, View release) {
        if (!"ACTIVE".equals(item.status())) {
            return item.withStage(STAGE_PENDING, "页面待核对");
        }
        if (reviewed == null || reviewed.page() == null) {
            int count = item.actionCount() == null ? 0 : item.actionCount();
            if (count <= 0) return item.withStage(STAGE_PENDING, "无启用动作");
            return item.withStage(STAGE_PENDING, "动作待核对");
        }
        PageView page = reviewed.page();
        List<ActionView> allActions = page.actions() == null ? List.of() : page.actions();
        List<ActionView> activeActions = allActions.stream()
                .filter(action -> action != null && "ACTIVE".equals(action.status()))
                .toList();
        if (activeActions.isEmpty()) {
            String label = "AI_SCAN".equals(page.sourceType()) && allActions.isEmpty() ? "仅扫描" : "无启用动作";
            return item.withStage(STAGE_PENDING, label);
        }
        Map<Long, Status> reviews = reviewed.actionReviewStatuses() == null ? Map.of() : reviewed.actionReviewStatuses();
        Map<Long, Verification> verifications = reviewed.actionVerifications() == null ? Map.of() : reviewed.actionVerifications();

        boolean contractChanged = false;
        boolean unapproved = false;
        boolean verificationFailed = false;
        for (ActionView action : activeActions) {
            Status review = action.id() == null ? null : reviews.get(action.id());
            if (review == Status.CONTRACT_CHANGED) contractChanged = true;
            else if (review != Status.APPROVED) unapproved = true;
            Verification verification = action.id() == null ? null : verifications.get(action.id());
            if (verification != null && "FAILED".equals(verification.state())) verificationFailed = true;
        }
        if (contractChanged) return item.withStage(STAGE_PENDING, "契约变化待重审");
        if (unapproved) return item.withStage(STAGE_PENDING, "动作待审核");
        if (verificationFailed) return item.withStage(STAGE_PENDING, "验证失败");
        if (release.enabled() && release.pagesEnabled()) {
            return item.withStage(STAGE_OPEN, "已开放");
        }
        return item.withStage(STAGE_CLOSED, "未开放");
    }

    private static String pendingStatusLabel(String status) {
        if (status == null) return "待处理";
        return switch (status) {
            case "DISCOVERED" -> "契约待接纳";
            case "CONTRACT_DRIFT", "CHANGED" -> "契约已变化";
            case "CONFLICT" -> "来源冲突";
            case "SOURCE_MISSING", "MISSING" -> "来源缺失";
            case "SOURCE_UNCONFIRMED" -> "来源待确认";
            default -> "待处理";
        };
    }

    private static String methodAvailabilityLabel(String availability) {
        if (availability == null) return "来源待核验";
        return switch (availability) {
            case "CONTRACT_DRIFT" -> "契约已变化";
            case "SOURCE_MISSING" -> "来源缺失";
            case "UNACCEPTED" -> "契约待接纳";
            default -> "来源待核验";
        };
    }
}
