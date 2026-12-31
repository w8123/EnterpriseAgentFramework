import { localMinute } from './memoryTime'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch, watchEffect } from 'vue'
import type { InputItem, InputOption, InputTarget, InputValue, MemoryControlsApi, MemoryPreferences, MemorySettings } from '@/types/memory'

// The proposal API returns UTC LocalDateTime, while query defaults carry an explicit offset.
export function proposalTime(value: string) {
  return Date.parse(/[zZ]|[+-]\d\d:\d\d$/.test(value) ? value : value + 'Z')
}

export function useMemoryControls(
  props: { api: MemoryControlsApi; locale?: string },
  emit: { (event: 'changed'): void; (event: 'count', value: number): void },
) {
  const en = computed(() => props.locale === 'en-US')
  const prefs = shallowRef<MemoryPreferences>()
  const items = shallowRef<InputItem[]>([])
  const options = shallowRef<InputOption[]>([])
  const busy = ref(false)
  const notice = ref('')
  const error = ref('')
  const binding = ref('')
  const selected = computed(() => options.value.find(o => o.bindingHash === binding.value))
  const removeId = ref<number>()
  const value = ref<InputValue>()
  const enabled = ref(true)
  const until = ref('')

  const loaded = ref(false)
  const defaultsUnavailable = ref(false)
  const now = ref(Date.now())
  const pending = computed(() => (prefs.value?.proposals || [])
    .filter(p => proposalTime(p.expiresAt) > now.value)
    .sort((a, b) => proposalTime(a.expiresAt) - proposalTime(b.expiresAt)))
  const available = computed(() => options.value.filter(o => !items.value.some(item => same(item, o))))
  let editingLive = false
  let epoch = 0
  let disposed = false

  function scope(project?: string) { return project || (en.value ? 'Personal' : '个人通用') }
  function domain(name: string) { return name === 'PLATFORM' ? (en.value ? 'Platform' : '平台账号') : name?.replace(/^BUSINESS:/, '') }
  function actionLabel(op: string) {
    const labels: Record<string, string> = en.value
      ? { CREATE_GROUP: 'Create group', UPDATE_GROUP: 'Edit group', DELETE_GROUP: 'Delete group', ADD_PROJECT: 'Add project' }
      : { CREATE_GROUP: '新建分组', UPDATE_GROUP: '修改分组', DELETE_GROUP: '删除分组', ADD_PROJECT: '添加项目' }
    if (Object.prototype.hasOwnProperty.call(labels, op)) return labels[op]
    if (op === 'FORGET') return en.value ? 'Delete' : '删除'
    if (op === 'UPDATE') return en.value ? 'Edit' : '修改'
    if (op === 'SAVE') return en.value ? 'Add' : '新增'
    return en.value ? 'Change' : '变更'
  }
  function useLabel(kind?: string) {
    if (!kind) return en.value ? 'Keep usage' : '用途不变'
    return ['RULE','PREFERENCE'].includes(kind) ? (en.value ? 'Preference' : '主动参考') : (en.value ? 'Note' : '按需查找')
  }
  function identify(item: InputTarget) {
    return [item.projectCode, item.environment, item.sourceKind, item.sourceRef, item.fieldKey].filter(Boolean).join(' · ')
  }
  function same(a: InputTarget, b: InputTarget) {
    return a.projectCode === b.projectCode && a.sourceKind === b.sourceKind && a.environment === b.environment &&
      a.sourceRef === b.sourceRef && a.fieldKey === b.fieldKey
  }
  function match(item: InputItem) { return options.value.find(o => same(o, item)) }
  function expired(item: InputItem) {
    return item.value == null || (!!item.expiresAt && Date.parse(item.expiresAt) <= Math.max(now.value, Date.now()))
  }
  function state(item: InputItem) {
    if (expired(item)) return en.value ? 'Expired' : '已过期'
    if (match(item)?.bindingHash !== item.bindingHash) return en.value ? 'Review required' : '需重新确认'
    return item.enabled ? (en.value ? 'Enabled' : '已启用') : (en.value ? 'Paused' : '已暂停')
  }
  function pick() {
    const o = selected.value
    const previous = o && items.value.find(i => same(o, i) && !expired(i))
    editingLive = !!previous
    value.value = previous?.value != null && o?.values.includes(previous.value) ? previous.value : undefined
    until.value = localMinute(previous?.expiresAt)
    enabled.value = previous?.enabled ?? true
  }
  function edit(item: InputItem) {
    binding.value = match(item)?.bindingHash || ''
    pick()
  }

  function checkExpiry() {
    now.value = Date.now()
    const target = selected.value
    if (editingLive && target && items.value.some(item => same(item, target) && expired(item))) {
      pick()
      error.value = en.value ? 'This default has expired. Choose again.' : '原默认值已过期，请重新选择。'
    }
  }
  // Use one timer for both proposals and query defaults, including while their editors are open.
  watchEffect(onCleanup => {
    const deadlines = [...pending.value.map(p => proposalTime(p.expiresAt)),
      ...items.value.map(i => i.expiresAt ? Date.parse(i.expiresAt) : NaN)]
    const next = Math.min(...deadlines.filter(t => t > now.value))
    if (!Number.isFinite(next)) return
    const timer = setTimeout(checkExpiry, Math.min(2147483647, Math.max(1, next - Date.now() + 1)))
    onCleanup(() => clearTimeout(timer))
  })
  watch([items, pending], () => emit('count', items.value.length + pending.value.length))

  async function refresh() {
    if (disposed) return
    const request = ++epoch
    busy.value = true
    binding.value = ''
    removeId.value = undefined
    error.value = ''
    const [p, d] = await Promise.allSettled([props.api.preferences(), props.api.defaults()])
    if (request !== epoch) return
    now.value = Date.now()
    prefs.value = p.status === 'fulfilled' && p.value?.settings ? p.value : undefined
    const data = d.status === 'fulfilled' ? d.value : null
    items.value = data?.items?.filter(item => item.bindingHash) || []
    options.value = data?.options || []
    defaultsUnavailable.value = !data || !!data.unavailable
    if (!prefs.value || defaultsUnavailable.value) {
      error.value = en.value ? 'Some settings could not be loaded.' : '部分设置未能加载，请刷新。'
    }
    loaded.value = true
    busy.value = false
  }
  async function change(request: () => Promise<string>) {
    if (disposed || busy.value) return false
    const current = epoch
    busy.value = true
    notice.value = error.value = ''
    try {
      const message = await request()
      if (current !== epoch) return false
      notice.value = message
      await refresh()
      if (epoch !== current + 1) return false
      emit('changed')
      return true
    } catch (e) {
      if (current === epoch) {
        error.value = e instanceof Error ? e.message : (en.value ? 'Could not save' : '未能保存，请刷新核对')
        busy.value = false
      }
      return false
    }
  }
  function configure(data: MemorySettings) {
    return change(async () => {
      await props.api.configure(data)
      return en.value ? 'Settings updated' : '记忆设置已保存'
    })
  }
  function proposalError(operation: string) {
    if (!['SAVE', 'UPDATE', 'FORGET', 'CREATE_GROUP', 'UPDATE_GROUP', 'DELETE_GROUP', 'ADD_PROJECT'].includes(operation)) {
      return en.value ? 'Unknown change.' : '这项变更暂时无法处理。'
    }
    const settings = prefs.value?.settings
    if (!settings?.writeEnabled || (!settings.readEnabled && operation !== 'SAVE')) {
      return en.value ? 'Check your memory settings before confirming.' : '当前开关不允许这次变更，请核对记忆设置。'
    }
    return ''
  }

  function decide(id: string, confirm: boolean) {
    const proposal = pending.value.find(p => p.id === id && proposalTime(p.expiresAt) > Date.now())
    if (!proposal) {
      checkExpiry()
      error.value = en.value ? 'This change has expired.' : '这项变更已经过期或已处理。'
      return false
    }
    const blocked = confirm && proposalError(proposal.change.operation)
    if (blocked) {
      error.value = blocked
      return false
    }
    return change(async () => {
      const { state } = await props.api.decide(id, confirm)
      if (confirm ? !['SAVED', 'UPDATED', 'UNCHANGED', 'FORGOTTEN'].includes(state) : state !== 'CANCELLED') {
        throw new Error(en.value ? 'Unexpected result. Refresh to check the change.' : '变更结果异常，请刷新核对。')
      }
      if (state === 'UNCHANGED') return en.value ? 'Already saved' : '内容相同，原记录未变'
      return confirm ? (en.value ? 'Confirmed' : '变更已确认') : (en.value ? 'Rejected' : '已拒绝')
    })
  }
  function save() {
    checkExpiry()
    const target = selected.value
    if (!target || value.value === undefined || !target.values.includes(value.value)) return false
    const current = items.value.find(i => same(i, target))
    // A datetime-local field displays minutes. Preserve the server's exact original deadline when untouched.
    const original = editingLive ? current?.expiresAt : null
    const time = Date.parse(original && until.value === localMinute(original) ? original : until.value)
    if (until.value && !(time > Date.now())) {
      error.value = en.value ? 'Choose a future time.' : '有效期请选在当前时间之后。'
      return false
    }
    const data = { bindingHash: target.bindingHash, value: value.value, enabled: enabled.value,
      revision: current?.revision ?? 0, id: current?.id, expiresAt: until.value ? new Date(time).toISOString() : undefined }
    return change(async () => { await props.api.setDefault(data); return en.value ? 'Default saved' : '默认值已保存' })
  }
  function remove(item: InputItem) {
    return change(async () => { await props.api.removeDefault(item.id, item.revision); return en.value ? 'Default removed' : '默认值已清除' })
  }
  function toggleDefault(item: InputItem) {
    if (item.value == null || expired(item) || match(item)?.bindingHash !== item.bindingHash) return
    const data = { id: item.id, revision: item.revision, bindingHash: item.bindingHash,
      value: item.value, enabled: !item.enabled, expiresAt: item.expiresAt || undefined }
    return change(async () => {
      await props.api.setDefault(data)
      return item.enabled ? '默认值已暂停' : '默认值已启用'
    })
  }

  onMounted(refresh)
  watch(() => props.api, () => {
    loaded.value = false
    prefs.value = undefined
    items.value = []
    options.value = []
    notice.value = ''
    void refresh()
  })
  onBeforeUnmount(() => { disposed = true; ++epoch })

  return {
    prefs, items, options, pending, available, busy, notice, error, loaded, defaultsUnavailable,
    binding, selected, removeId, value, enabled, until, pick, edit, state, identify, expired, match,
    scope, domain, actionLabel, useLabel, refresh, configure, proposalError, decide, save, remove, toggleDefault,
  }
}
