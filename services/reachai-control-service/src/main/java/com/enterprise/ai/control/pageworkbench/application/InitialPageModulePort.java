package com.enterprise.ai.control.pageworkbench.application;

import java.util.function.LongConsumer;

/** Assign a newly inserted page through the same validated directory as a manual reassignment. */
public interface InitialPageModulePort {
    /** Resolve the external directory first. The two local callbacks run in the page transaction. */
    record Prepared(Runnable lock, LongConsumer assign) {}
    Prepared prepare(long projectId, String projectCode, String moduleKey);
}
