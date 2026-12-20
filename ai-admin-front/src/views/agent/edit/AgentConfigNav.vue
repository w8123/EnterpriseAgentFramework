<template>
  <div class="agent-nav">
    <div ref="rail" class="rail" @keydown="navigate">
      <LiquidGlassNav source="wallpaper" aria-label="智能体配置">
        <button v-for="item in tabs" :id="'tab-' + item.key" :key="item.key" type="button"
          :class="{ 'is-active': item.key === activeConfigSection }"
          :aria-pressed="item.key === activeConfigSection" :title="item.label"
          :data-testid="'agent-nav-' + item.key" @click="showConfigSection(item.key)">
          <el-icon><component :is="item.icon" /></el-icon>
          {{ item.label }}
          <small v-if="'count' in item && item.count" :class="{ stale: item.key === 'workflows' && staleWorkflowTools.length }">{{ item.count }}</small>
        </button>
      </LiquidGlassNav>
    </div>
    <el-dropdown trigger="click">
      <LiquidGlassButton source="wallpaper" :icon="Operation">全部配置</LiquidGlassButton>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item v-if="isNew || canWriteAgent" @click="showConfigSection('basic')">基本信息</el-dropdown-item>
          <el-dropdown-item v-for="item in tabs" :key="item.key" @click="showConfigSection(item.key)" :icon="item.icon">{{ item.label }}</el-dropdown-item>
          <el-dropdown-item divided @click="advancedSettingsVisible = true">高级运行设置</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
    <el-dropdown v-if="canWriteAgent" trigger="click">
      <LiquidGlassButton source="wallpaper" :icon="Plus" type="primary">添加能力</LiquidGlassButton>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item @click="showConfigSection('business')">选择项目业务能力</el-dropdown-item>
          <el-dropdown-item @click="showConfigSection('workflows'); openWorkflowPicker()">添加 Workflow</el-dropdown-item>
          <el-dropdown-item :disabled="isNew" @click="showConfigSection('knowledge'); openKnowledgePicker()">添加知识库</el-dropdown-item>
          <el-dropdown-item v-if="canBindSkills" @click="showConfigSection('skills'); openSkillPicker()">添加 Skill</el-dropdown-item>
          <el-dropdown-item :disabled="isNew" @click="showConfigSection('remote'); openA2aBindingDialog()">添加协作 Agent</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Box, ChatDotRound, Coin, Grid, Link, Lock, Opportunity, Operation, Plus, Promotion, Reading, Share, User } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassNav } from '@/components/common/liquid-glass'
import { useAgentEditorContext } from './useAgentEditor'

const { activeConfigSection, showConfigSection, generalWorkflowEntries, knowledgeTools, skillBindings,
  remoteAgentBindings, handoffAgents, staleWorkflowTools, canWriteAgent, canBindSkills, isNew,
  openWorkflowPicker, openSkillPicker, openKnowledgePicker, openA2aBindingDialog, advancedSettingsVisible } = useAgentEditorContext()

const tabs = computed(() => [
  { key: 'decision', label: '对话与决策', icon: ChatDotRound },
  { key: 'business', label: '能力管理', icon: Grid },
  { key: 'workflows', label: '流程调用', icon: Share, count: generalWorkflowEntries.value.length },
  { key: 'knowledge', label: '知识问答', icon: Reading, count: knowledgeTools.value.length },
  { key: 'skills', label: '技能绑定', icon: Link, count: skillBindings.value.length },
  { key: 'plugins', label: '插件扩展', icon: Operation },
  { key: 'remote', label: '协作', icon: User, count: remoteAgentBindings.value.length + handoffAgents.value.length },
  { key: 'sandbox', label: '沙箱', icon: Box },
  { key: 'executor', label: '任务委派', icon: Promotion },
  { key: 'memory', label: '记忆', icon: Coin },
  { key: 'middleware', label: '钩子与护栏', icon: Lock },
  { key: 'suggestions', label: '沉淀建议', icon: Opportunity },
] as const)

const rail = ref<HTMLElement>()
function reveal() {
  const bar = rail.value?.querySelector('.liquid-glass-nav__items')
  const target = bar?.querySelector('button.is-active')?.getBoundingClientRect()
  if (!bar || !target) return
  const bounds = bar.getBoundingClientRect()
  if (target.left < bounds.left || target.right > bounds.right) bar.scrollLeft += (target.left + target.right - bounds.left - bounds.right) / 2
}
function navigate(e: KeyboardEvent) {
  const buttons = Array.from(rail.value!.querySelectorAll('button'))
  const index = buttons.indexOf(e.target as HTMLButtonElement)
  const n = buttons.length
  const next = ({ ArrowLeft: (index+n-1)%n, ArrowRight: (index+1)%n, Home: 0, End: n-1 } as Record<string, number>)[e.key]
  if (index < 0 || next === undefined) return
  e.preventDefault()
  buttons[next]?.click()
  buttons[next]?.focus({ preventScroll: true })
}
let observer: ResizeObserver | undefined
onMounted(() => {
  if (rail.value && typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(reveal)
    observer.observe(rail.value)
  }
})
onUnmounted(() => observer?.disconnect())
watch(activeConfigSection, reveal, { flush: 'post' })
</script>

<style scoped>
.agent-nav { display:flex; align-items:center; gap:10px; min-width:0; flex:none; container-type:inline-size; }
.rail { min-width:0; margin-right:auto; }
.rail :deep(.liquid-glass-nav__items) { flex-wrap:nowrap; gap:1px; overflow-x:auto; scrollbar-width:thin; }
.rail .liquid-glass-nav button { flex:none; white-space:nowrap; padding:5px 11px; gap:6px; min-height:36px; }
small { border-radius:6px; background:var(--brand-selected-bg); padding:1px 5px; font-size:11px; position:relative; }
.stale::after { content:''; position:absolute; right:-2px; top:-1px; width:6px; height:6px; border-radius:50%; background:var(--el-color-warning); }
@container (max-width:1360px) { .rail .liquid-glass-nav button { padding-inline:7px; gap:4px; } }
@container (max-width:1210px) { .rail .el-icon { display:none; } }
@container (max-width:1030px) { .rail .liquid-glass-nav button { padding-inline:5px; } }
@media(max-width:1050px) { .agent-nav { flex-wrap:wrap; gap:6px; } .rail { width:100%; } }
</style>
