<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { decideCapabilityAdditions, reviewPlatformAiApproval, type PlatformAiApproval } from '@/api/platformAiApprovals'

const props = defineProps<{ references: string; actor: string }>()
const emit = defineEmits<{ close: []; changed: [] }>()
const selected = ref<string[]>([])
const pending = ref<ReturnType<typeof addition>[]>([])
const busy = ref(false)
const error = ref('')
const outcome = ref('')
const first = computed(() => pending.value[0])
let generation = 0

function addition(row: PlatformAiApproval) {
  const args = row.arguments
  const change = args?.change as Record<string, unknown> | undefined
  if (row.action !== 'CAPABILITY_CHANGE_REVIEW' || !row.requestDigest || args?.contractVersion !== 1
      || !args.projectCode || args.action !== 'APPLY' || !Number.isSafeInteger(args.diffItemId)
      || row.subject !== `CAPABILITY_CHANGE:${args.projectCode}:${args.diffItemId}`
      || !change || change.id !== args.diffItemId || change.projectCode !== args.projectCode
      || change.changeType !== 'ADDED' || change.reviewStatus !== 'PENDING'
      || !change.qualifiedName || !change.syncId || !change.snapshotId) throw new Error()
  return { row, project: String(args.projectCode), name: String(change.name || change.qualifiedName),
    method: String(change.qualifiedName), sync: String(change.syncId), snapshot: change.snapshotId,
    note: args.note, fields: change.fieldDiffJson, impact: change.impactJson }
}

function pretty(raw: unknown) {
  if (!raw) return '未提供'
  try { return JSON.stringify(typeof raw === 'string' ? JSON.parse(raw) : raw, null, 2) }
  catch { return String(raw) }
}

async function load() {
  const current = ++generation
  busy.value = true
  selected.value = []
  pending.value = []
  error.value = outcome.value = ''
  try {
    const ids = props.references.split(',')
    if (ids.length < 2 || ids.length > 20 || new Set(ids).size !== ids.length
      || ids.some(id => !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id))) throw new Error()
    const rows = await Promise.all(ids.map(async id => {
      const { data } = await reviewPlatformAiApproval(id)
      if (data.id !== id) throw new Error()
      return data
    }))
    if (current !== generation) return
    const items = rows.filter(row => row.status === 'PENDING').map(addition)
    if (items.some(item => item.row.connectionId !== items[0].row.connectionId || item.project !== items[0].project
      || item.sync !== items[0].sync || item.snapshot !== items[0].snapshot)
      || new Set(items.map(item => item.row.subject)).size !== items.length) throw new Error()
    pending.value = items
    const skipped = ids.length - items.length
    if (skipped) outcome.value = `${skipped} 项已处理或已过期，未列入本次审核。`
  } catch {
    if (current === generation) error.value = '无法核对同一批新增方法，请刷新或在待办中逐项查看。'
  } finally {
    if (current === generation) busy.value = false
  }
}

async function decide(approve: boolean) {
  const rows = pending.value.filter(item => selected.value.includes(item.row.id)).map(item => item.row)
  if (busy.value || error.value || !rows.length) return
  const current = generation
  busy.value = true
  try {
    const { data } = await decideCapabilityAdditions(rows, approve)
    if (current !== generation) return
    if (data.length !== rows.length || !rows.every(row => data.some(item => item.id === row.id
      && item.status === (approve ? 'APPROVED' : 'REJECTED')))) throw new Error()
    pending.value = pending.value.filter(item => !selected.value.includes(item.row.id))
    selected.value = []
    outcome.value = approve ? `已批准 ${rows.length} 项，等待原 AI 连接执行接纳。` : `已拒绝 ${rows.length} 项申请。`
    emit('changed')
  } catch {
    if (current === generation) {
      error.value = '未能确认处理结果，请刷新核对最新状态。'
      selected.value = []
      outcome.value = ''
    }
  } finally {
    if (current === generation) busy.value = false
  }
}
watch([() => props.actor, () => props.references], load, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { generation++ })
</script>

<template>
  <AppDialog :model-value="true" title="审核新增业务方法" width="min(760px, 94vw)" :close-on-click-modal="false"
    :close-on-press-escape="!busy" :show-close="!busy" @update:model-value="emit('close')">
    <div class="additions">
      <p v-if="error" role="alert">{{ error }} <LiquidGlassButton link @click="load">刷新</LiquidGlassButton></p>
      <p v-if="outcome" role="status">{{ outcome }}</p>
      <p v-if="busy && !first" role="status">正在核对申请…</p>
      <template v-if="first">
        <strong>{{ first.project }} · 连接 #{{ first.row.connectionId }} · 待审核 {{ pending.length }} 项</strong>
        <p>批准后允许原 AI 连接接纳所选方法。不会调用业务接口、发布给员工或授予调用权限。未选项保留待审。</p>
        <div class="choice">
          <el-checkbox :model-value="selected.length === pending.length" :disabled="busy || !!error"
            :indeterminate="selected.length > 0 && selected.length < pending.length"
            @change="selected = $event ? pending.map(item => item.row.id) : []">全选本批</el-checkbox>
          <span>同步批次 {{ first.sync }}</span>
        </div>
        <ul>
          <li v-for="item in pending" :key="item.row.id">
            <el-checkbox :model-value="selected.includes(item.row.id)" :disabled="busy || !!error"
              @change="selected = $event ? [...selected, item.row.id] : selected.filter(id => id !== item.row.id)">{{ item.name }}</el-checkbox>
            <code>{{ item.method }}</code>
            <details>
              <summary>查看契约与引用影响</summary>
              <p v-if="item.note">申请说明　{{ item.note }}</p>
              <p>申请到期　{{ item.row.expiresAt }}</p>
              <b>字段差异</b><pre>{{ pretty(item.fields) }}</pre>
              <b>引用影响</b><pre>{{ pretty(item.impact) }}</pre>
            </details>
          </li>
        </ul>
      </template>
    </div>
    <template #footer>
      <LiquidGlassButton :disabled="busy" @click="emit('close')">关闭</LiquidGlassButton>
      <template v-if="first">
        <LiquidGlassButton :disabled="busy || !!error || !selected.length" @click="decide(false)">拒绝所选</LiquidGlassButton>
        <LiquidGlassButton type="primary" :disabled="busy || !!error || !selected.length" @click="decide(true)">批准所选（{{ selected.length }}）</LiquidGlassButton>
      </template>
    </template>
  </AppDialog>
</template>

<style scoped>
.additions { overflow-wrap: anywhere; line-height: 1.6; }
p { margin: 6px 0 12px; }
[role="alert"] { color: var(--el-color-danger); }
[role="status"] { color: var(--el-color-primary); }
.choice { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px 16px; }
.choice span, code { color: var(--text-muted); font-size: 12px; }
ul { max-height: 45vh; overflow: auto; list-style: none; padding: 0; margin: 0; }
li { padding: 10px 0; border-top: 1px solid var(--el-border-color-lighter); }
li :deep(.el-checkbox) { max-width: 100%; white-space: normal; height: auto; }
code, details { display: block; margin-left: 22px; }
summary { cursor: pointer; color: var(--el-color-primary); font-size: 13px; }
pre { white-space: pre-wrap; padding: 10px; background: var(--el-fill-color-light); }
</style>
