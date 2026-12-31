<template>
  <LiquidGlassPage class="biz-index-list-page">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="knowledge"
      title="业务数据索引"
      :description="project ? `项目 ${project}${tenant ? ' · 租户 ' + tenant : ''}` : '管理各项目的检索字段、数据同步与 SDK 授权。'"
      :show-back="Boolean(project)"
      back-label="返回项目详情"
      @back="router.push({ name: 'RegistryProjectDetail', params: { projectCode: project } })"
    >
      <template #meta>
        <MetricStrip v-if="canRead && !error" presentation="inline" source="wallpaper" :items="metrics" aria-label="筛选结果概览" />
      </template>
      <template v-if="canRead" #actions>
        <LiquidGlassButton source="wallpaper" circle :icon="Refresh" :loading="loading" aria-label="刷新索引" @click="fetchList" />
        <AiHandoffButton :key="scope" scenario="biz-index-manage" :context="{ projectCode: project, tenantId: tenant }" />
        <LiquidGlassButton v-if="canCreate" source="wallpaper" type="primary" :icon="Plus" @click="creating = true">新建索引</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice v-if="!canRead" type="warning" title="无法查看业务数据索引" description="请核对项目与租户链接，或联系管理员开通该项目的知识读取权限。" />
    <LiquidGlassNotice v-else-if="error" type="error" title="索引列表加载失败" :description="error">
      <template #actions><LiquidGlassButton @click="fetchList">重新加载</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassTable
      v-else
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="workbench-list-surface"
      :total="filtered.length"
      :loading="loading"
      :empty="!loading && filtered.length === 0"
      :empty-description="indexes.length ? '没有匹配的索引，请调整筛选条件。' : canCreate ? '暂无业务数据索引。可以新建索引，或通过 SDK 声明后在这里激活。' : '当前范围暂无业务数据索引。'"
      pagination-label="业务数据索引分页"
    >
      <template #toolbar>
        <LiquidGlassFilterBar query-label="筛选" @query="currentPage = 1" @reset="resetFilters">
          <LiquidGlassInput v-model="keyword" :prefix-icon="Search" clearable placeholder="索引名称、编码或来源系统" aria-label="搜索索引" />
          <LiquidGlassSelect v-if="!project" v-model="projectFilter" class="index-filter" clearable filterable placeholder="全部项目" aria-label="所属项目">
            <el-option v-for="code in projects" :key="code" :label="code" :value="code" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-if="!tenant" v-model="tenantFilter" class="index-filter" clearable filterable placeholder="全部租户" aria-label="所属租户">
            <el-option v-for="code in tenants" :key="code" :label="code" :value="code" />
          </LiquidGlassSelect>
          <LiquidGlassSelect v-model="status" class="index-filter" clearable placeholder="全部状态" aria-label="索引状态">
            <el-option v-for="item in statuses" :key="item" :label="indexStatus(item).label" :value="item" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>
      <el-table :data="paged" row-key="indexCode" stripe>
        <el-table-column label="索引名称 / 编码" min-width="195">
          <template #default="{ row }">
            <el-button type="primary" link @click="router.push(indexRoute(row))">{{ row.indexName || row.indexCode }}</el-button>
            <code>{{ row.indexCode }}</code>
          </template>
        </el-table-column>
        <el-table-column label="项目 / 租户" min-width="150">
          <template #default="{ row }">{{ row.projectCode || '未绑定' }}<small>{{ row.tenantId || '未配置' }}</small></template>
        </el-table-column>
        <el-table-column prop="sourceSystem" label="来源系统" min-width="110" show-overflow-tooltip />
        <el-table-column label="状态" width="98">
          <template #default="{ row }"><StatusTag v-bind="indexStatus(row.status)" /></template>
        </el-table-column>
        <el-table-column label="记录数" width="94" align="right">
          <template #default="{ row }">{{ row.recordCount?.toLocaleString() ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="SDK 授权" width="126" align="center">
          <template #default="{ row }">{{ [row.sdkWriteEnabled && '同步', row.sdkSearchEnabled && '搜索'].filter(Boolean).join(' · ') || '未开通' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="142">
          <template #default="{ row }">
            <el-button type="primary" link @click="router.push(indexRoute(row))">详情</el-button>
            <el-button v-if="row.status === 'PENDING'" type="primary" link @click="router.push(indexRoute(row, 'structure'))">{{ indexAccess(row.projectCode, true) ? '配置激活' : '数据结构' }}</el-button>
            <el-button v-else type="primary" link @click="router.push(indexRoute(row, 'test'))">检索测试</el-button>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <IndexEditor v-if="creating && canCreate && canRead" :key="scope" :project="project || projectFilter" :tenant="tenant || tenantFilter"
      @close="creating = false" @saved="created" />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Plus, Refresh, Search } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import {
  LiquidGlassButton, LiquidGlassFilterBar, LiquidGlassInput, LiquidGlassNotice, LiquidGlassPage,
  LiquidGlassSelect, LiquidGlassTable,
} from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import type { BizIndexForm, IndexStatus } from '@/types/bizIndex'
import IndexEditor from './biz-index/IndexEditor.vue'
import { indexAccess, indexProjects, useIndexScope } from './biz-index/indexAccess'
import { indexRoute, indexStatus } from './biz-index/indexModel'
import { useBizIndexList } from './biz-index/useBizIndexList'

