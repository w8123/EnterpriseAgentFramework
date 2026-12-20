<script setup lang="ts">
import { computed, ref } from 'vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { controlRequest } from '@/api/request'
import { getModelInstances } from '@/api/model'
import { listAgents, getAgentConfigVersion, listWorkflows } from '@/api/workflow'
import { getKnowledgeList } from '@/api/knowledge'
import type { ModelInstance } from '@/types/model'
import { featureLabels, instanceFeatures, normalizeListPayload } from '../modelCenterUi'

const props = defineProps<{ instance: ModelInstance }>()
const loading = ref(false)
const scanned = ref(false)
const missing = ref<string[]>([])
const references = ref<{ kind: string; name: string }[]>([])
const capabilities = computed(() => {
  const tests = props.instance.capabilityTests || {}
  const flags = new Set(instanceFeatures(props.instance))
  if (tests['vision-check']) flags.add('vision')
  return [...flags].map((key) => {
    const test =
      tests[
        ({ vision: 'vision-check', embedding: 'embed', reranker: 'rerank' } as Record<string, string>)[key] ||
          key
      ]
    const status =
      test === 'OK' ? '验证通过' : test === 'FAILED' ? '验证失败' : test === 'RUNNING' ? '测试中' : '已声明'
    return { key, label: featureLabels[key] || key, status }
  })
})

function usesModel(value: unknown, id: string): boolean {
  if (!value || typeof value !== 'object') return false
  return Object.entries(value).some(
    ([key, entry]) =>
      ([
        'modelInstanceId',
        'defaultModelInstanceId',
        'embeddingModelInstanceId',
        'rerankModelInstanceId',
      ].includes(key) &&
        entry === id) ||
      usesModel(entry, id),
  )
}

async function scan() {
  if (loading.value) return
  loading.value = true
  missing.value = []
  references.value = []
  const id = props.instance.id
  const add = (kind: string, name: string) => references.value.push({ kind, name })
  async function check(scope: string, run: () => Promise<void>) {
    try {
      await run()
    } catch {
      missing.value.push(scope)
    }
  }
  await Promise.all([
    check('项目授权', async () => {
      const { data } = await controlRequest.get<{ projectCode: string; alias: string }[]>(
        '/api/platform/project-resource-grants/references/model/' + encodeURIComponent(id),
        { errorFeedback: 'local' },
      )
      for (const row of data) add('项目别名', row.projectCode + ' / ' + row.alias)
    }),
    check('备用模型', async () => {
      const models = normalizeListPayload<ModelInstance>((await getModelInstances()).data)
      for (const item of models) {
        const fallbacks = item.defaultOptions?.fallbackInstanceIds
        if (Array.isArray(fallbacks) && fallbacks.includes(id)) add('备用模型', item.name)
      }
    }),
    check('知识库', async () => {
      for (const item of (await getKnowledgeList()).data) {
        if (item.embeddingModelInstanceId === id || item.rerankModelInstanceId === id)
          add('知识库', item.name)
      }
    }),
    check('工作流', async () => {
      for (const wf of (await listWorkflows()).data) {
        if (
          wf.defaultModelInstanceId === id ||
          usesModel(JSON.parse(wf.graphSpecJson || '{}'), id) ||
          usesModel(JSON.parse(wf.defaultResourceConfigJson || '{}'), id)
        )
          add('工作流', wf.name)
      }
    }),
    check('Agent', async () => {
      if (props.instance.modelType !== 'LLM') return
      const agents = (await listAgents()).data
      for (let i = 0; i < agents.length; i += 4) {
        await Promise.all(
          agents.slice(i, i + 4).map(async (agent) => {
            const versions = new Set([agent.activeConfigVersionId, agent.displayConfigVersionId])
            for (const version of versions) {
              if (!version) continue
              const config = (await getAgentConfigVersion(agent.id, version)).data
              if (config.modelInstanceId === id) {
                add('Agent', agent.name)
                break
              }
            }
          }),
        )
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
      <div v-for="item in capabilities" :key="item.key" class="line">
        <span>{{ item.label }}</span
        ><strong>{{ item.status }}</strong>
      </div>
      <div class="impact-actions">
        <LiquidGlassButton
          v-if="instance.status === 'ACTIVE'"
          @click="$router.push({ name: 'ModelPlayground', query: { instance: instance.id, mode: 'probe' } })"
          >去调试</LiquidGlassButton
        >
        <LiquidGlassButton :loading="loading" @click="scan">{{
          scanned ? '重新检查' : '检查使用位置'
        }}</LiquidGlassButton>
      </div>
      <p>
        按当前权限检查项目别名、备用模型、知识库、工作流工作副本和 Agent
        当前配置。历史发布版本仍可能引用此模型。
      </p>
      <div v-for="item in references" :key="item.kind + item.name" class="line">
        <span>{{ item.kind }}</span
        ><strong>{{ item.name }}</strong>
      </div>
      <p v-if="scanned && !loading && !references.length">已检查的范围内未找到引用。</p>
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
