package com.enterprise.ai.runtime.client.control;

import com.enterprise.ai.common.page.AssistantPageContract.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import java.util.List;

@FeignClient(name = "reachai-control-assistant-pages",
        url = "${services.control-service.url:http://localhost:18603}",
        configuration = RuntimeAgentSkillInternalAuthFeignConfig.class)
public interface RuntimeAssistantPageClient {
    @PostMapping("/internal/control/assistant-pages/scoped-search")
    List<Candidate> search(@RequestBody Search request);

    @PostMapping("/internal/control/assistant-pages/scoped-call")
    Result call(@RequestBody Call request);
}
