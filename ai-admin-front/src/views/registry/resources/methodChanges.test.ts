import { describe, expect, it } from 'vitest'
import type { CapabilityChangePage, PendingMethodChange } from '@/types/registry'
import { methodReviewQuery } from '@/views/capability/businessCapabilityRoutes'
import { methodChangeLabel, pendingMethodsFor } from './methodChanges'

const item: PendingMethodChange = { id: 6, name: 'find', qualifiedName: 'orders:find', changeType: 'CHANGED', fields: [], riskLevel: 'READ' }
const page: CapabilityChangePage = { records: [], pending: 1, automated: 0, total: 1, current: 1, size: 0 }

describe('业务方法生命周期提示', () => {
  it('请求待确认明细后拒绝缺失、数量不一致或跨项目的清单', () => {
    expect(() => pendingMethodsFor('orders', page)).toThrow()
    expect(pendingMethodsFor('orders', { ...page, pending: 0, pendingMethods: [] })).toEqual([])
    expect(() => pendingMethodsFor('orders', { ...page, pendingMethods: [] })).toThrow()
    expect(() => pendingMethodsFor('pay', { ...page, pendingMethods: [item] })).toThrow()
    expect(pendingMethodsFor('orders', { ...page, pendingMethods: [item] })).toEqual([item])
  })

  it('优先提醒读写风险，区分参数、返回值、说明和移除', () => {
    expect(methodChangeLabel({ ...item, fields: ['parameters', 'sideEffect'] })).toBe('读写行为变化')
    expect(methodChangeLabel({ ...item, fields: ['parameters'] })).toBe('参数变化')
    expect(methodChangeLabel({ ...item, fields: ['responseType'] })).toBe('返回结构变化')
    expect(methodChangeLabel({ ...item, fields: ['description'] })).toBe('说明变化')
    expect(methodChangeLabel({ ...item, changeType: 'DELETED' })).toBe('下线待确认')
  })

  it('改造记录和代码 Agent 只按项目内完整标识核对方法', () => {
    expect(methodReviewQuery('orders', 'orders:find')).toEqual({ tool: 'changes', changes: 'open', changeMethod: 'orders:find' })
    for (const reference of ['查询订单', 'other:find', 'orders: ', '', undefined]) {
      expect(methodReviewQuery('orders', reference)).toEqual({ tool: 'changes', changes: 'open', changeMethod: '' })
    }
  })
})
