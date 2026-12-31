package com.enterprise.ai.control.aicoding.onboarding;

import java.util.List;
import java.util.Map;

/** Only explicit workbench confirmation may bind previously discovered modules. */
public interface ProjectOnboardingModulePort {
    record Candidate(String sourceKey, String formalKey, String name, String description,
                     List<String> pageKeys, List<String> methodRefs) {}

    /** Freeze remote membership first. Apply page ownership only with the final local checkpoint. */
    record Alignment(Map<String, String> bindings, Runnable lock, Runnable assignPages) {}

    Alignment align(long projectId, String projectCode, List<Candidate> selected);
}
