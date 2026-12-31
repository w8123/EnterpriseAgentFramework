<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowRight } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import SemanticEvidence from '@/components/semantics/SemanticEvidence.vue'
import type { BusinessResource } from '@/api/projectBusinessResources'
import type { ObjectInsight } from './semanticInsights'

const props = defineProps<{ insight: ObjectInsight; keyword: string }>()
defineEmits<{ jump: [row: BusinessResource]; metric: [key: string] }>()
const definition = computed(() => props.insight.definition)
const expanded = ref({ providers: false, consumers: false })
const headings = { providers: '提供标识能力', consumers: '使用标识能力' }
const groups = computed(() => {
  const query = props.keyword.trim().toLowerCase()
  const matches = (row: BusinessResource) => [row.title, row.qualifiedName].some(text => text?.toLowerCase().includes(query))
  return (['providers', 'consumers'] as const).map(direction => {
    const links = [...props.insight[direction].values()]
    if (query) links.sort((a, b) => Number(matches(b.row)) - Number(matches(a.row)))
    return { direction, total: links.length, links: expanded.value[direction] ? links : links.slice(0, 4) }
  })
})
</script>

<template>
  <div class="object-links">
    <section>
      <h3>{{ definition.name }} <code>{{ definition.key }}</code></h3>
      <p v-if="definition.aliases?.length">又称 {{ definition.aliases.join('、') }}</p>
      <p v-if="definition.summary">{{ definition.summary }}</p>
      <div v-for="id in definition.identifiers" :key="id.key" class="identifier">
        <span>{{ id.name }}</span> <code>{{ id.key }}</code>
        <el-tag v-if="id.lookupOnly" size="small" effect="plain" type="info">仅限局部查询</el-tag>
        <p v-if="id.description">{{ id.description }}</p>
      </div>
    </section>
    <section v-for="{ direction, total, links } in groups" :key="direction">
      <h4>{{ headings[direction] }} <span>{{ total }}</span></h4>
      <p v-if="!total">当前范围暂无关联</p>
      <div v-for="{ row, identifiers, suspended } in links" :key="row.subjectType + row.qualifiedName" class="link">
        <LiquidGlassButton link type="primary" :title="row.qualifiedName"
          :aria-label="headings[direction] + ' ' + (row.title || row.qualifiedName)" @click="$emit('jump', row)">
          {{ row.title || row.qualifiedName }} <el-icon aria-hidden="true"><ArrowRight /></el-icon>
        </LiquidGlassButton>
        <p>{{ [...identifiers].map(id => id.name).join('、') }}</p>
        <p v-if="suspended" class="warning">分歧未决，暂停自动绑定</p>
      </div>
      <LiquidGlassButton v-if="total > 4" link :aria-expanded="expanded[direction]"
        @click="expanded[direction] = !expanded[direction]">
        {{ expanded[direction] ? '收起' : '展开全部 ' + total + ' 项' }}
      </LiquidGlassButton>
    </section>
    <section v-if="definition.perspectives?.length" class="perspectives">
      <h4>分析视角与关联词条</h4>
      <div v-for="view in definition.perspectives" :key="view.key" class="perspective link">
        <strong>{{ view.name }}</strong>
        <span v-if="view.aliases?.length">又称 {{ view.aliases.join('、') }}</span>
        <template v-for="key in view.metricKeys" :key="key">
          <LiquidGlassButton v-if="insight.metrics.has(key)" link type="primary"
            :aria-label="'查看指标 ' + insight.metrics.get(key)?.term" @click="$emit('metric', key)">
            {{ insight.metrics.get(key)?.term }}
          </LiquidGlassButton>
          <span v-else class="warning">未登记指标 {{ key }}</span>
        </template>
        <SemanticEvidence :items="view.evidence" />
      </div>
    </section>
  </div>
</template>

<style scoped>
.object-links { width: 100%; display: grid; grid-template-columns: minmax(0, 1fr); gap: var(--layout-section-gap); }
section { display: grid; min-width: 0; gap: 6px; align-content: start; justify-items: start; }
section + section { border-top: 1px solid var(--border-divider); padding-top: var(--layout-section-gap); }
h3, h4, p { margin: 0; line-height: 1.55; }
h3 { font-size: 15px; }
h4 { font-size: 13px; }
h4 span, code, p { color: var(--text-secondary); font-size: 12px; font-weight: 400; }
code { margin-inline-start: 4px; }
.identifier { font-size: 13px; line-height: 1.7; }
.identifier .el-tag { margin-inline-start: 6px; }
.link { min-width: 0; }
.perspectives { grid-column: 1 / -1; }
.perspective { display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px 12px; font-size: 13px; overflow-wrap: anywhere; }
.perspective span { color: var(--text-secondary); font-size: 12px; }
.link .liquid-glass-button { padding: 0; text-align: left; line-height: 1.55; white-space: normal; max-width: 100%; height: auto; color: var(--brand-on-surface); }
.link .el-icon { margin-inline-start: 4px; flex: none; }
.warning { color: var(--status-warning); }
</style>
