import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import type { Command, ResponseBody, WorkspaceClient } from '../client'
import type { Anchor, DocContent, WorkspaceDocument } from '../types'
import { exportDocument, importDocument } from '../office/files'
import { bytesToBase64, readBlobBytes } from '../office/binary'
import { useWorkspace } from '../useWorkspace'
import PdfEditor from './PdfEditor.vue'
import { checkContent, clone, snapshot } from '../workspace'
import { nearestGlyph, pageDifference, pdfAgentMessage, pdfLayout, planPdf, regions, searchPdf, type Glyph } from './model'

const bytes = new TextEncoder().encode('%PDF-1.4\nfixture')
const anchor: Anchor = { blockId: 'pdf-2', start: 3, end: 7, quote: '综合实力' }
const fixture = (): WorkspaceDocument => ({
  id: 'fixture',
  title: '公开测试',
  updatedAt: '2026-12-19',
  revision: 7,
  content: {
    format: 'pdf-v1',
    originalPdf: bytesToBase64(bytes),
    comments: [],
    suggestions: [],
    blocks: ['综合实力', '😀 综合实力 评分'].map((text, i) => ({
      id: 'pdf-' + (i + 1),
      text,
      kind: 'paragraph',
      width: 595,
      height: 842,
    })),
  },
})
const disposers: Array<() => void> = []
afterEach(() => {
  disposers.splice(0).forEach((f) => f())
  vi.restoreAllMocks()
})

async function open(readOnly = false) {
  const d = fixture()
  const calls: Command[] = []
  const client: WorkspaceClient = {
    agents: async () => [{ id: 'agent', name: '合同审阅' }],
    async command<C extends Command>(cmd: C) {
      calls.push(cmd)
      if (cmd.action === 'GET') return clone(d) as ResponseBody<C>
      if (cmd.action === 'PDF_PREVIEW') return { proof: 'verified' } as unknown as ResponseBody<C>
      if (cmd.action === 'PDF_APPLY') {
        d.content.originalPdf = bytesToBase64(new TextEncoder().encode('%PDF-1.4\nedited'))
        d.content.blocks[1].text = '😀 综合能力 评分'
        d.content.suggestions = cmd.suggestions
        d.revision++
        return clone(d) as ResponseBody<C>
      }
      if (cmd.action === 'SAVE') {
        d.content = clone(cmd.content)
        d.revision++
        return clone(d) as ResponseBody<C>
      }
      throw Error(cmd.action)
    },
  }
  let w!: ReturnType<typeof useWorkspace>
  const wrapper = mount(
    defineComponent({
      setup() {
        w = useWorkspace(client, { documentId: d.id, mode: 'auto', readOnly })
        return () => h('div')
      },
    }),
  )
  disposers.push(() => wrapper.unmount())
  await flushPromises()
  return { w, calls, d }
}

