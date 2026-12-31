import { describe, expect, it } from 'vitest'
import type { BusinessItem } from '@/api/agentBusinessCatalog'
import { discoveryConfig, emptyScope, entryEnabled, isSelected, loadingPreview, moduleRule, newBusinessDiscovery, planWriteBatch,
  selection, selectItems, updateDiscovery, type BusinessScope } from './businessDiscovery'

const read: BusinessItem = { type: 'CAPABILITY', name: 'find', key: 'CAPABILITY:shop:find', title: '查询',
  readOnly: true, approval: false, groups: { 'project-module:order': '订单', 'module:order': '来源分组', 'group:1': '客服' }, bytes: 100 }
const write: BusinessItem = { ...read, name: 'close', key: 'CAPABILITY:shop:close', title: '关闭', readOnly: false, approval: true,
  versions: ['d'.repeat(64)] }
const next = { ...read, key: 'CAPABILITY:shop:list' }
const rows = [read, write]
const custom: BusinessScope = { ...emptyScope('shop'), mode: 'CUSTOM' }
const settings = discoveryConfig(JSON.stringify({ businessDiscovery: newBusinessDiscovery }))!.settings

describe('Agent 能力管理', () => {
  it('未指定策略时按需检索，切换项目全部或停用入口时仍保留自定义选择', () => {
    expect(discoveryConfig('{}')!.settings.strategy).toBe('SEARCH')
    const saved = selectItems(custom, [read], true)
    const raw = updateDiscovery('{}', 'scope', { ...saved, mode: 'ALL', follow: 'READ' })
    const restored = discoveryConfig(updateDiscovery(raw, 'interfaces', false))!.settings
    expect(restored.scope?.include).toEqual([read.key])
    expect(selection(restored.scope!)(next)).toBe('随项目')
    expect(isSelected(selection(restored.scope!)(write))).toBe(false)
    expect(entryEnabled(read, restored)).toBe(false)
    expect(entryEnabled({ ...read, type: 'ACTION' }, { ...restored, pages: false, actions: true })).toBe(true)
    expect(entryEnabled({ ...read, type: 'PAGE' }, { ...restored, pages: false, actions: true })).toBe(false)
  })

  it('草稿按模块选择只读及页面草稿，固定只保存当前有效项，跨模块排除优先且可以重新勾选', () => {
    const all = moduleRule(custom, 'project-module:order', 'ALL', rows)
    const frozen = moduleRule(all, 'project-module:order', 'FIXED', rows)
    expect(selection(all)(next)).toBe('随模块')
    expect(selection(frozen)(next)).toBe('未选')
    expect(frozen.include).toEqual([read.key])
    const selected = moduleRule(all, 'project-module:order', 'READ', rows)
    const except = selectItems(selected, [read], false)
    expect(selection(except)(read)).toBe('已排除')
    expect(selection(selectItems(except, [read], true))(read)).toBe('随模块')
    const onlyRead = selectItems(selected, rows, 'READ')
    expect(isSelected(selection(onlyRead)(write))).toBe(false)
    expect(selection(onlyRead)(read)).toBe('随模块')
    expect(selection(moduleRule(custom, 'project-module:order', 'READ', rows))(write)).toBe('未选')
  })

  it('正式模块以外的分组在解析和选择时都被拒绝', () => {
    for (const key of ['module:order', 'group:1']) {
      expect(() => moduleRule(custom, key, 'ALL', rows)).toThrow('正式业务模块')
      for (const pins of [undefined, { [read.key]: ['c'.repeat(64)] }]) {
        const scope = { ...custom, modules: { [key]: 'ALL' }, pins }
        expect(discoveryConfig(JSON.stringify({ businessDiscovery: { scope } }))).toBeNull()
      }
    }
  })

  it('正式模块、旧 include 和普通全选不能自动选中真实写入，按项选择固定当前版本', () => {
    const key = 'project-module:m_orders'
    const save = { ...write, groups: { [key]: '订单' } }
    const draft = { ...save, key: 'ACTION:5:order:fill', type: 'ACTION' as const }
    const all = moduleRule(custom, key, 'ALL', [save, draft])
    expect(isSelected(selection(all)(draft))).toBe(true)
    expect(isSelected(selection(all)(save))).toBe(false)
    expect(isSelected(selection({ ...all, include: [save.key] })(save))).toBe(false)
    expect(isSelected(selection(selectItems(all, [save, draft], true))(save))).toBe(false)
    const approved = selectItems(all, [save], true)
    expect(approved.writes).toEqual({ [save.key]: 'd'.repeat(64) })
    expect(selection(approved)(save)).toBe('按项选择')
    expect(selection(approved)({ ...save, versions: ['a'.repeat(64), ...save.versions!] })).toBe('版本变化')
    expect(selection(selectItems(approved, [save], false))(save)).toBe('已排除')
  })

  it('显式批量写入只为有效的当前契约逐项固定版本，保留已排除项、旧版本和其他范围', () => {
    const http = { ...write, key: 'HTTP_API:orders:save', type: 'HTTP_API' as const, approval: false }
    const workflow = { ...write, key: 'WORKFLOW:orders:post', type: 'WORKFLOW' as const }
    const draft = { ...write, key: 'ACTION:5:order:fill', type: 'ACTION' as const }
    const stale = { ...write, key: 'CAPABILITY:shop:changed' }
    const already = { ...write, key: 'CAPABILITY:shop:already' }
    const invalid = { ...write, key: 'CAPABILITY:shop:invalid', versions: ['invalid'] }
    const missing = { ...write, key: 'CAPABILITY:shop:missing', versions: [] }
    const before: BusinessScope = {
      ...custom, modules: { 'project-module:order': 'ALL' }, include: [read.key, stale.key, already.key],
      exclude: [write.key], writes: { [stale.key]: 'b'.repeat(64), [already.key]: 'd'.repeat(64) },
    }
    const matches = [read, write, draft, http, workflow, http, invalid, stale, already, missing]
    const plan = planWriteBatch(before, matches)!
    expect(plan).toMatchObject({ count: 2, approval: 1, direct: 1, excluded: 1, changed: 1, selected: 1, unavailable: 2 })
    expect(plan.next).toEqual({ ...before, include: [...before.include, http.key, workflow.key],
      writes: { ...before.writes, [http.key]: 'd'.repeat(64), [workflow.key]: 'd'.repeat(64) } })
    expect(planWriteBatch(plan.next!, matches)?.next).toBeNull()
    const inherited = moduleRule(plan.next!, 'project-module:order', 'READ', [{ ...http, readOnly: true }])
    expect(inherited.writes?.[http.key]).toBeUndefined()
    expect(inherited.writes?.[workflow.key]).toBe('d'.repeat(64))
    expect(isSelected(selection(inherited)(http))).toBe(false)
    expect(planWriteBatch({ ...before, mode: 'ALL' }, matches)).toBeNull()
    expect(planWriteBatch({ ...before, pins: {} }, matches)).toBeNull()
    expect(isSelected(selection({ ...plan.next!, mode: 'ALL' })(workflow))).toBe(false)
    expect(selection(selectItems(plan.next!, [write], true))(write)).toBe('按项选择')
    expect(planWriteBatch(before, [read, draft])).toBeNull()
    expect(planWriteBatch({ ...custom, include: Array.from({ length: 20000 }, (_, i) => 'CAPABILITY:shop:' + i) },
      [write])).toMatchObject({ overLimit: true, next: null })
  })

  it('固定范围不因模块新增或移动而扩大，空快照无权调用', () => {
    const source = { ...read, versions: ['d'.repeat(64)] }
    const frozen = { ...emptyScope('shop'), pins: { [read.key]: source.versions } }
    expect(selection(frozen)({ ...source, groups: {} })).toBe('已固定')
    expect(selection(frozen)(next)).toBe('未选')
    expect(selection(frozen)({ ...source, versions: ['e'.repeat(64)] })).toBe('版本变化')
    expect(isSelected(selection({ ...frozen, pins: {} })(source))).toBe(false)
  })

  it('全量边界按员工可用项、条数和目录字节计算，手动全量仍受预算限制', () => {
    const twelve = Array.from({ length: 12 }, () => read)
    expect(loadingPreview([...twelve, { ...write, bytes: null }], settings, 1200)).toEqual({ count: 12, text: '全量加载' })
    expect(loadingPreview([...twelve, write], settings, 16384).text).toBe('超过全量上限，按需检索')
    expect(loadingPreview(twelve, { ...settings, strategy: 'FULL' }, 1199).text).toBe('超出目录预算，按需检索')
    expect(loadingPreview([read], { ...settings, strategy: 'SEARCH' }, 1200).text).toBe('按需检索')
    expect(loadingPreview([{ ...read, bytes: null }], settings, 1200).text).toBe('不加载')
  })

  it('不尝试修复结构异常的旧范围', () => {
    const raw = JSON.stringify({ businessDiscovery: { scope: { ...custom, modules: { 'project-module:order': 'ANY' } } } })
    expect(discoveryConfig(raw)).toBeNull()
    expect(updateDiscovery(raw, 'scope', emptyScope('shop'))).toBe(raw)
  })
})
