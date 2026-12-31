package com.enterprise.ai.control.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PersonalMemoryConversationServiceTest {
    @Test void onlyExplicitRequestsCanReachTheProposalFlow() {
        assertTrue(PersonalMemoryIntent.explicit("SAVE", "请记住我喜欢简短的回答"));
        assertTrue(PersonalMemoryIntent.explicit("SAVE", "以后默认用中文回答"));
        assertFalse(PersonalMemoryContentPolicy.isSafe("请记住 api_key=sk-abcdefghijklmnopqrstuvwxyz123456"));
        for (var message : List.of("我喜欢详细的回答","我希望以后都用中文回答","我的名字是小明",
                "请记住我住在青岛吗？","以后北京天气怎么样？","请不要记住我说的","举个例子请记住我喜欢简短的回答",
                "他说请记住这是我的偏好","以后别再保存","请记住“其他人的话”")) {
            assertFalse(PersonalMemoryIntent.explicit("SAVE", message), message);
        }
    }

    @Test void aPartialOrAlteredReplacementMustBeReviewed() {
        String message = "请把简洁回复改为详细回复";
        assertTrue(PersonalMemoryIntent.exactReplacement(message,"简洁回复","详细回复"));
        assertFalse(PersonalMemoryIntent.exactReplacement(message,"简洁回复","回复"));
        assertFalse(PersonalMemoryIntent.exactReplacement(message,"简洁","详细回复"));
        assertFalse(PersonalMemoryIntent.verbatim("请记住用中文回答，同时使用表格","用中文回答"));
    }

    @Test void onlyPlatformPresentationPreferencesCanBecomeSingletons() {
        assertEquals("response-language",PersonalMemoryIntent.preferenceKey("PREFERENCE","用中文回答"));
        assertEquals("response-detail",PersonalMemoryIntent.preferenceKey("RULE","回复简洁"));
        assertNull(PersonalMemoryIntent.preferenceKey("NOTE","回复简洁"));
        assertNull(PersonalMemoryIntent.preferenceKey("PREFERENCE","默认查询全部"));
    }

    @Test void rejectsCredentialFormsWithoutEchoingTheValue() {
        for (var input : List.of("口令为abcde", "Authorization: Bearer abcdefghijkl", "token=example-value",
                "client_secret: example-value","password is abcde", "Bearer test-value-123", "Cookie: id=abcde")) {
            var rejected = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> PersonalMemoryContentPolicy.validate(input));
            assertFalse(rejected.getReason().contains(input));
        }
        assertTrue(PersonalMemoryContentPolicy.isSafe("说明令牌的有效期和更新方式"));
    }
}
