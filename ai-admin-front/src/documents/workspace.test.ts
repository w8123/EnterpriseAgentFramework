import { describe, it, expect, vi, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { blank, clone, compare, decide, presentation, snapshot } from './workspace'
import { readPanel } from '../interaction/controlledUi'
import ControlledPanel from '../interaction/ControlledPanel.vue'
import type { WorkspaceClient, Answer, Command, DocumentOptions, ResponseBody } from './client'
import { createEmbedClient, DocumentError } from './client'
import { useWorkspace } from './useWorkspace'
import Workspace from './Workspace.vue'
import type { WorkspaceDocument, Anchor } from './types'
import type { EafPageBridge, PageActionHandler, PageActionRequest } from '../sdk/eafPageBridge'
import { registerDocumentActions } from './bridge'
import { readSkill } from './skill'
import { zipSync, strToU8 } from 'fflate'

const fixture = (): WorkspaceDocument => ({
  id: 'one',
  title: '采购约定',
  revision: 1,
  updatedAt: '2026-01-02',
  content: blank('采购约定', '预付40%，验收后付60%。'),
})
const anchor = (d: WorkspaceDocument, quote = '40%'): Anchor => {
  const b = d.content.blocks[1],
    start = b.text.indexOf(quote)
  return { blockId: b.id, start, end: start + quote.length, quote }
}
const result = (d: WorkspaceDocument) => ({
  type: 'document',
  documentId: d.id,
  revision: d.revision,
  suggestions: [{ ...anchor(d), replacement: '三成', reason: '据台账' }],
})
const unmounts: Array<() => void> = []
async function open(
  options: DocumentOptions = {},
  extra: Partial<WorkspaceClient> = {},
  initial?: Pick<DocumentOptions, 'documentId' | 'agentId'>,
) {
  const d = fixture()
  const client: WorkspaceClient = {
    async command<C extends Command>(cmd: C) {
      if (cmd.action === 'GET') return clone(d) as ResponseBody<C>
      if (cmd.action === 'LIST') return { documents: [d] } as unknown as ResponseBody<C>
      if (cmd.action === 'SAVE') {
        if (cmd.baseRevision !== d.revision) throw new DocumentError('已更新', 409)
        d.revision++
        d.content = clone(cmd.content)
        return clone(d) as ResponseBody<C>
      }
      throw Error('unexpected ' + cmd.action)
    },
    agents: async () => [{ id: 'a', name: '协作助手' }],
    ...extra,
  }
  let w!: ReturnType<typeof useWorkspace>
  const wrapper = mount(
    defineComponent({
      setup() {
        w = useWorkspace(client, options, initial)
        return () => h('div')
      },
    }),
  )
  unmounts.push(() => wrapper.unmount())
  await flushPromises()
  return { w, d }
}
afterEach(() => {
  unmounts.splice(0).forEach((f) => f())
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('文档工作台', () => {
  async function mountAssistant(run?: WorkspaceClient['run']) {
    const doc = fixture()
    const client: WorkspaceClient = {
      run,
      defaultAssistant: { name: '通用文档助手' },
      agents: async () => [{ id: 'a', name: '合同助手' }],
      async command<C extends Command>(cmd: C) {
        if (cmd.action === 'GET') return doc as ResponseBody<C>
        if (cmd.action === 'LIST') return { documents: [doc] } as unknown as ResponseBody<C>
        if (cmd.action === 'HISTORY') return { versions: [doc] } as unknown as ResponseBody<C>
        throw Error('unexpected ' + cmd.action)
      },
    }
    const wrapper = mount(Workspace, {
      props: { client, options: {}, initial: { documentId: doc.id } },
      global: { stubs: {
        DocumentEditor: defineComponent({
          name: 'DocumentEditor',
          props: ['showRevisions'],
          setup(_, { expose }) {
            expose({ getLayout: () => undefined })
            return () => h('div')
          },
        }),
      } },
    })
    unmounts.push(() => wrapper.unmount())
    await flushPromises()
    return { wrapper, doc }
  }

  it('点击发送和回车追问时先显示问题并收起欢迎区，回复到达后不重复问题', async () => {
    let resolve!: (answer: Answer) => void
    const { wrapper } = await mountAssistant(() => new Promise(r => { resolve = r }))
    const input = wrapper.get('.rd-box textarea')
    const stream = wrapper.get('.rd-stream')
    const questions = () => stream.findAll('.rd-human').map(node => node.text())
    await input.setValue('请核对预付款')
    expect(stream.find('.rd-welcome').exists()).toBe(true)
    await wrapper.get('[title="发送"]').trigger('click')
    expect(questions()).toEqual(['请核对预付款'])
    expect(stream.find('.rd-welcome').exists()).toBe(false)
    expect(stream.find('article').exists()).toBe(false)
    expect(stream.get('[role="status"]').text()).toContain('正在处理')
    expect((input.element as HTMLTextAreaElement).value).toBe('')
    resolve({ answer: '预付四成' })
    await flushPromises()
    expect(questions()).toEqual(['请核对预付款'])
    expect(stream.get('article').text()).toContain('预付四成')
    expect(stream.find('[role="status"]').exists()).toBe(false)

    await input.setValue('验收后呢？')
    await input.trigger('keydown', { key: 'Enter' })
    expect(questions()).toEqual(['请核对预付款', '验收后呢？'])
    expect(stream.findAll('article')).toHaveLength(1)
    resolve({ answer: '付六成' })
    await flushPromises()
    expect(questions()).toEqual(['请核对预付款', '验收后呢？'])
    expect(stream.findAll('article')).toHaveLength(2)
    await wrapper.get('[title="新建对话"]').trigger('click')
    expect(questions()).toEqual([])
    expect(stream.find('.rd-welcome').exists()).toBe(true)
  })

  it('停止或失败保留问题，迟到的回复不会写入后续对话，失败时可编辑重试', async () => {
    let late!: (answer: Answer) => void
    const run = vi.fn()
      .mockImplementationOnce(() => new Promise(r => { late = r }))
      .mockResolvedValueOnce({ success: false, answer: '请求失败' })
    const { wrapper } = await mountAssistant(run)
    const stream = wrapper.get('.rd-stream')
    const input = wrapper.get('.rd-box textarea')
    await input.setValue('第一条')
    await wrapper.get('[title="发送"]').trigger('click')
    expect(run).toHaveBeenCalledOnce()
    await wrapper.findAll('.rd-box button').find(b => b.text().includes('停止接收'))!.trigger('click')
    expect(stream.text()).toContain('已停止')
    await input.setValue('第二条')
    await input.trigger('keydown', { key: 'Enter' })
    late({ answer: '旧回复' })
    await flushPromises()
    expect(stream.findAll('.rd-human').map(node => node.text())).toEqual(['第一条', '第二条'])
    expect(stream.text()).toContain('未完成')
    expect(stream.text()).not.toContain('正在处理')
    expect(stream.text()).not.toContain('旧回复')
    expect((input.element as HTMLTextAreaElement).value).toBe('第二条')
  })

  it('工具栏集中打开和审阅操作，输入框可切换智能体或保留默认模型', async () => {
    const { wrapper, doc } = await mountAssistant()
    const label = () => wrapper.get('.rd-box .rd-agent span').text()
    const select = wrapper.get('.rd-box select[aria-label="智能体"]')
    expect(label()).toBe('智能体')
    expect(wrapper.get('.rd-box [title="挂载 Skill"]').text()).toBe('Skill')
    await select.setValue('a')
    expect(label()).toBe('合同助手')
    await select.setValue('')
    expect(label()).toBe('智能体')
    expect(wrapper.get('.rd-box textarea').attributes('disabled')).toBeUndefined()

    expect(wrapper.find('.rd-side .rd-tabs').exists()).toBe(false)
    await wrapper.get('.rd-box textarea').setValue('尚未发送的任务')
    await wrapper.get('[title="版本历史"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('.rd-canvas .rd-versions').text()).toContain('当前版本')
    expect(wrapper.get('.rd-side-head').text()).toBe('AI 助手')
    await wrapper.findAll('.rd-bar button').find(b => b.text() === '审阅')!.trigger('click')
    await wrapper.findAll('.rd-review-tools button').find(b => b.text().startsWith('修订'))!.trigger('click')
    expect(wrapper.get('.rd-side-head').text()).toContain('文档审阅')
    expect(wrapper.find('.rd-compose').exists()).toBe(false)
    await wrapper.get('[title="返回 AI 助手"]').trigger('click')
    expect((wrapper.get('.rd-box textarea').element as HTMLTextAreaElement).value).toBe('尚未发送的任务')

    await wrapper.get('.rd-bar .rd-open').trigger('click')
    expect(wrapper.get('.rd-start').text()).toContain(doc.title)
    await wrapper.get('.rd-bar .rd-menu-toggle').trigger('click')
    expect(wrapper.find('.rd-start').exists()).toBe(false)
    for (const entry of ['建议模式', '版本对比', '正文版 DOCX', '审阅版 DOCX']) {
      expect(wrapper.get('.rd-actions').text()).toContain(entry)
    }
    await wrapper.get('[title="显示或隐藏修订"]').trigger('click')
    expect(wrapper.getComponent({ name: 'DocumentEditor' }).props('showRevisions')).toBe(false)
    await wrapper.get('[title="收起侧栏"]').trigger('click')
    expect(wrapper.find('.rd-box').exists()).toBe(false)
    await wrapper.get('[title="展开侧栏"]').trigger('click')
    expect(wrapper.get('.rd-box textarea').attributes('disabled')).toBeUndefined()
  })

  it('新建对话隔离上下文，返回历史对话沿用原会话和草稿', async () => {
    const run = vi.fn()
      .mockResolvedValueOnce({ sessionId: 'first', answer: '第一条' })
      .mockResolvedValueOnce({ sessionId: 'second', answer: '第二条' })
      .mockResolvedValue({ sessionId: 'first', answer: '继续' })
    const { w } = await open({}, { run, defaultAssistant: { name: '通用助手' } })
    await w.run('第一项')
    const key = w.activeChat.value!.key
    w.message.value = '未发送'
    w.switchChat()
    expect(w.message.value).toBe('')
    expect(w.replies.value).toHaveLength(0)
    await w.run('第二项')
    expect(run.mock.calls[1][0].sessionId).toBeUndefined()
    w.switchChat(key)
    expect(w.message.value).toBe('未发送')
    expect(w.replies.value.map(r => r.answer)).toEqual(['第一条'])
    await w.run('继续')
    expect(run.mock.calls[2][0].sessionId).toBe('first')
    w.agentId.value = 'a'
    w.switchChat(key)
    expect(w.historyForAgent.value).toHaveLength(0)
    expect(w.replies.value).toHaveLength(0)
  })

  it('AI 结果按本次生成的审阅 ID 关联原文，保持在对话视图', async () => {
    const run = vi.fn()
    const { w, d } = await open({}, { run })
    run.mockResolvedValue({ answer: '建议修改', metadata: { workspaceResult: result(d) } })
    await w.run('核对付款')
    const item = w.doc.value!.content.suggestions[0]!
    expect(w.tab.value).toBe('assistant')
    expect(w.replies.value[0].issues).toEqual([item.id])
    w.focusIssue(item.id)
    expect(w.reviewId.value).toBe(item.id)
    expect(w.tab.value).toBe('assistant')
  })

  it('个人草稿默认可调用文档助手，企业智能体和临时 Skill 不串会话', async () => {
    const run = vi.fn().mockResolvedValueOnce({ success: true, sessionId: 'personal', answer: '个人' })
      .mockResolvedValueOnce({ success: true, sessionId: 'enterprise', answer: '企业' })
      .mockResolvedValue({ success: true, sessionId: 'temporary', answer: '完成' })
    const { w } = await open({}, { run, defaultAssistant: { name: '通用文档助手' } }, { documentId: 'one' })
    expect(w.agentId.value).toBe('')
    expect(run).not.toHaveBeenCalled()
    await w.run('提取要点')
    expect(run.mock.calls[0][0]).toMatchObject({ agentId: '', workspace: { documentId: 'one' } })
    w.agentId.value = 'a'
    expect(w.replies.value).toHaveLength(0)
    await w.run('检查全文')
    expect(run.mock.calls[1][0]).toMatchObject({ agentId: 'a', sessionId: undefined })
    w.agentId.value = ''
    expect(w.replies.value.map(r => r.answer)).toEqual(['个人'])
    w.skill.value = { name: '润色', instruction: '使用短句' }
    await w.run('改写')
    expect(run.mock.calls[2][0].message).toContain('使用短句')
    expect(run.mock.calls[2][0].sessionId).toBeUndefined()
    w.skill.value = undefined
    await w.run('继续')
    expect(run.mock.calls[3][0]).toMatchObject({ agentId: '', message: '继续', sessionId: 'personal' })
  })

  it('没有任何已发布智能体时仍可起草文档', async () => {
    const run = vi.fn().mockResolvedValue({ success: true, answer: '完成' })
    const { w } = await open({}, {
      run, agents: async () => [], defaultAssistant: { name: '通用文档助手' },
    }, { documentId: 'one' })
    await w.run('起草一份通知')
    expect(w.replies.value[0].subject).toBe('通用文档助手')
  })

  it('导入 Word 后仅在助手快照转换分页符，分页后的修订仍对应原文', async () => {
    const run = vi.fn()
    const { w } = await open({}, { run, defaultAssistant: { name: '通用文档助手' } }, { documentId: 'one' })
    const doc = w.doc.value!
    doc.content.format = 'word-v1'
    doc.content.blocks = [
      { id: 'wp-1', kind: 'paragraph', text: '\f' },
      { id: 'wp-2', kind: 'paragraph', text: '📄\f2026年' },
    ]
    const replace = vi.fn()
    w.editor.value = { capture: vi.fn(), replace, locate: vi.fn(), getLayout: vi.fn() }
    const selection = { blockId: 'wp-2', start: 0, end: 7, quote: '📄\f2026' }
    w.selected.value = selection
    const review = { ...selection, quote: '📄\n2026' }
    const suggestion = { ...anchor(doc, '2026'), replacement: '2027', reason: '更新年度' }
    run.mockResolvedValue({ success: true, metadata: { workspaceResult: {
      ...result(doc), suggestions: [suggestion], comments: [{ ...review, text: '核对年份' }],
    } } })
    await w.run('更新年度')
    const sent = run.mock.calls[0][0].workspace
    expect(sent.documentId).toBe(doc.id)
    expect(sent.blocks.map((b: { text: string }) => b.text)).toEqual(['\n', '📄\n2026年'])
    expect(sent.selection).toEqual(review)
    expect(w.handle.snapshot().selection).toEqual(selection)
    expect(w.handle.snapshot().blocks).toEqual(doc.content.blocks)
    expect(w.unresolved.value[0]).toMatchObject(selection)
    expect(w.pending.value[0]).toMatchObject({ ...suggestion, start: 3, end: 7 })
    w.apply([w.pending.value[0].id], true)
    expect(replace).toHaveBeenCalledOnce()
    expect(w.doc.value!.content.blocks[1].text).toBe('📄\f2027年')
  })

  it('分页符转换不放宽原文核对，拒绝错误引用和覆盖分页符的修订', () => {
    const d = fixture()
    d.content.format = 'word-v1'
    d.content.blocks[1].text = '甲\f乙'
    const at = { ...anchor(d, '甲\f乙'), quote: '甲\n乙' }
    const highlight = { ...result(d), suggestions: [], highlights: [at] }
    expect(presentation(d, highlight, '助手', true).highlights[0].quote).toBe('甲\f乙')
    expect(() => presentation(d, highlight, '宿主')).toThrow('原文已变化')
    expect(() => presentation(d, {
      ...highlight, highlights: [{ ...at, quote: '甲\n丙' }],
    }, '助手', true)).toThrow('原文已变化')
    expect(() => presentation(d, {
      ...highlight, suggestions: [{ ...at, replacement: '甲乙' }],
    }, '助手', true)).toThrow('分页符')
  })

  it('个人链接预选指定草稿和智能体，仍可切换文件且不自动执行', async () => {
    const run = vi.fn()
    const { w } = await open({}, {
      run,
      agents: async () => [{ id: 'b', name: '其他' }, { id: 'a', name: '协作助手' }],
    }, { documentId: 'one', agentId: 'a' })
    expect(w.doc.value?.id).toBe('one')
    expect(w.summaries.value).toHaveLength(1)
    expect(w.agentId.value).toBe('a')
    expect(run).not.toHaveBeenCalled()
  })
  it('无权访问指定草稿时不打开其他草稿，失效的智能体不替换为列表首项', async () => {
    const command = vi.fn().mockRejectedValue(new DocumentError('禁止访问', 403))
    const { w } = await open({}, { command }, { documentId: 'private', agentId: 'unknown' })
    expect(command).toHaveBeenCalledWith({ action: 'GET', id: 'private' })
    expect(w.doc.value).toBeUndefined()
    expect(w.agent.value).toBeUndefined()
  })
  it('Word 保存时只接收当前编辑器对应版本的文件，拒绝旧异步结果', async () => {
    const { w, d } = await open()
    const doc = w.doc.value!
    doc.content.format = 'word-v1'
    doc.content.originalDocx = 'first'
    let release!: (value: string) => void
    const capture = vi.fn(() => new Promise<string>(resolve => { release = resolve }))
    w.editor.value = { capture, locate: vi.fn(), getLayout: vi.fn() }
    w.wordChange([{ id: 'wp-1', kind: 'paragraph', text: '版本甲' }])
    const pending = w.save()
    expect(() => w.handle.exportFile()).toThrow('未序列化')
    w.wordChange([{ id: 'wp-1', kind: 'paragraph', text: '版本乙' }])
    release('obsolete')
    await expect(pending).rejects.toThrow('已变化')
    expect(d.revision).toBe(1)
    expect(w.dirty.value).toBe(true)
    const saving = w.save()
    release('newest')
    await saving
    expect(d.content.originalDocx).toBe('newest')
    expect(d.content.blocks[0].text).toBe('版本乙')
    expect(w.dirty.value).toBe(false)
  })
  it('Word 目标无法写入时保留待处理建议，不向服务端伪报已采纳', async () => {
    const { w, d } = await open()
    const doc = w.doc.value!
    doc.content.format = 'word-v1'
    const replace = vi.fn(() => { throw Error('受保护段落') })
    w.editor.value = { capture: vi.fn(), replace, locate: vi.fn(), getLayout: vi.fn() }
    const s = w.handle.snapshot()
    w.handle.present({ ...result(d), draftRevision: s.draftRevision })
    const id = w.pending.value[0].id
    w.apply([id], true)
    expect(replace).toHaveBeenCalledTimes(1)
    expect(w.error.value).toContain('受保护段落')
    expect(w.pending.value[0].status).toBe('pending')
    expect(w.doc.value!.content.blocks[1].text).toContain('40%')
    // The quote still matches at the same offset, but its paragraph has changed.
    const blocks = clone(w.doc.value!.content.blocks)
    blocks[1].text += '另有40%。'
    w.wordChange(blocks)
    expect(w.doc.value!.content.suggestions[0].status).toBe('stale')
  })
  it('按 UTF16 原文核验并保留后续锚点和文字样式', () => {
    const d = fixture(),
      c = d.content
    c.blocks[1].runs = [{ text: '预付4', bold: true }, { text: '0%，验收后付60%。' }]
    c.suggestions = presentation(d, result(d), '我').suggestions
    c.comments = [{ ...anchor(d, '60%'), id: 'n', text: '复核', author: '甲', resolved: false, replies: [] }]
    const a = decide(c, [c.suggestions[0].id], true)
    expect(a.blocks[1].text).toBe('预付三成，验收后付60%。')
    expect(a.blocks[1].runs?.[0]).toEqual({ text: '预付三成', bold: true })
    expect(a.comments[0].start).toBe(a.blocks[1].text.indexOf('60%'))
    expect(c.blocks[1].text).toContain('40%')
    expect(compare(c, a)).toHaveLength(1)
    expect(() => presentation(d, { ...result(d), revision: 2 }, '我')).toThrow()
    expect(() =>
      presentation(d, { ...result(d), comments: [{ ...anchor(d), quote: '错误' }] }, '我'),
    ).toThrow()
  })
  it('交叉修订批量处理失败时原稿不变，逐条采纳后可撤销和重做', async () => {
    const { w, d } = await open()
    const r = result(d)
    r.suggestions.push({ ...r.suggestions[0], replacement: '四成' })
    w.handle.present({ ...r, draftRevision: w.handle.snapshot().draftRevision })
    w.apply(
      w.pending.value.map((s) => s.id),
      true,
    )
    expect(w.pending.value).toHaveLength(2)
    w.apply([w.pending.value[0].id], true)
    expect(w.doc.value?.content.suggestions[1].status).toBe('stale')
    w.history()
    expect(w.pending.value).toHaveLength(2)
    w.history(true)
    await w.save()
    expect(d.revision).toBe(2)
    expect(d.content.blocks[1].text).toContain('三成')
  })
  it('智能体执行期间用户修改了内容，延迟返回只保留答复', async () => {
    let resolve!: (v: Answer) => void
    const { w, d } = await open(
      { mode: 'auto' },
      {
        run: () =>
          new Promise((r) => {
            resolve = r
          }),
      },
    )
    const run = w.run('请修改')
    const next = clone(d.content)
    next.blocks[0].text = '新的标题'
    w.changed(next)
    resolve({ answer: '修改一处', metadata: { workspaceResult: result(d) } })
    await expect(run).rejects.toThrow('执行期间')
    expect(w.replies.value[0].answer).toBe('修改一处')
    expect(w.doc.value?.content).toEqual(next)
  })
  it('禁止只读修订、冲突覆盖与未经确认的回写', async () => {
    const writeback = vi.fn()
    const { w, d } = await open({ readOnly: true }, { writeback })
    expect(() =>
      w.handle.present({ ...result(d), draftRevision: w.handle.snapshot().draftRevision }),
    ).toThrow('只读')
    expect(() => w.changed(d.content)).toThrow()
    await w.writeback()
    expect(writeback).not.toHaveBeenCalled()
    const second = await open({}, { writeback })
    second.w.changed(blank('本地修改'))
    second.d.revision = 9
    await expect(second.w.save()).rejects.toThrow('已更新')
    expect(second.w.conflict.value).toBe(true)
    await second.w.writeback()
    expect(writeback).not.toHaveBeenCalled()
    expect(second.w.dirty.value).toBe(true)
  })
  it('长文档可在宿主读取完整快照，智能体仍执行单轮上限', () => {
    const d = fixture()
    d.content.blocks = Array.from({ length: 3001 }, (_, i) => ({
      ...d.content.blocks[0], id: 'p-' + i, text: '条款' + i,
    }))
    d.content.originalDocx = 'sensitive'
    const local = snapshot(d, 'suggest', null, undefined, 'host')
    expect(local.blocks[local.blocks.length - 1]?.text).toBe('条款3000')
    expect(JSON.stringify(local)).not.toContain('sensitive')
    expect(() => snapshot(d, 'suggest')).toThrow('超过本轮智能体')
  })
  it.each([{ code: 0, data: {} }, { code: '200', data: {} }, { answer: 'bare' }, { code: 200 }])('拒绝未确认的嵌入回复 %j', async payload => {
    const client = createEmbedClient({
      baseUrl: 'https://example.test', session: () => ({ sessionId: 's1', token: 't' }),
    })
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(payload))))
    await expect(client.run!({ agentId: 'bound', message: 'x', files: [], workspace: snapshot(fixture(), 'suggest') }, new AbortController().signal))
      .rejects.toThrow('文档请求失败')
  })

  it('上下文不带原文件和图片，切换嵌入会话后拒绝复用', async () => {
    const d = fixture()
    d.content.originalDocx = 'raw'
    expect(JSON.stringify(snapshot(d, 'suggest'))).not.toContain('raw')
    let sessionId = 's1'
    const client = createEmbedClient({
      baseUrl: 'https://example.test',
      session: () => ({ sessionId, token: 't' }),
    })
    const stub = vi.fn(async () => new Response(JSON.stringify({ documents: [] })))
    vi.stubGlobal('fetch', stub)
    await client.command({ action: 'LIST' })
    sessionId = 's2'
    await expect(client.command({ action: 'LIST' })).rejects.toThrow('会话已切换')
    expect(stub).toHaveBeenCalledTimes(1)
  })
  it('宿主只提供令牌时自动创建一次会话，后续刷新令牌但不替换会话', async () => {
    const token = vi.fn(async (_page: { pageInstanceId: string }) => ({ token: 'short-token' }))
    const client = createEmbedClient({ baseUrl: 'https://example.test', tokenProvider: token })
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        return new Response(
          JSON.stringify(
            url.endsWith('/sessions') ? { code: 200, data: { sessionId: 's-1' } } : { documents: [] },
          ),
        )
      }),
    )
    await client.command({ action: 'LIST' })
    await client.command({ action: 'LIST' })
    expect(calls.filter((url) => url.endsWith('/sessions'))).toHaveLength(1)
    expect(calls[2]).toContain('/s-1/documents/commands')
    expect(token).toHaveBeenCalledTimes(2)
    expect(token.mock.calls[0][0].pageInstanceId).toMatch(/^document-/)
    expect(token.mock.calls[1][0]).toEqual(token.mock.calls[0][0])
  })
  it('桥接动作受页面、确认和未保存草稿约束，卸载后移除', async () => {
    const { w, d } = await open()
    const handlers = new Map<string, PageActionHandler>()
    const bridge = {
      pageInstanceId: 'p',
      registerAction: (key: string, handler: PageActionHandler) => {
        handlers.set(key, handler)
        return () => handlers.delete(key)
      },
    } as unknown as EafPageBridge
    const remove = registerDocumentActions(bridge, w.handle)
    function call(key: string, args: Record<string, unknown>, confirm = true) {
      return handlers.get('document.' + key)!(args, { confirm } as PageActionRequest)
    }
    const ctx = call('getContext', {}) as Record<string, unknown>
    expect(() => call('read', ctx, false)).toThrow('确认')
    expect(() => call('read', { ...ctx, pageInstanceId: 'other' })).toThrow()
    call('present', { ...ctx, ...result(d) })
    expect(w.pending.value).toHaveLength(1)
    expect(() => call('present', { ...ctx, ...result(d) })).toThrow()
    const doc = w.doc.value!
    doc.content.blocks = Array.from({ length: 2001 }, (_, i) => ({
      ...doc.content.blocks[0], id: 'large-' + i,
    }))
    expect(w.handle.snapshot().blocks).toHaveLength(2001)
    expect(() => call('read', call('getContext', {}) as Record<string, unknown>)).toThrow('超过本轮智能体')
    remove()
    expect(handlers.size).toBe(0)
  })
  it('动态组件不能执行脚本或指派动作，嵌套输入由用户发回', async () => {
    expect(() => readPanel([{ type: 'html', text: 'unsafe' }])).toThrow()
    expect(() => readPanel([{ type: 'input', key: 'constructor', label: 'x' }])).toThrow()
    const items = readPanel([
      { type: 'text', text: '<script>bad</script>' },
      { type: 'group', children: [{ type: 'input', key: 'v', label: '金额' }] },
      { type: 'button', label: '预览', value: 'ok', action: 'write' },
    ])
    const cmp = mount(ControlledPanel, { props: { items } })
    expect(cmp.find('script').exists()).toBe(false)
    await cmp.get('input').setValue('22')
    await cmp.get('button').trigger('click')
    expect(cmp.emitted('reply')?.[0]).toEqual([{ message: 'ok', values: { v: '22' } }])
    cmp.unmount()
  })
  it('无需修改原有 Skill 包，提取规则但不运行脚本', async () => {
    const zip = zipSync({
      'my/SKILL.md': strToU8('---\nname: 校对\n---\n核对数字'),
      'my/scripts/test.py': strToU8('never run'),
    })
    const skill = await readSkill(new File([new Uint8Array(zip)], 'skill.zip'))
    expect(skill.name).toBe('校对')
    expect(Object.keys(skill).sort()).toEqual(['instruction', 'name'])
    expect(skill.instruction).not.toContain('never run')
  })
})
