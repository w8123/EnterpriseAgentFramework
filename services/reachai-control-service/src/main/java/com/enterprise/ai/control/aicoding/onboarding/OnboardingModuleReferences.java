package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Opening and archive checks serialize on the same project checkpoint. */
@Service
@RequiredArgsConstructor
public class OnboardingModuleReferences {
    private final ProjectOnboardingCheckpointMapper checkpoints;
    private final ObjectMapper json;

    static ProjectOnboardingCheckpointEntity lock(ProjectOnboardingCheckpointMapper checkpoints,
                                                   long projectId, String projectCode) {
        var row = checkpoints.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                .eq(ProjectOnboardingCheckpointEntity::getProjectId, projectId).last("FOR UPDATE"));
        if (row != null && (!Long.valueOf(projectId).equals(row.getProjectId())
                || !projectCode.equals(row.getProjectCode()))) {
            throw new IllegalStateException("接入检查点与当前项目不一致");
        }
        return row;
    }

    @Transactional
    public boolean isOpen(long projectId, String projectCode, String moduleKey) {
        var row = lock(checkpoints, projectId, projectCode);
        if (row == null) return false;
        try {
            var root = json.readTree(row.getCheckpointJson());
            if (root == null || !root.isObject() || root.has("modules") && !root.path("modules").isArray()
                    || "OPENED".equals(row.getStage()) && root.path("modules").isEmpty()) {
                throw new IllegalStateException("无法核对已开放的接入模块");
            }
            for (var module : root.path("modules")) {
                if (!module.isObject() || module.has("formalModuleKey")
                        && !module.path("formalModuleKey").asText("").matches("m_[0-9a-f]{32}")) {
                    throw new IllegalStateException("接入模块引用格式异常");
                }
                // Incremental reports may move the overall stage back to RETROFITTING.
                if (moduleKey.equals(module.path("formalModuleKey").asText())) return true;
            }
            return false;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法核对已开放的接入模块", invalid);
        }
    }
}
