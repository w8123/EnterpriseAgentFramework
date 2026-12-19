import { defineComponent, h, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import {
  detectImClient,
  imClientLabel,
  isMobileAllowedConsolePath,
  isMobileUserAgent,
  provideMobileShell,
  resolveMobileNavItems,
  useMobileShell,
} from './mobileShell'

describe('mobileShell', () => {
  it('detects WeCom and Feishu user agents and distinguishes mobile vs PC clients', () => {
    const wecomIphone =
      'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 wxwork/4.1.20 MicroMessenger/7.0.1'
    const wecomWindows =
      'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 Chrome/116.0.5845.97 Safari/537.36 wxwork/4.1.20'
    const feishuAndroid =
      'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36 Lark/7.12.0 Feishu/7.12.0'
    const desktopChrome =
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/128.0.0.0 Safari/537.36'

    expect(detectImClient(wecomIphone)).toBe('wecom')
    expect(imClientLabel(detectImClient(wecomIphone))).toBe('企业微信')
    expect(isMobileUserAgent(wecomIphone)).toBe(true)

    expect(detectImClient(wecomWindows)).toBe('wecom')
    expect(isMobileUserAgent(wecomWindows)).toBe(false)

    expect(detectImClient(feishuAndroid)).toBe('feishu')
    expect(imClientLabel(detectImClient(feishuAndroid))).toBe('飞书')
    expect(isMobileUserAgent(feishuAndroid)).toBe(true)

    expect(detectImClient(desktopChrome)).toBeNull()
    expect(isMobileUserAgent(desktopChrome)).toBe(false)
  })

  it('allows user and manager mobile paths while blocking developer authoring paths', () => {
    expect(isMobileAllowedConsolePath('/me')).toBe(true)
    expect(isMobileAllowedConsolePath('/me/ai-approvals?tab=workflows')).toBe(true)
    expect(isMobileAllowedConsolePath('/me/documents')).toBe(true)
    expect(isMobileAllowedConsolePath('/me/memories')).toBe(true)
    expect(isMobileAllowedConsolePath('/dashboard')).toBe(true)
    expect(isMobileAllowedConsolePath('/usage')).toBe(true)
    expect(isMobileAllowedConsolePath('/workflows/wf-123/app')).toBe(true)

    expect(isMobileAllowedConsolePath('/workflows')).toBe(false)
    expect(isMobileAllowedConsolePath('/workflows/studio/wf-123')).toBe(false)
    expect(isMobileAllowedConsolePath('/business-capabilities')).toBe(false)
    expect(isMobileAllowedConsolePath('/registry/projects')).toBe(false)
    expect(isMobileAllowedConsolePath('/agent/ag-1/edit')).toBe(false)
    expect(isMobileAllowedConsolePath('/settings/auth-providers')).toBe(false)
  })

  it('resolves manager vs regular user bottom tabs', () => {
    const userTabs = resolveMobileNavItems([], [])
    expect(userTabs.map((item) => item.path)).toEqual(['/me', '/me/ai-approvals', '/me/memories'])

    const managerTabs = resolveMobileNavItems(['MANAGER'], ['runops:read'])
    expect(managerTabs.map((item) => item.path)).toEqual([
      '/me',
      '/me/ai-approvals',
      '/usage',
      '/dashboard',
      '/me/memories',
    ])
  })

  it('defaults useMobileShell to false on desktop and tracks provided mobile shell state', async () => {
    const Probe = defineComponent({
      setup() {
        const isMobile = useMobileShell()
        return () => h('span', { 'data-mobile': String(isMobile.value) })
      },
    })
    const standalone = mount(Probe)
    expect(standalone.attributes('data-mobile')).toBe('false')

    const mobileFlag = ref(true)
    const Host = defineComponent({
      setup() {
        provideMobileShell(mobileFlag)
        return () => h(Probe)
      },
    })
    const hosted = mount(Host)
    expect(hosted.find('span').attributes('data-mobile')).toBe('true')
    mobileFlag.value = false
    await hosted.vm.$nextTick()
    expect(hosted.find('span').attributes('data-mobile')).toBe('false')
  })
})
