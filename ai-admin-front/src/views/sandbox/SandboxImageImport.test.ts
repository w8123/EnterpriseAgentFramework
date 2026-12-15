import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { AxiosResponse } from 'axios'
import { controlRequest } from '@/api/request'
import SandboxImageImport from './components/SandboxImageImport.vue'

const config = { enabled: true, maxBytes: 1024, reason: '' }
const mountImport = () => mount(SandboxImageImport, {
  global: { stubs: { LiquidGlassButton: { template: '<button><slot /></button>' } } },
})

const response = <T>(data: T) => ({ data }) as AxiosResponse<T>
afterEach(() => { vi.restoreAllMocks() })

describe('offline sandbox image import', () => {
  it('explains when uploads are disabled and renders no file selector', async () => {
    vi.spyOn(controlRequest, 'get').mockResolvedValue(response({ ...config, enabled: false, reason: '未配置导入仓库' }))
    const view = mountImport()
    await flushPromises()
    expect(view.text()).toContain('未配置导入仓库')
    expect(view.find('input').exists()).toBe(false)
    view.unmount()
  })

  it('checks file type and size and only emits the registry digest after explicit upload', async () => {
    const image = 'registry.example.org:5443/team/docs@sha256:' + 'a'.repeat(64)
    vi.spyOn(controlRequest, 'get').mockResolvedValue(response(config))
    const send = vi.spyOn(controlRequest, 'post').mockResolvedValue(response({ image }))
    const view = mountImport()
    await flushPromises()
    const input = view.get('input')
    async function choose(file: File) {
      Object.defineProperty(input.element, 'files', { configurable: true, value: [file] })
      await input.trigger('change')
    }
    await choose(new File(['x'], 'image.zip'))
    expect(view.get('[role="alert"]').text()).toContain('.tar')
    await choose(new File([new Uint8Array(1025)], 'image.tar'))
    expect(view.get('[role="alert"]').text()).toContain('超过')
    const tar = new File(['fixture'], 'image.tar')
    await choose(tar)
    expect(send).not.toHaveBeenCalled()
    expect(view.emitted('imported')).toBeUndefined()
    await view.get('form').trigger('submit')
    await flushPromises()
    expect(send).toHaveBeenCalledWith('/api/sandbox/image-import', tar,
      expect.objectContaining({ headers: { 'Content-Type': 'application/octet-stream' } }))
    expect(view.emitted('imported')).toEqual([[image]])
    view.unmount()
  })
})
