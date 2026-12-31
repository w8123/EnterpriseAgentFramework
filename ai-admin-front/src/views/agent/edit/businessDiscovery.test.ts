import { describe, expect, it } from 'vitest'
import type { BusinessItem } from '@/api/agentBusinessCatalog'
import { discoveryConfig, emptyScope, entryEnabled, newBusinessDiscovery, selection, selectItems, updateDiscovery } from './businessDiscovery'

describe('业务能力检索配置', () => {
  it('无显式授权时不开页面，新建配置明确选择自动和混合检索', () => {
    expect(discoveryConfig('{}')?.settings).toMatchObject({ interfaces: true, pages: false, actions: false, strategy: 'SEARCH' })
    expect(newBusinessDiscovery).toMatchObject({ hybrid: true, pages: true, actions: true, limit: 8, strategy: 'AUTO' })
  })
  it('编辑单个开关、选择和清空模型时保留其他配置', () => {
    const before = { policy: { permissionRoles: { customer: ['sales'] } }, managedExecutor: { enabled: false } }
    const on = updateDiscovery(JSON.stringify(before), 'pages', true)
    const selected = updateDiscovery(on, 'embeddingModelInstanceId', 'embed-1')
    expect(discoveryConfig(selected)?.settings.embeddingModelInstanceId).toBe('embed-1')
    expect(JSON.parse(updateDiscovery(selected, 'embeddingModelInstanceId', '')))
      .toEqual({ ...before, businessDiscovery: { pages: true } })
    expect(updateDiscovery('{', 'pages', true)).toBe('{')
  })
  it('支持已接纳 HTTP_API 按接口分类参与模块规则与写入版本固定', () => {
    const hash = 'a'.repeat(64)
    const readApi: BusinessItem = {
      key: 'HTTP_API:http-api:orders:dev:GET:/api/orders',
      name: 'orders_get_api_orders',
      type: 'HTTP_API',
      title: 'GET /api/orders',
      readOnly: true,
      approval: false,
      groups: { 'project-module:orders': '订单履约' },
      versions: [hash],
    }
    const writeApi: BusinessItem = {
      ...readApi,
      key: 'HTTP_API:http-api:orders:dev:POST:/api/orders',
      name: 'orders_post_api_orders',
      title: 'POST /api/orders',
      readOnly: false,
      approval: true,
    }
    const settings = discoveryConfig('{}')!.settings
    expect(entryEnabled(readApi, settings)).toBe(true)
    const custom = { ...emptyScope('orders'), mode: 'CUSTOM' as const }
    const afterReadBatch = selectItems(custom, [readApi, writeApi], 'READ')
    expect(selection(afterReadBatch)(readApi)).toBe('按项选择')
    expect(selection(afterReadBatch)(writeApi)).toBe('未选')
    const afterSingleWrite = selectItems(afterReadBatch, [writeApi], true)
    expect(afterSingleWrite.writes?.[writeApi.key]).toBe(hash)
    expect(selection(afterSingleWrite)(writeApi)).toBe('按项选择')
  })
})