const router = useRouter()
const { project, tenant, scope, canRead, inScope } = useIndexScope()
const { indexes, loading, error, fetchList, reset } = useBizIndexList(inScope)
const keyword = ref('')
const projectFilter = ref('')
const tenantFilter = ref('')
const status = ref('')
const statuses: IndexStatus[] = ['PENDING', 'ACTIVE', 'REBUILDING', 'FAILED']
const currentPage = ref(1)
const pageSize = ref(20)
const creating = ref(false)
const canCreate = computed(() => {
  const code = project.value || projectFilter.value
  return indexAccess(code, true) || (!code && indexProjects(true).some(item => indexAccess(item)))
})
const projects = computed(() => [...new Set(indexes.value.flatMap(item => item.projectCode || []))])
const tenants = computed(() => [...new Set(indexes.value.flatMap(item => item.tenantId || []))])

function resetFilters() {
  keyword.value = projectFilter.value = tenantFilter.value = status.value = ''
  currentPage.value = 1
}

const filtered = computed(() => {
  const term = keyword.value.trim().toLowerCase()
  return indexes.value.filter(item =>
    (!projectFilter.value || item.projectCode === projectFilter.value)
    && (!tenantFilter.value || item.tenantId === tenantFilter.value)
    && (!status.value || item.status === status.value)
    && (!term || [item.indexName, item.indexCode, item.sourceSystem].some(v => v?.toLowerCase().includes(term))))
})
const paged = computed(() => filtered.value.slice((currentPage.value - 1) * pageSize.value, currentPage.value * pageSize.value))
const metrics = computed(() => {
  const rows = filtered.value
  const pending = loading.value && !indexes.value.length
  return [
    { key: 'total', label: '索引', value: pending ? '…' : rows.length },
    { key: 'records', label: '记录', value: pending ? '…' : rows.reduce((sum, i) => sum + i.recordCount, 0).toLocaleString() },
    { key: 'pending', label: '待激活', value: pending ? '…' : rows.filter(i => i.status === 'PENDING').length },
  ]
})

function created(row: BizIndexForm) {
  creating.value = false
  void router.push(indexRoute(row))
}

watch([keyword, projectFilter, tenantFilter, status, pageSize], () => { currentPage.value = 1 })
watch(filtered, rows => { currentPage.value = Math.min(currentPage.value, Math.ceil(rows.length / pageSize.value) || 1) })
watch(scope, () => {
  reset()
  resetFilters()
  creating.value = false
  if (canRead.value) void fetchList()
}, { immediate: true, flush: 'sync' })
</script>

<style scoped lang="scss">
.workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.index-filter) {
  flex: 1 1 130px;
  max-width: 190px;
}
code, small { display: block; font-size: 12px; color: var(--text-secondary); overflow-wrap: anywhere; }
code { font-family: var(--font-family-mono); }
</style>
