import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import SkillDetail from './SkillDetail.vue'
import type { AgentSkillDetail } from '@/types/skill'

const pushMock = vi.fn()
const replaceMock = vi.fn()
const getAgentSkillMock = vi.fn()
const getAgentSkillFilePreviewMock = vi.fn()
const getAgentSkillReviewsMock = vi.fn()
const listAgentSkillAgentBindingsMock = vi.fn()
const updateAgentSkillMetadataMock = vi.fn()
const approveAndPublishAgentSkillMock = vi.fn()
const editAgentSkillVersionFileMock = vi.fn()
const downloadAgentSkillPackageMock = vi.fn()
const getScanProjectsMock = vi.fn()
const getBusinessMethodsMock = vi.fn()
const listHttpApisMock = vi.fn()

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { skillId: '11' }, query: {} }),
  useRouter: () => ({ push: pushMock, replace: replaceMock }),
}))

vi.mock('@/api/skill', async () => {
  const actual = await vi.importActual<typeof import('@/api/skill')>('@/api/skill')
  return {
    ...actual,
    getAgentSkill: (...args: unknown[]) => getAgentSkillMock(...args),
    getAgentSkillFilePreview: (...args: unknown[]) => getAgentSkillFilePreviewMock(...args),
    getAgentSkillReviews: (...args: unknown[]) => getAgentSkillReviewsMock(...args),
    listAgentSkillAgentBindings: (...args: unknown[]) => listAgentSkillAgentBindingsMock(...args),
    updateAgentSkillMetadata: (...args: unknown[]) => updateAgentSkillMetadataMock(...args),
    approveAndPublishAgentSkill: (...args: unknown[]) => approveAndPublishAgentSkillMock(...args),
    editAgentSkillVersionFile: (...args: unknown[]) => editAgentSkillVersionFileMock(...args),
    downloadAgentSkillPackage: (...args: unknown[]) => downloadAgentSkillPackageMock(...args),
  }
})

vi.mock('@/api/scanProject', () => ({
  getScanProjects: (...args: unknown[]) => getScanProjectsMock(...args),
}))

vi.mock('@/api/businessMethod', () => ({
  getBusinessMethods: (...args: unknown[]) => getBusinessMethodsMock(...args),
}))

vi.mock('@/api/httpApi', () => ({
  listHttpApis: (...args: unknown[]) => listHttpApisMock(...args),
}))

let wrapper: ReturnType<typeof mount> | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.clearAllMocks()
})

function buildSkillDetail(overrides?: Partial<AgentSkillDetail>): AgentSkillDetail {
  return {
    skill: {
      id: 11,
      publisher: 'erp-team',
      name: 'order-refund-sop',
      displayName: '订单退款操作指引',
      description: '先核对订单状态再发起退款',
      visibility: 'PROJECT',
      projectCode: 'erp',
      status: 'ACTIVE',
      defaultVersionId: 22,
      defaultVersion: '1.1.0',
      latestVersionId: 22,
      latestVersion: '1.1.0',
      latestVersionStatus: 'PUBLISHED',
      versionCount: 2,
    },
    versions: [
      {
        id: 22,
        skillId: 11,
        version: '1.1.0',
        status: 'PUBLISHED',
        sourceType: 'UPLOAD_ZIP',
        sourceSha256: 'a'.repeat(64),
        contentTreeSha256: 'b'.repeat(64),
        artifactSize: 4096,
        hasScripts: false,
        packageManifest: {
          files: [
            { path: 'SKILL.md', kind: 'DOC', size: 320, sha256: 'c'.repeat(64) },
          ],
        },
      },
      {
        id: 21,
        skillId: 11,
        version: '1.0.0',
        status: 'PUBLISHED',
        sourceType: 'UPLOAD_ZIP',
        sourceSha256: 'd'.repeat(64),
        contentTreeSha256: 'e'.repeat(64),
        artifactSize: 3800,
        hasScripts: false,
        packageManifest: {
          files: [
            { path: 'SKILL.md', kind: 'DOC', size: 280, sha256: 'f'.repeat(64) },
          ],
        },
      },
    ],
    actions: {
      canEdit: true,
      canAuthor: true,
      canReview: true,
      canPublish: true,
      canBind: true,
    },
    ...overrides,
  }
}

