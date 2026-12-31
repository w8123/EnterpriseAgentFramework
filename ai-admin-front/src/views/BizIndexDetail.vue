<template>
  <WorkbenchPage class="biz-index-detail-page">
    <PageHeader
      variant="entity"
      presentation="plain"
      action-presentation="inline"
      domain="knowledge"
      :title="index?.indexName || '业务数据索引'"
      tag-placement="title"
      show-back
      back-label="返回业务数据索引列表"
      @back="back"
    >
      <template #tags>
        <StatusTag v-if="index" v-bind="indexStatus(index.status)" />
      </template>
      <template v-if="index" #meta>
        <div class="identity">
          <button type="button" title="复制索引编码" aria-label="复制索引编码" @click="copyCode">{{ code }}<el-icon><CopyDocument /></el-icon></button>
          <span>项目 {{ index.projectCode || '未绑定' }}</span>
          <span>租户 {{ index.tenantId || '未配置' }}</span>
          <span>来源 {{ index.sourceSystem }}</span>
        </div>
      </template>
      <template #actions>
        <LiquidGlassDropdown v-if="index && writable" trigger="click" source="wallpaper" @command="handleAction">
          <LiquidGlassButton source="wallpaper" circle :icon="MoreFilled" :disabled="loading || deleting" aria-label="更多索引操作" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="link" :icon="Link">复制详情链接</el-dropdown-item>
              <el-dropdown-item command="delete" divided :icon="Delete"><span class="danger">删除索引</span></el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </LiquidGlassDropdown>
        <LiquidGlassButton source="wallpaper" circle :icon="Refresh" title="刷新索引" :loading="loading" :disabled="editing || deleting" aria-label="刷新索引" @click="load" />
        <LiquidGlassButton v-if="index && writable" source="wallpaper" type="primary" :icon="EditPen"
          :disabled="loading || deleting" @click="editing = true">
          {{ index.status === 'PENDING' ? '配置并激活' : '编辑索引' }}
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice v-if="error" type="error" title="无法查看索引" :description="error">
      <template #actions><LiquidGlassButton @click="load">重新加载</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassNotice v-else-if="!index" title="正在读取索引配置…" />
    <template v-else>
      <LiquidGlassNotice v-if="index.status === 'PENDING'" type="warning" title="SDK 已声明索引，等待激活"
        description="核对租户与字段，选择向量模型。激活时默认开通本项目 SDK 同步和搜索。" />
      <LiquidGlassNotice v-if="statsError" type="warning" title="统计暂不可用" :description="statsError">
        <template #actions><LiquidGlassButton @click="loadStats">重试</LiquidGlassButton></template>
      </LiquidGlassNotice>

      <LiquidGlassCard :key="scope" source="wallpaper" class="index-workspace">
        <LiquidGlassTabs v-model="tab" presentation="underline" source="backdrop">
          <el-tab-pane v-for="pane in panes" :key="pane.name" :label="pane.label" :name="pane.name" lazy>
            <template #label>
              <span class="tab-label" :aria-label="pane.label"><el-icon><component :is="pane.icon" /></el-icon><span class="full">{{ pane.label }}</span><span class="short" aria-hidden="true">{{ pane.short }}</span>
                <span v-if="pane.name === 'sync' && hasFailure" class="failure-dot" aria-label="有同步异常" />
              </span>
            </template>
            <IndexOverview v-if="pane.name === 'overview'" :index="index" :stats="stats" :fields="fields"
              :embedding="embeddingLabel" :reranker="rerankerLabel" :has-failure="hasFailure" @navigate="tab = $event" />
            <IndexFields v-else-if="pane.name === 'structure'" :fields="fields" :template="index.textTemplate || ''" />
            <IndexSync v-else-if="pane.name === 'sync' && tab === 'sync'" :index="index" :stats="stats" :writable="writable" :refresh-key="refreshKey"
              @refresh="load" @guide="tab = 'sdk'" @test="tab = 'test'" />
            <IndexSearch v-else-if="pane.name === 'test'" :active="tab === 'test'" :index="index" :stats="stats" :fields="fields"
              @searched="loadStats" @guide="tab = 'sdk'" @sync="tab = 'sync'" />
            <IndexSdk v-else-if="pane.name === 'sdk'" :active="tab === 'sdk'" :index="index" :fields="fields" />
          </el-tab-pane>
        </LiquidGlassTabs>
      </LiquidGlassCard>

      <IndexEditor v-if="editing && writable" :key="scope" :index="index" :start-at="tab === 'structure' ? 1 : tab === 'sdk' ? 2 : 0" @close="editing = false" @saved="saved" />
      <AppDialog v-model="confirming" title="删除业务数据索引" width="min(460px, 96vw)" :show-close="!deleting"
        :close-on-press-escape="!deleting" :close-on-click-modal="false">
        <p>将删除项目 {{ index.projectCode }}、租户 {{ index.tenantId }} 的索引 {{ code }} 和全部索引记录。删除后无法恢复，编码也不能复用。</p>
        <p v-if="deleteError" role="alert">{{ deleteError }}</p>
        <template #footer>
          <LiquidGlassButton :disabled="deleting" @click="confirming = false">取消</LiquidGlassButton>
          <LiquidGlassButton type="danger" :loading="deleting" @click="remove">确认删除</LiquidGlassButton>
        </template>
      </AppDialog>
    </template>
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { CopyDocument, Delete, EditPen, Grid, Link, Monitor, MoreFilled, Odometer, Refresh, RefreshRight, Search } from '@element-plus/icons-vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassDropdown, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { deleteBizIndex, getBizIndexDetail, getBizIndexStats } from '@/api/bizIndex'
import type { BizIndex, BizIndexForm, BizIndexStats } from '@/types/bizIndex'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { errorText, indexAccess, useIndexScope } from './biz-index/indexAccess'
import { useKnowledgeModels } from './knowledge/useKnowledgeModels'
import { fieldsOf, indexRoute, indexStatus } from './biz-index/indexModel'
import IndexEditor from './biz-index/IndexEditor.vue'
import IndexFields from './biz-index/IndexFields.vue'
import IndexOverview from './biz-index/IndexOverview.vue'
import IndexSync from './biz-index/IndexSync.vue'
import IndexSearch from './biz-index/IndexSearch.vue'
import IndexSdk from './biz-index/IndexSdk.vue'

