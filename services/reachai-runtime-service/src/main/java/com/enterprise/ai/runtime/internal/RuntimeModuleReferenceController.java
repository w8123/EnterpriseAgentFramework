package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.ReferenceQuery;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.References;
import com.enterprise.ai.runtime.agent.RuntimeModuleReferences;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RuntimeModuleReferenceController {
    private final RuntimeModuleReferences modules;

    @PostMapping("/internal/runtime/project-module-references")
    public References inspect(@RequestBody ReferenceQuery query) {
        return modules.inspect(query);
    }
}
