<script setup lang="ts">
import { computed, ref } from 'vue'
import { DataLine, MagicStick } from '@element-plus/icons-vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassNotice,
  LiquidGlassTable,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import { getActivityReport } from '@/api/mcp'
import {
  PLATFORM_PERMISSION_MCP_EMPLOYEE_CONNECTION_MANAGE,
  PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE,
} from '@/auth/platformAccess'
import { formatCount, formatDateTime } from './aiUsageView'
import { activityViews, failureRate, operationLabel, type ActivityView } from './activityView'
import { useUsageReport } from './useUsageReport'
import { canUseProjectPermission } from './usageAccess'
import AiUsageInsights from './AiUsageInsights.vue'
import AiUsageSettings from './AiUsageSettings.vue'

const props = defineProps<{
  days: number
  projectCode?: string
  refreshVersion?: number
  systems: { projectCode: string; name: string }[]
}>()
const canManage = computed(() =>
  [
    PLATFORM_PERMISSION_MCP_WRITE_APPROVAL_MANAGE,
    PLATFORM_PERMISSION_MCP_EMPLOYEE_CONNECTION_MANAGE,
  ].some((permission) => canUseProjectPermission(permission, props.projectCode)),
)
const view = ref<ActivityView>('operations')
const { report, loading, loadError, load } = useUsageReport(props, getActivityReport)
const summary = computed(() => report.value?.summary ?? {})
const hasData = computed(() => Boolean(summary.value.total))
const systemName = (code: string) => props.systems.find((system) => system.projectCode === code)?.name || code
</script>

