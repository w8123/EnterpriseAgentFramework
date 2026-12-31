import { describe, expect, it, vi } from 'vitest'
import { platformSessionId } from '@/auth/platformSession'
import { getWorkDetail, getWorkSummary, listPersonalWork, readWork,
  getBriefModels, getWorkBrief, generateWorkBrief, getReportSettings, saveReportSettings } from '@/api/personalWork'

const http = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn(), put: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: http }))
vi.mock('@/auth/platformSession', () => ({ platformSessionId: { value: 'me' } }))
vi.mock('@/api/employeePortal', () => ({ EMPLOYEE_PORTAL_TOKEN_KEY: 'employee' }))

describe('个人工作关联的业务会话', () => {
  it('摘要、列表、详情、已读都只提交当前账号有效连接的请求头，切换账号不复用', async () => {
    const key = 'reachai.my-workbench.sessions.v1'
    const token = 'e'.repeat(64)
    const profile = { projectCode: 'erp' }
    window.sessionStorage.setItem(key, JSON.stringify({ owner: 'me', connections: [
      { token, profile }, { token: 'expired', profile, expired: true },
    ] }))
    try {
      await getWorkSummary()
      await listPersonalWork({ tab: 'follow' })
      await getWorkDetail('task')
      await readWork([{ id: 'task', revision: 'v1' }])
      await getBriefModels()
      await getWorkBrief('week',true)
      await generateWorkBrief('today',false,'model')
      await getReportSettings()
      await saveReportSettings({ projects:[], version:0, quiet:true, mode:'daily', immediateExceptions:false })
      const calls = [...http.get.mock.calls, ...http.post.mock.calls, ...http.put.mock.calls]
      expect(calls).toHaveLength(9)
      for (const args of calls) {
        expect(args[args.length - 1].headers['X-ReachAI-Employee-Sessions']).toBe(token)
        expect(JSON.stringify(args.slice(0, -1))).not.toContain(token)
      }
      ;(platformSessionId as { value: string }).value = 'other'
      await getWorkSummary()
      const last = http.get.mock.calls[http.get.mock.calls.length - 1]
      expect(last[last.length - 1].headers['X-ReachAI-Employee-Sessions']).toBe('')
    } finally {
      window.sessionStorage.removeItem(key)
    }
  })
})
