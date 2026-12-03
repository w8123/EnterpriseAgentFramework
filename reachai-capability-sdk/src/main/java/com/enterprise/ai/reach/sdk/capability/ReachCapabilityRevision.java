package com.enterprise.ai.reach.sdk.capability;

/** Versioned callback routes and signed token subjects use the same two stable identifiers. */
public final class ReachCapabilityRevision {
    private ReachCapabilityRevision() { }

    public static String optional(String revision) {
        if (revision == null || revision.isEmpty()) return null;
        if (!revision.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) {
            throw new IllegalArgumentException("Invalid ReachAI business implementation revision");
        }
        return revision;
    }

    public static String subject(String name, String revision) {
        String value = optional(revision);
        if (value == null) return name;
        if (name == null || !name.matches("[A-Za-z0-9_.-]{1,192}")) {
            throw new IllegalArgumentException("Invalid versioned ReachAI capability name");
        }
        return name + "/revisions/" + value;
    }

    public static String endpoint(String name, String revision) {
        return "/reachai/capabilities/" + subject(name, revision) + "/invoke";
    }
}
