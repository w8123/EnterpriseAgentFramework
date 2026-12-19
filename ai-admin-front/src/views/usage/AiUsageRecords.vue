<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Connection } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassInput, LiquidGlassTable } from '@/components/common/liquid-glass'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_SKILL_READ } from '@/auth/platformAccess'
import { useMobileShell } from '@/utils/mobileShell'
import type { AiUsageReport, AiUsageOperation, EvidenceKind, EvidenceSelection } from '@/types/mcp'
import { useCatalogQuery } from '@/composables/useCatalogQuery'
import AiUsageEvidence from './AiUsageEvidence.vue'
import { approvalSummary, formatCount, formatDateTime, skillStatusLabels } from './aiUsageView'
import { useUsagePagination } from './useUsagePagination'

const props = defineProps<{ report: AiUsageReport; tab: string; loading: boolean }>()
const router = useRouter()
const { can } = usePlatformCan()
const isMobile = useMobileShell()
const catalog = useCatalogQuery('usage', ['operation', 'order'])
const evidence = ref<EvidenceSelection | null>(null)
const { currentPage, pageSize, pageRows, changePage } = useUsagePagination(() =>
  props.tab === 'operations' ? props.report.operationsTotal : props.report.skills.length,
)
const skills = computed(() => pageRows(props.report.skills))
const metrics = [
  { key: 'calls', title: '外部工具调用', kind: 'CALL', failures: 'failed' },
  { key: 'assistantCalls', title: '助手调用', kind: 'ASSISTANT', failures: 'assistantFailed' },
] as const

function open(row: AiUsageOperation, kind: EvidenceKind, failures = false) {
  if (props.loading) return
  const name = { CALL: '外部工具调用', ASSISTANT: '助手调用', APPROVAL: '写操作审批', CHAT: '对话' }[kind]
  evidence.value = { title: [row.label, name, failures && '失败记录'].filter(Boolean).join(' · '), kind, failures,
    tool: row.toolName, projectCode: row.projectCode || undefined, unassigned: !row.projectCode }
}
function submit(event?: KeyboardEvent | string) {
  if (typeof event !== 'string' && event?.isComposing) return
  if (catalog.filters.value.operation !== catalog.draft.operation.trim()) void catalog.applyField('operation')
}
</script>

