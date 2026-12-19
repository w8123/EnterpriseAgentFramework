package com.enterprise.ai.runtime.contract.workspace;

/**
 * Shared size, count, coordinate, and depth bounds for untrusted workspace contexts
 * and declarative workspace outputs.
 */
public final class WorkspaceLimits {

    public static final int MAX_ID_LENGTH = 128;
    public static final int MAX_KIND_LENGTH = 64;
    public static final int MAX_TITLE_LENGTH = 512;
    public static final int MAX_SOURCE_LENGTH = 128;

    public static final int MAX_BLOCKS = 2_000;
    public static final int MAX_BLOCK_TEXT_LENGTH = 32_768;
    public static final int MAX_TOTAL_TEXT_LENGTH = 256_000;

    public static final int MAX_LAYOUT_PAGES = 2_000;
    public static final int MAX_LAYOUT_BLOCKS = 2_000;
    public static final double MAX_LAYOUT_COORDINATE = 100_000.0D;

    public static final int MAX_SUGGESTIONS = 64;
    public static final int MAX_SUGGESTIONS_PER_CALL = 32;
    public static final int MAX_REPLACEMENT_LENGTH = 32_768;
    public static final int MAX_REASON_LENGTH = 1_000;

    public static final int MAX_COMMENTS = 64;
    public static final int MAX_COMMENTS_PER_CALL = 32;
    public static final int MAX_COMMENT_TEXT_LENGTH = 2_000;

    public static final int MAX_HIGHLIGHTS = 64;
    public static final int MAX_HIGHLIGHTS_PER_CALL = 32;

    public static final int MAX_COMPONENTS = 64;
    public static final int MAX_COMPONENT_DEPTH = 4;
    public static final int MAX_GROUP_CHILDREN = 24;
    public static final int MAX_COMPONENT_KEY_LENGTH = 64;
    public static final int MAX_COMPONENT_LABEL_LENGTH = 256;
    public static final int MAX_COMPONENT_TEXT_LENGTH = 2_000;
    public static final int MAX_COMPONENT_VALUE_LENGTH = 1_000;
    public static final int MAX_BUTTON_LABEL_LENGTH = 120;
    public static final int MAX_BUTTON_VALUE_LENGTH = 500;
    public static final int MAX_TABLE_COLUMNS = 16;
    public static final int MAX_TABLE_ROWS = 100;
    public static final int MAX_TABLE_CELL_LENGTH = 512;
    public static final int MAX_SELECT_OPTIONS = 50;
    public static final int MAX_OPTION_LENGTH = 256;

    public static final int MAX_NEW_DOCUMENT_CONTENT_LENGTH = 128_000;

    private WorkspaceLimits() {
    }
}
