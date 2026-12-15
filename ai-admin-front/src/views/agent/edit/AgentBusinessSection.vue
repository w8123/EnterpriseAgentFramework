<template>
  <WorkbenchPanel
    v-show="activeConfigSection === 'business'"
    id="agent-config-business"
    title="业务能力检索"
    description="助手可以直接查找员工有权使用的接口和页面，无需先绑定 Workflow。"
    density="compact"
  >
    <AgentSetting title="按需查找项目业务能力" help="关闭后保留设置，已绑定的 Workflow 和 Skill 仍可使用。">
      <el-switch v-model="useProjectCapabilities" aria-label="按需查找项目业务能力" />
    </AgentSetting>
    <AgentBusinessDiscovery
      v-if="useProjectCapabilities && activeSection === 'config' && activeConfigSection === 'business'"
      v-model="entryConfigText"
      :project-code="form.projectCode"
    />
  </WorkbenchPanel>
</template>

<script setup lang="ts">
import AgentSetting from './AgentSetting.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import AgentBusinessDiscovery from './AgentBusinessDiscovery.vue'
import { useAgentEditorContext } from './useAgentEditor'

const { activeSection, activeConfigSection, useProjectCapabilities, entryConfigText, form } = useAgentEditorContext()
</script>
