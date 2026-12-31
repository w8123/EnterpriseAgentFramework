<template>
  <details class="input-policy" @toggle="onToggle">
    <summary>允许员工设置查询默认值</summary>
    <p>只为已核实的只读操作开放可选条件。设置适用于当前项目、环境和来源版本，员工自行选择具体值。</p>
    <p v-if="error" role="alert">{{ error }} <el-button link :disabled="busy" @click="load()">重新加载</el-button></p>
    <p v-if="busy" role="status">正在核对来源契约…</p>
    <template v-else-if="policy">
      <p v-if="!policy.fields.length">该来源没有可开放的可选枚举或布尔参数。</p>
      <template v-else>
        <p>环境 {{ policy.environment }} · 声明版本 {{ policy.revision }}。影响查询范围的条件失效时，必须由员工重新选择。</p>
        <div v-for="field in policy.fields" :key="field.key" class="input-policy__field">
          <el-checkbox v-model="field.enabled" :disabled="!canWrite">{{ field.key }}</el-checkbox>
          <small>{{ field.values.join(' / ') }}</small>
          <template v-if="field.enabled">
            <el-input v-model="field.label" :disabled="!canWrite" maxlength="64" :aria-label="field.key + ' 的显示名'" placeholder="员工看到的名称" />
            <el-checkbox v-model="field.affectsScope" :disabled="!canWrite">影响查询范围</el-checkbox>
          </template>
        </div>
        <p v-if="canWrite">保存后需重新发布。更改原有条件可能要求员工重新确认。</p>
        <el-button v-if="canWrite" type="primary" :disabled="!changed || invalid" @click="load(true)">保存声明</el-button>
        <span v-if="saved && !changed" role="status">声明已保存，请重新发布。</span>
      </template>
    </template>
  </details>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { controlRequest } from '@/api/request'

interface Field {
  key: string
  label: string
  values: (string | number | boolean)[]
  enabled: boolean
  affectsScope: boolean
}
interface Policy {
  projectCode: string
  sourceKind: string
  sourceRef: string
  environment: string
  revision: number
  contractHash: string
  fields: Field[]
}
const props = defineProps<{
  projectCode: string
  sourceKind: 'CAPABILITY' | 'HTTP_API'
  sourceRef: string
  canWrite: boolean
}>()
const policy = ref<Policy>()
const saved = ref(false)
const error = ref('')
const busy = ref(false)
const opened = ref(false)
const original = ref('')
const fields = computed(() => policy.value?.fields.filter(f => f.enabled)
  .map(f => ({ key: f.key, label: f.label?.trim(), affectsScope: f.affectsScope })) || [])
const changed = computed(() => original.value !== JSON.stringify(fields.value))
const invalid = computed(() => fields.value.some(f => !f.label))
let epoch = 0
function onToggle(e: Event) {
  opened.value = (e.target as HTMLDetailsElement).open
  if (opened.value && !policy.value && !busy.value) void load()
}
async function load(save = false) {
  if (busy.value || (save && (!props.canWrite || !changed.value || invalid.value || !policy.value))) return
  const seq = ++epoch
  busy.value = true
  saved.value = false
  error.value = ''
  const { projectCode, sourceKind, sourceRef } = props
  const url = '/api/projects/' + encodeURIComponent(projectCode) + '/input-default-policy'
  const config = { params: { sourceKind, sourceRef } }
  try {
    const { data } = save
      ? await controlRequest.put<Policy>(url, {
        revision: policy.value!.revision, contractHash: policy.value!.contractHash, fields: fields.value,
      }, config)
      : await controlRequest.get<Policy>(url, config)
    if (seq !== epoch) return
    if (data.projectCode !== projectCode || data.sourceKind !== sourceKind || data.sourceRef !== sourceRef ||
        !Array.isArray(data.fields)) throw new Error('来源已变化，请重新核对。')
    policy.value = data
    original.value = JSON.stringify(fields.value)
    saved.value = save
  } catch (e) {
    if (seq === epoch) {
      policy.value = undefined
      error.value = e instanceof Error ? e.message : '暂时无法核对该来源。'
    }
  } finally { if (seq === epoch) busy.value = false }
}
watch(() => [props.projectCode, props.sourceKind, props.sourceRef, props.canWrite], () => {
  epoch++
  busy.value = false
  policy.value = undefined
  error.value = ''
  if (opened.value) void load()
})
onBeforeUnmount(() => { epoch++ })
</script>

<style scoped>
.input-policy { margin: 16px 0; padding: 12px 0; border-block: 1px solid var(--el-border-color-lighter); font-size: 13px; overflow-wrap: anywhere; }
.input-policy summary { cursor: pointer; font-weight: 600; }
.input-policy p { color: var(--el-text-color-secondary); margin: 8px 0; line-height: 1.6; }
.input-policy [role=alert] { color: var(--el-color-danger); }
.input-policy__field { display: flex; align-items: center; flex-wrap: wrap; gap: 4px 16px; }
.input-policy__field .el-input { max-width: 210px; }
.input-policy__field small { flex: 1; min-width: 80px; }
.input-policy [role=status] { margin-inline-start: 8px; }
</style>
