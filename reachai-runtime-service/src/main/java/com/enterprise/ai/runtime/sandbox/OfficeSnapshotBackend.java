package com.enterprise.ai.runtime.sandbox;

public interface OfficeSnapshotBackend {
    record Revision(byte[] data, String version) {}

    Revision read(String key);

    boolean compareAndSet(String key, String expectedVersion, byte[] data);
}
