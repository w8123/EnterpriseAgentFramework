package com.enterprise.ai.reach.sdk.graph;

public final class ReachVars {

    private ReachVars() {
    }

    public static String input(String name) {
        return "${input." + requireText(name, "input name") + "}";
    }

    public static String var(String name) {
        return "${var." + requireText(name, "variable name") + "}";
    }

    public static String nodeOutput(String nodeId) {
        return "${nodeOutput." + requireText(nodeId, "node id") + "}";
    }

    public static String constValue(String value) {
        return "const:" + (value == null ? "" : value);
    }

    /** Canonical runtime path for a workflow start/USER_INPUT parameter: {@code params.<name>}. */
    public static String params(String name) {
        return "params." + requireText(name, "param name");
    }

    /** Canonical runtime path for a workflow environment variable: {@code env.<name>}. */
    public static String env(String name) {
        return "env." + requireText(name, "env name");
    }

    /** Canonical runtime path for a system variable: {@code sys.<name>}. */
    public static String sys(String name) {
        return "sys." + requireText(name, "sys variable name");
    }

    /** Canonical runtime path for a business variable: {@code var.<path>}. */
    public static String varPath(String path) {
        return "var." + requireText(path, "variable path");
    }

    /** Canonical runtime path for a node output (optionally followed by nested field segments). */
    public static String nodeOutputPath(String nodeId, String... segments) {
        StringBuilder builder = new StringBuilder("nodeOutput.").append(requireText(nodeId, "node id"));
        if (segments != null) {
            for (String segment : segments) {
                if (segment != null && !segment.trim().isEmpty()) {
                    builder.append('.').append(segment.trim());
                }
            }
        }
        return builder.toString();
    }

    /** Current LOOP item expression: {@code var.item}. */
    public static String item() {
        return "var.item";
    }

    /** Field on the current LOOP item: {@code var.item.<field>}. */
    public static String item(String field) {
        return "var.item." + requireText(field, "item field");
    }

    /** Current LOOP index expression: {@code var.index}. */
    public static String index() {
        return "var.index";
    }

    /** Template interpolation expression: {@code {{ <expression> }}}. */
    public static String expr(String expression) {
        return "{{ " + requireText(expression, "expression") + " }}";
    }

    private static String requireText(String value, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
