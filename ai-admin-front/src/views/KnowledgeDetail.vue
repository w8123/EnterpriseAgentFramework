<template>
  <WorkbenchPage :key="platformSessionId" class="knowledge-workspace" density="compact">
    <PageHeader variant="entity" presentation="plain" action-presentation="inline" domain="knowledge"
      :title="kb?.name || kbCode">
      <template #leading>
        <LiquidGlassButton source="wallpaper" circle :icon="ArrowLeft" aria-label="返回知识库列表"
          title="返回知识库列表" @click="router.push('/knowledge')" />
      </template>
      <template v-if="kb" #tags>
        <StatusTag :label="scopeLabel(kb.scope, kb.projectCode)" :tone="kb.scope === 'PROJECT' ? 'info' : 'success'" />
        <span v-if="external" class="summary">{{ kb.external?.providerName || kb.externalProvider }} · {{ kb.external?.datasets?.length ?? 0 }} 个远端库</span>
        <span v-else-if="stats" class="summary">{{ stats.fileCount }} 个文件　{{ stats.activeChunkCount }} / {{ stats.chunkCount }} 段启用</span>
        <el-button v-if="statsError && !external" link @click="fetchStats">统计未更新，重试</el-button>
        <el-button link @click="activeTab = 'hits'">{{ usageSummary }}</el-button>
      </template>
      <template v-if="kb" #actions>
        <AiHandoffButton v-if="canWrite && !external && kb?.scope !== 'RESOURCE'" scenario="knowledge-import" :context="{ knowledgeBaseCode: kbCode }" />
        <ResourceAccessButton v-if="kb?.scope === 'RESOURCE' && kb.resourceActions?.includes('MANAGE')" resource-type="KNOWLEDGE" :id="kb.id" :name="kb.name" />
        <LiquidGlassButton v-if="canAttach" source="wallpaper" type="primary" :icon="Connection"
          :disabled="kb.status !== 1" @click="attachVisible = true">接入 Agent</LiquidGlassButton>
      </template>
    </PageHeader>

    <el-alert v-if="loadError" type="error" :closable="false" title="无法读取最新库信息，请确认权限或重新加载">
      <el-button link @click="fetchBase">重新加载</el-button>
    </el-alert>
    <el-skeleton v-if="!kb && !loadError" :rows="5" animated />
    <LiquidGlassTabs v-if="kb" v-model="activeTab" source="wallpaper" class="knowledge-tabs">
      <el-tab-pane :label="external ? '外部连接' : '资料管理'" name="files" lazy>
        <ExternalKnowledgeConnectionTab v-if="external" ref="connection" :kb-code="kbCode" :kb="kb" @saved="fetchBase" />
        <KnowledgeFilesTab v-else ref="files" :key="workJob || kbCode" :work-job="workJob"
          :kb-code="kbCode" :kb="kb" :active="activeTab === 'files'"
          @changed="contentChanged" @inspect="inspect" @verify="verify" />
      </el-tab-pane>
      <el-tab-pane label="检索验证" name="retrieval" lazy>
        <KnowledgeRetrievalTab ref="retrieval" :kb-code="kbCode" :kb="kb" :active="activeTab === 'retrieval'"
          @recorded="refreshUsageData" @inspect="inspect" />
      </el-tab-pane>
      <el-tab-pane label="使用与质量" name="hits" lazy>
        <section class="references" aria-label="引用关系">
          <div class="reference-heading">
            <h2>引用关系</h2>
            <span>{{ usageSummary }}</span>
            <el-button link type="primary" :loading="usageState === 'loading'" @click="fetchUsage">刷新引用</el-button>
          </div>
          <p v-if="usageState === 'unavailable'" role="alert">未能核实引用。请检查 Workflow 读取权限和服务状态，变更范围前请联系项目负责人。</p>
          <template v-if="usageState === 'ready'">
            <p v-if="!usage.workflows.length && !usage.hiddenWorkflowCount">没有查到引用本库的 Workflow。可先验证常用问题，再接入 Agent。</p>
            <div v-for="flow in usage.workflows" :key="flow.id" class="reference">
              <router-link :to="'/workflows/' + encodeURIComponent(flow.id) + '/studio'">{{ flow.name }}</router-link>
              <span>{{ flow.projectCode }}</span>
              <StatusTag :label="referenceLabel(flow)" :tone="flow.publishedReference ? 'success' : 'info'" />
              <span v-if="flow.publishedWriteReference">含知识写入</span>
              <span v-if="!flow.agents?.length">无可见 Agent</span>
              <router-link v-for="agent in flow.agents" :key="agent.id" :to="'/agent/' + encodeURIComponent(agent.id) + '/edit'">
                {{ agent.name }}{{ agent.configVersion ? ' · 配置 v' + agent.configVersion : '' }}{{ agent.workflowVersion ? ' · 流程 ' + agent.workflowVersion : '' }}
              </router-link>
              <template v-if="!external">
                <el-button v-for="profile in flow.retrievalProfiles" :key="profile.version + '/' + profile.nodeId"
                  link type="primary" @click="tryProfile(flow, profile)">试用 {{ profile.version }} · {{ profile.nodeId }} 的检索参数</el-button>
              </template>
            </div>
            <p v-if="usage.hiddenWorkflowCount">另有 {{ usage.hiddenWorkflowCount }} 个引用来自不可见项目。</p>
          </template>
        </section>
        <KnowledgeHitsTab ref="hits" :kb-code="kbCode" :kb="kb" @verify="verify" @inspect="inspect" />
      </el-tab-pane>
      <el-tab-pane label="设置" name="settings" lazy>
        <KnowledgeSettingsTab ref="settings" :kb-code="kbCode" :kb="kb" :model-name="modelName"
          :impact="usageSummary" @saved="fetchBase" @trial="trial" />
      </el-tab-pane>
    </LiquidGlassTabs>
    <KnowledgeAttachAgentDialog v-if="kb && canAttach" v-model="attachVisible" :kb-code="kbCode"
      :kb-name="kb.name" :resource-id="kb.scope === 'RESOURCE' ? kb.id : undefined" :project-code="kb.scope === 'PROJECT' ? kb.projectCode : null" @attached="fetchUsage" />
    <KnowledgeEvidenceDrawer v-if="source && !external" ref="drawer" :key="source.fileId" :target="source"
      :kb-code="kbCode" :can-write="canWrite" @close="source = null" @changed="paragraphChanged" @verify="verify" />
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Connection } from '@element-plus/icons-vue'
import { ElMessageBox } from 'element-plus'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassButton, LiquidGlassTabs } from '@/components/common/liquid-glass'
import { getKnowledgeBase, getKnowledgeStats, getKnowledgeUsage } from '@/api/knowledge'
import type { KnowledgeBase, KnowledgeStats, KnowledgeUsage, KnowledgeWorkflowUsage, KbConfig } from '@/types/knowledge'
import KnowledgeFilesTab from './knowledge/KnowledgeFilesTab.vue'
import ExternalKnowledgeConnectionTab from './knowledge/ExternalKnowledgeConnectionTab.vue'
import KnowledgeRetrievalTab from './knowledge/KnowledgeRetrievalTab.vue'
import KnowledgeHitsTab from './knowledge/KnowledgeHitsTab.vue'
import KnowledgeSettingsTab from './knowledge/KnowledgeSettingsTab.vue'
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import KnowledgeAttachAgentDialog from './knowledge/KnowledgeAttachAgentDialog.vue'
import KnowledgeEvidenceDrawer from './knowledge/KnowledgeEvidenceDrawer.vue'
import type { EvidenceTarget } from './knowledge/knowledgeQuality'
import { resolveKnowledgeDetailTab, scopeLabel, usageFor, type KnowledgeDetailTab } from './knowledge/knowledgeDetailModel'
import { useModelNames } from './knowledge/useModelNames'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_AGENT_PUBLISH, PLATFORM_PERMISSION_KNOWLEDGE_WRITE, PLATFORM_PERMISSION_WORKFLOW_PUBLISH, PLATFORM_PERMISSION_WORKFLOW_READ } from '@/auth/platformAccess'

