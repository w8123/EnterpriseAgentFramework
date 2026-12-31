import { describe, expect, it } from 'vitest'
import { buildSdkAccessCapabilityModules } from './useSdkAccessCapabilityModules'

const baseChecks = {
  starter: false,
  identity: false,
  gateway: false,
  connection: false,
  frontend: false,
}

describe('buildSdkAccessCapabilityModules', () => {
  it('marks all 6 modules as available for an unregistered project and recommends backend SDK first', () => {
    const cards = buildSdkAccessCapabilityModules({
      projectCode: 'demohr',
      project: { id: 1, name: '智慧运营一体化管理平台', projectCode: 'demohr', projectKind: 'REGISTERED', baseUrl: 'http://localhost:8080', contextPath: '', status: 'created', apiCount: 0 },
      instances: [],
      projectSdkAccessState: 'unregistered',
      checkResult: null,
      taskDetail: null,
      aiDisplaySteps: [],
      aiReportAvailable: false,
      manualChecks: { ...baseChecks },
      resourceWorkspace: null,
      embedPolicies: [],
    })

    expect(cards).toHaveLength(6)
    expect(cards.filter(item => item.connected)).toHaveLength(0)
    const sdk = cards.find(item => item.key === 'backend-sdk')!
    expect(sdk.recommendedFirst).toBe(true)
    expect(sdk.prompt).toBe('帮我把当前项目接入 ReachAI')
  })

  it('partitions connected vs on-demand modules accurately from live instances, readiness, embed policies, and resources', () => {
    const cards = buildSdkAccessCapabilityModules({
      projectCode: 'demohr',
      project: { id: 1, name: '智慧运营一体化管理平台', projectCode: 'demohr', projectKind: 'REGISTERED', baseUrl: 'http://localhost:8080', contextPath: '', status: 'created', apiCount: 0 },
      instances: [
        {
          id: 10,
          projectId: 1,
          projectCode: 'demohr',
          instanceId: 'demohr-common-1',
          sdkVersion: '2.4.0',
          status: 'ONLINE',
          metadataJson: JSON.stringify({ sdkLanguage: 'java', serviceCode: 'demohr-common-service' }),
        },
      ],
      projectSdkAccessState: 'connected',
      checkResult: {
        projectId: 1,
        projectCode: 'demohr',
        overallStatus: 'PASS',
        readiness: [
          { key: 'CODE_READY', label: 'SDK 注册与配置', status: 'PASS', message: 'ok' },
          { key: 'RUNTIME_READY', label: '业务服务在线', status: 'PASS', message: 'ok' },
          { key: 'SDK_CALLBACK_READY', label: 'SDK 同步回调', status: 'PASS', message: 'ok' },
          { key: 'E2E_READY', label: '授权对话链路', status: 'PENDING', message: 'pending' },
        ],
        checks: [],
      },
      taskDetail: null,
      aiDisplaySteps: [],
      aiReportAvailable: false,
      manualChecks: { ...baseChecks },
      resourceWorkspace: {
        projectId: 1,
        projectName: '智慧运营一体化管理平台',
        projectCode: 'demohr',
        canManage: true,
        modules: [
          { moduleKey: 'hr', name: '人力资源', status: 'ACTIVE', revision: 1 },
          { moduleKey: 'quality', name: '质量管理', status: 'ACTIVE', revision: 1 },
        ],
        resources: [
          {
            subjectType: 'BUSINESS_METHOD',
            subjectId: 101,
            qualifiedName: 'demohr:hr.listEmployees',
            title: '查询员工列表',
            status: 'ACTIVE',
            primaryModuleKey: 'hr',
            referenceModuleKeys: [],
            revision: 1,
            manual: false,
            stage: 'OPEN',
          },
        ],
      },
      embedPolicies: [],
    })

    const connectedKeys = cards.filter(item => item.connected).map(item => item.key)
    const availableKeys = cards.filter(item => !item.connected).map(item => item.key)

    expect(connectedKeys).toEqual(['backend-sdk', 'gateway-callback', 'business-capabilities'])
    expect(availableKeys).toEqual(['business-identity', 'embed-chat', 'page-bridge'])

    const sdk = cards.find(item => item.key === 'backend-sdk')!
    expect(sdk.factSummary).toContain('1 个实例在线')
    expect(sdk.factSummary).toContain('SDK 2.4.0')
    expect(sdk.tags).toEqual(['demohr-common-service'])
    expect(sdk.prompt).toContain('service-code')

    const biz = cards.find(item => item.key === 'business-capabilities')!
    expect(biz.tags).toEqual(['人力资源', '质量管理'])
    expect(biz.factSummary).toContain('2 个业务模块')
    expect(biz.factSummary).toContain('1 项能力（1 项已开放）')

    for (const item of cards.filter(c => !c.connected)) {
      expect(item.prompt).toContain('demohr')
    }
  })
})
