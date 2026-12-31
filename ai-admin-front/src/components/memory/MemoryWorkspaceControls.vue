<template>
  <button v-if="first" type="button" class="memory-pending" :disabled="busy" @click="review(first.id)">
    <el-icon aria-hidden="true"><Clock /></el-icon><strong>{{ pending.length }} 条待确认</strong>
    <span class="memory-pending__summary">{{ proposalSummary(first.change) }} · {{ dateLabel(first.expiresAt, true) }} 前确认</span>
    <strong>查看变更</strong><el-icon aria-hidden="true"><ArrowRight /></el-icon>
  </button>
  <div v-if="loadError && !settingsOpen && !reviewOpen" class="memory-setting-error" role="alert">
    {{ loadError }}
    <LiquidGlassButton source="backdrop" link :icon="RefreshRight" :disabled="busy" @click="refresh">刷新</LiquidGlassButton>
  </div>

  <AppDrawer v-model="settingsOpen" title="记忆设置" size="min(488px, 100vw)" :before-close="closeSettings" destroy-on-close>
    <div class="memory-pane">
      <div class="pane-row">
        <span class="inline"><el-icon><User /></el-icon>{{ accountLabel }}</span>
        <LiquidGlassButton source="backdrop" link :icon="RefreshRight" :disabled="busy" @click="reloadSettings">刷新</LiquidGlassButton>
      </div>
      <el-segmented v-model="tab" block :options="tabs" aria-label="设置分类" />
      <p v-if="loadError && !editorOpen" class="memory-setting-error" role="alert">{{ loadError }}</p>
      <el-skeleton v-if="!loaded" animated :rows="4" />
      <template v-if="tab === 'access' && prefs && draft">
        <section>
          <p class="hint">设置仅对当前账号生效，助手仍需获得相应权限。</p>
          <div v-for="toggle in toggles" :key="toggle.key" class="switch-line">
            <div class="copy"><strong>{{ toggle.label }}</strong><span class="hint">{{ toggle.hint }}</span></div>
            <el-switch v-model="draft[toggle.key]" :aria-label="toggle.label" :disabled="busy" />
          </div>
        </section>
        <section class="inset copy">
          <strong>{{ draft.sharingEnabled ? '双向共享个人记忆的账号' : '共享状态' }}</strong>
          <p v-if="!draft.sharingEnabled" class="hint">个人记忆共享已关闭，原有账号关联仍会保留。</p>
          <p v-else-if="prefs.sharingUnavailable" role="alert" class="memory-setting-error">关联账号暂时无法核对，请刷新。</p>
          <p v-else-if="!prefs.settings.sharingEnabled" class="hint">保存后可查看双方都已开启共享的账号。</p>
          <p v-else-if="!prefs.sharedSystems?.length" class="hint">当前没有双向共享的账号。</p>
          <template v-else>
            <div v-for="peer in prefs.sharedSystems" :key="peer.linkId" class="pane-row">
              <b class="inline"><el-icon><Link /></el-icon>{{ peer.projectCode }} · {{ peer.accountHint }}</b>
              <span class="hint">{{ [peer.explicit && '账号关联', peer.directory && '企业人员目录'].filter(Boolean).join(' + ') }}</span>
            </div>
          </template>
          <p v-if="draft.sharingEnabled" class="hint">修改或删除共享的个人记忆会影响原账号。项目记忆和查询默认值不会共享。</p>
        </section>
        <p :class="cancelCount ? 'warning' : 'hint'" aria-live="polite">
          {{ cancelCount ? `保存后将取消 ${cancelCount} 条待确认变更，已保存的记忆会保留。` : '关闭任一开关会取消待确认变更，已保存的记忆会保留。' }}
        </p>
      </template>
      <template v-if="loaded && tab === 'defaults'">
        <div class="pane-row">
          <h3>我的查询默认值</h3>
          <LiquidGlassButton v-if="available.length" source="backdrop" type="primary" size="small" :icon="Plus" :disabled="busy" @click="openEditor()">新增默认值</LiquidGlassButton>
        </div>
        <p class="hint">仅用于已开放的只读查询。你本次明确指定的条件优先，默认值不会用于写入或共享给其他账号。</p>
        <section v-if="!items.length && !defaultsUnavailable" class="inset copy">
          <template v-if="available.length">
            <strong>还没有查询默认值</strong>
            <span class="hint">选择一个常用条件，下次查询时就可以省略它。</span>
          </template>
          <template v-else-if="prefs?.domain === 'PLATFORM'">
            <strong>请在业务系统中设置</strong>
            <span class="hint">平台账号暂无可设置的查询条件。请使用对应的业务账号，在助手的「我的记忆」中选择查询条件。</span>
          </template>
          <template v-else>
            <strong>暂无可设置的查询条件</strong>
            <span class="hint">请联系管理员核对查询是否已开放，以及当前账号是否有权使用。</span>
          </template>
        </section>
        <article v-for="item in items" :key="item.id" class="copy query-default">
          <div class="pane-row">
            <strong>{{ item.label }}</strong>
            <el-tag size="small" :type="expired(item) ? 'danger' : mismatch(item) ? 'warning' : item.enabled ? 'success' : 'info'">{{ state(item) }}</el-tag>
          </div>
          <p class="hint">{{ item.projectCode }} · {{ item.sourceRef }}</p>
          <p v-if="!expired(item)">默认值　<strong>{{ valueLabel(item.value) }}</strong>
            <span v-if="item.expiresAt" class="hint">　有效至 {{ dateLabel(item.expiresAt) }}</span>
          </p>
          <p v-if="!match(item) && !defaultsUnavailable" class="hint">此查询条件已不可选，你仍可清除原设置。</p>
          <p v-else-if="expired(item)" class="hint">重新选择默认值后即可启用。</p>
          <p v-else-if="mismatch(item)" class="hint">查询条件已变更，请核对后重新保存。</p>
          <details class="hint"><summary>查询条件详情</summary>{{ identify(item) }}</details>
          <div class="inline actions" role="group" :aria-label="item.label">
            <LiquidGlassButton v-if="!expired(item) && !mismatch(item)" source="backdrop" link :disabled="busy" @click="toggleDefault(item)">{{ item.enabled ? '暂停' : '启用' }}</LiquidGlassButton>
            <LiquidGlassButton v-if="match(item)" source="backdrop" link type="primary" :icon="EditPen" :disabled="busy" @click="openEditor(item)">{{ editLabel(item) }}</LiquidGlassButton>
            <LiquidGlassButton source="backdrop" link type="danger" :icon="Delete" :disabled="busy" @click="clearDefault(item)">清除</LiquidGlassButton>
          </div>
        </article>
      </template>
    </div>
    <template #footer>
      <LiquidGlassButton source="backdrop" :disabled="busy" @click="closeSettings()">{{ showSave ? '取消' : '完成' }}</LiquidGlassButton>
      <LiquidGlassButton v-if="showSave" source="backdrop" type="primary" :disabled="busy || !dirty" @click="applySettings">
        {{ tab === 'access' ? '确认并保存' : '保存使用设置' }}
      </LiquidGlassButton>
    </template>
  </AppDrawer>

  <AppDialog v-model="editorOpen" :title="editing ? editLabel(editing) + '默认值' : '新增默认值'" width="min(460px, 94vw)" :before-close="closeEditor" destroy-on-close>
    <div class="memory-pane">
      <span class="inline"><el-icon><User /></el-icon>{{ accountLabel }}</span>
      <div class="copy">查询条件
        <LiquidGlassSelect v-model="binding" source="backdrop" aria-label="查询条件" placeholder="选择要设置的查询条件" :disabled="busy || !!editing" @change="pick">
          <el-option v-for="option in choices" :key="option.bindingHash" :value="option.bindingHash" :label="targetName(option)" />
        </LiquidGlassSelect>
      </div>
      <template v-if="selected">
        <details class="hint"><summary>查询条件详情</summary>{{ identify(selected) }}</details>
        <p v-if="editing && mismatch(editing)" class="warning">查询条件已发生变化，请核对这次选择后再保存。</p>
        <div class="copy">默认值
          <LiquidGlassSelect v-model="value" source="backdrop" aria-label="默认值" placeholder="请选择默认值" :disabled="busy">
            <el-option v-for="v in selected.values" :key="typeof v + String(v)" :value="v" :label="valueLabel(v)" />
          </LiquidGlassSelect>
        </div>
        <div class="copy">有效至（可选）
          <LiquidGlassInput v-model="until" source="backdrop" type="datetime-local" aria-label="有效至" :disabled="busy" />
        </div>
        <div class="pane-row">启用<el-switch v-model="enabled" aria-label="启用" :disabled="busy" /></div>
      </template>
      <p v-if="error" class="memory-setting-error" role="alert">{{ error }}</p>
    </div>
    <template #footer>
      <LiquidGlassButton source="backdrop" :disabled="busy" @click="closeEditor()">取消</LiquidGlassButton>
      <LiquidGlassButton source="backdrop" type="primary" :disabled="busy || !selected || value === undefined" @click="saveEditor">确认并保存默认值</LiquidGlassButton>
    </template>
  </AppDialog>


  <AppDrawer v-model="reviewOpen" title="确认记忆变更" size="min(468px, 100vw)" :before-close="closeReview" destroy-on-close>
    <div class="memory-pane">
      <div class="pane-row">
        <span class="inline"><el-icon><User /></el-icon>{{ accountLabel }}</span>
        <div v-if="pending.length > 1 && current" class="inline">
          <LiquidGlassButton source="backdrop" link aria-label="上一条变更" :icon="ArrowLeft" :disabled="busy || index < 1" @click="review(pending[index - 1].id)" />
          <span class="hint">{{ index + 1 }} / {{ pending.length }}</span>
          <LiquidGlassButton source="backdrop" link aria-label="下一条变更" :icon="ArrowRight" :disabled="busy || index + 1 >= pending.length" @click="review(pending[index + 1].id)" />
        </div>
      </div>
      <template v-if="current && proposal">
        <section class="copy">
          <div class="pane-row">
            <h3>{{ proposal.title || proposal.groupName || proposalScope(proposal) }}</h3>
            <el-tag>{{ actionLabel(proposal.operation) }}</el-tag>
          </div>
          <p class="hint">{{ location }}</p>
        </section>
        <section class="copy">
          <p>{{ proposal.agentId || '助手' }} 发起</p>
          <p class="inline warning"><el-icon><Clock /></el-icon>有效至 {{ dateLabel(current.expiresAt) }}</p>
        </section>
        <section v-if="proposal.previous" class="copy">
          <strong>原记录 · {{ proposal.previousProject || '个人记忆' }}</strong>
          <div class="inset comparison removed">{{ diff.prefix }}<mark v-if="diff.before">{{ diff.before }}</mark>{{ diff.suffix }}</div>
        </section>
        <p v-if="proposal.operation === 'FORGET'" class="warning">确认后将删除上面的原记录。</p>
        <section v-else-if="proposal.content != null" class="copy">
          <strong>{{ proposal.operation === 'UPDATE' ? '修改后' : '新增内容' }}</strong>
          <div class="inset comparison after">{{ diff.prefix }}<mark v-if="diff.after">{{ diff.after }}</mark>{{ diff.suffix }}</div>
        </section>
        <p v-else-if="proposal.operation === 'UPDATE'" class="hint">正文保持不变。</p>
        <div v-if="proposal.tags?.length" class="inline"><span class="hint">标签</span>
          <el-tag v-for="(tag, i) in proposal.tags" :key="i" size="small">{{ tag }}</el-tag>
        </div>
        <p v-if="sharedImpact" class="hint">本次变更涉及个人记忆，双向共享的账号也会看到更新。</p>
        <p v-if="approvalError" class="memory-setting-error" role="alert">{{ approvalError }}</p>
      </template>
      <p v-else-if="!busy" class="warning">这项变更已经过期或已处理。</p>
      <div v-if="error" role="alert" class="memory-setting-error">{{ error }}
        <LiquidGlassButton source="backdrop" link :icon="RefreshRight" :disabled="busy" @click="refresh">刷新</LiquidGlassButton>
      </div>
    </div>
    <template #footer>
      <template v-if="current && proposal">
        <LiquidGlassButton source="backdrop" :disabled="busy" @click="decideCurrent(false)">拒绝</LiquidGlassButton>
        <LiquidGlassButton source="backdrop" :disabled="busy || !!approvalError" :type="['FORGET', 'DELETE_GROUP'].includes(proposal.operation) ? 'danger' : 'primary'" @click="decideCurrent(true)">确认{{ actionLabel(proposal.operation) }}</LiquidGlassButton>
      </template>
      <template v-else>
        <LiquidGlassButton source="backdrop" :disabled="busy" @click="closeReview()">关闭</LiquidGlassButton>
        <LiquidGlassButton v-if="first" source="backdrop" type="primary" :disabled="busy" @click="review(first.id)">查看下一条</LiquidGlassButton>
      </template>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, ArrowRight, Clock, Delete, EditPen, Link, Plus, RefreshRight, User } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { InputItem, InputTarget, InputValue, MemoryControlsApi, MemoryPreferences, MemorySettings } from '@/types/memory'
