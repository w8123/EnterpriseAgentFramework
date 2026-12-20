import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import type { SdkArtifact, SdkRelease } from '@/types/scanProject'
import SdkArtifactInstall from './SdkArtifactInstall.vue'

vi.mock('../composables/useSdkAccessWizardActions', () => ({ useSdkAccessWizardActions: () => ({ copyText: vi.fn() }) }))

const hash = 'a'.repeat(64)
const current: SdkRelease = {
  version: '1.2.0', runtime: 'Node.js 20+', dependencies: 'Express 4.18+', protocol: 1,
  notes: '增加回调支持', upgrade: '更新项目锁文件', requirements: { node: '>=20' }, sha256: { 'sdk.tgz': hash },
}
const previous = { ...current, version: '1.1.0', notes: '旧版说明' }

function artifact(props: Partial<SdkArtifact> = {}): SdkArtifact {
  return {
    language: 'node', type: 'npm', version: current.version, sourcePolicy: 'platform-artifact-download',
    repositoryUrls: [], coordinates: 'test', packageName: 'sdk', downloadUrl: '/sdk.tgz',
    installCommandTemplate: 'npm install sdk.tgz', integritySha256: hash, releases: [current, previous], ...props,
  }
}

const view = (artifacts: SdkArtifact[], language: 'node' | 'java' = 'node') => mount(SdkArtifactInstall, {
  props: { language, artifacts, packageUrl: '/toolkit.zip' },
  global: {
    stubs: {
      ElLink: { template: '<a><slot /></a>' },
      CodeSnippetBlock: { template: '<pre>{{ code }}</pre>', props: ['code'] },
      LiquidGlassNotice: { template: '<div role="alert" />' },
    },
  },
})

describe('SDK installation and release history', () => {
  it('keeps the download pinned while explaining compatibility and rollback', () => {
    const wrapper = view([artifact()])
    expect(wrapper.text()).toContain('Node.js 20+')
    expect(wrapper.get('.sdk-release > details').text()).toContain('更新项目锁文件')
    expect(wrapper.get('.sdk-release > details').text()).toContain('旧版说明')
    expect(wrapper.get('.sdk-requirements dd').text()).toBe('>=20')
    expect(wrapper.get('.sdk-release-history dd').text()).toBe(hash)
    expect(wrapper.get('a').attributes('href')).toBe('/sdk.tgz')
    expect(wrapper.findAll('a')).toHaveLength(1)
  })

  it('does not attach release notes to an unknown version or a legacy manifest', () => {
    for (const item of [artifact({ version: '0.5.0' }), artifact({ releases: undefined })]) {
      const wrapper = view([item])
      expect(wrapper.find('details').exists()).toBe(false)
      expect(wrapper.text()).toContain('npm install sdk.tgz')
    }
  })

  it('blocks installation when Java modules have different versions or the digest is absent', () => {
    const java = (artifactId: string, version: string) => artifact({
      artifactId, groupId: 'com.enterprise.ai', language: 'java', version,
      pomIntegritySha256: hash, pomDownloadUrl: '/sdk.pom',
    })
    const sdk = java('reachai-capability-sdk', current.version)
    const starter = java('reachai-spring-boot2-starter', previous.version)
    expect(view([sdk, starter], 'java').find('[role="alert"]').exists()).toBe(true)
    expect(view([sdk, { ...starter, version: current.version }], 'java').get('a').attributes('href')).toBe('/toolkit.zip')
    expect(view([artifact({ integritySha256: null })]).find('a').exists()).toBe(false)
  })
})