const route = useRoute()
const router = useRouter()
const { project, tenant, scope, canRead, inScope } = useIndexScope()
const code = computed(() => String(route.params.code))
const panes = [
  { name: 'overview', label: '概览', short: '概览', icon: Odometer },
  { name: 'structure', label: '数据结构', short: '结构', icon: Grid },
  { name: 'sync', label: '数据同步', short: '同步', icon: RefreshRight },
  { name: 'test', label: '检索测试', short: '检索', icon: Search },
  { name: 'sdk', label: 'SDK 接入', short: 'SDK', icon: Monitor },
]
const tab = computed({
  get: () => panes.find(pane => pane.name === route.query.tab)?.name ?? 'overview',
  set: (value: string) => { void router.replace({ query: { ...route.query, tab: value } }) },
})
const index = ref<BizIndex>()
const stats = ref<BizIndexStats>()
const hasFailure = computed(() => !!(stats.value?.failedCount || stats.value?.rebuildFailedCount || index.value?.status === 'FAILED'))
const error = ref('')
const statsError = ref('')
const loading = ref(false)
const editing = ref(false)
const confirming = ref(false)
const deleting = ref(false)
const deleteError = ref('')
const refreshKey = ref(0)
function modelLabel(type: 'EMBEDDING' | 'RERANKER', id: () => string | null | undefined) {
  const { models } = useKnowledgeModels(type, () => id() ? index.value?.projectCode || undefined : undefined)
  return computed(() => {
    const model = models.value.find(item => item.id === id())
    return model?.name || model?.modelName || id()
  })
}
const embeddingLabel = modelLabel('EMBEDDING', () => index.value?.embeddingModelInstanceId)
const rerankerLabel = modelLabel('RERANKER', () => index.value?.rerankModelInstanceId)
const fields = computed(() => fieldsOf(index.value?.fieldSchema || ''))
const writable = computed(() => !!index.value && inScope(index.value) && indexAccess(index.value.projectCode, true))
let generation = 0
let statsGeneration = 0
let timer: ReturnType<typeof setTimeout> | undefined

async function copyCode() {
  if ((await copyAiCodingText(code.value)).copied) ElMessage.success('已复制索引编码')
  else ElMessage.warning('请选中索引编码手动复制')
}
async function handleAction(command: string) {
  if (command === 'link' && index.value) {
    const href = router.resolve(indexRoute(index.value, tab.value)).href
    if ((await copyAiCodingText(new URL(href, window.location.href).href)).copied) ElMessage.success('已复制详情链接')
    else ElMessage.warning('浏览器未允许复制，请手动复制页面地址')
  }
  if (command === 'delete' && writable.value && !loading.value && !deleting.value) {
    deleteError.value = ''
    confirming.value = true
  }
}

function back() {
  void router.push({ name: 'BizIndexList', query: { projectCode: project.value || undefined, tenantId: tenant.value || undefined } })
}

