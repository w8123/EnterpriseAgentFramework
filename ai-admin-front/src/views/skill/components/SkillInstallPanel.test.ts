import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import SkillInstallPanel from './SkillInstallPanel.vue'
import type { AgentSkillSummary, AgentSkillVersion } from '@/types/skill'

const createLinkMock = vi.fn()

vi.mock('@/api/skill', async () => {
  const actual = await vi.importActual<typeof import('@/api/skill')>('@/api/skill')
  return {
    ...actual,
    createAgentSkillDownloadLink: (...args: unknown[]) => createLinkMock(...args),
  }
})

let wrapper: ReturnType<typeof mount> | undefined
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  createLinkMock.mockReset()
})

const publishedVersion: AgentSkillVersion = {
  id: 21,
  skillId: 11,
  version: '0.1.2',
  status: 'PUBLISHED',
  sourceType: 'BUILTIN',
  sourceSha256: 'a'.repeat(64),
  contentTreeSha256: 'b'.repeat(64),
  artifactSize: 12000,
  hasScripts: false,
}

describe('SkillInstallPanel', () => {
  it('shows immediate public install prompt, supports switching tools and version modes', async () => {
    const publicSkill: AgentSkillSummary = {
      id: 11,
      publisher: 'reachai',
      name: 'reachai-capability-retrofit',
      displayName: '业务能力改造指南',
      description: '帮 AI 工具接入更多业务能力',
      visibility: 'PUBLIC',
      status: 'ACTIVE',
      versionCount: 2,
      defaultVersion: '0.1.2',
      latestVersion: '0.1.2',
    }
    wrapper = mount(SkillInstallPanel, {
      props: { skill: publicSkill, version: publishedVersion, compact: true },
      global: { plugins: [ElementPlus] },
    })

    expect(wrapper.text()).toContain('/api/skills/public/reachai/reachai-capability-retrofit/latest.zip')
    expect(wrapper.text()).toContain('~/.claude/skills/reachai-capability-retrofit')

    const codexBtn = wrapper.findAll('button').find(btn => btn.text() === 'Codex')
    await codexBtn!.trigger('click')
    expect(wrapper.text()).toContain('~/.codex/skills/reachai-capability-retrofit')

    const pinnedButton = wrapper.findAll('button').find(btn => btn.text().includes('锁定 v0.1.2'))
    await pinnedButton!.trigger('click')
    expect(wrapper.text()).toContain('/api/skills/public/reachai/reachai-capability-retrofit/versions/0.1.2.zip')
  })

  it('generates temporary signed link for non-public skills and clears it when switching versions', async () => {
    const projectSkill: AgentSkillSummary = {
      id: 15,
      publisher: 'community',
      name: 'erp-inventory',
      displayName: 'ERP 库存查询',
      description: '项目内部库存查询做法',
      visibility: 'PROJECT',
      projectCode: 'erp',
      status: 'ACTIVE',
      versionCount: 2,
    }
    createLinkMock.mockResolvedValue({
      data: {
        url: 'https://console.example.com/api/skills/downloads/signed.token/erp-inventory-0.1.2.zip',
        version: '0.1.2',
        publicLink: false,
        expiresAt: '2026-12-09T14:00:00',
        ttlSeconds: 86400,
      },
    })

    wrapper = mount(SkillInstallPanel, {
      props: { skill: projectSkill, version: publishedVersion, compact: true },
      global: { plugins: [ElementPlus] },
    })

    expect(wrapper.text()).toContain('生成限时链接')
    expect(wrapper.text()).not.toContain('signed.token')

    const generateButton = wrapper.findAll('button').find(btn => btn.text().includes('生成限时链接'))
    await generateButton!.trigger('click')
    await flushPromises()

    expect(createLinkMock).toHaveBeenCalledWith(15, 21, { ttlSeconds: 86400 })
    expect(wrapper.text()).toContain('https://console.example.com/api/skills/downloads/signed.token/erp-inventory-0.1.2.zip')

    await wrapper.setProps({
      version: { ...publishedVersion, id: 22, version: '0.1.3' },
    })
    expect(wrapper.text()).not.toContain('signed.token')
  })

  it('blocks install links for unpublished versions and exposes unpublished-actions slot', () => {
    const skill: AgentSkillSummary = {
      id: 15,
      publisher: 'community',
      name: 'draft-skill',
      displayName: '草稿技能',
      visibility: 'PUBLIC',
      status: 'ACTIVE',
      versionCount: 1,
    }
    wrapper = mount(SkillInstallPanel, {
      props: { skill, version: { ...publishedVersion, status: 'REVIEW_PENDING' } },
      slots: { 'unpublished-actions': '<button class="slot-pub-btn">审核通过并发布</button>' },
      global: { plugins: [ElementPlus] },
    })
    expect(wrapper.text()).toContain('该版本尚未发布')
    expect(wrapper.text()).toContain('审核通过并发布')
    expect(wrapper.text()).not.toContain('/api/skills/public/')
  })
})
