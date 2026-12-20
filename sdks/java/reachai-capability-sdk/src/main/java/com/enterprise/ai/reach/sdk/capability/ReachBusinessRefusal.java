package com.enterprise.ai.reach.sdk.capability;

/**
 * A business method may throw this exception with a user-facing explanation of a refused read.
 * Supply a fixed, plain-text message suitable for every caller, without identifiers, input, or exception detail.
 */
public final class ReachBusinessRefusal extends RuntimeException {
    public static final String CODE = "CAPABILITY_BUSINESS_REFUSED";

    public ReachBusinessRefusal(String publicMessage) {
        super(requirePublicMessage(publicMessage));
    }

    public static boolean isPublicMessage(Object value) {
        if (!(value instanceof String)) return false;
        String message = (String) value;
        return !message.trim().isEmpty() && message.length() <= 240
                && message.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029 || c == '<' || c == '>' || c == '[' || c == ']' || c == '`');
    }

    private static String requirePublicMessage(String message) {
        if (!isPublicMessage(message)) throw new IllegalArgumentException("Expected a short plain-text business message");
        return message.trim();
    }
}
