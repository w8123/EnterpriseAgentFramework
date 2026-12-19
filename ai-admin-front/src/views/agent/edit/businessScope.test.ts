import { describe, expect, it } from 'vitest'
import type { BusinessItem } from '@/api/agentBusinessCatalog'
import { discoveryConfig, emptyScope, entryEnabled, isSelected, loadingPreview, moduleRule, newBusinessDiscovery,
  selection, selectItems, updateDiscovery, type BusinessScope } from './businessDiscovery'

const read: BusinessItem = { type: 'CAPABILITY', name: 'find', key: 'CAPABILITY:shop:find', title: '查询',
  readOnly: true, approval: false, groups: { 'module:order': '订单', 'group:1': '客服' }, bytes: 100 }
const write: BusinessItem = { ...read, name: 'close', key: 'CAPABILITY:shop:close', title: '关闭', readOnly: false, approval: true }
const next = { ...read, key: 'CAPABILITY:shop:list' }
const rows = [read, write]
const custom: BusinessScope = { ...emptyScope('shop'), mode: 'CUSTOM' }
const settings = discoveryConfig(JSON.stringify({ businessDiscovery: newBusinessDiscovery }))!.settings

describe('Agent 能力管理', () => {
  it('旧版配置沿用按需检索，切换项目全部或停用入口时仍保留自定义选择', () => {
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

  it('模块跟随新增，固定只保存当前有效项，跨模块排除优先且可以重新勾选', () => {
    const all = moduleRule(custom, 'module:order', 'ALL', rows)
    const frozen = moduleRule(all, 'module:order', 'FIXED', rows)
    expect(selection(all)(next)).toBe('随模块')
    expect(selection(frozen)(next)).toBe('未选')
    expect(frozen.include).toEqual(rows.map(i => i.key))
    const selected = moduleRule(all, 'group:1', 'READ', rows)
    const except = selectItems(selected, [read], false)
    expect(selection(except)(read)).toBe('已排除')
    expect(selection(selectItems(except, [read], true))(read)).toBe('随模块')
    const onlyRead = selectItems(selected, rows, 'READ')
    expect(onlyRead.exclude).toEqual([write.key])
    expect(selection(onlyRead)(read)).toBe('随模块')
    expect(selection(moduleRule(custom, 'module:order', 'READ', rows))(write)).toBe('未选')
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
    const raw = JSON.stringify({ businessDiscovery: { scope: { ...custom, modules: { 'module:order': 'ANY' } } } })
    expect(discoveryConfig(raw)).toBeNull()
    expect(updateDiscovery(raw, 'scope', emptyScope('shop'))).toBe(raw)
  })
})
