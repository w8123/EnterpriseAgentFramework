package com.enterprise.ai.runtime.contract.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Strict parser and factory for controlled declarative {@link WorkspaceComponent} trees.
 *
 * <p>Supported component types:
 * <ul>
 *   <li>{@code text | heading | notice}: {@code (text)}</li>
 *   <li>{@code metric}: {@code (label, value)}</li>
 *   <li>{@code progress}: {@code (label, value 0..100)}</li>
 *   <li>{@code table}: {@code (columns: string[], rows: string[][])}</li>
 *   <li>{@code input | select | checkbox}: {@code (key, label, options?: string[], value?)}</li>
 *   <li>{@code button}: {@code (label, value)} — {@code value} is plain reply text only</li>
 *   <li>{@code group}: {@code (children)}</li>
 * </ul>
 */
public final class WorkspaceComponents {

    private static final Set<String> TEXT_KEYS = Set.of("type", "text");
    private static final Set<String> METRIC_KEYS = Set.of("type", "label", "value");
    private static final Set<String> PROGRESS_KEYS = Set.of("type", "label", "value");
    private static final Set<String> TABLE_KEYS = Set.of("type", "columns", "rows");
    private static final Set<String> FIELD_KEYS = Set.of("type", "key", "label", "options", "value");
    private static final Set<String> BUTTON_KEYS = Set.of("type", "label", "value");
    private static final Set<String> GROUP_KEYS = Set.of("type", "children");

    private WorkspaceComponents() {
    }