async function loadStats() {
  const row = index.value
  if (!row) return
  clearTimeout(timer)
  const request = ++statsGeneration
  statsError.value = ''
  try {
    const { data } = await getBizIndexStats(row.indexCode)
    if (request !== statsGeneration || row !== index.value) return
    if (!data || data.indexCode !== row.indexCode) throw new Error('统计信息与索引不匹配。')
    const changed = stats.value && (data.failedCount !== stats.value.failedCount || data.rebuildFailedCount !== stats.value.rebuildFailedCount)
    stats.value = data
    if (changed && !loading.value) refreshKey.value++
    if (!editing.value && !confirming.value && data.status && row.status !== data.status && !loading.value) {
      void load()
      return
    }
    if (data.pendingCount || data.status === 'REBUILDING' || data.status !== row.status) {
      timer = setTimeout(loadStats, 5000)
    }
  } catch (e) {
    if (request === statsGeneration) {
      stats.value = undefined
      statsError.value = errorText(e)
    }
  }
}

async function load() {
  if (editing.value || deleting.value || loading.value) return
  const request = ++generation
  clearTimeout(timer)
  statsGeneration++
  error.value = statsError.value = ''
  loading.value = true
  try {
    if (!canRead.value || !/^[A-Za-z][A-Za-z0-9_]{1,62}$/.test(code.value)) throw new Error('请核对索引链接和项目读取权限。')
    const { data } = await getBizIndexDetail(code.value)
    if (request !== generation) return
    if (!data || data.indexCode !== code.value || !inScope(data)) throw new Error('索引与当前项目或租户不匹配，请返回列表重新选择。')
    index.value = data
    refreshKey.value++
    await loadStats()
  } catch (e) {
    if (request === generation) {
      index.value = stats.value = undefined
      error.value = errorText(e)
    }
  } finally {
    if (request === generation) loading.value = false
  }
}

function saved(form: BizIndexForm) {
  editing.value = false
  if (tenant.value && tenant.value !== form.tenantId) void router.replace(indexRoute(form, tab.value))
  else void load()
}

async function remove() {
  if (!confirming.value || !writable.value || deleting.value || !index.value) return
  const request = generation
  deleting.value = true
  deleteError.value = ''
  clearTimeout(timer)
  try {
    await deleteBizIndex(index.value.indexCode)
    if (request !== generation) return
    ElMessage.success('已删除业务数据索引')
    confirming.value = false
    back()
  } catch (e) {
    if (request === generation) deleteError.value = errorText(e)
  } finally {
    if (request === generation) deleting.value = false
  }
}
function invalidate() {
  generation++
  statsGeneration++
  clearTimeout(timer)
}
watch([scope, tab], () => {
  editing.value = confirming.value = false
  deleteError.value = ''
}, { flush: 'sync' })
watch(scope, () => {
  invalidate()
  index.value = stats.value = undefined
  loading.value = deleting.value = false
  void load()
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(invalidate)
</script>

<style scoped lang="scss">
.biz-index-detail-page :deep(.app-page-header:not(.is-collapsed) .app-page-header__meta) { max-height: none; }
.index-workspace { padding-top: 0; }
.short { display: none; }
.index-workspace :deep(.el-tab-pane) { padding: 20px 2px 2px; }
.identity, .identity button, .tab-label { display: flex; align-items: center; gap: 7px; }
.identity { flex-wrap: wrap; gap: 4px 0; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
.identity button {
  min-width: 0; cursor: pointer; padding: 0; border: 0; border-radius: 3px;
  background: none; font: 13px/1.6 var(--font-family-mono); color: inherit;
}
.identity button:hover { color: var(--text-on-wallpaper); text-decoration: underline; }
.identity span { display: inline-flex; align-items: center; }
.identity span::before { content: ''; height: 12px; border-left: 1px solid currentColor; opacity: .35; margin: 0 12px; }
.tab-label { font-size: 14px; }
.tab-label .el-icon { font-size: 17px; }
.failure-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--status-danger); }
.danger, [role=alert] { color: var(--status-danger); }
@media (max-width: 820px) {
  .tab-label .el-icon { display: none; }
  .identity { gap: 4px 14px; }
  .identity span::before { display: none; }
  .index-workspace :deep(.el-tabs__nav) { gap: 16px; }
}
@media (max-width: 580px) {
  .tab-label { font-size: 13px; gap: 3px; }
  .full { position: absolute; clip-path: inset(50%); white-space: nowrap; width: 1px; height: 1px; overflow: hidden; }
  .short { display: inline; }
  .identity, .identity button { font-size: 12px; line-height: 1.5; }
  .index-workspace :deep(.el-tabs__nav) { width: 100%; justify-content: space-between; }
  .index-workspace :deep(.el-tabs__nav) { gap: 10px; }
  .index-workspace :deep(.el-tab-pane) { padding-top: 14px; }
}
</style>
