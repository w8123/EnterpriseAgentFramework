import { beforeEach, expect, it, vi } from 'vitest'
import { getScanProjectOperationBlockers, triggerSdkCapabilityScan, triggerRescan } from './scanProject'

const get = vi.hoisted(() => vi.fn())
const post = vi.hoisted(() => vi.fn())
vi.mock('./request', () => ({ controlRequest: { get, post } }))
beforeEach(() => vi.clearAllMocks())

it.each(['DELETE', 'RESCAN'] as const)('sends the specific %s operation to the owning project', async operation => {
  const body = { blocked: false, tools: [], agents: [], assets: [] }
  get.mockResolvedValue({ data: body })
  expect(await getScanProjectOperationBlockers(7, operation)).toEqual({ data: body })
  expect(get).toHaveBeenCalledWith('/api/scan-projects/7/operation-blockers', { params: { operation } })
})

it('gives only the SDK full-inventory callback a bounded lease outside the 120s intake and 135s proxy budgets', async () => {
  await triggerSdkCapabilityScan(36)
  expect(post).toHaveBeenCalledWith('/api/scan-projects/36/sdk-sync/scan', undefined, { timeout: 150000 })
  post.mockClear()
  await triggerRescan(36)
  expect(post).toHaveBeenCalledWith('/api/scan-projects/36/rescan')
})
