<template>
  <section class="agent-version-section">
    <WorkbenchPanel
      title="配置版本"
      description="只读查看不会改变编辑区。复制将替换当前草稿。"
      density="compact"
    >
      <template #actions>
        <StatusTag v-if="activeConfig" :label="`线上 v${activeConfig.versionNo}`" tone="success" />
        <StatusTag v-if="draftConfig" :label="`草稿 v${draftConfig.versionNo}`" tone="warning" />
      </template>
      <el-table v-loading="loading" :data="versions" class="config-version-table agent-version-table">
        <el-table-column label="版本" width="90"><template #default="{ row }"><strong>v{{ row.versionNo }}</strong></template></el-table-column>
        <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="versionStatusType(row.status)">{{ configVersionStatusLabel(row.status) }}</el-tag></template></el-table-column>
        <el-table-column label="员工选模" min-width="140"><template #default="{ row }">{{ modelSelectionSummary(versionModelSelection(row.configJson)) }}</template></el-table-column>
        <el-table-column label="Workflow" width="100"><template #default="{ row }">{{ row.tools?.length || 0 }} 个</template></el-table-column>
        <el-table-column label="Skill" width="100"><template #default="{ row }">{{ row.skills?.length || 0 }} 个</template></el-table-column>
        <el-table-column prop="publishedBy" label="发布人" min-width="140" />
        <el-table-column label="更新时间" min-width="168"><template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template></el-table-column>
        <el-table-column label="操作" width="168" fixed="right">
          <template #default="{ row }">
            <el-button link :disabled="busy" @click="preview = row">查看</el-button>
            <el-button v-if="row.status !== 'DRAFT' && canWriteAgent" link type="primary" :disabled="busy || hasChanges" @click="copy(row)">复制为草稿</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-button v-if="failed" link type="primary" @click="load(page)">读取失败，重试</el-button>
      <el-pagination v-if="total > pageSize" :current-page="page" :page-size="pageSize" :total="total"
        layout="prev, pager, next" :disabled="loading" @current-change="load" />
    </WorkbenchPanel>
    <AppDrawer v-if="preview" :model-value="true" :title="'只读查看 · v' + preview.versionNo"
      description="关闭后可继续编辑原草稿。" size="680px" append-to-body @update:model-value="preview = null">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="发布人">{{ preview.publishedBy || '尚未发布' }}</el-descriptions-item>
        <el-descriptions-item label="发布时间">{{ preview.publishedAt ? formatDateTime(preview.publishedAt) : '—' }}</el-descriptions-item>
        <el-descriptions-item label="员工选模范围">{{ modelSelectionSummary(previewSelection) }}</el-descriptions-item>
        <el-descriptions-item :label="previewSelection.mode === 'FIXED' ? '固定模型' : '默认模型'">{{ modelName(preview.modelInstanceId) }}</el-descriptions-item>
        <el-descriptions-item v-if="previewSelection.mode === 'LIMITED'" label="可选模型">
          <div v-for="id in previewSelection.modelInstanceIds" :key="id">{{ modelName(id) }}</div>
        </el-descriptions-item>
        <el-descriptions-item label="策略">{{ preview.policyProfile === 'DEV_ALLOW_ALL' ? '研发模式' : '标准策略' }}</el-descriptions-item>
        <el-descriptions-item label="总超时">{{ preview.totalTimeoutMs / 1000 }} 秒</el-descriptions-item>
        <el-descriptions-item label="Workflow">
          <div v-for="tool in preview.tools" :key="tool.workflowId">
            {{ tool.workflowName || tool.workflowId }} · {{ tool.workflowVersion || tool.workflowVersionId || '待发布时确定' }}
          </div>
          <span v-if="!preview.tools?.length">未绑定</span>
        </el-descriptions-item>
        <el-descriptions-item label="Skill">
          <div v-for="skill in preview.skills" :key="skill.skillId">
            {{ skill.displayName || skill.name || skill.skillId }} · {{ skill.version || skill.skillVersionId }}
          </div>
          <span v-if="!preview.skills?.length">未绑定</span>
        </el-descriptions-item>
        <el-descriptions-item label="协作">
          <div v-for="agent in preview.remoteAgents" :key="agent.toolName">
            {{ agent.remoteAgentKey || agent.toolName }} · 修订 {{ agent.remoteAgentRevisionId }}
          </div>
          <span v-if="!preview.remoteAgents?.length">未绑定</span>
        </el-descriptions-item>
      </el-descriptions>
      <h3>工作要求</h3>
      <pre>{{ preview.systemPrompt || '未填写' }}</pre>
      <template v-if="draftConfig && preview.id !== draftConfig.id">
        <h3>当前已保存草稿的工作要求</h3>
        <pre>{{ draftConfig.systemPrompt || '未填写' }}</pre>
      </template>
    </AppDrawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { getAgentVersionHistory } from '@/api/workflow'
import type { AgentConfigVersion } from '@/types/agent'
import AppDrawer from '@/components/common/AppDrawer.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import { useAgentEditorContext } from './useAgentEditor'
import { modelSelectionSummary, versionModelSelection } from './agentModelSelection'

defineProps<{ busy?: boolean }>()

const { agentId, hasChanges, canWriteAgent, activeConfig, draftConfig, handleCopyVersion, llmModelInstances } = useAgentEditorContext()
const pageSize = 10
const page = ref(1)
const total = ref(0)
const versions = shallowRef<AgentConfigVersion[]>([])
const loading = ref(false)
const failed = ref(false)
const preview = shallowRef<AgentConfigVersion | null>(null)
const previewSelection = computed(() => versionModelSelection(preview.value?.configJson))

function modelName(id?: string | null) {
  if (!id) return '未配置'
  const model = llmModelInstances.value.find(item => item.id === id)
  return model?.name ? model.name + ' · ' + id : id
}

function versionStatusType(status?: string) {
  if (status === 'ACTIVE') return 'success'
  if (status === 'DRAFT') return 'warning'
  return 'info'
}

function configVersionStatusLabel(status?: string) {
  if (status === 'ACTIVE') return '生效中'
  if (status === 'DRAFT') return '草稿'
  if (status === 'ARCHIVED') return '已归档'
  return status || '未配置'
}

function formatDateTime(value?: string | null) {
  if (!value) return '-'
  const parsed = Date.parse(value)
  return Number.isFinite(parsed) ? new Date(parsed).toLocaleString() : value
}

async function load(target: number) {
  loading.value = true
  failed.value = false
  try {
    const { data } = await getAgentVersionHistory(agentId, target, pageSize)
    versions.value = data.items
    total.value = data.total
    page.value = target
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}

async function copy(row: AgentConfigVersion) {
  await handleCopyVersion(row)
}

onMounted(() => load(1))
</script>

<style scoped>
.agent-version-section { min-height: 0; flex: 1; overflow: auto; }
.agent-version-table :deep(.el-table__cell) { padding-block: 11px; }
.el-pagination { justify-content: flex-end; margin-top: var(--section-gap); }
h3 { margin: 20px 0 8px; font-size: 16px; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; font: inherit; }
</style>
