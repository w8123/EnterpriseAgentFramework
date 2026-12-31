package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** The same ordered capability references identify a proposed flow at creation and discovery. */
public final class RuntimeWorkflowDraftOrigin {
    public static final int MAX_STEPS = 4;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private RuntimeWorkflowDraftOrigin() {}

    public static Map<String, Object> encode(List<String> refs) {
        if (!valid(refs)) throw new IllegalArgumentException("流程来源必须包含完整、无重复的能力引用");
        return Map.of("source", RuntimeWorkflowImprovementReview.NEW_FLOW, "sourceRefs", List.copyOf(refs));
    }

    /** An unrelated workflow can have the same normalized key. Its key alone is never provenance. */
    public static List<String> refs(String extraJson) {
        if (!StringUtils.hasText(extraJson)) return List.of();
        try {
            var marker = JSON.readTree(extraJson);
            if (!RuntimeWorkflowImprovementReview.NEW_FLOW.equals(marker.path("source").textValue())
                    || !marker.path("sourceRefs").isArray() || marker.path("sourceRefs").size() > MAX_STEPS) return List.of();
            var refs = new ArrayList<String>();
            for (var ref : marker.path("sourceRefs")) refs.add(ref.textValue());
            return valid(refs) ? List.copyOf(refs) : List.of();
        } catch (IOException invalid) {
            return List.of();
        }
    }

    private static boolean valid(List<String> refs) {
        return refs != null && !refs.isEmpty() && refs.size() <= MAX_STEPS && refs.stream().allMatch(ref ->
                StringUtils.hasText(ref) && ref.equals(ref.trim())) && new HashSet<>(refs).size() == refs.size();
    }
}
