package com.enterprise.ai.runtime.eval;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/** Project policy for automatic creation of read-only review drafts. */
@Component
@RequiredArgsConstructor
public class RuntimeProjectEvalSettingLookup {

    private final RuntimeProjectEvalSettingMapper settingMapper;

    /** Recheck after scanning, holding the policy row until the draft transaction completes. */
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean lockAutoDraftEnabled(String projectCode) {
        if (!StringUtils.hasText(projectCode)) return false;
        var setting = settingMapper.selectOne(Wrappers.<RuntimeProjectEvalSettingEntity>lambdaQuery()
                .eq(RuntimeProjectEvalSettingEntity::getProjectCode, projectCode.trim()).last("FOR UPDATE"));
        return setting != null && Boolean.TRUE.equals(setting.getAutoDraftReadonlyFlows());
    }

    /** Systems whose administrator opted in to automatic read-only flow drafts. */
    public List<String> autoDraftProjects() {
        return settingMapper.selectList(Wrappers.<RuntimeProjectEvalSettingEntity>lambdaQuery()
                        .eq(RuntimeProjectEvalSettingEntity::getAutoDraftReadonlyFlows, true))
                .stream().map(RuntimeProjectEvalSettingEntity::getProjectCode).toList();
    }

    /** Toggles automatic read-only draft creation for one system without altering its eval schedule. */
    public boolean updateAutoDraftReadonlyFlows(String projectCode, boolean enabled, String actor) {
        if (!StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("projectCode is required");
        }
        if (!StringUtils.hasText(actor)) throw new IllegalArgumentException("updatedBy is required");
        String code = projectCode.trim();
        RuntimeProjectEvalSettingEntity existing = settingMapper.selectById(code);
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        if (existing == null) {
            RuntimeProjectEvalSettingEntity created = new RuntimeProjectEvalSettingEntity();
            created.setProjectCode(code);
            created.setAutoDraftReadonlyFlows(enabled);
            created.setUpdatedBy(actor.trim());
            created.setUpdatedAt(now);
            requireApplied(settingMapper.insert(created));
        } else {
            requireApplied(settingMapper.update(null, Wrappers.<RuntimeProjectEvalSettingEntity>lambdaUpdate()
                    .eq(RuntimeProjectEvalSettingEntity::getProjectCode, code)
                    .set(RuntimeProjectEvalSettingEntity::getAutoDraftReadonlyFlows, enabled)
                    .set(RuntimeProjectEvalSettingEntity::getUpdatedBy, actor.trim())
                    .set(RuntimeProjectEvalSettingEntity::getUpdatedAt, now)));
        }
        return enabled;
    }

    private static void requireApplied(int affected) {
        if (affected != 1) throw new IllegalStateException("Read-only draft policy update was not applied");
    }
}
