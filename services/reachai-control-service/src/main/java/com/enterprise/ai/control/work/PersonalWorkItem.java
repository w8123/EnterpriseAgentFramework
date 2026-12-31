package com.enterprise.ai.control.work;

/** Stable action identity is (kind, ref, step). A new report revision never inherits the old read receipt. */
public record PersonalWorkItem(
        String kind, String ref, String projectCode, String title, String description,
        String state, String status, boolean report, String revision, long updatedAt,
        String sessionId, String step, Progress progress, boolean exceptional, Long delegatedAt) {

    public record Progress(int completed, int total) {}

    public PersonalWorkItem(String kind, String ref, String projectCode, String title, String description,
                            String state, String status, boolean report, String revision, long updatedAt,
                            String sessionId, String step) {
        this(kind, ref, projectCode, title, description, state, status, report, revision, updatedAt, sessionId, step, null, false);
    }

    public PersonalWorkItem(String kind, String ref, String projectCode, String title, String description,
                            String state, String status, boolean report, String revision, long updatedAt,
                            String sessionId, String step, Progress progress, boolean exceptional) {
        this(kind, ref, projectCode, title, description, state, status, report, revision, updatedAt,
                sessionId, step, progress, exceptional, null);
    }

    public PersonalWorkItem withException(boolean value) {
        if (exceptional == value) return this;
        return new PersonalWorkItem(kind, ref, projectCode, title, description, state, status, report, revision,
                updatedAt, sessionId, step, progress, value, delegatedAt);
    }

    public PersonalWorkItem withProgress(int completed, int total) {
        if (total <= 0 || completed < 0 || completed > total) return this;
        return new PersonalWorkItem(kind, ref, projectCode, title, description, state, status, report, revision,
                updatedAt, sessionId, step, new Progress(completed, total), exceptional, delegatedAt);
    }
}