import { proposalTime, useMemoryControls } from './useMemoryControls'

type Change = MemoryPreferences['proposals'][number]['change']
type Tab = 'access' | 'defaults'
const props = defineProps<{ api: MemoryControlsApi }>()
const emit = defineEmits<{ changed: []; count: [value: number] }>()
const {
  prefs, items, pending, available, busy, notice, error, loaded, defaultsUnavailable,
  binding, selected, value, enabled, until, pick, edit, state, identify, expired, match,
  domain, actionLabel, useLabel, refresh, configure, proposalError, decide, save, remove, toggleDefault,
} = useMemoryControls(props, emit)

const ready = computed(() => !!prefs.value)
const accountLabel = computed(() => prefs.value ? `${prefs.value.account} · ${domain(prefs.value.domain)}` : loaded.value ? '账号暂时无法核对' : '正在加载账号…')
const readEnabled = computed(() => !!prefs.value?.settings.readEnabled)
const writeEnabled = computed(() => !!prefs.value?.settings.writeEnabled)
const sharingLabel = computed(() => {
  const data = prefs.value
  if (!data) return ''
  if (!data.settings.sharingEnabled) return '个人记忆共享已关闭'
  if (data.sharingUnavailable) return '共享账号暂时无法核对'
  return data.sharedSystems?.length ? `个人记忆与 ${data.sharedSystems.length} 个账号共享` : '允许共享，暂无共享账号'
})
const loadError = computed(() => error.value || (loaded.value && (!prefs.value || defaultsUnavailable.value) ? '部分设置未能加载，请刷新。' : ''))
watch(notice, message => { if (message) ElMessage.success(message) })
defineExpose({ refresh, accountLabel, readEnabled, writeEnabled, sharingLabel, openSettings, ready })

