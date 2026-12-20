package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generates a readable left-to-right layered DAG layout for SDK-synced Workflows instead of
 * collapsing branched/parallel/loop graphs onto a single horizontal y=220 line.
 */
public final class RuntimeSdkWorkflowLayeredLayout {

    private static final int START_X = 60;
    private static final int LAYER_GAP_X = 320;
    private static final int ROW_GAP_Y = 220;
    private static final int CENTER_Y = 260;

    private RuntimeSdkWorkflowLayeredLayout() {
    }

    public static Map<String, Object> buildCanvas(GraphSpec spec) {
        List<GraphSpec.Node> specNodes = spec == null || spec.getNodes() == null ? List.of() : spec.getNodes();
        List<GraphSpec.Edge> specEdges = spec == null || spec.getEdges() == null ? List.of() : spec.getEdges();

        Set<String> validIds = new LinkedHashSet<>();
        for (GraphSpec.Node node : specNodes) {
            if (node != null && StringUtils.hasText(node.getId())) {
                validIds.add(node.getId().trim());
            }
        }

        Map<String, List<String>> outgoing = new LinkedHashMap<>();
        for (String id : validIds) {
            outgoing.put(id, new ArrayList<>());
        }
        for (GraphSpec.Edge edge : specEdges) {
            if (edge == null || !StringUtils.hasText(edge.getFrom()) || !StringUtils.hasText(edge.getTo())) continue;
            String from = edge.getFrom().trim();
            String to = edge.getTo().trim();
            if (validIds.contains(from) && validIds.contains(to) && !from.equals(to)) {
                outgoing.get(from).add(to);
            }
        }

        // Longest-path-style bounded BFS layering from entryNodeId (cycle-safe via visit cap).
        Map<String, Integer> layers = new LinkedHashMap<>();
        Deque<String> queue = new ArrayDeque<>();
        String entry = spec != null && StringUtils.hasText(spec.getEntryNodeId())
                ? spec.getEntryNodeId().trim()
                : (validIds.isEmpty() ? null : validIds.iterator().next());
        if (entry != null && validIds.contains(entry)) {
            layers.put(entry, 0);
            queue.add(entry);
        }
        int maxLayerCap = Math.max(validIds.size(), 1);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int curLayer = layers.getOrDefault(cur, 0);
            for (String next : outgoing.getOrDefault(cur, List.of())) {
                int candidate = curLayer + 1;
                if (candidate >= maxLayerCap) continue; // break back-edges / cycles cleanly
                Integer prev = layers.get(next);
                if (prev == null || candidate > prev) {
                    layers.put(next, candidate);
                    queue.add(next);
                }
            }
        }

        // Place any disconnected / loop-body nodes cleanly in subsequent layers preserving declaration order.
        int maxAssigned = layers.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        for (String id : validIds) {
            if (!layers.containsKey(id)) {
                layers.put(id, ++maxAssigned);
            }
        }

        Map<Integer, List<String>> byLayer = new LinkedHashMap<>();
        int maxLayer = 0;
        for (String id : validIds) {
            int layer = layers.getOrDefault(id, 0);
            maxLayer = Math.max(maxLayer, layer);
            byLayer.computeIfAbsent(layer, k -> new ArrayList<>()).add(id);
        }

        List<Map<String, Object>> canvasNodes = new ArrayList<>();
        canvasNodes.add(layoutNode("start", START_X, CENTER_Y));
        for (int layer = 0; layer <= maxLayer; layer++) {
            List<String> column = byLayer.getOrDefault(layer, List.of());
            int count = column.size();
            int x = START_X + LAYER_GAP_X * (layer + 1);
            for (int row = 0; row < count; row++) {
                int offset = (row - (count - 1) / 2) * ROW_GAP_Y;
                int y = count % 2 == 0
                        ? CENTER_Y + (int) Math.round((row - (count - 1) / 2.0) * ROW_GAP_Y)
                        : CENTER_Y + offset;
                canvasNodes.add(layoutNode(column.get(row), x, Math.max(60, y)));
            }
        }
        int endX = START_X + LAYER_GAP_X * (maxLayer + 2);
        canvasNodes.add(layoutNode("end", endX, CENTER_Y));

        List<Map<String, Object>> canvasEdges = new ArrayList<>();
        int edgeIndex = 0;
        for (GraphSpec.Edge edge : specEdges) {
            if (edge == null) continue;
            String id = StringUtils.hasText(edge.getId()) ? edge.getId().trim() : "sdk-e-" + edgeIndex++;
            String label = StringUtils.hasText(edge.getCondition()) ? edge.getCondition().trim() : "always";
            canvasEdges.add(Map.of("id", id, "label", label, "style", "smoothstep"));
        }

        Map<String, Object> canvas = new LinkedHashMap<>();
        canvas.put("schemaVersion", 1);
        canvas.put("layoutVersion", 1);
        canvas.put("nodes", canvasNodes);
        canvas.put("edges", canvasEdges);
        return canvas;
    }

    private static Map<String, Object> layoutNode(String id, int x, int y) {
        return Map.of("id", id, "position", Map.of("x", x, "y", y));
    }
}
