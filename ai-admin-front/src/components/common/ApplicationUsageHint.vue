<script setup lang="ts">
import { computed } from 'vue'
import type { ApplicationKind } from '@/auth/independentResources'

const props = defineProps<{ kind: ApplicationKind; id?: string }>()
const key = computed(() => props.id ? props.kind + ':' + props.id : '')
</script>

<template>
  <el-popover trigger="click" placement="bottom-start" :width="330">
    <template #reference><el-button link type="primary" size="small">模型授权与限额</el-button></template>
    <div class="usage-hint">
      <strong v-if="key">应用 ID · {{ id }}</strong>
      <strong v-else>先保存草稿以获取应用 ID</strong>
      <div>请模型负责人在「资源授权」中向该应用授予使用权。</div>
      <div>再请全局模型管理员在「模型服务 → 用量与限额」设置该应用的限额。</div>
      <code v-if="key">{{ key }}</code>
      <div>选择「拦截调用」，每分钟请求或每日请求至少一项须为正数。可叠加 Token 上限和月预算，预算币种需与模型计价币种一致。</div>
    </div>
  </el-popover>
</template>

<style scoped>
.usage-hint { display: grid; gap: 8px; overflow-wrap: anywhere; }
code { user-select: all; color: var(--text-primary); }
</style>
