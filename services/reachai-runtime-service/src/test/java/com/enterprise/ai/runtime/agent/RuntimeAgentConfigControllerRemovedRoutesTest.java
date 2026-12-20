package com.enterprise.ai.runtime.agent;

import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class RuntimeAgentConfigControllerRemovedRoutesTest {
    @Test void obsoleteWriteRoutesAreAbsent() throws Exception {
        var service = mock(RuntimeAgentConfigService.class);
        var mvc = standaloneSetup(new RuntimeAgentConfigController(service)).build();
        String path = "/api/agents/agent-1/config-versions/";
        // The read-only /{versionId} mapping also matches this URL. No PUT handler exists.
        mvc.perform(put(path + "draft")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(path + "31/publish")).andExpect(status().isNotFound());
        mvc.perform(post(path + "31/copy-to-draft")).andExpect(status().isNotFound());
        verifyNoInteractions(service);
    }
}
