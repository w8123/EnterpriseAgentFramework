import { describe, expect, it } from 'vitest'
import type { ModelInstance } from '@/types/model'
import { capabilityTags, featureDetail, instanceFeatures, modelLabel, suitableModels, speechFormats } from './modelCapabilities'

const instance = (patch: Partial<ModelInstance> = {}) => ({
  id: 'id', modelType: 'LLM', name: '模型', modelName: 'alias', capabilities: ['chat'], ...patch,
}) as ModelInstance

describe('统一的模型选择和能力展示', () => {
  it('区分目录和当前连接的验证，检索仍可按文本对话筛选', () => {
    const item = instance({ capabilities: ['tools','chat','stream','vision','reasoning','json'],
      capabilitySources: { vision: 'BUILTIN', tools: 'VERIFIED' }, capabilityTests: { 'tools-check': 'OK' } })
    expect(capabilityTags(item).map(i => i.label)).toEqual(['图片理解','工具调用','深度思考','流式输出','结构化输出'])
    expect(featureDetail(item,'vision')).toContain('厂商声明')
    expect(featureDetail(item,'tools')).toBe('当前实例已验证')
    expect(instanceFeatures(item)).toContain('chat')
    expect(capabilityTags(instance())[0].label).toBe('能力待识别')
  })
  it('Agent 与工作流排序优先已验证和厂商声明，保留未知，排除禁用和专用接口', () => {
    const unknown = instance()
    const tool = instance({ capabilities: ['chat','tools'] })
    const tested = instance({ ...tool, capabilityTests: { 'tools-check': 'OK' } })
    const disabled = instance({ ...tested, capabilitySources: { tools: 'DISABLED' } })
    const decision = instance({ capabilityMode: 'DECISION' })
    expect(suitableModels([unknown, disabled, tool, decision, tested], ['tools'])).toEqual([tested, tool, unknown])
    expect(suitableModels([decision, unknown], [])).toEqual([unknown])
    expect(featureDetail(disabled,'tools')).toContain('禁用')
    expect(instanceFeatures(disabled)).not.toContain('tools')
    expect(modelLabel(unknown,['vision'])).toContain('待验证')
  })
  it('失败需要复核，不声称不支持', () => {
    const item = instance({ capabilitySources: { vision: 'PROVIDER' }, capabilities: ['vision','chat'],
      capabilityTests: { 'vision-check': 'FAILED' } })
    expect(featureDetail(item,'vision')).toBe('厂商接口声明 · 验证失败，待复核')
    expect(suitableModels([item], ['vision'])).toEqual([item])
  })
  it('语音卡片和对比测试只显示实际支持的格式', () => {
    const generic = instance({ modelType: 'TTS' })
    const wav = instance({ modelType: 'TTS', speechOptions: {
      formats: ['wav'], adjustableSpeed: false, defaultVoice: 'Cherry',
    } })
    expect(capabilityTags(generic)[0].label).toBe('文字 → MP3、WAV')
    expect(capabilityTags(wav)[0].label).toBe('文字 → WAV')
    expect(speechFormats([generic, wav])).toEqual(['wav'])
  })
})