<template>
  <div class="records-head">
    <template v-if="tab === 'operations'">
      <LiquidGlassInput v-model="catalog.draft.operation" class="operation-search" clearable
        placeholder="搜索操作、工具或系统" aria-label="搜索业务操作"
        @change="submit" @clear="submit" @keydown.enter="submit" />
      <LiquidGlassButton :type="catalog.filters.value.order === 'failed' ? 'primary' : 'default'"
        @click="catalog.applyField('order', catalog.filters.value.order === 'failed' ? '' : 'failed')">
        {{ catalog.filters.value.order === 'failed' ? '恢复按调用量排序' : '失败最多优先' }}
      </LiquidGlassButton>
      <p class="view-description">调用按发起入口分别统计。审批按申请时间统计，执行结果单列。点击数字查看记录。</p>
    </template>
    <template v-else>
      <p class="view-description">从运行生成 {{ formatCount(report.summary.capturedSkills) }} 个 Skill 版本，以下为最近 10 个。</p>
      <LiquidGlassButton v-if="!isMobile && can(PLATFORM_PERMISSION_SKILL_READ)" link type="primary"
        :icon="ArrowRight" @click="router.push('/skills')">查看 Skill 管理</LiquidGlassButton>
    </template>
  </div>
  <template v-if="tab === 'operations'">
    <LiquidGlassTable :current-page="currentPage" :page-size="pageSize" @change="changePage"
      :total="report.operationsTotal" :show-pagination="report.operationsTotal > 10"
      :page-sizes="[10, 20, 50]" :loading="loading" :empty="!report.operations.length"
      :body-layout="isMobile ? 'cards' : 'table'" pagination-label="业务操作分页"
      source="backdrop" presentation="collection" class="usage-data-table">
      <template #empty>
        <LiquidGlassEmptyState compact :icon="Connection"
          :title="catalog.filters.value.operation ? '没有匹配的操作' : '暂无业务操作'"
          description="可切换统计周期和业务系统，或清除搜索条件。" />
      </template>
      <div v-if="isMobile" class="mobile-usage-cards">
        <article v-for="row in report.operations" :key="`${row.projectCode}-${row.toolName}`" class="mobile-usage-card">
          <strong>{{ row.label }}</strong>
          <small>{{ row.systemName }} · {{ row.people }} 人使用</small>
          <div v-for="metric in metrics" :key="metric.key">
            <button class="number" :disabled="!row[metric.key]" @click="open(row,metric.kind)">{{ metric.title }} {{ row[metric.key] }}</button>
            <button v-if="row[metric.failures]" class="number danger" @click="open(row,metric.kind,true)">失败 {{ row[metric.failures] }}</button>
          </div>
          <button v-if="row.writes" class="number" @click="open(row,'APPROVAL')">审批 {{ row.writes }} · {{ approvalSummary(row.approvals) }}</button>
        </article>
      </div>
      <el-table v-else :data="report.operations" empty-text=" ">
        <el-table-column label="业务操作" min-width="205">
          <template #default="{ row }">
            <div class="cell-stack"><strong :title="row.toolName">{{ row.label }}</strong><small>{{ row.systemName }}</small></div>
          </template>
        </el-table-column>
        <el-table-column label="使用人数" width="90" align="right">
          <template #default="{ row }">{{ formatCount(row.people) }}</template>
        </el-table-column>
        <el-table-column v-for="metric in metrics" :key="metric.key" :label="metric.title" min-width="118" align="right">
          <template #default="{ row }">
            <div class="cell-stack">
              <button class="number" :disabled="!row[metric.key]" :aria-label="row.label + ' · ' + metric.title"
                @click="open(row,metric.kind)">{{ formatCount(row[metric.key]) }}</button>
              <button v-if="row[metric.failures]" class="number danger" @click="open(row,metric.kind,true)">失败 {{ formatCount(row[metric.failures]) }}</button>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="提交审批" width="96" align="right">
          <template #default="{ row }"><button class="number" :disabled="!row.writes" @click="open(row,'APPROVAL')">{{ row.writes }}</button></template>
        </el-table-column>
        <el-table-column label="审批与执行结果" min-width="176">
          <template #default="{ row }">
            <div v-if="row.writes" class="cell-stack">
              <span v-if="row.writes > row.approvals.failed">{{ approvalSummary({ ...row.approvals, failed: 0 }) }}</span>
              <button v-if="row.approvals.failed" class="number danger" @click="open(row,'APPROVAL',true)">执行失败 {{ row.approvals.failed }}</button>
            </div>
            <span v-else>—</span>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>
    <AiUsageEvidence v-model="evidence" :report="report" />
  </template>
  <div v-else class="skills-view">
    <LiquidGlassTable
      :current-page="currentPage"
      :page-size="pageSize"
      @change="changePage"
      :total="report.skills.length"
      :show-pagination="report.skills.length > pageSize"
      :page-sizes="[10, 20]"
      :loading="loading"
      :empty="!report.skills.length"
      body-layout="cards"
      pagination-label="沉淀 Skill 分页"
      source="backdrop"
      presentation="collection"
      class="usage-data-table"
    >
      <template #empty>
        <LiquidGlassEmptyState
          compact
          :icon="Connection"
          title="暂无沉淀的 Skill"
          description="在成功的 AI 工具调用记录或运行详情中，将可复用的操作生成 Skill。"
        >
          <LiquidGlassButton v-if="!isMobile" @click="router.push('/mcp-hub/call-logs')">
            查看调用记录
          </LiquidGlassButton>
        </LiquidGlassEmptyState>
      </template>
      <div class="skill-list">
        <article v-for="skill in skills" :key="`${skill.skillId}-${skill.version}`" class="skill-item">
          <div class="cell-stack">
            <LiquidGlassButton
              v-if="!isMobile && can(PLATFORM_PERMISSION_SKILL_READ)"
              link
              type="primary"
              @click="router.push('/skills/' + skill.skillId)"
            >
              {{ skill.displayName || skill.name }}
            </LiquidGlassButton>
            <strong v-else>{{ skill.displayName || skill.name }}</strong>
            <small>{{ skill.systemName }} · v{{ skill.version }}</small>
            <small>{{ skill.createdBy || '—' }} · {{ formatDateTime(skill.createdAt) }}</small>
          </div>
          <el-tag size="small" :type="skill.status === 'PUBLISHED' ? 'success' : 'info'" effect="light">
            {{ skillStatusLabels[skill.status] ?? skill.status }}
          </el-tag>
        </article>
      </div>
    </LiquidGlassTable>
  </div>
</template>

<style scoped lang="scss">
.operation-search { width: min(100%, 360px); }
.records-head > .view-description { flex: 1 1 300px; }
.number {
  font: inherit;
  background: transparent;
  padding: 1px 3px;
  cursor: pointer;
  border: 0;
  color: var(--text-link);
  font-variant-numeric: tabular-nums;
  text-align: inherit;
}
.number:hover:not(:disabled) { text-decoration: underline; }
.number:disabled { color: var(--text-muted); cursor: default; }
.number:focus-visible { outline: 2px solid var(--border-focus); }

.view-description {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
.records-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  justify-content: space-between;
}
.skill-list {
  display: grid;
  gap: 12px;
}
.skill-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-block: 14px;
  border-bottom: 1px solid var(--border-divider);
}
.skill-item > .el-tag {
  flex-shrink: 0;
}
.cell-stack {
  min-width: 0;
}
.cell-stack strong,
.cell-stack small {
  display: block;
  overflow-wrap: anywhere;
}
.cell-stack strong {
  color: var(--text-primary);
  font-weight: 600;
}
.cell-stack small {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}
.mobile-usage-cards {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.mobile-usage-card {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 11px 13px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
}
.mobile-usage-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.mobile-usage-card__head strong {
  min-width: 0;
  color: var(--text-primary);
  font-size: 14px;
  overflow-wrap: anywhere;
}
.mobile-usage-card__badge {
  flex-shrink: 0;
  color: var(--brand-primary);
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.mobile-usage-card__stats {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
}

.danger {
  color: var(--status-danger);
}
.skills-view {
  display: grid;
  min-width: 0;
  gap: var(--layout-section-gap);
}
</style>
