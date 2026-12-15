<template>
  <WorkbenchPage class="knowledge-detail-page" density="comfortable">
    <PageHeader
      variant="entity"
      presentation="plain"
      action-presentation="inline"
      domain="knowledge"
      :title="kbInfo?.name || '知识库详情'"
    >
      <template #leading>
        <LiquidGlassButton source="wallpaper" circle :icon="ArrowLeft" aria-label="返回知识库列表" title="返回知识库列表" @click="router.push('/knowledge')" />
      </template>
      <template #tags>
        <el-tag effect="plain" size="small">{{ kbCode }}</el-tag>
        <StatusTag :label="scopeLabel(kbInfo?.scope, kbInfo?.projectCode)" :tone="kbInfo?.scope === 'PROJECT' ? 'info' : 'success'" />
        <StatusTag v-if="isExternal" :label="`外部 · ${kbInfo?.external?.providerName || kbInfo?.externalProvider}`" tone="warning" />
      </template>
      <template #meta>
        <div class="knowledge-header-meta">
          <MetricStrip presentation="inline" source="wallpaper" :items="knowledgeMetrics" aria-label="知识库指标" />
          <span class="knowledge-header-meta__text">
            <template v-if="isExternal">内容在 {{ kbInfo?.external?.providerName || kbInfo?.externalProvider }} 里维护，检索时实时调用</template>
            <template v-else>
              向量模型 {{ modelName(kbInfo?.embeddingModelInstanceId) }}
              <template v-if="kbInfo?.rerankModelInstanceId"> · 重排模型 {{ modelName(kbInfo.rerankModelInstanceId) }}</template>
            </template>
          </span>
        </div>
      </template>
      <template #actions>
        <AiHandoffButton v-if="canWriteKnowledge && !isExternal" scenario="knowledge-import" :context="{ knowledgeBaseCode: kbCode }" />
        <LiquidGlassButton v-if="canAttachAgent" source="wallpaper" type="primary" :icon="Connection" @click="attachDialogVisible = true">接入 Agent</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassCard source="wallpaper" class="knowledge-usage" aria-labelledby="knowledge-usage-title">
      <h2 id="knowledge-usage-title" class="knowledge-usage__title">谁在用</h2>
      <div v-if="usage.workflows.length === 0 && !usage.hiddenWorkflowCount" class="usage-empty">
        <span>还没有 Agent 使用这个知识库。接入后，Agent 遇到相关问题会检索本库并按资料回答。</span>
        <el-button v-if="canAttachAgent" type="primary" link @click="attachDialogVisible = true">接入 Agent</el-button>
      </div>
      <div v-else class="usage-list">
        <div v-for="workflow in usage.workflows" :key="workflow.id" class="usage-row">
          <el-button type="primary" link @click="router.push(`/workflows/${workflow.id}/studio`)">{{ workflow.name }}</el-button>
          <StatusTag :label="workflow.status === 'ACTIVE' ? '已发布' : '草稿'" :tone="workflow.status === 'ACTIVE' ? 'success' : 'info'" />
          <span v-if="workflow.agents.length === 0" class="usage-muted">未接入 Agent</span>
          <template v-else>
            <span class="usage-muted">Agent</span>
            <el-button
              v-for="agent in workflow.agents"
              :key="agent.id"
              link
              @click="router.push(`/agent/${agent.id}/edit`)"
            >
              {{ agent.name }}
            </el-button>
          </template>
        </div>
        <div v-if="usage.hiddenWorkflowCount" class="usage-muted">另有 {{ usage.hiddenWorkflowCount }} 个 Workflow 在你没有权限的项目里。</div>
      </div>
    </LiquidGlassCard>

    <LiquidGlassTabs v-model="activeTab" source="wallpaper" class="knowledge-tabs">
      <el-tab-pane :label="isExternal ? '外部连接' : '文件'" name="files">
        <ExternalKnowledgeConnectionTab v-if="isExternal" :kb-code="kbCode" :kb="kbInfo" @saved="fetchKbInfo" />
        <KnowledgeFilesTab v-else-if="kbInfo" :key="kbCode" :kb-code="kbCode" :kb="kbInfo" :active="activeTab === 'files'" @changed="refreshSummary" />
      </el-tab-pane>
      <el-tab-pane label="检索测试" name="retrieval">
        <KnowledgeRetrievalTab :kb-code="kbCode" :kb="kbInfo" @recorded="hitsTabRef?.refresh()" />
      </el-tab-pane>
      <el-tab-pane label="命中分析" name="hits">
        <KnowledgeHitsTab ref="hitsTabRef" :kb-code="kbCode" :kb="kbInfo" />
      </el-tab-pane>
      <el-tab-pane label="设置" name="settings">
        <KnowledgeSettingsTab :kb-code="kbCode" :kb="kbInfo" :model-name="modelName" @saved="fetchKbInfo" />
      </el-tab-pane>
    </LiquidGlassTabs>

    <KnowledgeAttachAgentDialog
      v-model="attachDialogVisible"
      :kb-code="kbCode"
      :kb-name="kbInfo?.name || kbCode"
      @attached="fetchUsage"
    />
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Connection } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassTabs } from '@/components/common/liquid-glass'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { getKnowledgeBase, getKnowledgeStats, getKnowledgeUsage } from '@/api/knowledge'
import type { KnowledgeBase, KnowledgeStats, KnowledgeUsage } from '@/types/knowledge'
import KnowledgeFilesTab from './knowledge/KnowledgeFilesTab.vue'
import ExternalKnowledgeConnectionTab from './knowledge/ExternalKnowledgeConnectionTab.vue'
import KnowledgeRetrievalTab from './knowledge/KnowledgeRetrievalTab.vue'
import KnowledgeHitsTab from './knowledge/KnowledgeHitsTab.vue'
import KnowledgeSettingsTab from './knowledge/KnowledgeSettingsTab.vue'
import KnowledgeAttachAgentDialog from './knowledge/KnowledgeAttachAgentDialog.vue'
import { resolveKnowledgeDetailTab, scopeLabel, usageFor, type KnowledgeDetailTab } from './knowledge/knowledgeDetailModel'
import { useModelNames } from './knowledge/useModelNames'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_AGENT_WRITE, PLATFORM_PERMISSION_KNOWLEDGE_WRITE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const canAttachAgent = computed(() => can(PLATFORM_PERMISSION_AGENT_WRITE))
const canWriteKnowledge = computed(() => can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))

