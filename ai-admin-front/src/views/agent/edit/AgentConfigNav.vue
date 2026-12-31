<template>
  <div class="agent-nav">
    <div class="rail" @keydown="navigate">
      <LiquidGlassNav source="wallpaper" aria-label="智能体配置">
        <button v-for="item in primaryTabs" :id="'tab-' + item.key" :key="item.key" type="button"
          :class="{ 'is-active': item.key === activeConfigSection }"
          :aria-pressed="item.key === activeConfigSection" :title="item.label"
          :data-testid="'agent-nav-' + item.key" @click="showConfigSection(item.key)">
          <el-icon><component :is="item.icon" /></el-icon>
          {{ item.label }}
          <small v-if="'count' in item && item.count" :class="{ stale: item.key === 'workflows' && staleWorkflowTools.length }">{{ item.count }}</small>
        </button>
      </LiquidGlassNav>
    </div>
    <el-dropdown trigger="click" placement="bottom-end" max-height="65vh">
      <LiquidGlassButton source="wallpaper" :icon="activeExtra?.icon ?? Operation">
        全部配置<template v-if="activeExtra"> · {{ activeExtra.label }}</template>
      </LiquidGlassButton>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item v-for="item in [...extraSections, ...primaryTabs]" :key="item.key"
            :divided="item === primaryTabs[0]" :aria-current="item.key === activeConfigSection"
            :icon="item.key === activeConfigSection ? Check : item.icon" @click="showConfigSection(item.key)">
            {{ item.label }}
            <small v-if="'count' in item && item.count">{{ item.count }}</small>
          </el-dropdown-item>
          <el-dropdown-item v-if="isNew || canWriteAgent" divided @click="showConfigSection('basic')">基本信息</el-dropdown-item>
          <el-dropdown-item :divided="!isNew && !canWriteAgent" @click="advancedSettingsVisible = true">高级运行设置</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
    <el-dropdown v-if="canWriteAgent" trigger="click">
      <LiquidGlassButton source="wallpaper" :icon="Plus" type="primary">添加能力</LiquidGlassButton>
      <template #dropdown>
        <el-dropdown-menu>
          <el-dropdown-item @click="showConfigSection('business')">选择项目能力</el-dropdown-item>
          <el-dropdown-item @click="showConfigSection('market')">添加市场 API</el-dropdown-item>
          <el-dropdown-item @click="showConfigSection('workflows'); openWorkflowPicker()">添加 Workflow</el-dropdown-item>
          <el-dropdown-item :disabled="isNew" @click="showConfigSection('knowledge'); openKnowledgePicker()">添加知识库</el-dropdown-item>
          <el-dropdown-item v-if="canBindSkills" @click="showConfigSection('skills'); openSkillPicker()">添加 Skill</el-dropdown-item>
          <el-dropdown-item v-if="canBindRemote" @click="showConfigSection('remote'); openA2aBindingDialog()">添加协作 Agent</el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Box, ChatDotRound, Check, Coin, Grid, Link, Lock, Opportunity, Operation, Plus, Promotion, Reading, Share, Shop, User } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassNav } from '@/components/common/liquid-glass'
import { useAgentEditorContext } from './useAgentEditor'

const { activeConfigSection, showConfigSection, generalWorkflowEntries, knowledgeTools, skillBindings,
  remoteAgentBindings, handoffAgents, staleWorkflowTools, canWriteAgent, canBindSkills, canBindRemote, isNew, independentAgent,
  openWorkflowPicker, openSkillPicker, openKnowledgePicker, openA2aBindingDialog, advancedSettingsVisible } = useAgentEditorContext()

const primaryTabs = computed(() => [
  { key: 'decision', label: '对话与决策', icon: ChatDotRound },
  { key: 'business', label: '项目能力', icon: Grid },
  { key: 'market', label: 'API 市场', icon: Shop },
  { key: 'workflows', label: '流程调用', icon: Share, count: generalWorkflowEntries.value.length },
  { key: 'knowledge', label: '知识问答', icon: Reading, count: knowledgeTools.value.length },
  { key: 'skills', label: '技能绑定', icon: Link, count: skillBindings.value.length },
  { key: 'sandbox', label: '沙箱', icon: Box },
  { key: 'memory', label: '记忆', icon: Coin },
] as const)

const extraSections = computed(() => ([
  { key: 'plugins', label: '插件扩展', icon: Operation },
  { key: 'remote', label: '协作', icon: User, count: remoteAgentBindings.value.length + handoffAgents.value.length },
  { key: 'executor', label: '任务委派', icon: Promotion },
  { key: 'middleware', label: '钩子与护栏', icon: Lock },
  { key: 'suggestions', label: '流程改进', icon: Opportunity },
] as const).filter(item => item.key !== 'remote' || !independentAgent.value))
const activeExtra = computed(() => extraSections.value.find(item => item.key === activeConfigSection.value))

function navigate(e: KeyboardEvent) {
  const buttons = Array.from((e.currentTarget as HTMLElement).querySelectorAll('button'))
  const index = buttons.indexOf(e.target as HTMLButtonElement)
  const n = buttons.length
  const next = ({ ArrowLeft: (index+n-1)%n, ArrowRight: (index+1)%n, Home: 0, End: n-1 } as Record<string, number>)[e.key]
  if (index < 0 || next === undefined) return
  e.preventDefault()
  buttons[next]?.click()
  buttons[next]?.focus({ preventScroll: true })
}
</script>

<style scoped>
.agent-nav { display:flex; flex-wrap:wrap; align-items:center; gap:10px; min-width:0; flex:none; container-type:inline-size; }
.rail { min-width:0; margin-right:auto; }
.rail :deep(.liquid-glass-nav__items) { gap:1px; }
.rail .liquid-glass-nav button { flex:none; white-space:nowrap; padding:5px 11px; gap:6px; min-height:36px; }
small { border-radius:6px; background:var(--brand-selected-bg); padding:1px 5px; font-size:11px; position:relative; }
.el-dropdown-menu__item small { margin-left:8px; line-height:1.4; }
.stale::after { content:''; position:absolute; right:-2px; top:-1px; width:6px; height:6px; border-radius:50%; background:var(--el-color-warning); }
@container (max-width:1100px) { .rail .liquid-glass-nav button { padding-inline:7px; gap:4px; } }
@container (max-width:1020px) { .rail .el-icon { display:none; } }
@container (max-width:880px) { .rail { width:100%; } }
@container (max-width:570px) {
  .rail .liquid-glass-nav { border-radius:var(--radius-xl); }
  .rail .liquid-glass-nav button { flex:1 0 auto; padding-inline:5px; }
}
@container (max-width:340px) {
  .agent-nav :deep(.el-button .el-icon) { display:none; }
  .agent-nav :deep(.el-button .el-icon + span) { margin-inline-start:0; }
}
@media(max-width:1000px) { .agent-nav { gap:6px; } }
</style>
