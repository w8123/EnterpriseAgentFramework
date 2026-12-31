<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import { updateDisplayItems, type DisplayChange, type DisplayItem, type ProjectSemantics } from '@/api/projectSemantics'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { displayStatuses } from './displayInventory'
import { projectError, UNASSIGNED } from './resourceModel'

const props = defineProps<{ overview: ProjectSemantics; item?: DisplayItem; scope: string; blocked: boolean }>()
const emit = defineEmits<{ close: []; refresh: [] }>()
const code = props.overview.projectCode
const id = props.overview.projectId
const revision = ref(props.overview.revision)
const original = shallowRef(props.item)
const busy = ref(false)
const issue = ref('')
const message = ref('')
const committed = ref(false)
const undo = shallowRef<DisplayChange>()
const review = shallowRef<{ change: DisplayChange; result?: DisplayItem }>()
const empty: DisplayItem = { key: '', title: '', purpose: 'VALUE', status: 'UNMAPPED',
  module: props.scope && props.scope !== UNASSIGNED ? props.scope : undefined, bindings: [] }
function editable(row: DisplayItem) {
  const copy = { ...row }
  delete copy.statusReason
  if (copy.status === 'STALE') copy.status = 'PENDING'
  return copy
}
const draft = ref(JSON.stringify(editable(original.value ?? empty), null, 2))
const initial = ref(draft.value)
const stale = computed(() => props.overview.projectCode !== code || props.overview.projectId !== id ||
  props.overview.revision !== revision.value)
const disabled = computed(() => busy.value || props.blocked || stale.value)
const dirty = computed(() => draft.value !== initial.value || !!review.value)
const before = computed(() => original.value ? JSON.stringify(original.value, null, 2) : '无此页面数据项')
const after = computed(() => review.value?.result ? JSON.stringify(review.value.result, null, 2) : '删除此页面数据项')
let active = true
onBeforeUnmount(() => { active = false })
watch(draft, () => { review.value = undefined; issue.value = '' })
watch(() => props.overview.revision, () => { if (stale.value) review.value = undefined })
async function close() {
  if (busy.value) return
  if (dirty.value) {
    try { await ElMessageBox.confirm('关闭将放弃尚未保存的页面数据项变化。', '放弃修改？', { confirmButtonText: '放弃修改', cancelButtonText: '继续核对' }) }
    catch { return }
  }
  if (active && !busy.value) emit('close')
}
function recheck() {
  if (!original.value || disabled.value || dirty.value) return
  const copy = editable(original.value)
  copy.status = 'MAPPED'
  copy.bindings = copy.bindings?.map(b => {
    const binding = { ...b }
    delete binding.contractHash
    delete binding.basisHash
    return binding
  })
  draft.value = JSON.stringify(copy, null, 2)
}
function previewDraft() {
  let change: DisplayItem
  try { change = JSON.parse(draft.value) }
  catch { issue.value = '请核对 JSON 格式。'; return }
  if (typeof change?.title !== 'string' || !change.title.trim() || typeof change?.key !== 'string' || !change.key.trim() || 'deleted' in change ||
    (original.value ? original.value.key !== change.key : props.overview.displayItems?.some(i => i.key === change.key))) {
    issue.value = '请填写标题和唯一标识。已有页面数据项请从列表中打开，不能更换标识。'
    return
  }
  void submit(change, true)
}
async function submit(change: DisplayChange, preview: boolean) {
  if (disabled.value || (!preview && change !== review.value?.change)) return
  issue.value = ''
  message.value = ''
  busy.value = true
  const expected = revision.value
  if (preview) review.value = undefined
  try {
    const { data } = await updateDisplayItems(code, expected, [change], preview)
    if (!active || stale.value || props.blocked) return
    if (data.skippedLockedDisplayItems?.length || !data.changed) {
      issue.value = data.skippedLockedDisplayItems?.length ? '此项已锁定，请先核对人工锁。' : '与已保存内容一致，无需提交。'
      review.value = undefined
      return
    }
    const remove = 'deleted' in change
    if (!(remove ? data.deletedDisplayKeys : data.updatedDisplayKeys)?.includes(change.key)) throw new Error('Unconfirmed change')
    if (preview) {
      const result = data.displayItems?.find(row => row.key === change.key)
      if (!remove && !result) throw new Error('Incomplete preview')
      review.value = { change, result }
      return
    }
    if (!Number.isSafeInteger(data.revision) || data.revision <= expected) throw new Error('Version mismatch')
    const previous = original.value
    undo.value = !previous ? { key: change.key, deleted: true }
      : 'humanLocked' in change && !('title' in change) ? { key: change.key, humanLocked: !!previous.humanLocked }
      : previous.status === 'STALE' || previous.statusReason ? undefined : { ...editable(previous), humanLocked: !!previous.humanLocked }
    committed.value = true
    original.value = review.value?.result
    revision.value = data.revision
    draft.value = initial.value = JSON.stringify(editable(original.value ?? empty), null, 2)
    review.value = undefined
    message.value = '已保存至修订 ' + data.revision + '，请核对回读结果。'
    emit('refresh')
  } catch (error) {
    if (!active) return
    review.value = undefined
    issue.value = projectError(error, preview ? '预览失败，请核对页面数据项、字段路径、证据与契约。' : '提交结果未确认，请刷新核对。不要直接重复提交。')
  } finally { if (active) busy.value = false }
}
</script>

