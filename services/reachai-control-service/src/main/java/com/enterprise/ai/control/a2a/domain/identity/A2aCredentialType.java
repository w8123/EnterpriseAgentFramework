package com.enterprise.ai.control.a2a.domain.identity;

import com.enterprise.ai.control.a2a.domain.A2aDomainText;

public enum A2aCredentialType {
    API_KEY,
    BEARER;

    public static A2aCredentialType parse(String value) {
        return A2aDomainText.parseEnum(A2aCredentialType.class, value, "credentialType");
    }
}