    public record TextComponent(String type, String text) implements WorkspaceComponent {
        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(2);
            map.put("type", type);
            map.put("text", text);
            return Map.copyOf(map);
        }
    }

    public record MetricComponent(String label, String value) implements WorkspaceComponent {
        @Override
        public String type() {
            return "metric";
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(3);
            map.put("type", "metric");
            map.put("label", label);
            map.put("value", value);
            return Map.copyOf(map);
        }
    }

    public record ProgressComponent(String label, double value) implements WorkspaceComponent {
        @Override
        public String type() {
            return "progress";
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(3);
            map.put("type", "progress");
            map.put("label", label);
            map.put("value", WorkspaceSupport.compactDouble(value));
            return Map.copyOf(map);
        }
    }

    public record TableComponent(List<String> columns, List<List<String>> rows) implements WorkspaceComponent {
        public TableComponent {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
        }

        @Override
        public String type() {
            return "table";
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(3);
            map.put("type", "table");
            map.put("columns", columns);
            map.put("rows", rows);
            return Map.copyOf(map);
        }
    }

    public record FormFieldComponent(String type,
                                     String key,
                                     String label,
                                     List<String> options,
                                     Object value) implements WorkspaceComponent {
        public FormFieldComponent {
            options = options == null ? null : List.copyOf(options);
            if (value instanceof List<?> list) {
                value = List.copyOf(list);
            }
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(5);
            map.put("type", type);
            map.put("key", key);
            map.put("label", label);
            if (options != null) {
                map.put("options", options);
            }
            if (value != null) {
                map.put("value", value);
            }
            return Map.copyOf(map);
        }
    }

    public record ButtonComponent(String label, String value) implements WorkspaceComponent {
        @Override
        public String type() {
            return "button";
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(3);
            map.put("type", "button");
            map.put("label", label);
            map.put("value", value);
            return Map.copyOf(map);
        }
    }

    public record GroupComponent(List<WorkspaceComponent> children) implements WorkspaceComponent {
        public GroupComponent {
            children = List.copyOf(children);
        }

        @Override
        public String type() {
            return "group";
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(2);
            map.put("type", "group");
            map.put("children", children.stream().map(WorkspaceComponent::toMap).toList());
            return Map.copyOf(map);
        }
    }

    public static List<WorkspaceComponent> parseList(Object raw) {
        return parseList(raw, 0);
    }

    public static List<WorkspaceComponent> parseList(Object raw, int existingComponentCount) {
        if (!(raw instanceof List<?> list)) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID", "components must be an array");
        }
        AtomicInteger counter = new AtomicInteger(Math.max(0, existingComponentCount));
        List<WorkspaceComponent> parsed = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            parsed.add(parseComponent(list.get(i), 1, counter, "components[" + i + "]"));
        }
        return List.copyOf(parsed);
    }

    public static int countNodes(List<WorkspaceComponent> components) {
        if (components == null || components.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (WorkspaceComponent component : components) {
            total += countNode(component);
        }
        return total;
    }

    private static int countNode(WorkspaceComponent component) {
        if (component == null) {
            return 0;
        }
        if (component instanceof GroupComponent group) {
            return 1 + countNodes(group.children());
        }
        return 1;
    }

    private static WorkspaceComponent parseComponent(Object raw,
                                                     int depth,
                                                     AtomicInteger counter,
                                                     String path) {
        if (depth > WorkspaceLimits.MAX_COMPONENT_DEPTH) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    path + " exceeds maximum nesting depth of " + WorkspaceLimits.MAX_COMPONENT_DEPTH);
        }
        int currentCount = counter.incrementAndGet();
        if (currentCount > WorkspaceLimits.MAX_COMPONENTS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    "Total workspace components exceed maximum count of " + WorkspaceLimits.MAX_COMPONENTS);
        }
        if (raw instanceof WorkspaceComponent alreadyParsed) {
            // Re-serialize & re-parse to guarantee uniform depth, count, and content verification.
            return parseComponentMap(alreadyParsed.toMap(), depth, counter, path, true);
        }
        Map<String, Object> map = WorkspaceSupport.requireObjectMap(
                raw, "WORKSPACE_COMPONENT_INVALID", path);
        return parseComponentMap(map, depth, counter, path, false);
    }

    private static WorkspaceComponent parseComponentMap(Map<String, Object> map,
                                                        int depth,
                                                        AtomicInteger counter,
                                                        String path,
                                                        boolean nodeAlreadyCounted) {
        Object rawType = map.get("type");
        if (!(rawType instanceof String typeStr) || typeStr.isBlank()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID", path + ".type is required");
        }
        String type = typeStr.trim();
        return switch (type) {
            case "text", "heading", "notice" -> {
                WorkspaceSupport.requireAllowedKeys(map, TEXT_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
                boolean multiline = !"heading".equals(type);
                int maxLen = "heading".equals(type)
                        ? WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH
                        : WorkspaceLimits.MAX_COMPONENT_TEXT_LENGTH;
                String text = WorkspaceSupport.requireSafeUiString(
                        map.get("text"), maxLen, false, multiline, path + ".text");
                yield new TextComponent(type, text);
            }
            case "metric" -> {
                WorkspaceSupport.requireAllowedKeys(map, METRIC_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
                String label = WorkspaceSupport.requireSafeUiString(
                        map.get("label"), WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH, false, false, path + ".label");
                Object rawValue = map.get("value");
                Object normalizedVal = (rawValue instanceof Number num
                        && Double.isFinite(num.doubleValue())) ? num.toString() : rawValue;
                String value = WorkspaceSupport.requireSafeUiString(
                        normalizedVal, WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH, false, false, path + ".value");
                yield new MetricComponent(label, value);
            }
            case "progress" -> {
                WorkspaceSupport.requireAllowedKeys(map, PROGRESS_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
                String label = WorkspaceSupport.requireSafeUiString(
                        map.get("label"), WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH, false, false, path + ".label");
                double value = WorkspaceSupport.requireFiniteDoubleInRange(
                        map.get("value"), 0.0D, 100.0D, "WORKSPACE_COMPONENT_INVALID", path + ".value");
                yield new ProgressComponent(label, value);
            }
            case "table" -> parseTable(map, path);
            case "input", "select", "checkbox" -> parseFormField(type, map, path);
            case "button" -> {
                WorkspaceSupport.requireAllowedKeys(map, BUTTON_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
                String label = WorkspaceSupport.requireSafeUiString(
                        map.get("label"), WorkspaceLimits.MAX_BUTTON_LABEL_LENGTH, false, false, path + ".label");
                String value = WorkspaceSupport.requireSafeUiString(
                        map.get("value"), WorkspaceLimits.MAX_BUTTON_VALUE_LENGTH, false, true, path + ".value");
                yield new ButtonComponent(label, value);
            }
            case "group" -> {
                WorkspaceSupport.requireAllowedKeys(map, GROUP_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
                Object rawChildren = map.get("children");
                if (!(rawChildren instanceof List<?> childrenList) || childrenList.isEmpty()) {
                    throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                            path + ".children must be a non-empty array");
                }
                if (childrenList.size() > WorkspaceLimits.MAX_GROUP_CHILDREN) {
                    throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                            path + ".children exceeds maximum count of " + WorkspaceLimits.MAX_GROUP_CHILDREN);
                }
                List<WorkspaceComponent> children = new ArrayList<>(childrenList.size());
                for (int i = 0; i < childrenList.size(); i++) {
                    children.add(parseComponent(childrenList.get(i), depth + 1, counter,
                            path + ".children[" + i + "]"));
                }
                yield new GroupComponent(children);
            }
            default -> throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    "Unsupported workspace component type '" + type + "' at " + path);
        };
    }

    private static TableComponent parseTable(Map<String, Object> map, String path) {
        WorkspaceSupport.requireAllowedKeys(map, TABLE_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
        Object rawColumns = map.get("columns");
        if (!(rawColumns instanceof List<?> colList) || colList.isEmpty()) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    path + ".columns must be a non-empty string array");
        }
        if (colList.size() > WorkspaceLimits.MAX_TABLE_COLUMNS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    path + ".columns exceeds maximum count of " + WorkspaceLimits.MAX_TABLE_COLUMNS);
        }
        List<String> columns = new ArrayList<>(colList.size());
        for (int i = 0; i < colList.size(); i++) {
            columns.add(WorkspaceSupport.requireSafeUiString(
                    colList.get(i), WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH, false, false,
                    path + ".columns[" + i + "]"));
        }
        Object rawRows = map.get("rows");
        if (!(rawRows instanceof List<?> rowList)) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    path + ".rows must be a 2D string array");
        }
        if (rowList.size() > WorkspaceLimits.MAX_TABLE_ROWS) {
            throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                    path + ".rows exceeds maximum count of " + WorkspaceLimits.MAX_TABLE_ROWS);
        }
        List<List<String>> rows = new ArrayList<>(rowList.size());
        for (int r = 0; r < rowList.size(); r++) {
            if (!(rowList.get(r) instanceof List<?> cells) || cells.size() != columns.size()) {
                throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                        path + ".rows[" + r + "] must be an array matching columns length (" + columns.size() + ")");
            }
            List<String> cleanRow = new ArrayList<>(cells.size());
            for (int c = 0; c < cells.size(); c++) {
                cleanRow.add(WorkspaceSupport.requireSafeUiString(
                        cells.get(c), WorkspaceLimits.MAX_TABLE_CELL_LENGTH, true, true,
                        path + ".rows[" + r + "][" + c + "]"));
            }
            rows.add(cleanRow);
        }
        return new TableComponent(columns, rows);
    }

    private static FormFieldComponent parseFormField(String type, Map<String, Object> map, String path) {
        WorkspaceSupport.requireAllowedKeys(map, FIELD_KEYS, "WORKSPACE_COMPONENT_INVALID", path);
        String key = WorkspaceSupport.requireComponentKey(map.get("key"), path + ".key");
        String label = WorkspaceSupport.requireSafeUiString(
                map.get("label"), WorkspaceLimits.MAX_COMPONENT_LABEL_LENGTH, false, false, path + ".label");

        Object rawOptions = map.get("options");
        List<String> options = null;
        if (rawOptions != null) {
            if ("input".equals(type)) {
                throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                        path + ".options is not permitted on 'input' components");
            }
            if (!(rawOptions instanceof List<?> optList) || optList.isEmpty()) {
                throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                        path + ".options must be a non-empty string array");
            }
            if (optList.size() > WorkspaceLimits.MAX_SELECT_OPTIONS) {
                throw new WorkspaceValidationException("WORKSPACE_LIMIT_EXCEEDED",
                        path + ".options exceeds maximum count of " + WorkspaceLimits.MAX_SELECT_OPTIONS);
            }
            options = new ArrayList<>(optList.size());
            for (int i = 0; i < optList.size(); i++) {
                options.add(WorkspaceSupport.requireSafeUiString(
                        optList.get(i), WorkspaceLimits.MAX_OPTION_LENGTH, false, false,
                        path + ".options[" + i + "]"));
            }
        } else if ("select".equals(type)) {
            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                    path + ".options is required for 'select' components");
        }

        Object rawValue = map.get("value");
        Object cleanValue = null;
        if (rawValue != null) {
            if ("input".equals(type)) {
                cleanValue = WorkspaceSupport.requireSafeUiString(
                        rawValue, WorkspaceLimits.MAX_COMPONENT_VALUE_LENGTH, true, true, path + ".value");
            } else if ("select".equals(type)) {
                String selected = WorkspaceSupport.requireSafeUiString(
                        rawValue, WorkspaceLimits.MAX_OPTION_LENGTH, false, false, path + ".value");
                if (!options.contains(selected)) {
                    throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                            path + ".value must match one of the declared select options");
                }
                cleanValue = selected;
            } else {
                // checkbox
                if (rawValue instanceof Boolean boolVal) {
                    cleanValue = boolVal;
                } else if (rawValue instanceof String strVal) {
                    String checked = WorkspaceSupport.requireSafeUiString(
                            strVal, WorkspaceLimits.MAX_OPTION_LENGTH, false, false, path + ".value");
                    if (options != null && !options.contains(checked)) {
                        throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                                path + ".value must match one of the declared checkbox options");
                    }
                    cleanValue = checked;
                } else if (rawValue instanceof List<?> listVal && options != null) {
                    if (listVal.size() > options.size()) {
                        throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                                path + ".value has more items than declared options");
                    }
                    List<String> selectedList = new ArrayList<>(listVal.size());
                    for (int i = 0; i < listVal.size(); i++) {
                        String item = WorkspaceSupport.requireSafeUiString(
                                listVal.get(i), WorkspaceLimits.MAX_OPTION_LENGTH, false, false,
                                path + ".value[" + i + "]");
                        if (!options.contains(item)) {
                            throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                                    path + ".value[" + i + "] must match one of the declared checkbox options");
                        }
                        selectedList.add(item);
                    }
                    cleanValue = List.copyOf(selectedList);
                } else {
                    throw new WorkspaceValidationException("WORKSPACE_COMPONENT_INVALID",
                            path + ".value has an invalid type for 'checkbox'");
                }
            }
        }
        return new FormFieldComponent(type, key, label, options, cleanValue);
    }
}
