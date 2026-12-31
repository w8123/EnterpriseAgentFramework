package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.aicoding.retrofit.ProjectRetrofitPageTruthPort;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.ReviewedPage;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.Status;
import com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.Verification;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class PageWorkbenchRetrofitTruthAdapter implements ProjectRetrofitPageTruthPort {

    private final PageCatalogApplicationService pageCatalog;
    private final PageReviewStatusPort reviewStatusPort;

    @Override
    public List<PageTruth> listActivePages(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return List.of();
        }
        List<PageView> pages = pageCatalog.listPages(projectCode.trim(), false);
        if (pages == null || pages.isEmpty()) {
            return List.of();
        }
        List<ReviewedPage> reviewed = reviewStatusPort.withReviewStatuses(projectCode.trim(), pages);
        if (reviewed == null || reviewed.isEmpty()) {
            return List.of();
        }
        List<PageTruth> result = new ArrayList<>(reviewed.size());
        for (ReviewedPage item : reviewed) {
            if (item == null || item.page() == null) continue;
            PageView page = item.page();
            Map<Long, Status> reviews = item.actionReviewStatuses() == null ? Map.of() : item.actionReviewStatuses();
            Map<Long, Verification> verifications = item.actionVerifications() == null ? Map.of() : item.actionVerifications();
            List<ActionTruth> actions = new ArrayList<>();
            if (page.actions() != null) {
                for (ActionView action : page.actions()) {
                    if (action == null) continue;
                    Status review = action.id() == null ? null : reviews.get(action.id());
                    Verification verification = action.id() == null ? null : verifications.get(action.id());
                    actions.add(new ActionTruth(
                            action.actionKey(),
                            action.title(),
                            action.status(),
                            review == null ? null : review.name(),
                            verification == null ? null : verification.state()));
                }
            }
            result.add(new PageTruth(
                    page.id(),
                    page.pageKey(),
                    page.name(),
                    page.routePattern(),
                    page.sourceType(),
                    List.copyOf(actions)));
        }
        return List.copyOf(result);
    }
}
