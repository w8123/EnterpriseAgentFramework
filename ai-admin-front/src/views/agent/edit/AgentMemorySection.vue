<template>
  <WorkbenchPanel
    v-show="activeConfigSection === 'memory'"
    id="agent-config-memory"
    class="memory-panel"
    title="记忆设置"
    density="compact"
  >
    <div class="settings-list">
      <AgentSetting title="会话记忆" help="开启后，助手会结合本次对话的上下文回答。关闭后，每轮独立回答。">
        <el-switch v-model="memoryPolicy.sessionMemoryEnabled" aria-label="会话记忆" />
      </AgentSetting>
      <AgentSetting v-if="memoryPolicy.sessionMemoryEnabled" title="最近消息条数" help="保留的消息越多，每轮消耗的模型 Token 越多。">
        <el-input-number v-model="memoryPolicy.sessionMemoryWindow" aria-label="最近消息条数" :min="4" :max="100" :step="2" controls-position="right" />
      </AgentSetting>
      <h3>个人记忆</h3>
      <AgentSetting title="读取个人记忆" help="只读取当前用户在不同 Agent 间共享的偏好和事实。">
        <el-switch v-model="memoryPolicy.personalMemoryRead" aria-label="读取个人记忆" />
      </AgentSetting>
      <AgentSetting title="写入个人记忆" help="用户可以在「我的记忆」里编辑或删除已写入的内容。">
        <el-select v-model="memoryPolicy.personalMemoryWrite" aria-label="写入个人记忆" class="memory-policy-form__select">
          <el-option label="关闭" value="OFF" />
          <el-option label="仅用户明确要求（如“记住……”）" value="EXPLICIT" />
          <!-- 旧版本的「明确要求 + 自动候选」：候选已取消，效果等同于仅明确要求。 -->
          <el-option
            v-if="memoryPolicy.personalMemoryWrite === 'EXPLICIT_AND_CANDIDATE'"
            label="仅用户明确要求（旧设置）"
            value="EXPLICIT_AND_CANDIDATE"
          />
        </el-select>
      </AgentSetting>
    </div>
  </WorkbenchPanel>
</template>

<script setup lang="ts">
import AgentSetting from './AgentSetting.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { useAgentEditorContext } from './useAgentEditor'

const {
  activeConfigSection,
  memoryPolicy,
} = useAgentEditorContext()
</script>

<style scoped lang="scss">
h3 { margin:14px 0 2px; font-size:15px; }
.memory-policy-form__select {
  width: 100%;
  max-width: 360px;
}
</style>
