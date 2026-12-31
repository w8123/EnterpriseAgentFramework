package com.enterprise.ai.control.work;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import java.util.List;

/** Each owner performs its own access and business checks. Only safe, user-facing summaries leave it. */
public interface PersonalWorkSource {
    String name();
    List<PersonalWorkItem> load(PlatformAuthenticatedSession actor);
}
