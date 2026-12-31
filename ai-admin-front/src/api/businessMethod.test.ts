import { beforeEach, describe, expect, it, vi } from 'vitest'
import { businessMethodFixture } from '@/test/fixtures/businessMethod'
const request = vi.hoisted(() => ({ get: vi.fn() }))
vi.mock('./request', () => ({ controlRequest: request }))
import { getBusinessMethods, listAllBusinessMethods } from './businessMethod'
import { listHttpApis } from './httpApi'

beforeEach(() => vi.resetAllMocks())
describe('business-method owner pagination', () => {
  it.each([{ groupId: 3 }, { ungrouped: false }])('rejects retired filters before listing %j', filter => {
    const params = { projectId: 7, current: 1, size: 20, ...filter }
    expect(() => getBusinessMethods(params)).toThrow('分类筛选')
    expect(() => listHttpApis(params)).toThrow('分类筛选')
    expect(request.get).not.toHaveBeenCalled()
  })
  const firstPage = { size: 100, pages: 2, current: 1, total: 101,
    records: Array.from({ length: 100 }, (_, i) => businessMethodFixture({ assetId: 701 + i, name: 'orders_' + i })) }
  it('loads all project pages and keeps accepted source identities', async () => {
    request.get.mockResolvedValueOnce({ data: firstPage })
      .mockResolvedValueOnce({ data: { ...firstPage, current: 2, records: [businessMethodFixture({ assetId: 801, name: 'orders_other' })] } })
    expect((await listAllBusinessMethods(7)).map(method => method.assetId)).toEqual(Array.from({ length: 101 }, (_, i) => 701 + i))
    expect(request.get).toHaveBeenLastCalledWith('/api/business-methods', { params: { projectId: 7, enabled: true, current: 2, size: 100 }, errorFeedback: 'local' })
  })
  it('requires an explicit project before sending a request', async () => {
    await expect(listAllBusinessMethods(0)).rejects.toThrow('关联')
    expect(request.get).not.toHaveBeenCalled()
  })
  it('rejects a mixed catalog instead of presenting a partial list as complete', async () => {
    const active = businessMethodFixture()
    const removed = businessMethodFixture({ assetId: 702, status: 'REMOVED', name: 'orders_old' })
    request.get.mockResolvedValueOnce({ data: { records: [active, removed], size: 100, pages: 1, current: 1, total: 2 } })
    await expect(listAllBusinessMethods(7)).rejects.toThrow('业务方法目录')
  })
  it.each([
    { records: [{ name: 'projection', assetType: 'BUSINESS_METHOD', projectId: 7, parameters: [] }], pages: 1, current: 1, total: 1 },
    { records: [businessMethodFixture({ enabled: false })], pages: 1, current: 1, total: 1 },
    { records: [], pages: null, current: 1, total: 0 },
    { records: [], pages: 0, current: 1, total: null },
    { records: [businessMethodFixture({ projectId: 8 })], pages: 1, current: 1, total: 1 },
    { records: [businessMethodFixture()], pages: 1, current: 1, total: 2 },
    { records: [], pages: 'unknown', current: 1, total: 0 },
  ])('rejects an unproven or incomplete catalog: %j', async (data) => {
    request.get.mockResolvedValueOnce({ data: { size: 100, ...data } })
    await expect(listAllBusinessMethods(7)).rejects.toThrow()
  })
  it('does not return partial pages when a later request fails', async () => {
    request.get.mockResolvedValueOnce({ data: firstPage })
      .mockRejectedValueOnce(new Error('owner unavailable'))
    await expect(listAllBusinessMethods(7)).rejects.toThrow('owner unavailable')
  })

})
