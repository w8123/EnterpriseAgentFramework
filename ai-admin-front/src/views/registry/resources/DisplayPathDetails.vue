<script setup lang="ts">
import { computed } from 'vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import SemanticEvidence from '@/components/semantics/SemanticEvidence.vue'
import type { BusinessResource } from '@/api/projectBusinessResources'
import { displayStatuses, parameterSources } from './displayInventory'
import { termTypes, type DisplayNode, type DisplayPath, type Relation } from './displayPath'

const props = defineProps<{ path: DisplayPath; panel: DisplayNode; field: number; canManage: boolean; canAnalyze: boolean }>()
const emit = defineEmits<{ term: [key: string]; jump: [resource: BusinessResource]; impact: [relation: Relation]; edit: [] }>()
const item = computed(() => props.path.row)
const term = computed(() => props.path.term)
const binding = computed(() => props.path.sources[props.field]?.binding)
const capability = computed(() => props.path.sources[props.field]?.capability)
</script>

<template>
  <div class="evidence">
    <p v-if="item.status !== 'MAPPED'" class="warn">{{ item.statusReason || '数据来源尚未核实，以下内容仅供排查。' }}</p>
    <p v-else>已核实字段绑定，助手可执行范围和实际结果仍需单独验证。</p>
    <dl>
      <template v-if="panel === 'page' || panel === 'item'">
        <dt>页面位置</dt>
        <dd>{{ path.pageTitle || '未登记页面' }} {{ item.component }}</dd>
        <dd v-if="item.routePath"><code>{{ item.routePath }}</code></dd>
        <dd v-if="path.pageWarning" class="warn">{{ path.pageWarning }}</dd>
      </template>
      <template v-if="panel === 'term' || panel === 'item'">
        <dt>业务词条</dt>
        <dd v-if="term"><b>{{ term.term }}</b> · {{ termTypes[term.category] }} · {{ path.association }}</dd>
        <dd v-else>{{ item.termKey ? '未找到对应的项目词条' : '未关联' }}</dd>
        <template v-if="item.termKey && panel === 'term'">
          <dt>词条标识</dt><dd><code>{{ item.termKey }}</code></dd>
          <template v-if="term?.unit"><dt>词条单位</dt><dd>{{ term.unit }}</dd></template>
          <template v-if="term?.definition"><dt>词条定义</dt><dd>{{ term.definition }}</dd></template>
          <dd v-if="term?.evidence?.length"><SemanticEvidence :items="term.evidence" /></dd>
        </template>
      </template>
      <dt>页面数据项 · {{ path.purpose }}</dt>
      <dd><b>{{ item.title }}</b>{{ item.unit ? '（' + item.unit + '）' : '' }}{{ item.humanLocked ? ' · 人工锁定' : '' }}</dd>
      <template v-if="item.aggregation"><dt>{{ term?.category === 'METRIC' ? '统计口径' : '取值规则' }}</dt><dd>{{ item.aggregation }}</dd></template>
      <template v-if="item.scope || item.object"><dt>适用范围</dt><dd>{{ item.scope }} {{ item.object }}</dd></template>
      <template v-if="item.transform || item.formula">
        <dt>转换规则</dt><dd>{{ item.transform }} {{ item.formula }}</dd>
      </template>
      <dd v-if="item.evidence?.length"><SemanticEvidence :items="item.evidence" /></dd>
      <dt>返回字段 · {{ displayStatuses[item.status] }}</dt>
      <dd><code>{{ binding?.path || '未登记字段绑定' }}</code></dd>
      <template v-if="binding">
        <dt>业务能力</dt>
        <dd>{{ capability?.title }} {{ binding.usageKey || '默认用法' }}</dd>
        <dd><code>{{ binding.qualifiedName }}</code></dd>
        <dd v-if="!capability" class="warn">当前资源目录无法核实此来源。</dd>
        <dt v-if="binding.parameters?.length">参数来源</dt>
        <dd v-for="arg in binding.parameters" :key="arg.name">{{ arg.name }} ← {{ parameterSources[arg.source] }} {{ arg.description }}</dd>
        <template v-if="binding.contractHash"><dt>契约指纹</dt><dd><code>{{ binding.contractHash }}</code></dd></template>
        <dd v-if="binding.evidence?.length"><SemanticEvidence :items="binding.evidence" /></dd>
      </template>
      <dt>来源修订</dt>
      <dd>{{ item.sourceRevision || '未知' }} · {{ item.batch || '未标注批次' }} · {{ item.module || '未归类' }}</dd>
    </dl>
    <div class="detail-btns">
      <LiquidGlassButton v-if="panel === 'term' && term" link type="primary" @click="emit('term', term.key)">查看业务词条</LiquidGlassButton>
      <LiquidGlassButton v-if="panel === 'page' && path.pageResource" link type="primary" @click="emit('jump', path.pageResource)">查看页面</LiquidGlassButton>
      <LiquidGlassButton v-if="capability && (panel === 'cap' || panel === 'field')" link type="primary" @click="emit('jump', capability)">查看业务能力</LiquidGlassButton>
      <LiquidGlassButton v-if="canAnalyze" link type="primary" @click="emit('impact', panel === 'item' ? 'field' : panel)">影响分析</LiquidGlassButton>
      <LiquidGlassButton v-if="canManage" link type="primary" @click="emit('edit')">核对与修订</LiquidGlassButton>
    </div>
  </div>
</template>

<style scoped>
.evidence, dl { display: grid; gap: 5px; margin: 0; }
dt, p { color: var(--text-secondary); font-size: 12px; line-height: 1.65; margin: 0; }
dt { margin-top: 9px; }
dd { margin: 0; font-size: 14px; line-height: 1.6; }
.warn { color: var(--status-warning); }
.detail-btns { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; border-top: 1px solid var(--border-divider); margin-top: 8px; padding-block: 12px; }
code { font: 13px/1.55 Consolas,monospace; overflow-wrap: anywhere; color: var(--brand-on-surface); }
</style>
