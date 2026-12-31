package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;

/** Revoke local bindings after a verified removal. Retrying must not repeat the owner decision. */
public interface BusinessMethodRevocationPort {
    void revoke(PlatformAuthenticatedSession actor, String projectCode, String qualifiedName, String storageName);
}