const tabs = [{ label: '使用与共享', value: 'access' }, { label: '查询默认值', value: 'defaults' }]
const toggles = [
  { key: 'readEnabled', label: '读取记忆', hint: '允许助手在回答时参考你的记忆。' },
  { key: 'writeEnabled', label: '按要求从对话保存', hint: '你明确提出要求时，助手可以保存或修改记忆。' },
  { key: 'sharingEnabled', label: '与关联账号共享', hint: '双方都允许时，可互相查看和管理个人记忆。' },
] as const
const settingsOpen = ref(false)
const tab = ref<Tab>('access')
const draft = ref<MemorySettings>()
function different(a?: MemorySettings, b?: MemorySettings) {
  return !!a && !!b && toggles.some(({ key }) => a[key] !== b[key])
}
const dirty = computed(() => different(draft.value, prefs.value?.settings))
const showSave = computed(() => (tab.value === 'access' && !!draft.value) || dirty.value)
const cancelCount = computed(() => toggles.some(({ key }) => prefs.value?.settings[key] && !draft.value?.[key]) ? pending.value.length : 0)
function openSettings(initial: Tab = 'access') {
  tab.value = initial === 'defaults' ? initial : 'access'
  draft.value = prefs.value && { ...prefs.value.settings }
  settingsOpen.value = true
}
async function confirmAction(title: string, message: string, confirmButtonText: string) {
  const api = props.api
  try {
    await ElMessageBox.confirm(message, title, { confirmButtonText, cancelButtonText: '取消', type: 'warning' })
    return api === props.api && settingsOpen.value && !busy.value
  } catch { return false }
}
function discard() {
  return confirmAction('放弃未保存的修改？', '关闭后，本次未保存的修改将丢失。', '放弃修改')
}
async function closeSettings(done?: () => void) {
  if (busy.value || (dirty.value && !await discard())) return
  error.value = ''
  if (done) done()
  else settingsOpen.value = false
}
async function reloadSettings() {
  if (dirty.value && !await confirmAction('重新加载设置？', '尚未保存的开关调整会被还原。', '重新加载')) return
  await refresh()
  draft.value = prefs.value && { ...prefs.value.settings }
}
async function applySettings() {
  if (!dirty.value || !draft.value || busy.value) return
  const account = prefs.value
  if (cancelCount.value && !await confirmAction('取消待确认变更？', `关闭开关后，当前 ${cancelCount.value} 条待确认变更将被取消，已保存的记忆不会删除。`, '关闭并保存')) return
  if (prefs.value === account && await configure({ ...draft.value })) settingsOpen.value = false
}

