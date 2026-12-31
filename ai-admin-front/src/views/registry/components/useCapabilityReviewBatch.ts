import { computed, onBeforeUnmount, reactive, ref, shallowReactive, shallowRef, watch, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { listCapabilityChanges, reviewCapabilityDiffItem } from '@/api/registry'
import { platformSessionId } from '@/auth/platformSession'
import type { CapabilityDiffReviewItem as Change } from '@/types/registry'

type Reference = { kind: string; id: string; name?: string; stage?: string; version?: string }
interface Impact {
  reason?: string
  policyVersion?: string
  sourceAvailability?: string
  currentCandidate?: boolean
  runtimeEvidence?: string
  publicationEvidence?: string
  references?: Reference[]
  checkedAt?: string
  candidate?: { title?: string; description?: string; sideEffect?: string; httpMethod?: string; endpointPath?: string }
}

export function impactOf(item: Change): Impact {
  try { return JSON.parse(item.impactJson || '{}') || {} } catch { return {} }
}

export function errorText(reason: unknown) {
  const value = reason as { response?: { data?: { message?: string } }; message?: string }
  return value?.response?.data?.message || value?.message || '请求未完成，请稍后重试'
}

type Decision = 'APPLY' | 'IGNORE'
type Entry = Pick<Change, 'id' | 'qualifiedName' | 'changeType'> & {
  title: string
  effect?: string
  referenced: boolean
  incomplete: boolean
}
type Result = { message: string; issues: string[] }

export function useCapabilityReviewBatch(options: {
  project: () => string
  method: Ref<string>
  keyword: Ref<string>
  enabled: Ref<boolean>
  loading: Ref<boolean>
  items: Ref<Change[]>
  total: Ref<number>
  title: (item: Change) => string
  refresh: () => Promise<void>
}) {
  const { project, method, keyword, enabled, loading, items, total } = options
  // Only retain the fields needed for confirmation, never entire cross-page payloads.
  const checked = shallowReactive(new Map<number, Entry>())
  const collecting = ref(false)
  const progress = ref(0)
  const result = shallowRef<Result>()
  const decision = shallowRef<{ action: Decision; rows: Entry[] }>()
  const note = ref('')
  const submitting = ref(false)
  const stopping = ref(false)
  const locked = computed(() => loading.value || collecting.value || !!decision.value)
  let generation = 0

  function reset() {
    generation++
    checked.clear()
    collecting.value = submitting.value = stopping.value = false
    decision.value = result.value = undefined
    note.value = ''
  }
  watch([project, method, keyword, enabled, platformSessionId], reset, { flush: 'sync' })
  onBeforeUnmount(reset)

  function matches(item: Change) {
    return item.projectCode === project() && item.qualifiedName?.startsWith(project() + ':')
      && item.qualifiedName.length > project().length + 1
      && (!method.value || method.value === item.qualifiedName) && item.reviewStatus === 'PENDING'
      && Number.isSafeInteger(item.id) && item.id > 0 && ['ADDED', 'CHANGED', 'DELETED'].includes(item.changeType)
  }
  function eligible(item: Change) {
    return matches(item) && impactOf(item).currentCandidate === true
  }
  function entry(item: Change): Entry {
    const impact = impactOf(item)
    return {
      id: item.id, qualifiedName: item.qualifiedName, changeType: item.changeType, title: options.title(item),
      effect: impact.candidate?.sideEffect, referenced: !!impact.references?.length,
      incomplete: impact.runtimeEvidence !== 'COMPLETE' || impact.publicationEvidence !== 'COMPLETE',
    }
  }
  const available = computed(() => items.value.filter(eligible))
  const selectedHere = computed(() => available.value.filter(item => checked.has(item.id)).length)
  function toggle(rows: Change[], select: boolean) {
    if (!enabled.value || locked.value) return
    for (const item of rows) {
      if (select && eligible(item)) checked.set(item.id, entry(item))
      else checked.delete(item.id)
    }
  }
  watch(items, rows => {
    for (const item of rows) {
      if (!checked.has(item.id)) continue
      if (eligible(item)) checked.set(item.id, entry(item))
      else checked.delete(item.id)
    }
    if (!total.value) checked.clear()
  })

  async function selectAll() {
    if (!enabled.value || locked.value) return
    const token = ++generation
    const expected = total.value
    const size = 50
    const seen = new Set<number>()
    const selection = new Map<number, Entry>()
    collecting.value = true
    progress.value = 0
    result.value = undefined
    try {
      // Project-wide pending counts ignore search. Snapshot the exact filtered IDs before any write.
      for (let current = 1; seen.size < expected; current++) {
        const { data } = await listCapabilityChanges(project(), {
          state: 'PENDING', current, size, keyword: keyword.value.trim(),
          ...(method.value ? { qualifiedName: method.value } : {}),
        })
        if (token !== generation) return
        if (data?.total !== expected || data.current !== current || data.size !== size
          || !Array.isArray(data.records) || data.records.length !== Math.min(size, expected - seen.size)) {
          throw new Error('待处理列表已变化，请刷新后重新全选。')
        }
        for (const item of data.records) {
          if (!matches(item) || seen.has(item.id)) throw new Error('待处理记录重复或范围不符，请刷新后重新全选。')
          seen.add(item.id)
          if (eligible(item)) selection.set(item.id, entry(item))
        }
        progress.value = seen.size
      }
      if (items.value.some(item => !seen.has(item.id))) {
        throw new Error('当前页的待办已变化，请刷新后重新全选。')
      }
      checked.clear()
      selection.forEach((row, id) => checked.set(id, row))
      if (selection.size < expected) result.value = { message: `已跳过 ${expected - selection.size} 项已被替代的变化。`, issues: [] }
    } catch (reason) {
      if (token === generation) result.value = { message: '全选未完成，已保留原选择。' + errorText(reason), issues: [] }
    } finally {
      if (token === generation) collecting.value = false
    }
  }

  function prepare(action: Decision) {
    if (!enabled.value || locked.value || !checked.size) return
    note.value = ''
    decision.value = { action, rows: [...checked.values()] }
  }
  const summary = computed(() => {
    const rows = decision.value?.rows ?? []
    const count = (type: Change['changeType']) => rows.filter(row => row.changeType === type).length
    const effects = rows.filter(row => row.changeType !== 'DELETED').map(row => row.effect ?? '')
    const writes = effects.filter(effect => ['WRITE', 'IDEMPOTENT_WRITE', 'IRREVERSIBLE'].includes(effect)).length
    const reads = effects.filter(effect => ['READ', 'READ_ONLY', 'NONE'].includes(effect)).length
    return {
      added: count('ADDED'), changed: count('CHANGED'), deleted: count('DELETED'),
      writes, unknown: effects.length - writes - reads,
      referenced: rows.filter(row => row.referenced).length, incomplete: rows.filter(row => row.incomplete).length,
    }
  })

  async function submit() {
    if (!decision.value || submitting.value || !enabled.value || loading.value) return
    const { action, rows } = decision.value
    const token = ++generation
    const code = project()
    const body = { action, note: note.value.trim() || undefined }
    const issues: string[] = []
    progress.value = 0
    submitting.value = true
    stopping.value = false
    const completed = new Set<number>()
    let uncertain = false
    // Reviews lock the same project. Wait for each receipt before starting the next one.
    for (const row of rows) {
      if (token !== generation) return
      if (stopping.value) break
      try {
        const { data } = await reviewCapabilityDiffItem(code, row.id, body)
        if (token !== generation) return
        if (data?.id !== row.id || data.projectCode !== code || data.qualifiedName !== row.qualifiedName
          || data.reviewStatus !== (action === 'APPLY' ? 'APPLIED' : 'IGNORED')) {
          throw new Error('处理结果与提交项不符')
        }
        completed.add(row.id)
      } catch (reason) {
        if (token !== generation) return
        const status = (reason as { response?: { status?: number } })?.response?.status
        issues.push(`${row.title}（${row.qualifiedName}） · ${errorText(reason)}`)
        if (status !== 400 && status !== 409) {
          uncertain = true
          checked.delete(row.id)
          stopping.value = true
        }
      }
      progress.value++
    }
    for (const id of completed) checked.delete(id)
    const skipped = rows.length - progress.value
    const saved = `已${action === 'APPLY' ? '接受' : '忽略'} ${completed.size} 项`
    decision.value = undefined
    submitting.value = false
    if (issues.length || skipped) {
      const counts = [saved]
      const failed = issues.length - Number(uncertain)
      if (failed) counts.push(`失败 ${failed} 项`)
      if (uncertain) counts.push('1 项结果待核实')
      if (skipped) counts.push(`未提交 ${skipped} 项`)
      const check = action === 'APPLY' && rows[progress.value - 1]?.changeType === 'DELETED' ? '刷新目录和待办核对下线结果' : '核对处理记录'
      result.value = { message: counts.join('，') + (uncertain ? `。已停止提交，请先${check}。` : '。'), issues }
    } else {
      result.value = undefined
      ElMessage.success(saved + '变化')
    }
    await options.refresh()
  }

  return reactive({
    checked, collecting, progress, result, decision, note, submitting, stopping, locked,
    available, selectedHere, summary, eligible, toggle, selectAll, prepare, submit, reset,
  })
}
