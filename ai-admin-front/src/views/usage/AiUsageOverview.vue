<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { Connection, Download, Refresh } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassNotice,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import { useMobileShell } from '@/utils/mobileShell'
import AiUsageActivityPanel from './AiUsageActivityPanel.vue'
import AiUsageCostPanel from './AiUsageCostPanel.vue'
import AiUsageDashboard from './AiUsageDashboard.vue'
import AiUsagePeople from './AiUsagePeople.vue'
import AiUsageRecords from './AiUsageRecords.vue'
import { approvalSummary, formatCount, formatRate, periodOptions } from './aiUsageView'
import { PLATFORM_PERMISSION_MCP_HUB_READ } from '@/auth/platformAccess'
import { canUseProjectPermission } from './usageAccess'
import { useUsageScope } from './useUsageScope'
import { useAuditExport } from './useAuditExport'

const router = useRouter()
const isMobile = useMobileShell()
const { catalog, scope, globalAccess, canReadMcp, canReadRuns, systems, rememberCostSystems, scopeLabel, report, loading, loadError, updatedAt, activeTab } =
  useUsageScope()
const { exporting, exportAudit, exportError, exportNotice } = useAuditExport(scope)

const metrics = computed<MetricStripItem[]>(() => {
  const value = report.value?.summary
  return [
    {
      key: 'people',
      label: '活跃人数',
      value: value ? formatCount(value.activePeople) : '—',
      hint: report.value?.unlinkedAccounts
        ? `含未关联账号 ${formatCount(report.value.unlinkedAccounts)} 个`
        : `当前有效工具连接 ${formatCount(value?.activeConnections)} 个`,
      iconKey: 'agent-total',
      tone: 'brand',
    },
    {
      key: 'embed',
      label: '业务系统内对话',
      value: value && report.value?.embedIncluded ? formatCount(value.embedRuns) : '—',
      hint: !value
        ? '按对话轮次统计'
        : report.value?.embedIncluded
          ? `${formatCount(value.embedSessions)} 个会话`
          : '未纳入统计',
      iconKey: 'agent-page',
      tone: 'brand',
    },
    {
      key: 'tool-calls',
      label: '外部工具调用',
      value: value ? formatCount(value.toolCalls) : '—',
      hint: value?.toolCalls
        ? `调用成功率 ${formatRate(value.toolCalls, value.toolFailedCalls)} · 失败 ${formatCount(value.toolFailedCalls)}`
        : 'Claude Code、Codex 等',
      iconKey: 'api',
      tone: value?.toolFailedCalls ? 'warning' : 'brand',
    },
    {
      key: 'approvals',
      label: '写操作审批',
      value: value ? formatCount(value.approvals.submitted) : '—',
      hint: value?.approvals.submitted ? approvalSummary(value.approvals) : '暂无审批记录',
      iconKey: 'workflow-published',
      tone: value?.approvals.pending ? 'warning' : 'brand',
    },
  ]
})
</script>