const editorOpen = ref(false)
const editing = shallowRef<InputItem>()
const choices = computed(() => editing.value ? (selected.value ? [selected.value] : []) : available.value)
const snapshot = () => JSON.stringify([binding.value, value.value, until.value, enabled.value])
let initialEditor = ''
function valueLabel(v: InputValue | null) { return v === true ? '是' : v === false ? '否' : String(v ?? '') }
function targetName(o: InputTarget) { return [o.projectCode, o.sourceRef, o.label].filter(Boolean).join(' · ') }
function mismatch(item: InputItem) { return match(item)?.bindingHash !== item.bindingHash }
function editLabel(item: InputItem) { return expired(item) ? '重新选择' : mismatch(item) ? '重新确认' : '修改' }
function openEditor(item?: InputItem) {
  error.value = ''
  editing.value = item
  if (item) edit(item)
  else { binding.value = ''; pick() }
  initialEditor = snapshot()
  editorOpen.value = true
}
async function closeEditor(done?: () => void) {
  if (busy.value || (initialEditor !== snapshot() && !await discard())) return
  error.value = binding.value = ''
  if (done) done()
  else editorOpen.value = false
}
async function saveEditor() {
  if (await save()) editorOpen.value = false
}
async function clearDefault(item: InputItem) {
  if (!await confirmAction('清除这项默认值？', `将移除「${targetName(item)}」的默认值。此操作不会更改业务数据。`, '确认清除这项默认值')) return
  if (items.value.includes(item)) await remove(item)
}