import { platformSessionId } from '@/auth/platformSession'
const { can } = usePlatformCan()
const canAttach = computed(() => can(PLATFORM_PERMISSION_AGENT_PUBLISH) && can(PLATFORM_PERMISSION_WORKFLOW_PUBLISH)
  && (kb.value?.scope !== 'RESOURCE' || kb.value.resourceActions?.includes('MANAGE')))
const canWrite = computed(() => kb.value?.scope === 'RESOURCE'
  ? !!kb.value.resourceActions?.includes('WRITE') : can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))
const route = useRoute()
const workJob = computed(() => typeof route.query.workJob === 'string' && /^dij_[A-Za-z0-9_-]+$/.test(route.query.workJob)
  ? route.query.workJob : undefined)
const router = useRouter()
const kbCode = String(route.params.code)
const activeTab = ref<KnowledgeDetailTab>(resolveKnowledgeDetailTab(route.query.tab))
const kb = ref<KnowledgeBase | null>(null)
const stats = ref<KnowledgeStats | null>(null)
const usages = ref<KnowledgeUsage[]>([])
const attachVisible = ref(false)
const loadError = ref(false)
const statsError = ref(false)
const usageState = ref<'loading' | 'unavailable' | 'ready'>('loading')
const source = ref<EvidenceTarget | null>(null)
const files = ref<InstanceType<typeof KnowledgeFilesTab>>()
const drawer = ref<InstanceType<typeof KnowledgeEvidenceDrawer>>()
const hits = ref<InstanceType<typeof KnowledgeHitsTab>>()
const retrieval = ref<InstanceType<typeof KnowledgeRetrievalTab>>()
const settings = ref<InstanceType<typeof KnowledgeSettingsTab>>()
const connection = ref<InstanceType<typeof ExternalKnowledgeConnectionTab>>()
const { loadModelNames, modelName } = useModelNames()
const usage = computed(() => usageFor(usages.value, kbCode))
const external = computed(() => kb.value?.sourceType === 'EXTERNAL')
const usageSummary = computed(() => {
  if (usageState.value === 'loading') return '正在核实引用'
  if (usageState.value !== 'ready') return '引用未核实'
  const total = usage.value.workflows.length + (usage.value.hiddenWorkflowCount || 0)
  return total ? total + ' 个 Workflow 引用' : '暂无引用'
})
function referenceLabel(flow: KnowledgeWorkflowUsage) {
  if (flow.publishedReference) return flow.draftReference ? '已发布 · 当前配置' : '仅发布版'
  if (flow.draftReference) return '仅当前配置'
  return flow.status === 'ACTIVE' ? '工作流已发布' : '草稿'
}

