<script setup lang="ts">
import AgentSetting from './AgentSetting.vue'
import { computed, onMounted, ref } from 'vue'
import { getModelInstances } from '@/api/model'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import type { ModelInstance } from '@/types/model'
import { businessEntries as flags, discoveryConfig, updateDiscovery } from './businessDiscovery'

const props = defineProps<{ projectCode?: string | null }>()
const raw = defineModel<string>({ required: true })
const settings = computed(() => discoveryConfig(raw.value)?.settings)
const models = [
  { key: 'embeddingModelInstanceId', type: 'EMBEDDING', title: '向量模型' },
  { key: 'rerankModelInstanceId', type: 'RERANKER', title: '重排模型' },
] as const
const catalog = ref<ModelInstance[]>([])
const failed = ref(false)
const allowed = canLoadModelCatalog()
const available = computed(() => catalog.value.filter(m => !m.projectCode || m.projectCode === props.projectCode))
function update(key: string, value: string | boolean | number) {
  raw.value = updateDiscovery(raw.value, key, value ?? '')
}
onMounted(async () => {
  if (!allowed) return
  await Promise.all(models.map(async ({ type }) => {
    try {
      const { data } = await getModelInstances({ modelType: type })
      catalog.value.push(...normalizeActiveModelInstances(data, type))
    } catch {
      failed.value = true
    }
  }))
})
</script>

<template>
  <section v-if="settings" class="discovery" aria-label="业务检索设置">
    <AgentSetting v-for="flag in flags" :key="flag.key" :title="flag.title" :help="flag.help">
      <el-switch :aria-label="flag.title" :model-value="settings[flag.key]" @change="update(flag.key, $event)" />
    </AgentSetting>
    <template v-if="settings.interfaces || settings.pages || settings.actions">
      <h3>检索设置</h3>
      <AgentSetting title="混合检索" help="结合向量匹配相近含义。没有可用向量模型时，按名称、编码和关键词查找。">
        <el-switch aria-label="混合检索" :model-value="settings.hybrid" @change="update('hybrid', $event)" />
      </AgentSetting>
      <AgentSetting title="每次最多返回" help="限制本轮提供给模型的候选数量，范围为 1 至 8 项。">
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
    </template>
    <small v-else>三个入口均已关闭。已绑定的 Workflow 和 Skill 仍按原有配置加载。</small>
  </section>
  <p v-else>请先修正高级设置中的扩展配置，再编辑业务检索设置。</p>
</template>

<style scoped>
.discovery { border-top:1px solid var(--border-divider); }
h3 { margin:14px 0 0; font-size:15px; }
.models { display:grid; grid-template-columns:repeat(auto-fit, minmax(min(215px,100%),1fr)); gap:12px 24px; font-size:14px; }
.models label { display: grid; gap: 6px; min-width: 0; }
small { color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
</style>
