import { describe, expect, it } from 'vitest'
import { discoveryConfig, newBusinessDiscovery, updateDiscovery } from './businessDiscovery'

describe('业务能力检索配置', () => {
  it('存量配置不自动打开页面，新建配置开启混合检索', () => {
    expect(discoveryConfig('{}')?.settings).toMatchObject({ interfaces: true, pages: false, actions: false })
    expect(newBusinessDiscovery).toMatchObject({ hybrid: true, pages: true, actions: true, limit: 8 })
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
})