let baseGeneration = 0
let usageGeneration = 0
let statsGeneration = 0
async function fetchBase() {
  const id = ++baseGeneration
  loadError.value = false
  try {
    const { data } = await getKnowledgeBase(kbCode)
    if (id !== baseGeneration) return
    if (!data || data.code !== kbCode) throw new Error()
    kb.value = data
    if (!external.value) {
      void fetchStats()
      void loadModelNames()
    }
  } catch {
    if (id === baseGeneration) loadError.value = true
  }
}
async function fetchStats() {
  if (external.value) return
  const id = ++statsGeneration
  try {
    const { data } = await getKnowledgeStats(kbCode)
    if (id === statsGeneration) { stats.value = data; statsError.value = false }
  } catch {
    if (id === statsGeneration) { statsError.value = true; stats.value = null }
  }
}
async function fetchUsage() {
  const id = ++usageGeneration
  usageState.value = 'loading'
  try {
    if (!can(PLATFORM_PERMISSION_WORKFLOW_READ)) throw new Error()
    const { data } = await getKnowledgeUsage([kbCode])
    if (id !== usageGeneration) return
    if (!Array.isArray(data) || !data.some(row => row.knowledgeBaseCode === kbCode && Array.isArray(row.workflows))) throw new Error()
    usages.value = data
    usageState.value = 'ready'
  } catch {
    if (id === usageGeneration) usageState.value = 'unavailable'
  }
}

function inspect(target: EvidenceTarget) { source.value = target }
async function verify(query = '', run = false) {
  source.value = null
  activeTab.value = 'retrieval'
  await nextTick()
  retrieval.value?.prepare(query, run)
}
async function tryProfile(flow: KnowledgeWorkflowUsage, profile: NonNullable<KnowledgeWorkflowUsage['retrievalProfiles']>[number]) {
  activeTab.value = 'retrieval'
  await nextTick()
  retrieval.value?.applyWorkflow(flow.name, profile)
}
async function trial(config: KbConfig) {
  activeTab.value = 'retrieval'
  await nextTick()
  retrieval.value?.applyTrial(config)
}
function refreshUsageData() {
  void hits.value?.refresh()
  void fetchStats()
}
function paragraphChanged() {
  void files.value?.fetchFiles()
  contentChanged()
}
function contentChanged() {
  retrieval.value?.invalidate()
  refreshUsageData()
}

watch(() => route.query.tab, tab => { activeTab.value = resolveKnowledgeDetailTab(tab) })
watch(activeTab, tab => {
  if (route.query.tab !== tab) void router.replace({ query: { ...route.query, tab } })
})

const dirty = computed(() => settings.value?.dirty || connection.value?.dirty || drawer.value?.dirty || retrieval.value?.dirty)
function protect(event: BeforeUnloadEvent) {
  if (dirty.value) { event.preventDefault(); event.returnValue = '' }
}
async function canLeave() {
  if (!dirty.value) return true
  try {
    const message = retrieval.value?.dirty
      ? '离开后会丢失未导出的题集和未保存的修改。可先在「检索验证」中导出题集。'
      : '离开后会丢失未保存的修改。'
    await ElMessageBox.confirm(message, '离开知识库', { confirmButtonText: '放弃修改并离开', cancelButtonText: '继续编辑' })
    return true
  } catch { return false }
}
watch(platformSessionId, () => {
  kb.value = null
  stats.value = null
  usages.value = []
  source.value = null
  attachVisible.value = false
  statsGeneration++
  void fetchBase()
  void fetchUsage()
}, { flush: 'sync' })
onBeforeRouteLeave(canLeave)
onBeforeRouteUpdate(to => String(to.params.code) === kbCode || canLeave())
onMounted(() => {
  window.addEventListener('beforeunload', protect)
  void fetchBase()
  void fetchUsage()
})
onBeforeUnmount(() => {
  baseGeneration++; usageGeneration++; statsGeneration++
  window.removeEventListener('beforeunload', protect)
})
</script>

<style scoped lang="scss">
.summary, .references { font-size: 13px; color: var(--text-secondary); }
.references { border-bottom: 1px solid var(--border-subtle); padding: 0 4px 12px; margin-bottom: 16px; }
.reference, .reference-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; }
.reference { margin-top: 8px; }
.reference-heading h2 { font-size: 16px; margin: 0; color: var(--text-primary); }
.reference a { color: var(--text-link); overflow-wrap: anywhere; }
.references p { margin: 8px 0 0; }
</style>
