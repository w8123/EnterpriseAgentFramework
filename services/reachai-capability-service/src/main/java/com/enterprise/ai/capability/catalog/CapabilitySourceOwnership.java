package com.enterprise.ai.capability.catalog;


/** Source identity is assigned by registry governance, never by catalog edit requests. */
public final class CapabilitySourceOwnership {
    private CapabilitySourceOwnership() { }

    public static boolean isSdkLocation(String location) {
        return location != null && location.trim().regionMatches(true, 0, "sdk:", 0, 4);
    }
}
