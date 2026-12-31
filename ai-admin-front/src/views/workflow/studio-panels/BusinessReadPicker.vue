<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { listBusinessSystems, loadBusinessCatalog, type BusinessItem, type BusinessSystem } from '@/api/agentBusinessCatalog'
import { platformSessionId } from '@/auth/platformSession'
import type { ToolNodeConfig } from '@/types/studio'
import ConfigSection from './ConfigSection.vue'

const props = defineProps<{ workflowId?: string; config: ToolNodeConfig }>()
const emit = defineEmits<{ change: [value: ToolNodeConfig] }>()
const systems = ref<BusinessSystem[]>([])
const selected = ref<number>()
const items = ref<BusinessItem[]>([])
const error = ref('')
const busy = ref(false)
const system = computed(() => systems.value.find(s => s.projectId === selected.value))
const bound = computed(() => props.config.businessBinding)
const match = computed(() => items.value.find(item => item.key === bound.value?.key
  && item.versions?.includes(bound.value.version) && bound.value.projectId === selected.value
  && bound.value.projectCode === system.value?.projectCode))
let pending: AbortController | undefined
onBeforeUnmount(() => pending?.abort())

async function reload(projectId?: number) {
  pending?.abort()
  const id = props.workflowId?.trim()
  error.value = ''
  items.value = []
  busy.value = false
  if (projectId == null || !id) {
    systems.value = []
    selected.value = undefined
  }
  if (!id) return
  const token = new AbortController()
  pending = token
  busy.value = true
  const application = { kind: 'WORKFLOW' as const, id }
  try {
    if (projectId == null) {
      const { data } = await listBusinessSystems(application, token.signal)
      if (token.signal.aborted) return
      if (!Array.isArray(data) || data.some(row => !Number.isSafeInteger(row.projectId) || row.projectId < 1 || !row.projectCode?.trim())
        || new Set(data.map(row => row.projectId)).size !== data.length) throw new Error()
      systems.value = data
      selected.value = data.find(row => row.projectId === bound.value?.projectId && row.projectCode === bound.value?.projectCode)?.projectId
    } else selected.value = projectId
    const target = system.value
    if (!target) return
    const { data } = await loadBusinessCatalog({ ...application, projectId: target.projectId,
      projectCode: target.projectCode }, token.signal)
    if (token.signal.aborted) return
    if (!data.opened || !Array.isArray(data.items) || new Set(data.items.map(item => item.key)).size !== data.items.length)
      throw new Error()
    items.value = data.items.filter(item => item.readOnly === true && !item.approval && item.key.startsWith(item.type + ':')
      && /^(CAPABILITY|HTTP_API):\S{1,255}$/.test(item.key)
      && (item.type === 'CAPABILITY' || item.type === 'HTTP_API')
      && item.versions?.length === 1 && /^[a-f0-9]{64}$/.test(item.versions[0]))
  } catch {
    if (!token.signal.aborted) error.value = '无法读取已授权的业务操作，请核对编辑权与系统授权。'
  } finally {
    if (!token.signal.aborted) busy.value = false
  }
}
watch([() => props.workflowId, () => props.config, platformSessionId], () => { void reload() }, { immediate: true, flush: 'sync' })

function choose(key: string) {
  const op = items.value.find(row => row.key === key)
  const target = system.value
  if (!op?.versions?.[0] || !target || busy.value) return
  const { projectId, projectCode } = target
  const reference = 'internal-read:' + projectCode + ':' + key
  const preserve = bound.value?.projectId === projectId && bound.value?.projectCode === projectCode && bound.value?.key === key
    && bound.value.version === op.versions[0]
  emit('change', { ref: reference, qualifiedName: reference, projectCode,
    businessBinding: { projectId, projectCode, key, version: op.versions[0] },
    inputMapping: preserve ? { ...props.config.inputMapping } : {} })
}
</script>

<template>
  <ConfigSection title="业务系统查询" description="每个节点单独选择来源。运行时使用当前员工在目标系统的身份。">
    <p v-if="!workflowId">先保存独立工作流，再请业务系统管理员向该流程授权只读操作。</p>
    <template v-else>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="!busy && !systems.length">尚未获得系统授权。请在业务能力的“内部应用工具”中授权本流程。</p>
      <el-form-item label="业务系统">
        <el-select :model-value="selected" filterable placeholder="选择获准的业务系统" :loading="busy" @change="reload">
          <el-option v-for="row in systems" :key="row.projectId" :value="row.projectId"
            :label="row.name + ' · ' + row.projectCode + ' · #' + row.projectId" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="system" label="只读操作">
        <el-select :model-value="match?.key" filterable :disabled="busy" placeholder="选择方法或 HTTP API" @change="choose">
          <el-option v-for="item in items" :key="item.key" :value="item.key" :label="item.title + ' · ' + item.key" />
        </el-select>
      </el-form-item>
      <p v-if="system && !busy && !error && !items.length" role="status">此系统没有可绑定的只读操作，请核对授权与版本。</p>
      <p v-if="bound">已绑定 {{ bound.projectCode }} · #{{ bound.projectId }} · {{ bound.key }} · 版本 {{ bound.version.slice(0, 10) }}</p>
      <p v-if="bound && !busy && !match" role="alert">当前选择与原绑定不一致或原授权已失效。请重新选择操作，或移除此节点。</p>
      <p v-if="bound">请在节点输入中按契约映射参数。选定其他系统、操作或版本后会清空原参数映射。</p>
      <el-button link :disabled="busy" @click="reload()">重新读取</el-button>
      <el-button v-if="bound" link type="danger" @click="emit('change', { inputMapping: {} })">移除绑定</el-button>
    </template>
  </ConfigSection>
</template>

<style scoped>
p { overflow-wrap: anywhere; color: var(--text-secondary); }
[role=alert] { color: var(--status-warning); }
</style>
