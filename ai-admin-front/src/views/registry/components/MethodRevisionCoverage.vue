<template>
  <section v-if="pins.length" class="method-coverage" aria-label="业务方法修订覆盖">
    <div class="coverage-heading">
      <strong>业务方法修订覆盖</strong>
      <LiquidGlassButton size="small" :loading="loading" @click="refresh">刷新心跳</LiquidGlassButton>
    </div>
    <p v-if="loading" role="status">正在读取在线实例…</p>
    <p v-else-if="!reports" role="status">暂时无法读取该项目的在线实例，修订覆盖未知。</p>
    <template v-else>
      <p>截至 {{ observedAt }}，{{ reports.length }} 个实例在最近 5 分钟内上报心跳。</p>
      <ul>
        <li v-for="row in rows" :key="JSON.stringify([row.label, row.reference, row.revision])">
          {{ row.label }} · <code>{{ row.reference }}</code> 当前代码要求 <code>{{ row.revision }}</code>
          <span v-if="row.mixed"> · 多修订混部</span>
          <div>匹配 {{ row.matching }}/{{ row.total }} · 无对应修订 {{ row.other }} · 未知 {{ row.unknown }}</div>
        </li>
      </ul>
      <p>同一方法编码的新来源与已接纳契约有差异时，平台会在派发前拒绝旧发布的调用。</p>
      <p v-if="rows.some(row => row.other > 0)">契约校验通过后，流量到达未提供对应修订的实例仍可能失败。</p>
      <p v-if="rows.some(row => row.unknown > 0)">部分实例未提供可核对的修订清单。</p>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { listRegistryProjectInstances } from '@/api/registry'
import { platformSessionId } from '@/auth/platformSession'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { countMethodRevisions, onlineRevisionReports, type MethodRevisionPin } from '../methodRevisionCoverage'

const props = defineProps<{ projectId: number; projectCode: string; pins: MethodRevisionPin[] }>()
const reports = shallowRef<ReturnType<typeof onlineRevisionReports> | null>(null)
const loading = ref(false)
const observedAt = ref('')
let generation = 0
const rows = computed(() => props.pins.map(pin => ({ ...pin, ...countMethodRevisions(reports.value || [], props.projectCode, pin) })))
async function refresh() {
  const request = ++generation
  reports.value = null
  loading.value = false
  if (!props.projectId || !props.projectCode || !props.pins.length || !platformSessionId.value) return
  loading.value = true
  try {
    const { data } = await listRegistryProjectInstances(props.projectCode, true)
    if (request !== generation) return
    reports.value = onlineRevisionReports(data, props.projectId, props.projectCode)
    observedAt.value = new Date().toLocaleTimeString()
  } catch {
    if (request === generation) reports.value = null
  } finally {
    if (request === generation) loading.value = false
  }
}
watch(() => [props.projectId, props.projectCode, !!props.pins.length, platformSessionId.value], refresh, { immediate: true })
onScopeDispose(() => { generation++ })
</script>

<style scoped>
.method-coverage { margin-block: 12px; overflow-wrap: anywhere; }
.coverage-heading { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; }
.method-coverage p, .method-coverage li div { color: var(--text-secondary); font-size: 13px; }
.method-coverage ul { padding-inline-start: 18px; }
</style>
