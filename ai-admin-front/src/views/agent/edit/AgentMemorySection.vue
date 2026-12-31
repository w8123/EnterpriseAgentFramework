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
      <AgentSetting
        v-if="memoryPolicy.sessionMemoryEnabled"
        title="长对话自动压缩"
        help="开启后，逼近消息窗口上限或上下文超长时自动将早期轮次压缩为安全历史摘要，避免直接截断丢失前序约束。"
      >
        <el-switch v-model="memoryPolicy.sessionCompactionEnabled" aria-label="长对话自动压缩" />
      </AgentSetting>
      <h3>个人记忆</h3>
      <AgentSetting title="读取个人记忆" help="常驻偏好自动带入，工作备注与事实按问题双轨召回并支持助手按需检索（项目层记忆严格按当前项目隔离）。">
        <el-switch v-model="memoryPolicy.personalMemoryRead" aria-label="读取个人记忆" />
      </AgentSetting>
      <AgentSetting title="写入个人记忆" help="开启后，当用户明确提出记住、更正或忘掉习惯与备注时，助手可通过受控工具同步更新个人或当前项目记忆。">
        <el-select v-model="memoryPolicy.personalMemoryWrite" aria-label="写入个人记忆" class="memory-policy-form__select">
          <el-option label="关闭" value="OFF" />
          <el-option label="仅用户明确要求（支持对话内记住 / 修改 / 删除）" value="EXPLICIT" />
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
