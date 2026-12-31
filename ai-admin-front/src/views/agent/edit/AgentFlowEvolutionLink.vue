<script setup lang="ts">
import { useRouter } from 'vue-router'
import { LiquidGlassButton } from '@/components/common/liquid-glass'

const props = defineProps<{ agentId: string; projectCode: string; disabled?: boolean }>()
const router = useRouter()
function openWorkspace() {
  if (props.disabled || !props.agentId || !props.projectCode) return
  const target = router.resolve({
    path: '/evolution', query: { evolutionSystem: props.projectCode, evolutionAgent: props.agentId },
  })
  window.open(target.href, '_blank', 'noopener')
}
</script>

<template>
  <section class="agent-improvement">
    <strong>流程改进</strong>
    <p>按当前助手查看运行样本、改进已有流程或提炼新流程。发布前请核对草稿和评测结果。</p>
    <p v-if="disabled">请先保存修改并结束调试。</p>
    <LiquidGlassButton type="primary" :disabled="disabled" @click="openWorkspace">查看此助手的改进事项</LiquidGlassButton>
  </section>
</template>

<style scoped>
.agent-improvement { padding: 16px; color: var(--text-primary); }
.agent-improvement p { color: var(--text-secondary); font-size: 14px; line-height: 1.6; }
</style>
