import { describe, expect, it } from 'vitest'
import { evaluateSandboxSelection, parseSkillSandboxContract, parseSandboxTaskOrigin } from '@/utils/sandboxConsumer'
import type { SandboxOptionEnvironment } from '@/types/sandbox'

function env(id: string, overrides: Partial<SandboxOptionEnvironment> = {}): SandboxOptionEnvironment {
  return { id, name: id, version: 1, ready: true, lang: ['python'], components: ['python'], skills: [], ...overrides }
}
const options = (...environments: SandboxOptionEnvironment[]) =>
  ({ environments, canApprove: false, canSelect: false, canGenerate: false })

describe('沙箱消费方的环境判断', () => {
  it('绑定环境未就绪时不绕过绑定', () => {
    const result = evaluateSandboxSelection({
      options: options(env('default'), env('bound', { skills: ['team/test'], ready: false })),
      skillIdentities: ['team/test'],
    })
    expect(result.blocking).toBe(true)
    expect(result.matchedEnv?.id).toBe('bound')
  })
  it('默认环境缺组件时只回退到共享环境', () => {
    const result = evaluateSandboxSelection({
      options: options(env('default'), env('other', { skills: ['org/finance'], components: ['ffmpeg'] }),
        env('shared', { components: ['ffmpeg'] })),
      requiredComponents: ['ffmpeg'],
    })
    expect(result.matchedEnv?.id).toBe('shared')
    expect(evaluateSandboxSelection({ options: options(env('other', { skills: ['org/finance'] })) }).blocking).toBe(true)
  })
  it('节点未报告动态代码隔离能力时阻止启用', () => {
    expect(evaluateSandboxSelection({ options: options(env('default')), requiresDynamicCode: true }).blocking).toBe(true)
  })
  it('按包内声明解析入口和依赖', () => {
    const manifest = { sandbox: { required: ['ocr'], entrypoints: [{ path: 'scripts/run.py', inputs: { page: 'file' } }] } }
    const info = parseSkillSandboxContract({ hasScripts: true, packageManifest: manifest })
    expect(info.required).toContain('ocr')
    expect(info.scriptOptions[0]?.inputs.page).toBe('file')
    expect(parseSandboxTaskOrigin({ name: 'acme/ocr', source: 'skill' }).skillName).toBe('ocr')
  })
})