describe('PDF 文档', () => {
  it('切换 PDF 版本时清除旧命中计数，并重新取页', async () => {
    const doc = fixture()
    const command = vi.fn().mockResolvedValue({ glyphs: [], image: '' })
    const client = { command } as unknown as WorkspaceClient
    const wrapper = mount(PdfEditor, {
      props: { content: doc.content, id: doc.id, revision: doc.revision, client, readOnly: false },
    })
    disposers.push(() => wrapper.unmount())
    await flushPromises()
    const search = wrapper.get('input[type="search"]')
    await search.setValue('综合实力')
    await search.trigger('keydown.enter')
    expect(wrapper.get('.pdf-search').text()).toContain('1/2')
    const content = clone(doc.content)
    content.originalPdf = bytesToBase64(new TextEncoder().encode('%PDF-1.4\nnew'))
    content.blocks.forEach((b) => (b.text = '新稿'))
    await wrapper.setProps({ content, revision: 8 })
    await flushPromises()
    expect((search.element as HTMLInputElement).value).toBe('')
    expect(wrapper.get('.pdf-search').text()).not.toContain('1/0')
    expect(command).toHaveBeenLastCalledWith({ action: 'PDF_PAGE', id: doc.id, revision: 8, page: 1 })
  })

  it('保留原始字节和 MIME，拒绝伪装文件和审阅版导出', async () => {
    const content = checkContent(await importDocument(new File([bytes], '合同.PDF')))
    const blob = exportDocument(content)
    expect(blob.type).toBe('application/pdf')
    expect(Array.from(await readBlobBytes(blob))).toEqual(Array.from(bytes))
    expect(() => exportDocument(content, true)).toThrow('审阅')
    await expect(importDocument(new File(['bad'], '合同.pdf'))).rejects.toThrow('有效')
    const huge = new File(['bad'], '合同.pdf')
    Object.defineProperty(huge, 'size', { value: 8 * 1024 * 1024 + 1 })
    await expect(importDocument(huge)).rejects.toThrow('8 MiB')
  })
  it('拖选和多处匹配使用物理页与 UTF-16 偏移', () => {
    const d = fixture()
    expect(searchPdf(d.content, '综合实力')[1]).toEqual(anchor)
    const glyphs: Glyph[] = [
      [3, 4, 10, 20, 20, 30, 10, '宋体'],
      [4, 5, 20, 20, 30, 30, 10, '宋体'],
    ]
    expect(nearestGlyph(glyphs, 24, 25)).toEqual(glyphs[1])
    expect(regions(glyphs, anchor)).toEqual([[10, 20, 30, 30]])
    const block = d.content.blocks[1]
    expect(pageDifference(block, { ...block, text: block.text.replace('实', '能') }).quote).toBe('实')
  })
  it('选区只发送所在页及其版面，宿主仍可读取全稿，不带 PDF 字节', () => {
    const d = fixture()
    const layout = pdfLayout(d.content, d.id, d.revision)
    const turn = snapshot(d, 'suggest', anchor, layout)
    expect(turn.blocks.map((b) => b.id)).toEqual(['pdf-2'])
    expect(turn.layout?.blocks.map((b) => b.page)).toEqual([2])
    expect(JSON.stringify(turn)).not.toContain(d.content.originalPdf)
    expect(snapshot(d, 'suggest', anchor, layout, 'host').blocks.length).toBe(2)
  })
  it('长 PDF 提示选区提问，用物理页码区分印刷页码并明确图片不可见', () => {
    const d = fixture()
    d.content.blocks[0].text = '甲'.repeat(24000)
    d.content.blocks[1].text = '😀 综合实力 评分'
    for (let i = 3; i <= 13; i++)
      d.content.blocks.push({ ...d.content.blocks[0], id: 'pdf-' + i })
    expect(() => snapshot(d, 'suggest')).toThrow('拖选文字')
    const turn = snapshot(d, 'suggest', anchor, pdfLayout(d.content, d.id, d.revision))
    expect(turn.blocks).toHaveLength(1)
    const message = pdfAgentMessage('审阅这个短语', turn.selection)
    expect(message).toContain('物理第 2 页')
    expect(message).toContain('没有附带页面图像')
    expect(message.endsWith('审阅这个短语')).toBe(true)
  })
  it('迁移后缀批注，未命中、跨行及过期选区不能发起编辑', () => {
    const c: DocContent = fixture().content
    c.comments.push({
      ...anchor,
      start: 8,
      end: 10,
      quote: '评分',
      id: 'c',
      author: '我',
      text: '意见',
      resolved: false,
      replies: [],
    })
    expect(planPdf(c, anchor, '能力').comments[0].start).toBe(6)
    expect(() => planPdf(c, anchor, '不\n同')).toThrow('同一行')
    expect(() => planPdf(c, { ...anchor, start: 1 }, '能力')).toThrow('原文')
    expect(() => planPdf(c, anchor, '能力', 'stale')).toThrow('修订')
  })
  it('自动模式降为建议，采纳需确认，服务端回传字节为准', async () => {
    const { w, calls, d } = await open()
    expect(w.mode.value).toBe('suggest')
    w.handle.present({
      type: 'document',
      documentId: d.id,
      revision: 7,
      draftRevision: w.handle.snapshot().draftRevision,
      suggestions: [{ ...anchor, replacement: '综合能力' }],
    })
    const id = w.pending.value[0].id
    w.apply([id], true)
    await flushPromises()
    expect(calls.map((c) => c.action)).toEqual(['GET', 'SAVE', 'PDF_PREVIEW'])
    expect(w.pdfProof.value?.edit.baseRevision).toBe(8)
    expect(w.doc.value!.content.blocks[1].text).toContain('综合实力')
    await w.commitPdf()
    expect(calls[3]).toMatchObject({ action: 'PDF_APPLY', baseRevision: 8, proof: 'verified', page: 2 })
    expect(w.doc.value?.revision).toBe(9)
    expect(w.doc.value?.content.suggestions[0].status).toBe('accepted')
    expect(w.doc.value?.content.originalPdf).toBe(d.content.originalPdf)
    expect(w.dirty.value).toBe(false)
  })
  it('提示词和修订结果共用物理页锚点，回传的审阅字段不进入选区协议', async () => {
    const d = fixture()
    const mark = { ...anchor, id: 'proposal', replacement: '综合能力', status: 'pending' }
    const turn = snapshot(d, 'suggest', mark, pdfLayout(d.content, d.id, d.revision))
    expect(turn.selection).toEqual(anchor)
    expect(Object.keys(turn.blocks[0]).sort()).toEqual(['id', 'kind', 'text'])
  })
  it('只读模式无法预览或写入，取消不改版本', async () => {
    const { w, calls } = await open(true)
    await w.previewPdf(anchor, '综合能力')
    await w.commitPdf()
    expect(calls.map((c) => c.action)).toEqual(['GET'])
    const edit = await open()
    await edit.w.previewPdf(anchor, '综合能力')
    edit.w.pdfProof.value = undefined
    await edit.w.commitPdf()
    expect(edit.calls.map((c) => c.action)).toEqual(['GET', 'PDF_PREVIEW'])
    expect(edit.w.doc.value?.revision).toBe(7)
  })
})
