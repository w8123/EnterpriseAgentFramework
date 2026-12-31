import { ref } from 'vue'
import { describe, expect, it } from 'vitest'
import type {
  AiOnboardingManifest,
  ScanProject,
} from '@/types/scanProject'
import { useSdkAccessWizardCsharpSnippets } from './useSdkAccessWizardCsharpSnippets'
import { useSdkAccessWizardGoSnippets } from './useSdkAccessWizardGoSnippets'
import { useSdkAccessWizardNodeSnippets } from './useSdkAccessWizardNodeSnippets'
import { useSdkAccessWizardPhpSnippets } from './useSdkAccessWizardPhpSnippets'
import { useSdkAccessWizardPythonSnippets } from './useSdkAccessWizardPythonSnippets'
import { useSdkAccessWizardSnippets } from './useSdkAccessWizardSnippets'

describe('useSdkAccessWizardSnippets', () => {
  it.each([['test-eu', 'test-eu'], [undefined, 'default']])('emits each host’s environment option for %s', (configured, expected) => {
    const project = ref<ScanProject | null>({ environment: configured } as ScanProject)
    const manifest = ref<AiOnboardingManifest | null>(null)
    const java = useSdkAccessWizardSnippets({
      projectCode: ref('demo-project'), project, aiOnboardingManifest: manifest,
      gatewayBaseUrl: ref('http://localhost:8080'), embedTokenPath: ref('/reachai/embed/token'),
    })
    expect(java.starterApplicationSnippet.value).toContain(`environment: "${expected}"`)
    expect(JSON.parse(useSdkAccessWizardCsharpSnippets(project, manifest).application.value).ReachAI.Environment).toBe(expected)
    expect(useSdkAccessWizardNodeSnippets(project, manifest).startup.value).toContain(`environment: "${expected}"`)
    expect(useSdkAccessWizardPythonSnippets(project, manifest).startup.value).toContain(`environment="${expected}"`)
    expect(useSdkAccessWizardGoSnippets(project, manifest).startup.value).toContain(`Environment: "${expected}"`)
    expect(useSdkAccessWizardPhpSnippets(project, manifest).startup.value).toContain(`'environment' => '${expected}'`)
  })

  it('keeps the SDK-owned page identity unchanged through the token broker', () => {
    const snippets = useSdkAccessWizardSnippets({
      projectCode: ref('demo-project'),
      project: ref({
        id: 27,
        projectCode: 'demo-project',
        name: 'Demo Project',
      } as ScanProject),
      aiOnboardingManifest: ref<AiOnboardingManifest | null>(null),
      gatewayBaseUrl: ref('http://localhost:8080'),
      embedTokenPath: ref('/reachai/embed/token'),
    })

    const snippet = snippets.frontendSnippet.value
    expect(snippets.gatewaySnippet.value)
      .toContain('Path=/api/reachai/embed/**')
    expect(snippets.gatewaySnippet.value)
      .toContain('Path=/reachai/embed/token')
    expect(snippets.gatewaySnippet.value)
      .toContain('/api/embed/$\\{segment}')
    expect(snippets.gatewaySnippet.value)
      .toContain('must bypass ordinary business')
    expect(snippets.gatewaySnippet.value)
      .toContain('/reachai/embed/token remains on the normal business login and CSRF chain')
    expect(snippet).toContain('apiBase: "http://localhost:8080"')
    expect(snippet).toContain("embedPathPrefix: '/api/reachai/embed'")
    expect(snippet)
      .toContain('fetch("http://localhost:8080/reachai/embed/token",')
    expect(snippet).toContain("method: 'POST'")
    expect(snippet).toContain("headers: { 'Content-Type': 'application/json' }")
    expect(snippet).toContain('body: JSON.stringify({')
    expect(snippet).toContain("credentials: 'include'")
    expect(snippet).toContain('const pageBridge = createEafPageBridge({ route })')
    expect(snippet).toContain('pageKey: tokenContext.pageKey')
    expect(snippet).toContain('pageAwareness: true')
    expect(snippet).not.toContain('<current-page-')
    expect(snippet).toContain('pageInstanceId: tokenContext.pageInstanceId')
    expect(snippet).toContain('route: tokenContext.route')
    expect(snippet).toContain('origin: tokenContext.origin')
    expect(snippet).not.toContain('crypto.randomUUID')
    expect(snippet).not.toContain('sessionStorage')
    expect(snippet).not.toContain('pageInstanceId: pageBridge.pageInstanceId')
  })

  it('does not duplicate the starter heartbeat default in business config', () => {
    const snippets = useSdkAccessWizardSnippets({
      projectCode: ref('demo-project'),
      project: ref<ScanProject | null>(null),
      aiOnboardingManifest: ref<AiOnboardingManifest | null>(null),
      gatewayBaseUrl: ref('http://localhost:8080'),
      embedTokenPath: ref('/reachai/embed/token'),
    })

    expect(snippets.starterApplicationSnippet.value)
      .not.toContain('heartbeat-interval-ms')
    expect(snippets.starterApplicationSnippet.value)
      .toContain('scan-mode: ANNOTATED_ONLY')
  })
})
