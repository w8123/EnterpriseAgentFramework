package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** Called only with bindings from the SDK-owned definition currently being executed. */
@Component
@RequiredArgsConstructor
public class RuntimeSdkResourceGuard {
    private final RuntimeSdkResourceGrantClient control;

    public void require(Long projectId, String projectCode, List<SdkResourceBinding> bindings) {
        if (projectId == null || projectId <= 0 || projectCode == null || projectCode.isBlank()
                || bindings == null || bindings.isEmpty()) {
            throw new IllegalStateException("SDK 资源缺少项目或发布时的绑定，请重新同步并发布定义");
        }
        var reply = control.check(new SdkResourceBinding.Check(projectId, projectCode, List.copyOf(bindings)));
        if (reply == null || !reply.allowed()) {
            throw new IllegalStateException("SDK 资源授权已失效或无法确认");
        }
    }
}