const route = useRoute()
const router = useRouter()
const kbCode = route.params.code as string

const activeTab = ref<KnowledgeDetailTab>(resolveKnowledgeDetailTab(route.query.tab))
const kbInfo = ref<KnowledgeBase | null>(null)
const stats = ref<KnowledgeStats | null>(null)
const usages = ref<KnowledgeUsage[]>([])
const attachDialogVisible = ref(false)
const hitsTabRef = ref<InstanceType<typeof KnowledgeHitsTab> | null>(null)
const { loadModelNames, modelName } = useModelNames()

const usage = computed(() => usageFor(usages.value, kbCode))
const isExternal = computed(() => kbInfo.value?.sourceType === 'EXTERNAL')
const knowledgeMetrics = computed<MetricStripItem[]>(() => isExternal.value ? [
  { key: 'datasets', label: '远端库', value: kbInfo.value?.external?.datasets?.length ?? 0, tone: 'brand' },
] : [
  { key: 'files', label: '文件', value: stats.value?.fileCount ?? 0 },
  { key: 'chunks', label: '段落', value: stats.value?.chunkCount ?? 0 },
  { key: 'active', label: '启用段落', value: stats.value?.activeChunkCount ?? 0 },
  { key: 'hits', label: '命中', value: stats.value?.hitCount ?? 0, tone: 'brand' },
])

async function fetchKbInfo() {
  const { data } = await getKnowledgeBase(kbCode)
  kbInfo.value = data ?? null
  if (kbInfo.value && kbInfo.value.sourceType !== 'EXTERNAL') {
    await Promise.all([fetchStats(), loadModelNames()])
  }
}

async function fetchStats() {
  const { data } = await getKnowledgeStats(kbCode)
  stats.value = data
}

async function fetchUsage() {
  try {
    const { data } = await getKnowledgeUsage([kbCode])
    usages.value = Array.isArray(data) ? data : []
  } catch {
    usages.value = []
  }
}

function refreshSummary() {
  if (!isExternal.value) void fetchStats()
}

watch(activeTab, (tab) => {
  void router.replace({ query: { ...route.query, tab } })
})

onMounted(() => {
  void Promise.all([fetchKbInfo(), fetchUsage()])
})
</script>

<style scoped lang="scss">
.knowledge-header-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 18px;
  min-width: 0;
}

.knowledge-header-meta__text {
  color: var(--text-on-wallpaper-secondary);
  font-size: 12.5px;
}

.knowledge-usage {
  display: grid;
  gap: 8px;
  padding-block: 12px;
}

.knowledge-usage__title {
  margin: 0;
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
}

.usage-empty,
.usage-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
  color: var(--text-secondary);
}

.usage-list {
  display: grid;
  gap: 6px;
}

.usage-muted {
  font-size: 12px;
  color: var(--text-muted);
}
</style>
