package com.enterprise.ai.runtime.execution.interaction;

/** Safe diagnostics. Never interpolate a provider string, source value, path or input name. */
public final class ReadValidationException extends IllegalArgumentException {
    public enum Rule {
        PATH_SYNTAX, RESTRICTED_FIELD, INPUT_NAME, REQUIRED_INPUT, INPUT_TYPE, INPUT_RANGE,
        ARGUMENT_BINDING, ROW_LIMIT, COLUMN_LIMIT, NON_SCALAR, TEXT_LIMIT, CONTROL_CHARACTER,
        MISSING_VALUE, INVALID_SELECTION, INVALID_VIEW, ROW_SCOPE_MISMATCH
    }

    private final Rule rule;
    private final int column;

    public ReadValidationException(Rule rule) {
        this(rule, -1);
    }

    private ReadValidationException(Rule rule, int column) {
        super(rule.name() + (column < 0 ? "" : " at columns[" + column + "]"));
        this.rule = rule;
        this.column = column;
    }

    public Rule rule() { return rule; }
    public int column() { return column; }
    public ReadValidationException atColumn(int index) {
        return new ReadValidationException(rule, index);
    }
}