const reviewOpen = ref(false)
const reviewId = ref('')
const first = computed(() => pending.value[0])
const index = computed(() => pending.value.findIndex(p => p.id === reviewId.value))
const current = computed(() => pending.value[index.value])
const proposal = computed(() => current.value?.change)
const approvalError = computed(() => proposal.value ? proposalError(proposal.value.operation) : '')
const sharedImpact = computed(() => {
  const c = proposal.value
  return prefs.value?.settings.sharingEnabled && prefs.value.sharedSystems?.length && c &&
    ((!c.project && ['SAVE', 'UPDATE'].includes(c.operation)) || (!c.previousProject && ['UPDATE', 'FORGET'].includes(c.operation)))
})
function dateLabel(iso: string, compact = false) {
  const date = new Date(proposalTime(iso))
  if (!compact) return date.toLocaleString('zh-CN', { hour12: false })
  const day = date.toDateString() === new Date().toDateString() ? '今天' : date.toLocaleDateString('zh-CN')
  return day + ' ' + date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}
function proposalScope(c: Change) { return (c.operation === 'FORGET' ? c.previousProject : c.project) || '个人记忆' }
function proposalSummary(c: Change) {
  const name = c.title || c.groupName
  return `${proposalScope(c)} · ${actionLabel(c.operation)}` + (name ? `「${name}」` : '')
}
const location = computed(() => {
  const c = proposal.value
  if (!c) return ''
  const usage = ['ADD_PROJECT', 'DELETE_GROUP', 'FORGET'].includes(c.operation) ? '' : useLabel(c.kind)
  return [proposalScope(c), c.groupName, usage].filter(Boolean).join(' · ')
})
// Highlight just the changed span. Both versions are rendered as text, including Markdown and HTML.
const diff = computed(() => {
  const c = proposal.value
  const a = [...(c?.previous || '')]
  const b = [...(c?.content ?? c?.previous ?? '')]
  if (!a.length) return { prefix: b.join(''), before: '', after: '', suffix: '' }
  const limit = Math.min(a.length, b.length)
  let start = 0, end = 0
  while (start < limit && a[start] === b[start]) start++
  while (end + start < limit && a[a.length - end - 1] === b[b.length - end - 1]) end++
  return {
    prefix: a.slice(0, start).join(''), suffix: a.slice(a.length - end).join(''),
    before: a.slice(start, a.length - end).join(''), after: b.slice(start, b.length - end).join(''),
  }
})
function review(id: string) {
  error.value = ''
  reviewId.value = id
  reviewOpen.value = true
}
function closeReview(done?: () => void) {
  if (busy.value) return
  error.value = ''
  if (done) done()
  else reviewOpen.value = false
}
async function decideCurrent(confirm: boolean) {
  const id = reviewId.value
  if (!current.value || (confirm && approvalError.value) || !await decide(id, confirm)) return
  const next = pending.value.find(p => p.id !== id)
  if (next) review(next.id)
  else reviewOpen.value = false
}