<template>
  <LiquidGlassPage scrollable class="ai-usage-page">
    <PageHeader
      v-if="!isMobile"
      variant="overview"
      presentation="plain"
      action-presentation="inline"
      domain="governance"
      title="AI 使用情况"
      :description="canReadMcp ? '按业务系统查看活跃员工、对话和调用趋势，追踪执行失败。' : '按业务系统查看模型用量与费用。'"
    >
      <template #actions>
        <LiquidGlassButton
          v-if="canReadMcp"
          source="wallpaper"
          :icon="Download"
          :loading="exporting"
          :disabled="exporting || !scope.enabled || loading"
          :title="`导出${scopeLabel}的审计记录（CSV），不受员工和操作筛选影响`"
          @click="exportAudit"
        >
          导出审计记录
        </LiquidGlassButton>
        <LiquidGlassButton
          source="wallpaper"
          :icon="Refresh"
          :loading="loading"
          :disabled="loading || !scope.enabled"
          @click="scope.refreshVersion++"
        >
          刷新
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <div class="usage-scope" :class="{ 'usage-scope--mobile': isMobile }">
      <div class="scope-fields">
        <span v-if="!isMobile" class="scope-label">统计范围</span>
        <LiquidGlassSelect
          :model-value="scope.days"
          source="wallpaper"
          class="period-select"
          dropdown-title="统计周期"
          aria-label="统计周期"
          @update:model-value="(value) => catalog.applyField('days', String(value))"
        >
          <el-option
            v-for="option in periodOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </LiquidGlassSelect>
        <LiquidGlassSelect
          :model-value="scope.projectCode || ''"
          source="wallpaper"
          class="system-select"
          :clearable="globalAccess"
          filterable
          :placeholder="globalAccess ? '全部业务系统' : '选择业务系统'"
          dropdown-title="业务系统"
          aria-label="业务系统"
          @update:model-value="(value) => catalog.applyField('system', value || '')"
        >
          <el-option
            v-for="system in systems"
            :key="system.projectCode"
            :label="system.name"
            :value="system.projectCode"
          />
        </LiquidGlassSelect>
        <LiquidGlassButton
          v-if="isMobile"
          source="wallpaper"
          :icon="Refresh"
          :loading="loading"
          :disabled="loading || !scope.enabled"
          aria-label="刷新"
          @click="scope.refreshVersion++"
        />
        <LiquidGlassButton
          v-else-if="scope.days !== 30 || (globalAccess && scope.projectCode)"
          source="wallpaper"
          link
          @click="catalog.clear(globalAccess ? ['days', 'system'] : ['days'])"
        >
          重置范围
        </LiquidGlassButton>
      </div>
      <span v-if="!isMobile" class="update-status" role="status">
        {{ loading ? '正在更新…' : loadError ? '统计更新失败' : updatedAt ? `统计截至 ${updatedAt}` : '' }}
      </span>
    </div>

    <LiquidGlassNotice
      v-if="!scope.enabled"
      source="wallpaper"
      type="info"
      title="请选择有权限的业务系统"
      description="当前账号仅可分系统查看使用情况。"
    />
    <template v-else>
      <LiquidGlassNotice v-if="canReadMcp && exportError" type="error" title="审计记录导出失败" :description="exportError">
        <template #actions>
          <LiquidGlassButton :disabled="exporting" @click="exportAudit">重新导出</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>
      <LiquidGlassNotice v-if="canReadMcp && exportNotice" type="warning" title="审计记录未完整导出" :description="exportNotice" />
      <LiquidGlassNotice
        v-if="report?.embedNotice && ['overview','people'].includes(activeTab)"
        source="wallpaper"
        type="info"
        title="业务系统内对话未纳入统计"
        :description="report.embedNotice"
      />
      <LiquidGlassNotice
        v-if="loadError && scope.view === 'range'"
        type="warning"
        title="暂时无法同步统计范围"
        description="当前页独立取数，业务系统选项可能不完整。"
      />
      <LiquidGlassNotice
        v-if="loadError && scope.view !== 'range'"
        source="wallpaper"
        type="error"
        title="使用情况加载失败"
        :description="loadError"
      >
        <template #actions>
          <LiquidGlassButton :disabled="loading" @click="scope.refreshVersion++">重试</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <WorkbenchPanel class="usage-detail-panel" aria-label="使用明细">
        <div v-if="['activity', 'skills'].includes(activeTab)" class="usage-nav">
          <strong>{{ activeTab === 'activity' ? '员工操作分析' : '沉淀 Skill' }}</strong>
          <LiquidGlassButton link type="primary" @click="activeTab = 'overview'">返回使用概览</LiquidGlassButton>
        </div>
        <div v-else class="usage-nav">
          <LiquidGlassTabs v-model="activeTab" presentation="underline" class="usage-tabs" aria-label="使用情况视图">
            <el-tab-pane v-if="canReadMcp" name="overview" label="使用概览" />
            <el-tab-pane v-if="canReadMcp" name="people" label="员工使用" />
            <el-tab-pane v-if="canReadMcp" name="operations" label="业务操作" />
            <el-tab-pane v-if="canReadRuns" name="cost" label="模型费用" />
          </LiquidGlassTabs>
          <div v-if="activeTab === 'overview'" class="related">
            <LiquidGlassButton link @click="activeTab = 'activity'">员工操作分析</LiquidGlassButton>
            <LiquidGlassButton link @click="activeTab = 'skills'">沉淀 Skill</LiquidGlassButton>
          </div>
        </div>

        <div v-if="scope.view === 'range' && loading && !scope.asOf" v-loading="true" class="initial-loading" role="status" aria-label="正在读取统计范围" />
        <AiUsageCostPanel
          v-else-if="activeTab === 'cost'"
          @systems="rememberCostSystems"
          :can-read-people="canReadMcp"
          :key="scope.viewer"
          :as-of="scope.asOf"
          :days="scope.days"
          :project-code="scope.projectCode"
          :refresh-version="scope.refreshVersion"
        />
        <AiUsageActivityPanel
          v-else-if="activeTab === 'activity'"
          :key="scope.viewer"
          :days="scope.days"
          :project-code="scope.projectCode"
          :refresh-version="scope.refreshVersion"
          :systems="systems"
        />
        <div
          v-else-if="loading && !report"
          v-loading="true"
          class="initial-loading"
          role="status"
          aria-label="正在加载使用情况"
        />
        <template v-else-if="report">
          <template v-if="activeTab === 'overview'">
            <MetricStrip :items="metrics" density="compact" aria-label="AI 使用概览" />
            <AiUsageDashboard :report="report" @system="code => catalog.applyField('system', code)" />
          </template>
          <LiquidGlassEmptyState
            v-else-if="!report.summary.activePeople && activeTab === 'people'"
            compact
            :icon="Connection"
            :title="report.embedIncluded ? '当前范围暂无使用记录' : '当前范围暂无可查看的使用记录'"
            :description="`${scopeLabel}。员工在业务系统中使用助手或通过 AI 工具办理业务后，这里会显示使用记录。`"
          >
            <LiquidGlassButton v-if="scope.days < 90" @click="catalog.applyField('days', '90')">
              查看近 90 天
            </LiquidGlassButton>
            <LiquidGlassButton v-if="scope.projectCode && canUseProjectPermission(PLATFORM_PERMISSION_MCP_HUB_READ)" @click="catalog.clear(['system'])">
              查看全部业务系统
            </LiquidGlassButton>
            <LiquidGlassButton v-if="!isMobile" @click="router.push('/mcp-hub/employee-connections')">
              查看员工 AI 连接
            </LiquidGlassButton>
          </LiquidGlassEmptyState>
          <AiUsagePeople
            v-else-if="activeTab === 'people'"
            :report="report"
            :scope-label="scopeLabel"
            :loading="loading"
          />
          <AiUsageRecords v-else-if="activeTab === 'operations' || activeTab === 'skills'"
            :report="report" :tab="activeTab" :loading="loading" />
        </template>
      </WorkbenchPanel>
    </template>
  </LiquidGlassPage>
