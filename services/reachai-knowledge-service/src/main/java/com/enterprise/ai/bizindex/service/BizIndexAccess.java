package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

@Component
@RequiredArgsConstructor
public class BizIndexAccess {
    private final BusinessIndexRepository indexes;

    public record Project(long id, String code) {
        public Project {
            if (id <= 0 || code == null || !code.matches("[a-z0-9][a-z0-9_-]{0,95}")) throw denied();
        }
    }

    public BusinessIndex console(String tenant, String code) {
        BusinessIndex index = indexes.byCode(code);
        if (tenant == null || tenant.isBlank() || !valid(index, code) || !tenant.equals(index.getConsoleTenantId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "索引不存在");
        }
        return index;
    }

    public BusinessIndex project(Project project, String code, boolean search) {
        BusinessIndex index = indexes.byCode(code);
        checkProject(project, code, search, index);
        return index;
    }

    public static void checkProject(Project project, String code, boolean search, BusinessIndex index) {
        if (!valid(index, code) || project == null || !Objects.equals(project.id(), index.getProjectId())
                || !project.code().equals(index.getProjectCode()) || index.getCollectionName() == null
                || !Boolean.TRUE.equals(search ? index.getSdkSearchEnabled() : index.getSdkWriteEnabled())) throw denied();
    }

    public BusinessIndex lock(BusinessIndex authorized) {
        BusinessIndex current = indexes.lock(authorized.getId());
        if (!valid(current, authorized.getIndexCode())
                || !Objects.equals(authorized.getConsoleTenantId(), current.getConsoleTenantId())
                || !Objects.equals(authorized.getProjectId(), current.getProjectId())) throw denied();
        return current;
    }

    private static boolean valid(BusinessIndex index, String code) {
        return index != null && !"DELETED".equals(index.getStatus()) && index.getIndexCode().equals(code);
    }

    public static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "项目身份不匹配或未获该索引授权");
    }
}