<template>
  <AppDrawer :model-value="true" title="核对页面数据项变更" :description="code + ' · 语义修订 ' + revision"
    size="min(790px, 96vw)" :before-close="close">
    <div class="review">
      <LiquidGlassNotice v-if="stale || blocked" type="warning" title="清单正在刷新或修订已变化，暂不能提交。请核对最新版本。" />
      <LiquidGlassNotice v-if="issue" type="error" :title="issue" />
      <p v-if="message" role="status">{{ message }}</p>
      <template v-if="!review">
        <p>关联词条时，termKey 仅支持已登记的指标。其他类型可先登记页面数据项，暂不填写 termKey。</p>
        <p>仅登记口径、参数来源和证据定位。不要粘贴业务原始数据、凭据或完整源码。变更不授予助手权限。</p>
        <div class="actions">
          <LiquidGlassButton v-if="original" link type="primary" :disabled="disabled || dirty"
            @click="submit({ key: original.key, humanLocked: !original.humanLocked }, true)">
            {{ original.humanLocked ? '预览解除锁定' : '预览人工锁定' }}
          </LiquidGlassButton>
          <LiquidGlassButton v-if="original?.status === 'STALE' && !original.humanLocked" :disabled="disabled || dirty" link
            @click="recheck">按现行契约重新核对</LiquidGlassButton>
          <LiquidGlassButton v-if="original && !original.humanLocked" link type="danger" :disabled="disabled || dirty"
            @click="submit({ key: original.key, deleted: true }, true)">预览移除</LiquidGlassButton>
          <LiquidGlassButton v-if="committed && undo" link type="primary" :disabled="disabled || dirty"
            @click="submit(undo, true)">预览撤销上次变更</LiquidGlassButton>
        </div>
        <LiquidGlassInput v-model="draft" type="textarea" :rows="17" :disabled="disabled || original?.humanLocked"
          aria-label="页面数据项定义 JSON" />
      </template>
      <template v-else>
        <b>{{ review.result ? displayStatuses[review.result.status] : '将移除' }} · {{ review.change.key }}</b>
        <div class="diff">
          <div><b>当前</b><pre>{{ before }}</pre></div>
          <div><b>提交后</b><pre>{{ after }}</pre></div>
        </div>
      </template>
    </div>
    <template #footer>
      <div class="actions">
        <LiquidGlassButton :disabled="busy" @click="close">关闭</LiquidGlassButton>
        <LiquidGlassButton v-if="review" :disabled="busy" @click="review = undefined">返回核对</LiquidGlassButton>
        <LiquidGlassButton v-if="review" type="primary" :loading="busy" :disabled="disabled" @click="submit(review.change, false)">确认保存</LiquidGlassButton>
        <LiquidGlassButton v-else type="primary" :loading="busy" :disabled="disabled || !!original?.humanLocked" @click="previewDraft">预览变更</LiquidGlassButton>
      </div>
    </template>
  </AppDrawer>
</template>

<style scoped>
.review { display: grid; gap: 12px; overflow-wrap: anywhere; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.diff { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(280px, 100%), 1fr)); gap: 12px; }
pre { font-size: 12px; white-space: pre-wrap; padding: 10px; background: var(--surface-hover); border-radius: var(--radius-md); }
p { margin: 0; color: var(--text-secondary); line-height: 1.65; }
</style>
