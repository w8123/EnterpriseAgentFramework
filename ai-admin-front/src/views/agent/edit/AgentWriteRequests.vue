<script setup lang="ts">
import { computed, ref } from 'vue'
import { discoveryConfig } from './businessDiscovery'
import { readWrites, type WriteRequest } from './businessSystems'

const props = defineProps<{ editable: boolean; ownerCode?: string; version?: number | string }>()
const model = defineModel<string>({ required: true })
const projectCode = ref('')
const projectId = ref<number>()
const sourceKind = ref<WriteRequest['sourceKind']>('CAPABILITY')
const sourceRef = ref('')
const error = ref('')
const parsed = computed(() => discoveryConfig(model.value))
const requests = computed(() => {
  try { return parsed.value ? readWrites(parsed.value.root.businessDiscovery?.writeRequests) : null }
  catch { return null }
})
function save(list: WriteRequest[]) {
  const root = parsed.value?.root
  if (!root || !props.editable || !requests.value) return false
  try {
    const discovery = { ...root.businessDiscovery, sourceVersion: 2, writeRequests: readWrites(list) }
    if (!props.ownerCode) discovery.ownerEnabled = false
    if (!list.length) delete discovery.writeRequests
    model.value = JSON.stringify({ ...root, businessDiscovery: discovery }, null, 2)
    error.value = ''
    return true
  } catch (cause) {
    error.value = (cause as Error).message
    return false
  }
}
function add() {
  if (!requests.value || !projectId.value) return
  if (projectCode.value.trim().toLowerCase() === props.ownerCode?.toLowerCase()) {
    error.value = '本项目写入请在「所属项目」中切换到「自定义」，逐项勾选或按筛选结果批量添加。'
    return
  }
  if (save([...requests.value, { projectId: projectId.value, projectCode: projectCode.value.trim(),
    sourceKind: sourceKind.value, sourceRef: sourceRef.value.trim() }])) sourceRef.value = ''
}
</script>

<template>
  <section class="write-requests">
    <strong>跨项目写入</strong>
    <p>向目标项目负责人获取项目 ID、编码和操作来源标识。保存草稿后，由目标项目在“内部应用工具”核准候选版本和写入策略。无需先开通查询。</p>
    <div v-if="version">当前版本 ID · {{ version }}</div>
    <p v-if="!requests" role="alert">无法识别原写入声明，请联系应用维护者核对申请配置。原配置已保留。</p>
    <template v-else>
      <div v-for="(row, i) of requests" :key="i" class="request">
        <span>{{ row.projectCode }} #{{ row.projectId }} · {{ row.sourceKind === 'HTTP_API' ? 'HTTP 接口' : '业务方法' }} · {{ row.sourceRef }}</span>
        <el-button v-if="editable" type="danger" link @click="save(requests.filter((_, n) => i !== n))">移除声明</el-button>
      </div>
      <div v-if="editable" class="request">
        <el-input-number v-model="projectId" :min="1" :precision="0" :controls="false" aria-label="目标项目 ID" placeholder="项目 ID" />
        <el-input v-model="projectCode" aria-label="目标项目编码" placeholder="项目编码" />
        <el-select v-model="sourceKind" aria-label="操作类型">
          <el-option value="CAPABILITY" label="业务方法" /><el-option value="HTTP_API" label="HTTP 接口" />
        </el-select>
        <el-input v-model="sourceRef" class="ref-field" aria-label="操作来源标识" placeholder="操作来源标识" />
        <el-button :disabled="!projectId || !projectCode.trim() || !sourceRef.trim()" @click="add">添加写入声明</el-button>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
    </template>
  </section>
</template>
<style scoped>
.write-requests { display:grid; gap:12px; border-top:1px solid var(--border-divider); padding-top:18px; margin-top:18px; }
p { color:var(--text-secondary); margin:0; line-height:1.7; }
.request { display:flex; gap:10px; align-items:center; flex-wrap:wrap; overflow-wrap:anywhere; }
.request > :is(.el-input,.el-input-number,.el-select){ flex:1 1 120px; max-width:100%; }
.request > .el-input.ref-field { flex-basis:220px; }
[role=alert]{ color:var(--status-warning); }
</style>
