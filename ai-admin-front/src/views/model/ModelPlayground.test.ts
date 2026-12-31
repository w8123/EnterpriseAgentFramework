import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ModelPlayground from './ModelPlayground.vue'
import { audioTypes, imageTypes, readSample } from './playground'

const api = vi.hoisted(() => ({
  query: {} as Record<string, string>,
  getModelInstances: vi.fn(), modelChat: vi.fn(), probe: vi.fn(), start: vi.fn(), alert: vi.fn(),
}))
vi.mock('@/api/model', () => api)
vi.mock('@/api/request', () => ({ modelRequest: { post: api.probe } }))
vi.mock('vue-router', () => ({ useRoute: () => api }))
vi.mock('element-plus', () => ({ ElMessage: { error: api.alert }, ElMessageBox: { confirm: vi.fn() } }))
vi.mock('./useModelStream', async () => {
  const { ref } = await import('vue')
  return { useModelStream: () => ({ state: ref({}), isStreaming: ref(false), stop: vi.fn(), start: api.start }) }
})

const rows = [
  { id: 'a', name: '客服', modelName: 'qwen-plus', modelType: 'LLM', status: 'ACTIVE', providerAccountName: '生产账号' },
  { id: 'b', name: '翻译', modelName: 'qwen-max', modelType: 'LLM', status: 'ACTIVE', providerAccountName: '研发账号',
    capabilitySources: { tools: 'DISABLED', stream: 'DISABLED' } },
  { id: 'c', name: '已停用', modelType: 'LLM', status: 'DISABLED' },
  { id: 'd', name: '文档', modelType: 'EMBEDDING', status: 'ACTIVE' },
  { id: 'e', name: '排序', modelType: 'RERANKER', status: 'ACTIVE' },
  { id: 'f', name: '决策', modelType: 'LLM', status: 'ACTIVE', capabilityMode: 'DECISION' },
  { id: 'g', name: '合成', modelType: 'TTS', status: 'ACTIVE', speechOptions: { formats: ['wav'], adjustableSpeed: false } },
]
enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.resetAllMocks()
  api.getModelInstances.mockResolvedValue({ data: rows })
  api.probe.mockResolvedValue({ data: { content: '测试通过' } })
  api.modelChat.mockResolvedValue({ data: { content: '翻译结果' } })
  api.start.mockImplementation(async (_, callbacks) => callbacks.onTerminal({
    content: '你好！', terminal: 'completed', toolCalls: [], usage: { promptTokens: 6, completionTokens: 3, totalTokens: 9 },
  }))
})
const drawer = { props: ['modelValue'], template: '<aside v-if="modelValue"><slot /><slot name="footer" /></aside>' }
async function openPage(query: Record<string, string> = {}) {
  api.query = query
  const page = mount(ModelPlayground, { global: { stubs: {
    PageHeader: { template: '<header><slot name="actions" /></header>' },
    LiquidGlassCard: { template: '<section><slot /></section>' },
    LiquidGlassEmptyState: { props: ['title'], template: '<div>{{ title }}<slot /></div>' },
    LiquidGlassNotice: { props: ['title'], template: '<div role="alert">{{ title }}</div>' },
    LiquidGlassNav: { template: '<nav><slot /></nav>' },
    LiquidGlassButton: { props: ['icon', 'loading'], template: '<button><slot /></button>' },
    LiquidGlassInput: { props: ['modelValue', 'prefixIcon'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
    LiquidGlassSelect: { props: ['modelValue'], emits: ['change'], template: '<select :value="modelValue" @change="$emit(\'change\', $event.target.value)"><slot /></select>' },
    ElOption: { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
    ElInput: { props: ['modelValue', 'autosize'], template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />', methods: { focus: vi.fn() } },
    ElSkeleton: true, ElIcon: true, ElSwitch: true, ElForm: true, ElFormItem: true, ElInputNumber: true,
    ElRadioGroup: true, ElRadioButton: true, AppDrawer: drawer, AppDialog: drawer, ModelProviderIcon: true,
  } } })
  await flushPromises()
  const button = (name: string) => page.findAll('button').find(node => node.text() === name)!
  const click = async (name: string) => { await button(name).trigger('click'); await flushPromises() }
  const choose = async (name: string) => {
    await page.findAll('.choice').find(node => node.text().includes(name))!.trigger('click')
  }
  return { page, button, click, choose }
}

describe('模型调试台', () => {
  it('从模型中心保留所选实例，切换模式保留各自草稿，不可流式的模型使用普通对话', async () => {
    const { page, click } = await openPage({ instance: 'b', mode: 'probe' })
    expect(page.get('.lab .target').text()).toContain('翻译')
    await page.get('.lab textarea').setValue('对比用例')
    await click('对话调试')
    expect(page.get('.chat .target').text()).toContain('翻译')
    await page.get('.composer textarea').setValue('你好')
    await click('模型对比')
    expect(page.get<HTMLTextAreaElement>('.lab textarea').element.value).toBe('对比用例')
    await click('对话调试')
    await click('发送')
    expect(api.start).not.toHaveBeenCalled()
    expect(api.modelChat).toHaveBeenCalledWith({ modelInstanceId: 'b', messages: [{ role: 'user', content: '你好' }] })
    expect(page.get('.reply').text()).toContain('翻译结果')
  })

  it.each(['c', 'f', 'gone'])('失效或专用实例 %s 不自动改用其他模型', async id => {
    const { page, click } = await openPage({ instance: id, mode: 'probe' })
    expect(page.get('[role=alert]').text()).toContain('重新选择')
    expect(page.find('.lab .target').exists()).toBe(false)
    await click('对话调试')
    expect(page.find('.composer').exists()).toBe(false)
    expect(api.probe).not.toHaveBeenCalled()
    expect(api.start).not.toHaveBeenCalled()
  })

  it('按账号搜索模型，分别保存草稿和上下文，记录只展示元数据', async () => {
    const { page, click, choose } = await openPage()
    const input = () => page.get<HTMLTextAreaElement>('.composer textarea')
    await input().setValue('客户问题')
    await input().trigger('keydown', { key: 'Enter', ctrlKey: true })
    await flushPromises()
    expect(page.get('.reply-footer').text()).toContain('共 9 Token')
    await input().setValue('未发送的草稿')
    await page.get('.chat .target').trigger('click')
    expect(page.findAll('.choice')).toHaveLength(2)
    await page.get('input[aria-label="搜索模型"]').setValue('研发')
    expect(page.findAll('.choice')).toHaveLength(1)
    await choose('翻译')
    expect(input().element.value).toBe('')
    await input().setValue('翻译请求')
    await click('发送')
    expect(api.modelChat.mock.calls[0][0].messages).toHaveLength(1)
    await page.get('.chat .target').trigger('click')
    await choose('客服')
    expect(input().element.value).toBe('未发送的草稿')
    await click('发送')
    expect(api.start.mock.calls[1][0].messages.map((m: { content: string }) => m.content)).toEqual(['客户问题', '你好！', '未发送的草稿'])
    await click('调试记录')
    expect(page.findAll('.record')).toHaveLength(3)
    expect(page.get('aside').text()).not.toMatch(/客户问题|未发送的草稿|翻译请求/)
    await click('清空记录')
    expect(page.find('.record').exists()).toBe(false)
  })

  it('刷新失败保留草稿，实例被停用后要求重选', async () => {
    const { page, click } = await openPage()
    await page.get('.composer textarea').setValue('未发送')
    api.getModelInstances.mockRejectedValueOnce(new Error('Network Error'))
    await click('刷新模型')
    expect(api.alert).toHaveBeenCalled()
    expect(page.get<HTMLTextAreaElement>('.composer textarea').element.value).toBe('未发送')
    api.getModelInstances.mockResolvedValueOnce({ data: rows.slice(1) })
    await click('刷新模型')
    expect(page.get('[role=alert]').text()).toContain('重新选择')
    expect(page.find('.composer').exists()).toBe(false)
  })

  it('停止等待时保留已完成的对比结果，下一轮不受迟到的响应影响', async () => {
    const { page, click, choose, button } = await openPage({ mode: 'probe' })
    let finish!: (value: unknown) => void
    api.probe.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await click('添加模型')
    await choose('翻译')
    await page.get('.lab textarea').setValue('同一份样本')
    await click('对比模型')
    const signal = api.probe.mock.calls[0][2].signal
    await click('停止等待')
    expect(signal.aborted).toBe(true)
    expect(button('模型对比').attributes('disabled')).toBeUndefined()
    expect(page.get('.result').text()).toContain('测试通过')
    expect(page.text()).toContain('已停止等待')
    await click('对比模型')
    expect(api.probe.mock.calls[2][2].signal.aborted).toBe(false)
    finish({ data: { content: '上一轮的回复' } })
    await flushPromises()
    expect(page.text()).not.toContain('上一轮的回复')
    expect(page.text()).not.toContain('已停止等待')
    expect(page.findAll('.result')).toHaveLength(2)
  })

  it('对比按返回顺序显示，允许先重试失败项，输入变化后清除旧结果', async () => {
    const { page, click, choose, button } = await openPage({ mode: 'probe' })
    let finish!: (value: unknown) => void
    api.probe.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
      .mockRejectedValueOnce(new Error('单个模型失败'))
    await click('添加模型')
    expect(page.get('.choice').attributes('disabled')).toBeDefined()
    await choose('翻译')
    await page.get('.lab textarea').setValue('同一份样本')
    await click('对比模型')
    expect(page.get('.failure').text()).toContain('单个模型失败')
    expect(page.findAll('.column [role=status]')).toHaveLength(1)
    await click('重试此模型')
    expect(api.probe.mock.calls.map(call => call[1].modelInstanceId)).toEqual(['a', 'b', 'b'])
    expect(page.get('.result').text()).toContain('测试通过')
    expect(button('模型对比').attributes('disabled')).toBeDefined()
    finish({ data: { content: '较慢模型的回答' } })
    await flushPromises()
    expect(page.findAll('.result')).toHaveLength(2)
    expect(button('模型对比').attributes('disabled')).toBeUndefined()
    await page.get('.lab textarea').setValue('新输入')
    expect(page.find('.result').exists()).toBe(false)
  })

  it('验证仅发送合成样本操作，禁用工具时也禁用并行工具', async () => {
    const { page, click, button } = await openPage({ instance: 'b', mode: 'verify' })
    await click('并行工具')
    expect(button('开始验证').attributes('disabled')).toBeDefined()
    await click('图片理解')
    await click('开始验证')
    expect(api.probe.mock.calls[0][1]).toEqual({ operation: 'vision', modelInstanceId: 'b' })
    expect(page.get('.verified').text()).toContain('验证通过')
    await click('结构化输出')
    expect(page.find('.verified').exists()).toBe(false)
    await click('开始验证')
    expect(api.probe.mock.calls[1][1]).toEqual({ operation: 'verify-json', modelInstanceId: 'b' })
  })

  it('向量校验行数，重排按索引显示原始文档，切换类型保留输入', async () => {
    const { page, click, button } = await openPage({ instance: 'd' })
    const docs = () => page.get<HTMLTextAreaElement>('textarea[aria-label="候选文本"]')
    await docs().setValue(Array(33).fill('样本').join('\n'))
    expect(button('运行测试').attributes('disabled')).toBeDefined()
    await docs().setValue('甲\n\n乙')
    api.probe.mockResolvedValueOnce({ data: { embeddings: [[1, 2], [3, 4]] } })
    await click('运行测试')
    expect(api.probe.mock.calls[0][1].documents).toEqual(['甲', '乙'])
    expect(page.get('.result').text()).toContain('2 条向量 · 2 维')
    await page.get('.kind').setValue('RERANKER')
    await docs().setValue('员工手册\n报销指南')
    await page.get('textarea[aria-label="测试内容"]').setValue('报销')
    api.probe.mockResolvedValueOnce({ data: { results: [{ score: 0.931, index: 1 }] } })
    await click('运行测试')
    expect(page.get('.ranked').text()).toContain('报销指南')
    await page.get('.kind').setValue('EMBEDDING')
    expect(docs().element.value).toBe('甲\n\n乙')
  })

  it('语音合成沿用实例支持的格式和语速，音频可下载', async () => {
    const { page, click } = await openPage({ instance: 'g' })
    api.probe.mockResolvedValueOnce({ data: { data: 'QUJD', mimeType: 'audio/wav' } })
    await page.get('.lab textarea').setValue('收到了')
    await click('运行测试')
    const payload = api.probe.mock.calls[0][1].input
    expect(payload.format).toBe('wav')
    expect(payload.speed).toBeUndefined()
    expect(page.get('audio').attributes('src')).toBe('data:audio/wav;base64,QUJD')
    expect(page.get('a').attributes('download')).toBe('合成.wav')
  })

  it('读取附件时拒绝空文件、错误类型和超大文件', async () => {
    await expect(readSample(new File([], 'a.png', { type: 'image/png' }), imageTypes)).rejects.toThrow('文件')
    await expect(readSample(new File(['abc'], 'a.png', { type: 'image/png' }), audioTypes)).rejects.toThrow('文件')
    await expect(readSample(new File([new Uint8Array(8 * 1024 * 1024 + 1)], 'b.wav', { type: 'audio/wav' }), audioTypes)).rejects.toThrow('8 MiB')
  })
})
