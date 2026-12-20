import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import SystemCheckPanel from './SystemCheckPanel.vue'
import { getSystemCheck } from './gettingStarted'

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/components/common/liquid-glass', () => ({
  LiquidGlassCard: defineComponent({ template: '<section><slot /></section>' }),
  LiquidGlassButton: defineComponent({ template: '<button><slot /></button>' }),
}))
vi.mock('./gettingStarted', () => ({
  SYSTEM_CHECK_GROUPS: [{ key: 'services', title: '服务' }],
  getSystemCheck: vi.fn(),
}))

describe('数据库体检', () => {
  it('在正常服务组内显示安装记录，刷新后区分待升级版本和旧数据', async () => {
    const database = {
      currentVersion: '20261219.01', targetVersion: '20261219.01', pending: [],
      history: [{ version: '20261219.01', kind: 'BASELINE', appliedAt: '2026-12-19 08:00:00' }],
    }
    const item = { key: 'database', title: '数据库', group: 'services', status: 'OK', detail: '达梦 DM 8.1 · 已连接', database }
    const result = (record: object) => ({ data: { items: [record], summary: { OK: 1 } } }) as unknown as Awaited<ReturnType<typeof getSystemCheck>>
    vi.mocked(getSystemCheck).mockResolvedValueOnce(result(item)).mockResolvedValueOnce(result({
      ...item, status: 'WARN', database: { ...database, targetVersion: '20261220.01', pending: ['20261220.01'] },
    })).mockRejectedValueOnce(new Error('服务不可用'))
    const wrapper = mount(SystemCheckPanel, { global: { stubs: { 'el-icon': true } } })
    await flushPromises()
    await wrapper.get('[data-testid="system-check-group-services"]').trigger('click')
    expect(wrapper.text()).toContain('达梦 DM 8.1')
    expect(wrapper.text()).toContain('结构版本 20261219.01')
    expect(wrapper.text()).not.toContain('程序要求')
    expect(wrapper.get('details').text()).toContain('新库安装')
    expect(wrapper.get('time').text()).toContain('08:00:00')
    await wrapper.get('[data-testid="system-check-refresh"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('程序要求 20261220.01')
    expect(wrapper.text()).toContain('待处理 20261220.01')
    await wrapper.get('[data-testid="system-check-refresh"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('上次检查结果')
    wrapper.unmount()
  })
})
