<template>
  <div class="memory-status">
    <template v-if="state?.ready">
      <span class="account">{{ state.accountLabel }}</span>
      <span class="read" :class="{ enabled: state.readEnabled }">{{ state.readEnabled ? '读取已开启' : '读取已关闭' }}</span>
      <span v-if="!state.writeEnabled">对话保存已关闭</span>
      <span v-if="state.sharingLabel"><el-icon aria-hidden="true"><Link /></el-icon>{{ state.sharingLabel }}</span>
    </template>
    <span v-else>管理 AI 可以参考的偏好和工作资料</span>
  </div>
</template>
<script setup lang="ts">
import { Link } from '@element-plus/icons-vue'
defineProps<{ state?: { ready: boolean; accountLabel: string; readEnabled: boolean; writeEnabled: boolean; sharingLabel: string } }>()
</script>
<style scoped>
.memory-status, .memory-status span { display: flex; align-items: center; gap: 6px; }
.memory-status { color: var(--text-secondary); flex-wrap: wrap; gap: 6px 16px; font-size: 13px; }
.account { overflow-wrap: anywhere; }
.read::before { content: ''; height: 7px; width: 7px; border-radius: 50%; background: var(--text-muted); }
.read.enabled::before { background: var(--status-success); }
</style>
