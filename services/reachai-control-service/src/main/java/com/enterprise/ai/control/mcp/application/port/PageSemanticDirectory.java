package com.enterprise.ai.control.mcp.application.port;

import java.util.List;
import java.util.Set;

/** Navigation labels only. Reading them does not grant access to a page or its actions. */
public interface PageSemanticDirectory {
    record Page(String pageKey, String title, String routePattern) {}
    List<Page> active(long projectId, String projectCode);
    List<Page> matching(long projectId, String projectCode, Set<String> keys, Set<String> routes);
}
