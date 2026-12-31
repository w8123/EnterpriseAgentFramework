<template>
  <AppDrawer
    v-model="advancedSettingsVisible"
    title="高级运行设置"
    description="大多数 Agent 保持默认值即可。修改后会和当前配置一起保存。"
    size="720px"
    append-to-body
  >
    <div class="form-grid two">
      <el-form-item label="运行时引擎" class="wide">
        <el-input model-value="AgentScope Java" disabled />
      </el-form-item>
      <el-form-item label="单次 Workflow 超时（秒）">
        <el-input-number v-model="workflowTimeoutSeconds" :min="5" :max="300" />
      </el-form-item>
      <el-form-item label="页面动作执行超时（秒）">
        <el-input-number v-model="pageBridgeTimeoutSeconds" :min="5" :max="120" />
      </el-form-item>
    </div>
    <LiquidGlassNotice
      class="advanced-settings-note"
      type="info"
      title="执行步数、计划调用上限、总超时与运行策略已在「对话与决策」面板统一维护。"
      source="backdrop"
    />

    <el-form-item label="自定义策略（JSON）">
      <el-input
        v-model="policyText"
        type="textarea"
        :rows="6"
        placeholder='策略 JSON，如 {"allowedTenantIds":["default"],"permissionRoles":{"team:read":["operator"]},"irreversibleMode":"DENY"}'
      />
    </el-form-item>
    <template #footer>
      <LiquidGlassButton type="primary" @click="advancedSettingsVisible = false">完成</LiquidGlassButton>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import AppDrawer from '@/components/common/AppDrawer.vue'
import { useAgentEditorContext } from './useAgentEditor'
import { LiquidGlassNotice, LiquidGlassButton } from '@/components/common/liquid-glass'

const {
  advancedSettingsVisible,
  policyText,
  workflowTimeoutSeconds,
  pageBridgeTimeoutSeconds,
} = useAgentEditorContext()

</script>

<style scoped lang="scss">
.form-grid {
  min-width: 0;
}

.form-grid {
  display: grid;
  gap: var(--section-gap);
}

.form-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.wide {
  grid-column: span 2;
}

.advanced-settings-note {
  margin-bottom: var(--section-gap);
}

@media (max-width: 960px) {
  .form-grid.two {
      grid-template-columns: 1fr;
    }

  .wide {
      grid-column: auto;
    }
}
</style>
