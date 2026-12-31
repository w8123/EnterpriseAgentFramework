package com.enterprise.ai.reach.spring;

public class ReachAiPrincipal {

    private String tenantId;
    private String externalUserId;
    private String globalUserId;
    private String userName;

    public static Builder builder() {
        return new Builder();
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getExternalUserId() {
        return externalUserId;
    }

    public String getGlobalUserId() {
        return globalUserId;
    }

    public String getUserName() {
        return userName;
    }

    public static class Builder {
        private final ReachAiPrincipal principal = new ReachAiPrincipal();

        public Builder tenantId(String value) {
            principal.tenantId = trimToNull(value);
            return this;
        }

        public Builder externalUserId(String value) {
            principal.externalUserId = trimToNull(value);
            return this;
        }

        public Builder globalUserId(String value) {
            principal.globalUserId = trimToNull(value);
            return this;
        }

        public Builder userName(String value) {
            principal.userName = trimToNull(value);
            return this;
        }

        public ReachAiPrincipal build() {
            return principal;
        }

        private static String trimToNull(String value) {
            return value == null || value.trim().isEmpty() ? null : value.trim();
        }
    }
}
