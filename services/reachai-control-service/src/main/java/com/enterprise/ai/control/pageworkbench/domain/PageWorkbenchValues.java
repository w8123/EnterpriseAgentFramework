package com.enterprise.ai.control.pageworkbench.domain;

import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class PageWorkbenchValues {

    private PageWorkbenchValues() {
    }

    public enum PageSource {
        AI_SCAN,
        AI_ONBOARDING,
        MANUAL,
        SDK
    }

    public enum PageLifecycle {
        ACTIVE,
        ARCHIVED
    }

    /** Terminal browser receipts. REQUESTED and EXECUTING belong to the server lease. */
    public enum PageActionResultStatus {
        SUCCESS, NO_DATA, PRECONDITION_FAILED, USER_CANCELLED,
        FAILED, ACTION_NOT_FOUND, FORBIDDEN, TIMEOUT;

        public static final List<String> NAMES = Arrays.stream(values()).map(Enum::name).toList();

        public static boolean isKnown(String status) {
            return status != null && NAMES.contains(status);
        }

        public static boolean isBusinessTerminal(String status) {
            return NO_DATA.name().equals(status)
                    || PRECONDITION_FAILED.name().equals(status)
                    || USER_CANCELLED.name().equals(status);
        }
    }

    public enum ResourceType {
        ROUTE,
        COMPONENT,
        API,
        CONFIG,
        PERMISSION,
        STORE,
        STYLE,
        TEST
    }

    public enum ResourceAccess {
        READ_ONLY,
        READ_WRITE
    }

    public enum FindingStatus {
        UNREAD,
        KEPT,
        IGNORED
    }

    public static <E extends Enum<E>> E requiredEnum(Class<E> enumType, String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            return Enum.valueOf(enumType, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(field + " is invalid: " + value, ex);
        }
    }
}
