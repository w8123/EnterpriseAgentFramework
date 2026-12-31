package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class ControlRuntimePublicControllerRemovedRoutesTest {
    @Test void obsoleteWriteRoutesAreAbsent() throws Exception {
        var service = mock(RuntimeProxyClient.class);
        var mvc = standaloneSetup(new RuntimeControllerFixture(service).build()).build();
        String path = "/api/agents/agent-1/config-versions/";
        // GET /{versionId} matches this path, but the obsolete PUT must never dispatch.
        mvc.perform(put(path + "draft")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(path + "31/publish")).andExpect(status().isNotFound());
        mvc.perform(post(path + "31/copy-to-draft")).andExpect(status().isNotFound());
        verifyNoInteractions(service);
    }
}