</template>

<style scoped lang="scss">
.ai-usage-page {
  width: min(100%, 1840px);
  margin-inline: auto;
}
.ai-usage-page > * {
  flex-shrink: 0;
}
.usage-scope,
.scope-fields {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--layout-control-gap);
  min-width: 0;
}
.usage-scope {
  justify-content: space-between;
}
.scope-label,
.update-status {
  color: var(--text-on-wallpaper-secondary);
  font-size: 12px;
}
.scope-label {
  margin-inline-end: 4px;
}
.update-status {
  font-variant-numeric: tabular-nums;
}
.period-select {
  width: 136px;
}
.system-select {
  width: 220px;
}
.usage-detail-panel {
  padding-block-start: 0;
  min-width: 0;
}
.usage-detail-panel :deep(.workbench-panel__body) {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--layout-section-gap);
}
.usage-nav, .related {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--layout-control-gap);
  min-width: 0;
}
.usage-nav > strong { padding-block-start: var(--layout-section-gap); }
.usage-tabs { flex: 1 1 420px; min-width: 0; }
.related { gap: 16px; }
.usage-scope--mobile .scope-fields {
  flex-wrap: nowrap;
  width: 100%;
}
.usage-scope--mobile .period-select {
  flex: 0 0 112px;
  width: 112px;
}
.usage-scope--mobile .system-select {
  flex: 1 1 auto;
  min-width: 0;
  width: auto;
}

.ai-usage-page :deep(.metric-strip__hint) {
  white-space: normal;
  overflow-wrap: anywhere;
  line-height: 1.4;
}
@media (min-width: 761px) and (max-width: 1120px) {
  .ai-usage-page :deep(.metric-strip) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.initial-loading {
  min-height: 220px;
}

@media (max-width: 760px) {
  .scope-fields {
    width: 100%;
  }
  .period-select {
    flex: 1;
  }
  .system-select {
    flex: 2;
  }
  .usage-tabs :deep(.el-tabs__nav) {
    gap: 16px;
  }
}
</style>
