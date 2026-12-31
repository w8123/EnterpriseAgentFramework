<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { getBusinessMethodReferences } from '@/api/businessMethod'
import { getHttpApiReferences } from '@/api/httpApi'
import { listPublishedPageWorkflows, listWorkbenchPageActionReferences, type PageActionWorkflowReference } from '@/api/pageWorkbench'
import type { BusinessResource } from '@/api/projectBusinessResources'
import type { ProjectPage, PublishedPageWorkflow } from '@/types/pageWorkbench'
import type { AssetReferences, AssetUsage } from '@/types/assetReferences'
import { referenceKindLabel, referenceStage, usageRoute } from '@/views/capability/referenceUsage'
import { projectError } from './resourceModel'

const props = defineProps<{ projectCode: string; row: BusinessResource; page?: ProjectPage; initialAction?: string }>()
const router = useRouter()
const references = ref<AssetReferences>()
const workflows = ref<PublishedPageWorkflow[]>([])
const nodes = ref<PageActionWorkflowReference[]>([])
const actionKey = ref(props.initialAction || props.page?.actions[0]?.actionKey || '')
const loading = ref(false)
const error = ref('')
const nodeError = ref('')
const nodeLoading = ref(false)
let request = 0
let nodeRequest = 0

async function load() {
  const seq = ++request
  const { projectCode, row } = props
  loading.value = true
  error.value = ''
  references.value = undefined
  workflows.value = []
  try {
    if (row.subjectType === 'PAGE') {
      const { data } = await listPublishedPageWorkflows(projectCode, row.qualifiedName)
      if (request !== seq) return
      if (!Array.isArray(data) || data.some(w => w.pageKey !== row.qualifiedName)) throw new Error('Page mismatch')
      workflows.value = data
    } else {
      const { data } = await (row.subjectType === 'HTTP_API' ? getHttpApiReferences(row.subjectId)
        : getBusinessMethodReferences(projectCode, row.qualifiedName))
      if (request !== seq) return
      if (!Array.isArray(data?.references)) throw new Error('Usage unavailable')
      references.value = data
    }
  } catch (cause) {
    if (request === seq) error.value = projectError(cause, '当前无法查询使用引用，请重试。')
  } finally {
    if (request === seq) loading.value = false
  }
}

async function loadNodes() {
  const seq = ++nodeRequest
  nodes.value = []
  nodeError.value = ''
  const { projectCode, page } = props
  const key = actionKey.value
  if (!page || !key) return
  nodeLoading.value = true
  try {
    const { data } = await listWorkbenchPageActionReferences(projectCode, page.pageKey, key)
    if (seq !== nodeRequest) return
    if (!Array.isArray(data) || data.some(item => item.projectCode !== projectCode || item.pageKey !== page.pageKey || item.actionKey !== key)) {
      throw new Error('Action mismatch')
    }
    nodes.value = data
  } catch (cause) {
    if (seq === nodeRequest) nodeError.value = projectError(cause, '当前无法查询动作的流程节点引用，请稍后重试。')
  } finally {
    if (seq === nodeRequest) nodeLoading.value = false
  }
}
function go(usage: AssetUsage) {
  const target = usageRoute(usage)
  if (target) void router.push(target)
}
watch(() => props.row, load, { immediate: true })
watch([actionKey, () => props.page], loadNodes, { immediate: true })
onBeforeUnmount(() => { request++; nodeRequest++ })
</script>

<template>
  <section class="usage">
    <header><h3>{{ page ? '页面发布与 Agent 绑定' : '使用位置' }}</h3>
      <LiquidGlassButton link :icon="Refresh" :loading="loading" @click="load">刷新</LiquidGlassButton>
    </header>
    <LiquidGlassNotice v-if="error" type="warning" :title="error" />
    <el-skeleton v-else-if="loading" :rows="2" animated />
    <template v-else-if="references">
      <LiquidGlassNotice v-if="references.runtimeEvidence !== 'COMPLETE' || references.publicationEvidence !== 'COMPLETE'"
        type="warning" title="运行或发布证据尚未完整取得，不能据此判断没有引用。" />
      <p v-if="!references.references.length">暂无已确认的直接引用。</p>
      <article v-for="(item, i) in references.references" :key="i">
        <header><strong>{{ item.name || item.id }}</strong><el-tag>{{ referenceKindLabel(item.kind) }}</el-tag></header>
        <p>{{ referenceStage(item.stage) }} {{ item.version }} {{ item.nodeId }}</p>
        <LiquidGlassButton v-if="usageRoute(item)" link type="primary" @click="go(item)">查看{{ item.kind === 'WORKFLOW' ? '编排' : '详情' }}</LiquidGlassButton>
      </article>
    </template>
    <template v-else>
      <p v-if="!workflows.length">暂无已确认的页面发布记录。</p>
      <article v-for="item in workflows" :key="`${item.workflowVersionId}/${item.agentConfigVersionId}`">
        <header>
          <LiquidGlassButton link type="primary" @click="go({ kind: 'WORKFLOW', id: item.workflowId, versionId: item.workflowVersionId })">
            {{ item.workflowName }} · {{ item.workflowVersion }}
          </LiquidGlassButton>
          <LiquidGlassButton v-if="item.agentId" link type="primary" @click="go({ kind: 'AGENT', id: item.agentId })">
            {{ item.agentName }} · 版本 {{ item.agentConfigVersion }}
          </LiquidGlassButton>
        </header>
        <p>近期调用 {{ item.recentCallCount }} 次 · {{ item.latestCallAt || '暂无最近调用' }} {{ item.latestCallStatus }}</p>
        <code v-if="item.latestTraceId">Trace {{ item.latestTraceId }}</code>
      </article>
    </template>
    <template v-if="page?.actions.length">
      <header><h3>按动作定位 Workflow 节点</h3><LiquidGlassButton link :icon="Refresh" :loading="nodeLoading" @click="loadNodes">刷新</LiquidGlassButton></header>
      <LiquidGlassSelect v-model="actionKey" aria-label="选择页面动作">
        <el-option v-for="action in page.actions" :key="action.id" :value="action.actionKey" :label="`${action.title} · ${action.actionKey}`" />
      </LiquidGlassSelect>
      <LiquidGlassNotice v-if="nodeError" type="warning" :title="nodeError" />
      <p v-else-if="nodeLoading">正在获取节点引用…</p>
      <p v-else-if="!nodes.length">当前动作暂无已确认的节点引用。</p>
      <article v-for="(item, i) in nodes" :key="i">
        <strong>{{ item.workflowName }} {{ item.workflowVersion || '' }} · {{ item.nodeName || item.nodeId }}</strong>
        <p>{{ item.graphSource === 'PUBLISHED' ? '已发布版本' : '草稿编排' }}{{ item.agentName ? ` · 关联 Agent：${item.agentName}` : '' }}</p>
        <LiquidGlassButton v-if="item.workflowId" link type="primary" @click="go({ kind: 'WORKFLOW', id: item.workflowId,
          versionId: item.workflowVersionId ?? undefined, stage: item.graphSource, nodeId: item.nodeId })">打开编排</LiquidGlassButton>
      </article>
    </template>
  </section>
</template>

<style scoped>
.usage, article { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; overflow-wrap: anywhere; }
header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
h3, p { margin: 0; }
article { padding: 14px; border: 1px solid var(--border-divider); border-radius: var(--radius-lg); gap: 8px; justify-items: start; }
code, p { color: var(--text-secondary); line-height: 1.6; font-size: 13px; }
</style>
