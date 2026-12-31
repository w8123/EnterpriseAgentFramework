import { defineComponent, h } from 'vue'
import { mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import { useSandboxOptions } from './useSandboxOptions'

const api = vi.hoisted(() => ({
  options: vi.fn(),
  user: { permissions: ['*'], permissionGrants: [] as { permissionCode: string; scopeType: string; scopeValue: string }[] },
}))
vi.mock('@/api/sandbox', () => ({ getSandboxOptions: api.options }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: { value: api.user } }))

it('requires explicit global scope and server options for sandbox capabilities', async () => {
  let sandbox!: ReturnType<typeof useSandboxOptions>
  const mountSandbox = () => mount(defineComponent({
    setup() {
      sandbox = useSandboxOptions({ immediate: false })
      return () => h('div')
    },
  }))
  const flat = mountSandbox()
  expect(sandbox.isPlatformAdmin.value).toBe(false)
  expect(sandbox.canApprove.value).toBe(false)
  flat.unmount()
  api.user.permissionGrants.push({ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' })
  const global = mountSandbox()
  expect(sandbox.isPlatformAdmin.value).toBe(true)
  expect(sandbox.canApprove.value).toBe(false)
  api.options.mockResolvedValueOnce({ data: { canSelect: true, canApprove: false, canGenerate: true, environments: [] } })
  await sandbox.reload()
  expect(sandbox.canSelect.value).toBe(true)
  expect(sandbox.canApprove.value).toBe(false)
  expect(sandbox.canGenerate.value).toBe(true)
  api.options.mockResolvedValueOnce({ data: null })
  await sandbox.reload()
  expect(sandbox.errorMessage.value).toContain('沙箱')
  expect(sandbox.canSelect.value).toBe(false)
  expect(sandbox.canApprove.value).toBe(false)
  expect(sandbox.canGenerate.value).toBe(false)
  global.unmount()
})