<template>
  <div class="activity-panel">
    <div class="activity-head">
      <p class="view-description">这里单独统计员工在业务系统中的手动操作、搜索和错误，需由业务系统开启采集。</p>
      <AiUsageSettings
        v-if="projectCode && canManage"
        :key="projectCode"
        :project-code="projectCode"
        :system-name="systemName(projectCode)"
        :setting="report?.setting"
        :loading="loading"
        @saved="load"
      />
    </div>

    <LiquidGlassNotice v-if="loadError" type="error" title="员工操作加载失败" :description="loadError">
      <template #actions><LiquidGlassButton :disabled="loading" @click="load">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassNotice
      v-else-if="report?.setting && !report.setting.enabled"
      type="warning"
      title="这个业务系统的采集已关闭"
      description="业务系统上报的操作会被忽略。需要时在「采集设置」里重新打开。"
    />

    <div v-if="hasData" class="activity-summary" role="group" aria-label="员工操作合计">
      <div class="activity-summary__item">
        <span>操作次数</span>
        <strong>{{ formatCount(summary.total) }}</strong>
        <small>{{ formatCount(summary.operations) }} 种操作</small>
      </div>
      <div class="activity-summary__item">
        <span>员工</span>
        <strong>{{ formatCount(summary.people) }} 人</strong>
        <small>最近一次 {{ formatDateTime(summary.lastAt ?? null) }}</small>
      </div>
      <div class="activity-summary__item">
        <span>失败</span>
        <strong>{{ formatCount(summary.failures) }}</strong>
        <small>失败率 {{ failureRate(summary.total ?? 0, summary.failures ?? 0) }}</small>
      </div>
      <div class="activity-summary__item">
        <span>搜索</span>
        <strong>{{ formatCount(summary.searches) }}</strong>
        <small>带搜索词的查询</small>
      </div>
    </div>

    <LiquidGlassTabs v-model="view" presentation="segmented" class="activity-tabs" aria-label="员工操作视图">
      <el-tab-pane v-for="option in activityViews" :key="option.value" :name="option.value" :label="option.label" />
    </LiquidGlassTabs>

    <!-- AI 归纳 -->
    <template v-if="view === 'insights'">
      <LiquidGlassEmptyState
        v-if="!projectCode"
        compact
        :icon="MagicStick"
        title="先选择一个业务系统"
        description="AI 归纳按业务系统进行。在上方选择业务系统后，可以归纳常用流程和易错步骤，并把快捷操作推荐给员工。"
      />
      <AiUsageInsights
        v-else
        :key="projectCode"
        :project-code="projectCode"
        :days="days"
        :can-manage="canManage"
        :refresh-version="refreshVersion"
      />
    </template>

    <!-- 统计 -->
    <template v-else>
      <div
        v-if="loading && !report"
        v-loading="true"
        class="activity-loading"
        role="status"
        aria-label="正在加载员工操作"
      />
      <div v-else-if="report && !hasData" class="activity-onboarding">
        <LiquidGlassEmptyState
          compact
          :icon="DataLine"
          title="还没有收到员工操作"
          description="业务系统打开采集后，员工在系统里查询、提交、搜索的记录会出现在这里。默认不采集，需要在业务系统里加一行配置。"
        />
        <div class="activity-setup">
          <div>
            <strong>Java（Spring Boot starter）</strong>
            <span>升级到最新的 reachai-spring-boot2-starter，在配置里加上：</span>
            <code>reachai.activity.enabled: true</code>
          </div>
          <div>
            <strong>PHP（Laravel / ThinkPHP）</strong>
            <span>注册 RecordActivity 中间件，并设置环境变量：</span>
            <code>REACHAI_ACTIVITY_ENABLED=true</code>
          </div>
        </div>
      </div>
      <LiquidGlassTable
        v-else-if="report"
        :loading="loading"
        :empty="false"
        source="backdrop"
        presentation="collection"
        class="usage-data-table"
      >
        <el-table
          v-if="view === 'operations'"
          :data="report.operations"
          empty-text="暂无"
          :row-key="(row: any) => `${row.projectCode}:${row.operationKey}`"
        >
          <el-table-column label="操作" min-width="240">
            <template #default="{ row }">
              <div class="cell-stack">
                <strong>{{ operationLabel(row) }}</strong>
                <small>
                  {{ row.operationKey }}
                  <template v-if="!projectCode">· {{ systemName(row.projectCode) }}</template>
                </small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="次数" min-width="90" align="right">
            <template #default="{ row }">{{ formatCount(row.total) }}</template>
          </el-table-column>
          <el-table-column label="人数" min-width="80" align="right">
            <template #default="{ row }">{{ formatCount(row.people) }}</template>
          </el-table-column>
          <el-table-column label="失败率" min-width="90" align="right">
            <template #default="{ row }">
              <span :class="{ danger: row.failures > 0 }">{{ failureRate(row.total, row.failures) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="平均耗时" min-width="100" align="right">
            <template #default="{ row }">
              {{ row.avgDurationMs == null ? '—' : `${formatCount(row.avgDurationMs)} ms` }}
            </template>
          </el-table-column>
        </el-table>
        <el-table
          v-else-if="view === 'keywords'"
          :data="report.keywords"
          empty-text="暂无搜索记录"
          :row-key="(row: any) => `${row.projectCode}:${row.keyword}`"
        >
          <el-table-column label="搜索词" min-width="200">
            <template #default="{ row }">
              <div class="cell-stack">
                <strong>{{ row.keyword }}</strong>
                <small>
                  {{ row.operationName || '' }}
                  <template v-if="!projectCode">· {{ systemName(row.projectCode) }}</template>
                </small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="次数" min-width="90" align="right">
            <template #default="{ row }">{{ formatCount(row.total) }}</template>
          </el-table-column>
          <el-table-column label="人数" min-width="80" align="right">
            <template #default="{ row }">{{ formatCount(row.people) }}</template>
          </el-table-column>
          <el-table-column label="最近" min-width="150">
            <template #default="{ row }">{{ formatDateTime(row.lastAt) }}</template>
          </el-table-column>
        </el-table>
        <el-table
          v-else-if="view === 'problems'"
          :data="report.problems"
          empty-text="最近没有失败的操作"
          :row-key="
            (row: any) => `${row.projectCode}:${row.operationKey}:${row.errorMessage || ''}:${row.pagePath || ''}`
          "
        >
          <el-table-column label="哪一步出错" min-width="200">
            <template #default="{ row }">
              <div class="cell-stack">
                <strong>{{ operationLabel(row) }}</strong>
                <small>
                  {{ row.pagePath ? `页面 ${row.pagePath}` : row.operationKey }}
                  <template v-if="!projectCode">· {{ systemName(row.projectCode) }}</template>
                </small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="错误信息" min-width="240">
            <template #default="{ row }">
              <span class="error-text">{{ row.errorMessage || '（没有错误信息）' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="次数" min-width="80" align="right">
            <template #default="{ row }">{{ formatCount(row.total) }}</template>
          </el-table-column>
          <el-table-column label="人数" min-width="80" align="right">
            <template #default="{ row }">{{ formatCount(row.people) }}</template>
          </el-table-column>
        </el-table>
        <el-table
          v-else
          :data="report.people"
          empty-text="暂无"
          :row-key="(row: any) => `${row.projectCode}:${row.userId}`"
        >
          <el-table-column label="员工" min-width="180">
            <template #default="{ row }">
              <div class="cell-stack">
                <strong>{{ row.userName || row.userId }}</strong>
                <small>
                  {{ row.userName ? row.userId : '' }}
                  <template v-if="!projectCode">· {{ systemName(row.projectCode) }}</template>
                </small>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="90" align="right">
            <template #default="{ row }">{{ formatCount(row.total) }}</template>
          </el-table-column>
          <el-table-column label="用过的功能" min-width="100" align="right">
            <template #default="{ row }">{{ formatCount(row.operations) }}</template>
          </el-table-column>
          <el-table-column label="失败" min-width="80" align="right">
            <template #default="{ row }">
              <span :class="{ danger: row.failures > 0 }">{{ formatCount(row.failures) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="最近" min-width="150">
            <template #default="{ row }">{{ formatDateTime(row.lastAt) }}</template>
          </el-table-column>
        </el-table>
      </LiquidGlassTable>
    </template>
  </div>
</template>

<style scoped lang="scss">
.activity-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  min-width: 0;
}
.activity-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.view-description {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}
.activity-summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 160px), 1fr));
  gap: 12px;
}
.activity-summary__item {
  display: grid;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;
  min-width: 0;
  span {
    color: var(--text-secondary);
    font-size: 12px;
  }
  strong {
    color: var(--text-primary);
    font-size: 20px;
    font-weight: 650;
    font-variant-numeric: tabular-nums;
  }
  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}
.activity-loading {
  min-height: 160px;
}
.activity-setup {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 240px), 1fr));
  gap: 12px;
  margin-top: 12px;
  > div {
    display: grid;
    gap: 6px;
    padding: 12px 14px;
    border: 1px dashed var(--border-divider);
    border-radius: 12px;
  }
  span {
    color: var(--text-secondary);
    font-size: 13px;
  }
  code {
    font-size: 12px;
    padding: 6px 8px;
    border-radius: 8px;
    background: var(--surface-reading-hover);
    overflow-wrap: anywhere;
  }
}
.cell-stack {
  display: grid;
  gap: 2px;
  min-width: 0;
  strong {
    color: var(--text-primary);
    font-weight: 600;
    overflow-wrap: anywhere;
  }
  small {
    color: var(--text-muted);
    font-size: 12px;
    overflow-wrap: anywhere;
  }
}
.danger,
.error-text {
  color: var(--el-color-danger);
}
.error-text {
  overflow-wrap: anywhere;
}
</style>
