import { beforeEach, describe, expect, it, vi } from 'vitest'
import { controlRequest } from './request'
import {
  deleteSandboxEnvironment,
  getSandboxOverview,
  runSandboxCheck,
  saveSandboxEnvironment,
  updateSandboxPolicy,
} from './sandbox'

describe('sandbox API client contract', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
  })

  it('calls GET /api/sandbox/overview with local error feedback', async () => {
    const getSpy = vi.spyOn(controlRequest, 'get').mockResolvedValue({ data: {} } as any)
    const controller = new AbortController()
    await getSandboxOverview(controller.signal)
    expect(getSpy).toHaveBeenCalledWith('/api/sandbox/overview', {
      signal: controller.signal,
      errorFeedback: 'local',
    })
  })

  it('calls POST /api/sandbox/check with empty object body', async () => {
    const postSpy = vi.spyOn(controlRequest, 'post').mockResolvedValue({ data: {} } as any)
    await runSandboxCheck()
    expect(postSpy).toHaveBeenCalledWith('/api/sandbox/check', {}, { errorFeedback: 'local' })
  })

  it('calls PUT /api/sandbox/policy with { revision, policy }', async () => {
    const putSpy = vi.spyOn(controlRequest, 'put').mockResolvedValue({ data: {} } as any)
    const payload = {
      revision: 3,
      policy: { limit: 2, queue: true, wait: 60, calls: 6 },
    }
    await updateSandboxPolicy(payload)
    expect(putSpy).toHaveBeenCalledWith('/api/sandbox/policy', payload, { errorFeedback: 'local' })
  })

  it('calls POST /api/sandbox/environments with { revision, environment } (empty id on create)', async () => {
    const postSpy = vi.spyOn(controlRequest, 'post').mockResolvedValue({ data: {} } as any)
    const payload = {
      revision: 4,
      environment: {
        id: '',
        name: '报表环境',
        worker: 'default',
        version: 1,
        max: 4,
        timeout: 30,
        out: 256,
        lang: ['python'],
        skills: ['finance/monthly-report'],
        required: ['openpyxl'],
      },
    }
    await saveSandboxEnvironment(payload)
    expect(postSpy).toHaveBeenCalledWith('/api/sandbox/environments', payload, {
      errorFeedback: 'local',
    })
  })

  it('calls DELETE /api/sandbox/environments/:id with revision query parameter', async () => {
    const deleteSpy = vi.spyOn(controlRequest, 'delete').mockResolvedValue({ data: {} } as any)
    await deleteSandboxEnvironment('env-8c0c454a', 9)
    expect(deleteSpy).toHaveBeenCalledWith('/api/sandbox/environments/env-8c0c454a', {
      params: { revision: 9 },
      errorFeedback: 'local',
    })
  })
})