watch(() => props.api, () => {
  settingsOpen.value = reviewOpen.value = editorOpen.value = false
  draft.value = editing.value = undefined
})
watch(prefs, (next, previous) => {
  if (previous && next && (previous.account !== next.account || previous.domain !== next.domain)) {
    settingsOpen.value = reviewOpen.value = editorOpen.value = false
    draft.value = editing.value = undefined
  } else if (!next || !different(draft.value, previous?.settings)) {
    // A query default may refresh while a switch edit in the other tab is still unsaved.
    draft.value = next && { ...next.settings }
  }
})
</script>


<style scoped>
.memory-pending {
  display: flex; align-items: center; gap: 9px; flex: none; min-width: 0; width: 100%;
  border: 0; border-radius: var(--radius-md); background: var(--status-warning-soft); color: var(--status-warning);
  font: inherit; font-size: 13px; line-height: 1.5; cursor: pointer; padding: 12px 16px; margin: 0; text-align: start;
}
.memory-pending:hover { background: color-mix(in srgb, var(--status-warning) 16%, transparent); }
.memory-pending:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
.memory-pending .el-icon { flex: none; font-size: 17px; }
.memory-pending strong { white-space: nowrap; }
.memory-pending__summary { min-width: 0; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.memory-setting-error { color: var(--status-danger); font-size: 13px; line-height: 1.65; overflow-wrap: anywhere; }
.memory-pane { display: grid; gap: var(--section-gap); grid-template-columns: minmax(0, 1fr); color: var(--text-primary); line-height: 1.6; font-size: 14px; overflow-wrap: anywhere; }
.memory-pane :is(h3, p) { margin: 0; }
.memory-pane h3 { font-size: 16px; }
.pane-row, .inline, .switch-line { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.pane-row, .switch-line { justify-content: space-between; }
.switch-line { flex-wrap: nowrap; gap: 16px; padding: 16px 0; border-bottom: 1px solid var(--border-divider); }
.switch-line .el-switch { flex: none; }
.copy { min-width: 0; display: grid; gap: 6px; grid-template-columns: minmax(0, 1fr); }
.hint { font-size: 13px; color: var(--text-secondary); }
.warning { color: var(--status-warning); font-size: 13px; }
.inset { background: var(--surface-hover); border-radius: var(--radius-md); padding: 14px 16px; gap: 10px; }
.inset b { color: var(--brand-on-surface); }
.query-default { border-top: 1px solid var(--border-divider); padding-top: 14px; }
.memory-pane summary { cursor: pointer; }
.actions { justify-content: flex-end; }
.comparison { line-height: 1.8; white-space: pre-wrap; }
.after { background: var(--surface-reading-hover); }
.comparison mark { color: var(--brand-on-surface); background: var(--surface-reading-current); font-weight: 650; }
.removed mark { color: var(--status-danger); background: var(--status-danger-soft); text-decoration: line-through; }
@media (max-width: 600px) {
  .memory-pending { gap: 6px; padding: 10px 12px; }
  .memory-pending__summary { visibility: hidden; }
  .switch-line { gap: 8px; }
}
</style>
