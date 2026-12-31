package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.page.AssistantPageContract.Caller;
import java.util.List;
import java.util.Map;

/** Metadata only. Page reviews and executable contracts stay in the platform module. */
public interface AgentPageCatalogPort {
    record Item(String key, String type, String name, String title, String description,
                       boolean readOnly, boolean approval, Map<String, String> groups, Integer bytes, List<String> versions) {}

    List<Item> pageItems(Caller caller, Long projectId, List<String> employeeRoles,
                         Map<String, Map<String, String>> pageGroups, String publicationKeySlug);
}