describe('SkillDetail', () => {
  it('renders SKILL.md prose, active Agent pinned bindings, top ZIP download button, and supports inline metadata edit', async () => {
    const detail = buildSkillDetail()
    getScanProjectsMock.mockResolvedValue({ data: [{ id: 1, name: 'ERP 系统', projectCode: 'erp' }] })
    getAgentSkillMock.mockResolvedValue({ data: detail })
    getAgentSkillFilePreviewMock.mockResolvedValue({
      data: {
        path: 'SKILL.md',
        kind: 'DOC',
        size: 320,
        previewable: true,
        truncated: false,
        content: '---\nname: order-refund-sop\ndescription: 退款指引\n---\n\n# 退款步骤\n\n1. 先查询订单状态',
      },
    })
    getAgentSkillReviewsMock.mockResolvedValue({ data: [] })
    listAgentSkillAgentBindingsMock.mockResolvedValue({
      data: [
        {
          agentId: 'agent-erp-1',
          agentName: '客服退款助手',
          projectCode: 'erp',
          skillId: 11,
          skillVersionId: 21,
          version: '1.0.0',
          activationMode: 'MODEL_SELECTED',
          enabled: true,
        },
      ],
    })
    updateAgentSkillMetadataMock.mockResolvedValue({
      data: { ...detail.skill, displayName: '订单退款标准指引', description: '已更新简介' },
    })
    downloadAgentSkillPackageMock.mockResolvedValue({
      data: new Blob(['PK'], { type: 'application/zip' }),
    })

    const createObjectUrlSpy = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:skill-zip')
    const revokeObjectUrlSpy = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})

    wrapper = mount(SkillDetail, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(wrapper.text()).toContain('订单退款操作指引')
    expect(wrapper.text()).toContain('退款步骤')
    expect(wrapper.text()).toContain('员工个人页与助手已开放下载')
    expect(wrapper.text()).toContain('客服退款助手')
    expect(wrapper.text()).toContain('去升至 v1.1.0')
    expect(wrapper.text()).not.toContain('给外部 AI 工具安装')

    const topDownloadBtn = wrapper.get('.skill-hero-actions').findAll('button').find(btn => btn.text().includes('下载 ZIP'))
    expect(topDownloadBtn).toBeTruthy()
    await topDownloadBtn!.trigger('click')
    await flushPromises()
    expect(downloadAgentSkillPackageMock).toHaveBeenCalledWith(11, 22)
    expect(createObjectUrlSpy).toHaveBeenCalledTimes(1)
    expect(revokeObjectUrlSpy).toHaveBeenCalledWith('blob:skill-zip')
    createObjectUrlSpy.mockRestore()
    revokeObjectUrlSpy.mockRestore()

    const editMetaBtn = wrapper.findAll('button').find(btn => btn.text().includes('编辑名称与简介'))
    await editMetaBtn!.trigger('click')
    const saveMetaBtn = wrapper.findAll('button').find(btn => btn.text().includes('保存修改'))
    await saveMetaBtn!.trigger('click')
    await flushPromises()

    expect(updateAgentSkillMetadataMock).toHaveBeenCalledWith(11, {
      displayName: '订单退款操作指引',
      description: '先核对订单状态再发起退款',
    })
    expect(wrapper.text()).toContain('订单退款标准指引')
  })

  it('supports one-click approve-and-publish on pending versions and project capability insertion', async () => {
    const pendingDetail = buildSkillDetail({
      skill: {
        ...buildSkillDetail().skill,
        defaultVersionId: null,
        defaultVersion: null,
        latestVersionId: 30,
        latestVersion: '1.2.0',
        latestVersionStatus: 'REVIEW_PENDING',
      },
      versions: [
        {
          id: 30,
          skillId: 11,
          version: '1.2.0',
          status: 'REVIEW_PENDING',
          sourceType: 'RUN_CAPTURE',
          sourceSha256: 'a'.repeat(64),
          contentTreeSha256: 'b'.repeat(64),
          artifactSize: 4096,
          hasScripts: false,
          packageManifest: {
            files: [{ path: 'SKILL.md', kind: 'DOC', size: 220, sha256: 'c'.repeat(64) }],
          },
        },
      ],
    })
    getScanProjectsMock.mockResolvedValue({ data: [{ id: 7, name: 'ERP 系统', projectCode: 'erp' }] })
    getAgentSkillMock.mockResolvedValue({ data: pendingDetail })
    getAgentSkillFilePreviewMock.mockResolvedValue({
      data: {
        path: 'SKILL.md',
        kind: 'DOC',
        size: 220,
        previewable: true,
        truncated: false,
        content: '# 初始说明',
      },
    })
    getAgentSkillReviewsMock.mockResolvedValue({ data: [] })
    listAgentSkillAgentBindingsMock.mockResolvedValue({ data: [] })
    approveAndPublishAgentSkillMock.mockResolvedValue({
      data: { ...pendingDetail.versions[0], status: 'PUBLISHED' },
    })
    getBusinessMethodsMock.mockResolvedValue({
      data: {
        records: [
          {
            assetType: 'BUSINESS_METHOD',
            assetId: 91,
            name: 'queryOrderStatus',
            title: '查询订单状态',
            description: '根据订单号查询状态',
            sideEffect: 'READ',
            parameters: [{ name: 'orderNo' }],
          },
        ],
      },
    })
    listHttpApisMock.mockResolvedValue({ data: { records: [] } })
    editAgentSkillVersionFileMock.mockResolvedValue({
      data: {
        created: true,
        skill: pendingDetail.skill,
        version: { ...pendingDetail.versions[0], id: 31, version: '1.2.1', status: 'PUBLISHED' },
      },
    })

    wrapper = mount(SkillDetail, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    const publishBtn = wrapper.findAll('button').find(btn => btn.text().includes('审核通过并发布'))
    expect(publishBtn).toBeTruthy()
    await publishBtn!.trigger('click')
    await flushPromises()
    expect(approveAndPublishAgentSkillMock).toHaveBeenCalledWith(11, 30, { setDefault: true })

    const authorBtn = wrapper.findAll('button').find(btn => btn.text().includes('在线编辑发新版'))
    await authorBtn!.trigger('click')
    const capBtn = wrapper.findAll('button').find(btn => btn.text().includes('插入本项目业务能力'))
    await capBtn!.trigger('click')
    await flushPromises()

    expect(getBusinessMethodsMock).toHaveBeenCalledWith({ projectId: 7, enabled: true, current: 1, size: 100 })
    const capItem = wrapper.find('.skill-cap-item')
    expect(capItem.text()).toContain('queryOrderStatus')
    await capItem.trigger('click')

    const savePublishBtn = wrapper.findAll('button').find(btn => btn.text().includes('保存并立即发布'))
    await savePublishBtn!.trigger('click')
    await flushPromises()

    expect(editAgentSkillVersionFileMock).toHaveBeenCalledWith(
      11,
      30,
      expect.objectContaining({
        path: 'SKILL.md',
        publishImmediately: true,
        content: expect.stringContaining('queryOrderStatus'),
      }),
    )
  })
})
