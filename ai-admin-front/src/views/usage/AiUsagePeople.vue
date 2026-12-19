<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ChatDotRound, Connection, Cpu, Monitor, Search } from '@element-plus/icons-vue'
import {
  LiquidGlassButton,
  LiquidGlassEmptyState,
  LiquidGlassInput,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import { useCatalogQuery } from '@/composables/useCatalogQuery'
import type { AiUsagePerson, AiUsageReport } from '@/types/mcp'
import { useMobileShell } from '@/utils/mobileShell'
import {
  approvalParts,
  approvalSummary,
  channelHints,
  channelLabel,
  formatCount,
  formatDateTime,
  formatRate,
  completionRate,
  peopleSortOptions,
  usesUnit,
} from './aiUsageView'
import AiUsagePersonDrawer from './AiUsagePersonDrawer.vue'
import { useUsagePagination } from './useUsagePagination'

const props = defineProps<{ report: AiUsageReport; loading: boolean; scopeLabel: string }>()
const isMobile = useMobileShell()
const catalog = useCatalogQuery('usage', ['keyword', 'channel', 'sort', 'tab'])
function applyPeopleFilter(field: 'keyword' | 'channel' | 'sort', value: string) {
  catalog.draft[field] = value
  catalog.draft.tab = 'people'
  return catalog.applyFields([field, 'tab'])
}
const searchInput = ref<InstanceType<typeof LiquidGlassInput>>()
const selected = ref<AiUsagePerson | null>(null)
const drawerOpen = ref(false)
const channelIcons = { EMBED: ChatDotRound, CLAUDE_CODE: Monitor, CODEX: Cpu, OTHER: Connection }
const channel = computed(() =>
  props.report.channels.find(
    (item) =>
      item.channel === catalog.filters.value.channel && (item.channel !== 'EMBED' || props.report.embedIncluded),
  ),
)
const sort = computed(
  () => peopleSortOptions.find((o) => o.value === catalog.filters.value.sort)?.value ?? 'recent',
)
const filtered = computed(() => !!catalog.filters.value.keyword || !!catalog.filters.value.channel)
const total = computed(() => props.report.peopleTotal)
const { currentPage, pageSize, changePage } = useUsagePagination(() => total.value)
const people = computed(() => props.report.people)
const measures = computed(
  () =>
    [
      { label: '对话轮数', count: 'embedRuns', failures: 'embedFailed', total: props.report.summary.embedRuns, available: props.report.embedIncluded },
      { label: '外部调用', count: 'toolCalls', failures: 'toolFailed', total: props.report.summary.toolCalls, available: true },
      { label: '助手调用', count: 'assistantCalls', failures: 'assistantFailed', total: props.report.assistantCalls, available: true },
    ] as const,
)

function share(value: number, total: number) {
  return total ? `${Math.round((1000 * value) / total) / 10}%` : '0%'
}
function selectChannel(value: string) {
  void applyPeopleFilter('channel', value === channel.value?.channel ? '' : value)
}
function commitKeyword(event?: KeyboardEvent | string) {
  if (typeof event !== 'string' && event?.isComposing) return
  if (catalog.filters.value.keyword !== catalog.draft.keyword.trim()) void applyPeopleFilter('keyword', catalog.draft.keyword)
}
async function clearFilters() {
  catalog.draft.tab = 'people'
  catalog.draft.keyword = ''
  catalog.draft.channel = ''
  await catalog.applyFields(['keyword', 'channel', 'tab'])
  await nextTick()
  searchInput.value?.focus()
}
function openPerson(person: AiUsagePerson) {
  if (props.loading) return
  selected.value = person
  drawerOpen.value = true
}
watch(
  () => props.loading,
  () => {
    drawerOpen.value = false
  },
)
</script>

<template>
  <div class="people-view">
    <div class="people-toolbar">
      <div class="channel-list" role="group" aria-label="按 AI 工具筛选员工">
        <button type="button" class="channel-choice" :aria-pressed="!channel" @click="selectChannel('')">
          全部
          <span>{{ formatCount(report.summary.activePeople) }} 人</span>
        </button>
        <button
          v-for="item in report.channels"
          :key="item.channel"
          type="button"
          class="channel-choice"
          :aria-pressed="channel?.channel === item.channel"
          :title="channelHints[item.channel]"
          :disabled="item.channel === 'EMBED' && !report.embedIncluded"
          @click="selectChannel(item.channel)"
        >
          <el-icon aria-hidden="true"><component :is="channelIcons[item.channel]" /></el-icon>
          {{ channelLabel(item.channel) }}
          <span>
            {{ item.channel === 'EMBED' && !report.embedIncluded ? '—' : formatCount(item.people) + ' 人' }}
          </span>
        </button>
      </div>
      <div class="people-filters">
        <LiquidGlassInput
          ref="searchInput"
          v-model="catalog.draft.keyword"
          :prefix-icon="Search"
          clearable
          :placeholder="isMobile ? '姓名或账号' : '姓名、账号或业务系统'"
          aria-label="搜索员工"
          @change="commitKeyword"
          @keydown.enter="commitKeyword"
          @clear="commitKeyword"
        />
        <LiquidGlassSelect
          :model-value="sort"
          class="sort-select"
          dropdown-title="员工排序"
          aria-label="员工排序"
          @update:model-value="(value) => applyPeopleFilter('sort', value)"
        >
          <el-option
            v-for="option in peopleSortOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </LiquidGlassSelect>
      </div>
    </div>
    <div v-if="filtered" class="selection" role="status">
      <span>匹配 {{ formatCount(total) }} 人 · 入口筛选保留员工的全部使用数据</span>
      <span v-if="channel">
        {{ channelLabel(channel.channel) }}合计 · {{ formatCount(channel.uses) }} {{ usesUnit(channel.channel) }}
        <template v-if="channel.channel === 'EMBED'">· 完成率 {{ completionRate(report.outcomes) }}</template>
        <template v-else-if="channel.uses">· 调用成功率 {{ formatRate(channel.uses, channel.failed) }}</template>
        <template v-if="channel.approvals.submitted">· {{ approvalSummary(channel.approvals) }}</template>
      </span>
      <LiquidGlassButton link type="primary" @click="clearFilters">清除筛选</LiquidGlassButton>
    </div>
    <LiquidGlassTable
      :current-page="currentPage"
      :page-size="pageSize"
      @change="changePage"
      :total="total"
      :show-pagination="total > 10 || total > pageSize"
      :page-sizes="[10, 20, 50]"
      :loading="loading"
      :empty="!total"
      :body-layout="isMobile ? 'cards' : 'table'"
      pagination-label="员工使用分页"
      source="backdrop"
      presentation="collection"
    >
      <template #empty>
        <LiquidGlassEmptyState
          compact
          :icon="Search"
          title="没有匹配的员工"
          description="试试其他姓名、账号，或清除 AI 工具筛选。"
        />
      </template>
      <div v-if="isMobile" class="people-cards">
        <button
          v-for="row in people"
          :key="row.key"
          type="button"
          :disabled="loading"
          :aria-label="`查看${row.name}的使用详情`"
          @click="openPerson(row)"
        >
          <strong>{{ row.name }}</strong>
          <span>{{ row.channels.map(channelLabel).join(' · ') }} · 活跃 {{ row.activeDays }} 天</span>
          <span>
            {{ report.embedIncluded ? formatCount(row.embedRuns) + ' 轮对话' : '对话未纳入' }} ·
            外部 {{ formatCount(row.toolCalls) }} 次 · 助手 {{ formatCount(row.assistantCalls) }} 次
          </span>
          <span v-if="row.approvals.submitted">{{ approvalSummary(row.approvals) }}</span>
          <small v-if="row.toolFailed || row.assistantFailed || (report.embedIncluded && row.embedFailed)" class="danger">
            {{ report.embedIncluded && row.embedFailed ? '对话失败 ' + row.embedFailed : '' }}
            {{ row.toolFailed ? '外部失败 ' + row.toolFailed : '' }}
            {{ row.assistantFailed ? '助手失败 ' + row.assistantFailed : '' }}
          </small>
          <small>{{ formatDateTime(row.lastActiveAt) }}</small>
        </button>
      </div>
      <el-table v-else :data="people" empty-text=" " row-key="key">
        <el-table-column label="员工 / 账号" min-width="170">
          <template #default="{ row }">
            <strong class="person-name">{{ row.name }}</strong>
            <small class="account">{{ row.businessUserId ? row.accounts.join('、') || '—' : '未关联员工' }}</small>
          </template>
        </el-table-column>
        <el-table-column label="活跃天数" width="80" align="right">
          <template #default="{ row }">{{ row.activeDays }} 天</template>
        </el-table-column>
        <el-table-column label="使用入口" min-width="132">
          <template #default="{ row }">
            <div class="channels">
              <span v-for="item in (row as AiUsagePerson).channels" :key="item" :title="channelLabel(item)">
                <el-icon aria-hidden="true"><component :is="channelIcons[item]" /></el-icon>
                {{ item === 'EMBED' ? '系统内助手' : channelLabel(item) }}
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column
          v-for="metric in measures"
          :key="metric.count"
          :label="metric.label"
          min-width="104"
          align="right"
        >
          <template #default="{ row }">
            <template v-if="metric.available">
              <span
                class="measure"
                :title="`占${metric.label}的 ${share(row[metric.count], metric.total)}`"
                :class="{ muted: !row[metric.count] }"
              >
                <span class="meter" aria-hidden="true">
                  <span :style="{ width: share(row[metric.count], metric.total) }" />
                </span>
                {{ formatCount(row[metric.count]) }}
              </span>
              <small v-if="row[metric.failures]" class="danger">失败 {{ formatCount(row[metric.failures]) }}</small>
            </template>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="写操作审批" min-width="138">
          <template #default="{ row }">
            <span :class="{ muted: !row.approvals.submitted, warning: row.approvals.pending }">
              <template v-if="row.approvals.submitted">
                <span v-for="part in approvalParts(row.approvals)" :key="part" class="approval-part">
                  {{ part }}
                </span>
              </template>
              <template v-else>—</template>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="最近使用" width="148">
          <template #default="{ row }">{{ formatDateTime(row.lastActiveAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="96" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="loading"
              :aria-label="`查看${row.name}的使用详情`"
              @click="openPerson(row)"
            >
              查看详情
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>
    <p class="view-description">
      同一员工可使用多个入口。
      <template v-if="!isMobile">条形表示个人对话轮数或各类调用次数占对应总量的比例。</template>
    </p>
    <AiUsagePersonDrawer
      v-model="drawerOpen"
      :selected="selected"
      :scope-label="scopeLabel"
      :report="report"
    />
  </div>
</template>

<style scoped lang="scss">
.people-view {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--layout-section-gap);
  font-variant-numeric: tabular-nums;
}
.people-toolbar,
.people-filters,
.selection,
.channel-list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
}
.people-toolbar {
  justify-content: space-between;
}
.people-filters {
  flex: 1 1 350px;
  max-width: 465px;
  .liquid-glass-input {
    flex: 1 1 180px;
    min-width: 0;
  }
  .sort-select {
    flex: 1 1 145px;
    max-width: 176px;
    min-width: 0;
  }
}
.channel-list {
  gap: 4px;
}
.channel-choice {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px;
  border-radius: var(--radius-md);
  border: 1px solid transparent;
  background: transparent;
  color: var(--text-secondary);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
  span {
    font-size: 12px;
    font-weight: 600;
  }
  &:hover {
    background: var(--surface-reading-hover);
  }
  &:disabled {
    color: var(--text-muted);
    cursor: not-allowed;
  }
  &[aria-pressed='true'] {
    color: var(--brand-on-surface);
    background: var(--surface-reading-current);
    border-color: var(--border-focus);
    font-weight: 600;
  }
}
button:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}
.view-description,
.selection,
.account,
.muted {
  margin: 0;
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.6;
}
.selection {
  gap: 14px;
}
.person-name,
.account,
.danger {
  display: block;
  overflow-wrap: anywhere;
}
.person-name {
  color: var(--text-primary);
  font-weight: 600;
}
.account,
.muted {
  color: var(--text-muted);
}
.danger {
  color: var(--status-danger);
}
.warning {
  color: var(--status-warning);
}
.approval-part {
  display: inline-block;
  margin-inline-end: 8px;
}
.approval-part:last-child {
  margin-inline-end: 0;
}
.channels {
  display: grid;
  gap: 2px;
  span {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
  }
  .el-icon {
    color: var(--brand-on-surface);
  }
}
.measure {
  display: inline-flex;
  align-items: center;
  justify-content: end;
  gap: 8px;
}
.meter {
  width: 44px;
  height: 5px;
  border-radius: var(--radius-pill);
  background: var(--border-divider);
  overflow: hidden;
  span {
    display: block;
    background: var(--brand-primary);
    height: 100%;
    border-radius: inherit;
  }
}
.people-cards {
  display: grid;
  button {
    display: grid;
    gap: 5px;
    text-align: start;
    background: transparent;
    border: 0;
    border-bottom: 1px solid var(--border-divider);
    padding: 12px 0;
    font: inherit;
    font-size: 13px;
    color: var(--text-secondary);
    overflow-wrap: anywhere;
  }
  strong {
    color: var(--text-primary);
  }
}
@media (max-width: 760px) {
  .people-filters {
    max-width: none;
    flex-wrap: nowrap;
  }
  .people-filters .sort-select {
    max-width: 48%;
  }
  .channel-choice {
    padding: 6px;
    font-size: 12px;
  }
  .channel-choice .el-icon {
    display: none;
  }
}
@media (forced-colors: active) {
  .channel-choice[aria-pressed='true'] {
    border-color: Highlight;
  }
  .meter span {
    background: Highlight;
  }
}
</style>
