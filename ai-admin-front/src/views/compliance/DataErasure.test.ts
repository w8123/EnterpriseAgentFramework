import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { platformSessionId } from '@/auth/platformSession'
import type { Ref } from 'vue'
import DataErasure from './DataErasure.vue'

const api = vi.hoisted(() => ({
  getMemoryErasureRequest: vi.fn(),
  listMemoryErasureRequests: vi.fn(),
  attestMemoryErasureDomain: vi.fn(),
  retryMemoryErasureRequest: vi.fn(),
}))
vi.mock('@/api/compliance', () => api)
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('one'), platformSessionUser: ref({ permissions: ['*'] }) }
})

function ticket(requestId: string) {
  return {
    requestId, referenceId: 'ticket-' + requestId, tenantId: 'tenant', runtimeUserHash: 'hash-' + requestId,
    automatedCompletedAt: '2026-12-01', status: 'ACTION_REQUIRED',
    domains: [{ domainCode: 'BUSINESS_INDEX', status: 'WAITING_EVIDENCE', executionMode: 'MANUAL_EVIDENCE' }],
  }
}
type Ticket = ReturnType<typeof ticket>
const a = ticket('A')
const b = ticket('B')

async function setup() {
  api.listMemoryErasureRequests.mockResolvedValue({ data: [a, b] })
  api.getMemoryErasureRequest.mockResolvedValue({ data: b })
  const wrapper = shallowMount(DataErasure, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  return { wrapper, vm: wrapper.vm as unknown as {
    currentRequest: Ticket
    evidenceForm: { evidenceReference: string }
    evidenceVisible: boolean
    refreshCurrent(): Promise<void>
    retryRequest(): Promise<void>
    selectRecent(item: Ticket): void
    openEvidence(domain: Ticket['domains'][number]): void
    submitEvidence(): Promise<void>
  } }
}

describe('erasure ticket selection', () => {
  afterEach(() => { vi.restoreAllMocks(); vi.clearAllMocks() })

  it('ignores a late A refresh while recording evidence for B', async () => {
    const { wrapper, vm } = await setup()
    let finish!: (value: unknown) => void
    api.getMemoryErasureRequest.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const stale = vm.refreshCurrent()
    vm.selectRecent(b)
    await flushPromises()
    vm.openEvidence(vm.currentRequest.domains[0])
    vm.evidenceForm.evidenceReference = 'evidence-B'
    finish({ data: a })
    await stale
    expect(vm.currentRequest.requestId).toBe('B')
    api.attestMemoryErasureDomain.mockResolvedValue({ data: b })
    await vm.submitEvidence()
    expect(api.attestMemoryErasureDomain).toHaveBeenCalledWith('B', 'BUSINESS_INDEX', {
      evidenceReference: 'evidence-B', resultCode: 'ERASED',
    })
    wrapper.unmount()
  })

  it('invalidates an open evidence draft on a ticket or session change', async () => {
    const { wrapper, vm } = await setup()
    vm.openEvidence(vm.currentRequest.domains[0])
    vm.evidenceForm.evidenceReference = 'evidence-A'
    vm.selectRecent(b)
    await vm.submitEvidence()
    await flushPromises()
    vm.openEvidence(vm.currentRequest.domains[0])
    expect(vm.evidenceVisible).toBe(true)
    vm.evidenceForm.evidenceReference = 'evidence-B'
    api.listMemoryErasureRequests.mockResolvedValue({ data: [] })
    const session = platformSessionId as Ref<string>
    session.value = 'two'
    await vm.submitEvidence()
    expect(vm.currentRequest).toBeNull()
    expect(api.attestMemoryErasureDomain).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('cancels a pending retry if the selected request changes before confirmation', async () => {
    const { wrapper, vm } = await setup()
    vm.currentRequest = { ...a, status: 'FAILED' }
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    const pending = vm.retryRequest()
    vm.selectRecent(b)
    await pending
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('ticket-A'), expect.anything(), expect.anything())
    expect(api.retryMemoryErasureRequest).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
