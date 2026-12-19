import { it, expect, vi } from 'vitest'
import { createControlledPanel } from './document'
it('其他页面可独立挂载受控面板，更新前必须卸载', () => {
  const target = document.createElement('div')
  const handler = vi.fn()
  const p = createControlledPanel(
    target,
    [{ type: 'button', label: '继续', value: 'ok', action: 'no' }],
    handler,
  )
  expect(() => createControlledPanel(target, [], handler)).toThrow()
  target.querySelector('button')!.click()
  expect(handler).toHaveBeenCalledWith({ message: 'ok', values: {} })
  p.destroy()
  expect(target.innerHTML).toBe('')
  expect(() => createControlledPanel(target, [{ type: 'script' }], handler)).toThrow()
  const next = createControlledPanel(target, [], handler)
  p.destroy()
  expect(target.querySelector('.reach-panel')).toBeTruthy()
  next.destroy()
})
