<script setup lang="ts">
import { computed, ref } from 'vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { controlRequest } from '@/api/request'
import { getModelInstances } from '@/api/model'
import { getKnowledgeList } from '@/api/knowledge'
import type { ModelInstance } from '@/types/model'
import { modelReferenceNotice, referenceScope } from '../modelReferences'
import { normalizeListPayload } from '../modelCenterUi'
import { checks, featureLabels, featureDetail, instanceFeatures, modeNotice } from '@/utils/modelCapabilities'

const props = defineProps<{ instance: ModelInstance }>()
const loading = ref(false)
const scanned = ref(false)
const missing = ref<string[]>([])
const references = ref<{ kind: string; name: string; id: string }[]>([])
const notice = ref('')
const capabilities = computed(() => {
  const item = props.instance
  const keys = item.modelType === 'LLM' && item.capabilityMode !== 'DECISION' ? checks : instanceFeatures(item)
  return keys.map(key => ({ key, label: featureLabels[key], status: featureDetail(item, key) }))
})
const limits: Record<string,string> = { contextWindow: '上下文窗口', maxInputTokens: '最大输入', maxOutputTokens: '最大输出' }

async function scan() {
  if (loading.value) return
  loading.value = true
  missing.value = []
  references.value = []
  const id = props.instance.id
  notice.value = ''
  const add = (kind: string, name: string, id = name) => references.value.push({ kind, name, id })
  async function check(scope: string, run: () => Promise<void>) {
    try {
      await run()
    } catch {
      missing.value.push(scope)
    }
  }
  await Promise.all([
    check('SDK 资源授权', async () => {
      const { data } = await controlRequest.get<{ projectCode: string; alias: string; definitions: boolean; direct: boolean }[]>(
        '/api/platform/project-resource-grants/references/model/' + encodeURIComponent(id),
        { errorFeedback: 'local' },
      )
      for (const row of data) {
        const usage = [row.definitions && '代码定义的 Agent / Workflow', row.direct && '业务代码直调'].filter(Boolean)
        add('SDK 资源授权', row.projectCode + ' / ' + row.alias + ' · ' + (usage.join('、') || '用途未确认'))
      }
    }),
    check('模型与配置引用', async () => {
      const { data } = await getModelInstances({ includeArchived: true, includeReferences: true })
      const models = normalizeListPayload<ModelInstance>(data)
      const refs = models.find((item) => item.id === id)?.references
      notice.value = modelReferenceNotice(refs)
      for (const item of refs?.agents ?? []) add('Agent', item.name, item.id)
      for (const item of refs?.workflows ?? []) add('工作流', item.name, item.id)
      for (const item of models) {
        const fallbacks = item.defaultOptions?.fallbackInstanceIds
        if (item.status !== 'ARCHIVED' && Array.isArray(fallbacks) && fallbacks.includes(id))
          add('备用模型', item.name, item.id)
      }
    }),
    check('知识库', async () => {
      for (const item of (await getKnowledgeList()).data) {
        if (item.embeddingModelInstanceId === id || item.rerankModelInstanceId === id)
          add('知识库', item.name, String(item.id))
      }
    }),
  ])
  loading.value = false
  scanned.value = true
}
</script>

<template>
  <WorkbenchPanel
    class="glass-workspace-adaptive model-detail__panel"
    title="能力与使用位置"
    density="comfortable"
  >
    <div class="impact">
      <p v-if="modeNotice(instance)">{{ modeNotice(instance) }}</p>
      <div v-for="(count,key) in instance.capabilityLimits" :key="key" class="line">
        <span>{{ limits[key] }}</span><strong>{{ count.toLocaleString() }} Token</strong>
      </div>
      <div v-for="item in capabilities" :key="item.key" class="line">
        <span>{{ item.label }}</span
        ><strong>{{ item.status }}</strong>
      </div>
      <div class="impact-actions">
        <LiquidGlassButton
          v-if="instance.status === 'ACTIVE' && instance.capabilityMode !== 'DECISION'"
          @click="$router.push({ name: 'ModelPlayground', query: { instance: instance.id, mode: 'probe' } })"
          >去调试</LiquidGlassButton
        >
        <LiquidGlassButton :loading="loading" @click="scan">{{
          scanned ? '重新检查' : '检查使用位置'
        }}</LiquidGlassButton>
      </div>
      <p>
        {{ referenceScope }} 同时检查 SDK 资源授权、备用模型和知识库。其他历史版本仍可能引用此模型。
      </p>
      <div v-for="item in references" :key="item.kind + item.id" class="line">
        <span>{{ item.kind }}</span
        ><strong>{{ item.name }}</strong>
      </div>
      <p v-if="scanned && !loading && !references.length && !missing.length && !notice">已检查的范围内未找到引用。</p>
      <p v-if="notice">{{ notice }}</p>
      <p v-if="missing.length">未能核对{{ missing.join('、') }}，请检查权限或服务状态。</p>
    </div>
  </WorkbenchPanel>
</template>

<style scoped>
.impact {
  display: grid;
  gap: 12px;
  font-size: 14px;
}
.line,
.impact-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.line {
  justify-content: space-between;
  overflow-wrap: anywhere;
}
.impact p {
  margin: 0;
  line-height: 1.6;
  color: var(--el-text-color-secondary);
}
</style>
