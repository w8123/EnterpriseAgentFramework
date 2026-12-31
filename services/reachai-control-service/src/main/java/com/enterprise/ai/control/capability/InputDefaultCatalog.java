package com.enterprise.ai.control.capability;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

@Service
@RequiredArgsConstructor
public class InputDefaultCatalog implements com.enterprise.ai.control.memory.PersonalInputDefaultApplier.Catalog {
    private final CapabilityProxyClient capability;

    @Override
    public InputDefaultPolicy currentPolicy(String project, String kind, String ref) {
        return fetch(project, kind, ref, null);
    }

    public InputDefaultPolicy fetch(String project, String kind, String ref, InputDefaultPolicy.Change change) {
        var req = new InputDefaultPolicy.Request(project, kind, ref, change);
        try {
            var result = change == null ? capability.inputDefaultPolicy(req) : capability.replaceInputDefaultPolicy(req);
            if (result == null || !Objects.equals(project, result.projectCode()) || !Objects.equals(kind, result.sourceKind())
                    || !Objects.equals(ref, result.sourceRef()) || result.fields() == null)
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法确认个人默认值声明来源");
            return result;
        } catch (FeignException ex) {
            if (ex.status() == 409) throw new ResponseStatusException(HttpStatus.CONFLICT, "声明或来源已变化，请刷新后重新核对");
            if (ex.status() == 400 || ex.status() == 404)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对参数、读取权限和能力来源");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取个人默认值声明");
        }
    }
}
