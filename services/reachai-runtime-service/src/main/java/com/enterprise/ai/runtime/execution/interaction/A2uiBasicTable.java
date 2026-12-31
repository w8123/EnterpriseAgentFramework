package com.enterprise.ai.runtime.execution.interaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Static Basic Catalog rows for already selected, authorized display strings. */
public final class A2uiBasicTable {
    private A2uiBasicTable() {}

    public static void append(List<Map<String, Object>> components, List<String> children, Map<String, Object> model,
                              List<String> headings, List<List<String>> rows) {
        if (headings.isEmpty() || headings.size() > 6 || rows.isEmpty() || rows.size() > 48
                || rows.stream().anyMatch(row -> row.size() != headings.size())) {
            throw new IllegalArgumentException("Unsupported table dimensions");
        }
        for (int index = -1; index < rows.size(); index++) {
            boolean header = index < 0;
            String id = header ? "tableHead" : "row" + index;
            var cells = new ArrayList<String>();
            children.add(id);
            components.add(Map.of("id", id, "component", "Row", "children", cells));
            for (int i = 0; i < headings.size(); i++) {
                String cell = header ? "head" + i : "cell" + index + "_" + i;
                cells.add(cell);
                if (!header) model.put(cell, rows.get(index).get(i));
                components.add(Map.of("id", cell, "component", "Text", "variant", "body",
                        "text", header ? headings.get(i) : Map.of("@path", "/" + cell)));
            }
        }
    }
}
