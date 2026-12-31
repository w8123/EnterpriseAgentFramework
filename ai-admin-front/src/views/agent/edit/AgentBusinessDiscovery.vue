<script setup lang="ts">
import AgentSetting from './AgentSetting.vue'
import { computed, onMounted, ref } from 'vue'
import { getModelInstances } from '@/api/model'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import type { ModelInstance } from '@/types/model'
import { discoveryConfig, updateDiscovery, strategyNames } from './businessDiscovery'

const props = defineProps<{ projectCode?: string | null; independentAgentId?: string }>()
const raw = defineModel<string>({ required: true })
const settings = computed(() => discoveryConfig(raw.value)?.settings)
const models = [
  { key: 'embeddingModelInstanceId', type: 'EMBEDDING', title: '向量模型' },
  { key: 'rerankModelInstanceId', type: 'RERANKER', title: '重排模型' },
] as const
const catalog = ref<ModelInstance[]>([])
const failed = ref(false)
const allowed = !!props.independentAgentId || canLoadModelCatalog()
const available = computed(() => catalog.value.filter(m => !m.projectCode || m.projectCode === props.projectCode))
function update(key: string, value: string | boolean | number) {
  raw.value = updateDiscovery(raw.value, key, value ?? '')
}
onMounted(async () => {
  if (!allowed) return
  await Promise.all(models.map(async ({ type }) => {
    try {
      const { data } = await getModelInstances(props.independentAgentId
        ? { modelType: type, forUse: true, appKind: 'AGENT', appId: props.independentAgentId }
        : { modelType: type })
      catalog.value.push(...normalizeActiveModelInstances(data, type))
    } catch {
      failed.value = true
    }
  }))
})
</script>

<template>
  <section v-if="settings" class="discovery" aria-label="业务检索设置">
    <AgentSetting title="加载策略" help="自动按员工权限过滤后的数量和目录大小选择。全量加载直接提供名称、用途、参数与风险，超出预算时改用检索。">
      <el-radio-group :model-value="settings.strategy" aria-label="加载策略" @change="update('strategy', $event)">
        <el-radio-button v-for="(label, value) in strategyNames" :key="value" :value="value">{{ label }}</el-radio-button>
      </el-radio-group>
    </AgentSetting>
    <AgentSetting v-if="settings.strategy === 'AUTO'" title="全量加载上限" help="不超过此数量且目录大小符合预算时，全量提供给模型。">
      <el-input-number :model-value="settings.threshold" aria-label="全量加载上限" :min="1" :max="64" :precision="0"
        @change="update('threshold', $event ?? 12)" />
    </AgentSetting>
    <small>全量目录最多 64 项，描述与参数合计最多 16 KiB。此限制也适用于手动选择的全量加载。</small>
    <h3>按需检索</h3>
    <AgentSetting title="混合检索" help="结合向量匹配相近含义。没有可用向量模型时，按名称、编码和关键词查找。">
      <el-switch aria-label="混合检索" :model-value="settings.hybrid" @change="update('hybrid', $event)" />
    </AgentSetting>
    <AgentSetting title="每次最多返回" help="限制单次检索提供给模型的候选数量，范围为 1 至 8 项。">
      <el-input-number aria-label="每次最多返回（项）" :min="1" :max="8" :precision="0"
        :model-value="settings.limit" @change="update('limit', $event || 8)" />
    </AgentSetting>
    <div v-if="settings.hybrid" class="models">
      <label v-for="model in models" :key="model.key">{{ model.title }}
        <el-select :aria-label="model.title" :model-value="settings[model.key]" placeholder="使用平台默认配置"
          clearable filterable :disabled="!allowed" @update:model-value="update(model.key, $event)">
          <el-option v-for="item in available.filter(m => m.modelType === model.type)" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
      </label>
    </div>
    <small v-if="failed">部分模型列表加载失败，已保留原配置。</small>
  </section>
  <p v-else>业务检索配置格式无效，请联系应用维护者修正后重新加载。</p>
</template>

<style scoped>
.discovery { min-width:0; }
h3 { margin:24px 0 0; padding-top:18px; border-top:1px solid var(--border-divider); font-size:15px; }
.models { display:grid; grid-template-columns:repeat(auto-fit, minmax(min(215px,100%),1fr)); gap:12px 24px; font-size:14px; }
.models label { display: grid; gap: 6px; min-width: 0; }
small { color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
</style>
