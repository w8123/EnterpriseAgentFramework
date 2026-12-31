import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus from 'element-plus'
import type { Anchor, DocContent, LayoutInfo } from '../types'
import { decide } from '../workspace'
import ImageBlockEditor from './ImageBlockEditor.vue'
import DocumentEditor from './DocumentEditor.vue'
import { restoreSelectionOffsetsInDom } from './richText'

function buildFixtureContent(): DocContent {
  return {
    blocks: [
      { id: 'blk-title', kind: 'title', text: '技术服务合作协议' },
      { id: 'blk-h1', kind: 'heading', text: '一、服务范围与交付' },
      {
        id: 'blk-p1',
        kind: 'paragraph',
        text: '乙方应在合同签订后三十日内完成系统部署上线。',
      },
      {
        id: 'blk-table',
        kind: 'table',
        text: '阶段\t周期\n部署\t10天',
        cells: [
          ['阶段', '周期'],
          ['部署', '10天'],
        ],
      },
      { id: 'blk-break', kind: 'pageBreak', text: '' },
      { id: 'blk-h2', kind: 'heading', text: '二、保密与知识产权' },
      {
        id: 'blk-p2',
        kind: 'paragraph',
        text: '双方对履约过程中获知的商业秘密承担保密义务。',
      },
    ],
    comments: [
      {
        id: 'cmt-1',
        blockId: 'blk-p1',
        start: 0,
        end: 2,
        quote: '乙方',
        author: '评审人',
        text: '请核对乙方主体全称',
        resolved: false,
        replies: [],
      },
    ],
    suggestions: [
      {
        id: 'sug-1',
        blockId: 'blk-p1',
        start: 9,
        end: 13,
        quote: '三十日内',
        replacement: '二十个工作日内',
        reason: '对齐项目里程碑计划',
        status: 'pending',
        level: 'high',
      },
    ],
  }
}

type ExposedEditor = {
  locate: (anchor: Anchor | string) => void
  getLayout: () => LayoutInfo
}

let wrapper: VueWrapper | undefined

beforeEach(() => {
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  )
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
})

describe('DocumentEditor component', () => {
  it('renders paginated A4 pages, exposes getLayout, and emits layout coordinates', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '技术服务合作协议.docx',
        showRevisions: true,
      },
    })
    await flushPromises()

    const pages = wrapper.findAll('.doc-page')
    expect(pages).toHaveLength(2)
    expect(pages[0]!.text()).toContain('技术服务合作协议')
    expect(pages[1]!.text()).toContain('二、保密与知识产权')

    const emittedLayouts = wrapper.emitted('layout')
    expect(emittedLayouts).toBeTruthy()
    expect(emittedLayouts!.length).toBeGreaterThanOrEqual(1)

    const exposed = wrapper.vm as unknown as ExposedEditor
    const layout = exposed.getLayout()
    expect(layout.pages).toBe(2)
    expect(layout.blocks).toHaveLength(content.blocks.length)

    const p1Layout = layout.blocks.find((b) => b.blockId === 'blk-p1')!
    const p2Layout = layout.blocks.find((b) => b.blockId === 'blk-p2')!
    expect(p1Layout.page).toBe(1)
    expect(p1Layout.x).toBe(80)
    expect(p1Layout.width).toBe(634)
    expect(p2Layout.page).toBe(2)
  })

  it('handles Chinese IME composition safely without emitting mid-composition changes', async () => {
    const content = buildFixtureContent()
    const snapshot = JSON.stringify(content)

    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: false,
      },
    })
    await flushPromises()

    const p2Surface = wrapper.get('[data-block-id="blk-p2"].doc-editable-surface')
    const el = p2Surface.element as HTMLElement

    await p2Surface.trigger('compositionstart')
    el.textContent = '双方对履约过程中获知的商业秘密承担保密义务。补充拼音zhong'
    await p2Surface.trigger('input')

    // Must not emit change while Chinese IME composition is active
    expect(wrapper.emitted('change')).toBeUndefined()

    el.textContent = '双方对履约过程中获知的商业秘密承担保密义务。补充中文条款。'
    await p2Surface.trigger('compositionend')
    await flushPromises()

    const changes = wrapper.emitted('change') as Array<[DocContent]>
    expect(changes).toHaveLength(1)
    expect(changes[0]![0].blocks.find((b) => b.id === 'blk-p2')?.text).toBe(
      '双方对履约过程中获知的商业秘密承担保密义务。补充中文条款。',
    )
    // Input prop was never mutated
    expect(JSON.stringify(content)).toBe(snapshot)
  })

  it('splits paragraph on Enter and pastes multi-line plain text immutably', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: false,
      },
    })
    await flushPromises()

    const p2Surface = wrapper.get('[data-block-id="blk-p2"].doc-editable-surface')
    const el = p2Surface.element as HTMLElement
    el.focus()
    restoreSelectionOffsetsInDom(el, 2, 2)

    await p2Surface.trigger('keydown', { key: 'Enter' })
    await flushPromises()

    const changes = wrapper.emitted('change') as Array<[DocContent]>
    expect(changes).toHaveLength(1)
    const afterSplit = changes[0]![0]
    expect(afterSplit.blocks).toHaveLength(content.blocks.length + 1)
    const idx = afterSplit.blocks.findIndex((b) => b.id === 'blk-p2')
    expect(afterSplit.blocks[idx]!.text).toBe('双方')
    expect(afterSplit.blocks[idx + 1]!.text).toBe('对履约过程中获知的商业秘密承担保密义务。')

    // Test multi-line paste
    await wrapper.setProps({ content: afterSplit })
    await flushPromises()

    const targetSurface = wrapper.get('[data-block-id="blk-p2"].doc-editable-surface')
    const targetEl = targetSurface.element as HTMLElement
    restoreSelectionOffsetsInDom(targetEl, 2, 2)
    const pasteEvent = new Event('paste', { bubbles: true, cancelable: true })
    Object.defineProperty(pasteEvent, 'clipboardData', {
      value: {
        getData: (mime: string) => (mime === 'text/plain' ? '以及关联方\n新增独立条款' : ''),
      },
    })
    targetEl.dispatchEvent(pasteEvent)
    await flushPromises()

    const latestChange = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    expect(latestChange.blocks.length).toBe(afterSplit.blocks.length + 1)
    expect(latestChange.blocks.find((b) => b.id === 'blk-p2')?.text).toBe('双方以及关联方')
  })

  it('emits selection anchor, formats selected runs, and triggers comment & ask actions', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: true,
      },
    })
    await flushPromises()

    const p2Surface = wrapper.get('[data-block-id="blk-p2"].doc-editable-surface')
    const el = p2Surface.element as HTMLElement
    el.focus()
    restoreSelectionOffsetsInDom(el, 11, 15) // "商业秘密"
    await p2Surface.trigger('mouseup')
    await nextTick()

    const selectionEvents = wrapper.emitted('selection') as Array<[Anchor | null]>
    expect(selectionEvents).toBeTruthy()
    const emittedAnchor = selectionEvents.slice(-1)[0]![0]!
    expect(emittedAnchor).toEqual({
      blockId: 'blk-p2',
      start: 11,
      end: 15,
      quote: '商业秘密',
    })

    // Floating toolbar actions
    await wrapper.get('[aria-label="对选中内容问智能体"]').trigger('click')
    expect(wrapper.emitted('ask')?.[0]).toEqual([emittedAnchor])

    await wrapper.get('[aria-label="对选中内容添加批注"]').trigger('click')
    expect(wrapper.emitted('comment')?.[0]).toEqual([emittedAnchor])

    // Inline bold on selected range creates TextRun[]
    await wrapper.get('[aria-label="选区加粗"]').trigger('click')
    const formattedDoc = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    const formattedP2 = formattedDoc.blocks.find((b) => b.id === 'blk-p2')!
    expect(formattedP2.runs?.some((r) => r.text === '商业秘密' && r.bold === true)).toBe(true)
  })

  it('renders red/green revisions, emits issue on click, and accepts/rejects revisions immutably', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: true,
      },
    })
    await flushPromises()

    const chip = wrapper.get('.doc-revision-chip')
    expect(chip.text()).toContain('二十个工作日内')

    await chip.trigger('click')
    expect(wrapper.emitted('issue')?.[0]).toEqual(['sug-1'])

    const commentSpan = wrapper.get('.doc-run--comment')
    await commentSpan.trigger('click')
    expect(wrapper.emitted('issue')?.[1]).toEqual(['cmt-1'])

    // Accept revision inline
    await wrapper.get('[aria-label="采纳修订"]').trigger('click')
    expect(wrapper.emitted('change')).toBeUndefined()
    expect(wrapper.emitted('decide')).toEqual([[[content.suggestions[0]!.id], true]])
    const afterAccept = decide(content, [content.suggestions[0]!.id], true)
    expect(afterAccept.blocks.find((b) => b.id === 'blk-p1')?.text).toBe(
      '乙方应在合同签订后二十个工作日内完成系统部署上线。',
    )
    expect(afterAccept.suggestions[0]!.status).toBe('accepted')

    // Hiding revisions hides chip rendering
    await wrapper.setProps({ showRevisions: false })
    await flushPromises()
    expect(wrapper.find('.doc-revision-chip').exists()).toBe(false)
  })

  it('supports locate(blockId), locate(anchor), Find & Replace, and Undo/Redo shortcuts', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: true,
      },
    })
    await flushPromises()

    const exposed = wrapper.vm as unknown as ExposedEditor

    // Locate block on Page 2 by blockId string
    exposed.locate('blk-h2')
    await nextTick()
    expect(wrapper.get('.doc-statusbar__page-text').text()).toContain('第 2 / 2 页')

    // Locate specific Anchor back on Page 1
    exposed.locate({
      blockId: 'blk-p1',
      start: 9,
      end: 13,
      quote: '三十日内',
    })
    await nextTick()
    expect(wrapper.get('.doc-statusbar__page-text').text()).toContain('第 1 / 2 页')
    expect(wrapper.find('.doc-run--flashed').exists()).toBe(true)

    await wrapper.get('[aria-label="拒绝修订"]').trigger('click')
    expect(wrapper.emitted('decide')?.[0]).toEqual([[content.suggestions[0]!.id], false])
    exposed.locate('blk-p2')
    await flushPromises()
    expect(wrapper.get('.doc-statusbar__page-text').text()).toContain('第 2 / 2 页')

    // Undo / Redo keyboard shortcuts
    await wrapper.trigger('keydown', { key: 'z', ctrlKey: true })
    await wrapper.trigger('keydown', { key: 'y', ctrlKey: true })
    expect(wrapper.emitted('undo')).toHaveLength(1)
    expect(wrapper.emitted('redo')).toHaveLength(1)

    // Find & Replace via toolbar
    await wrapper.get('[aria-label="查找与替换"]').trigger('click')
    await flushPromises()
    const findInput = wrapper.get('[aria-label="查找内容"]')
    await findInput.setValue('保密')
    await nextTick()
    expect(wrapper.get('.doc-find-bar__count').text()).toBe('1 / 2')

    const replaceInput = wrapper.get('[aria-label="替换为"]')
    await replaceInput.setValue('严格保密')
    const replaceAllBtn = wrapper
      .findAll('.doc-find-bar__btn')
      .find((b) => b.text() === '全部替换')!
    await replaceAllBtn.trigger('click')
    const afterReplace = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    expect(afterReplace.blocks.find((b) => b.id === 'blk-h2')?.text).toBe('二、严格保密与知识产权')
  })

  it('rejects remote image sources both on display and edit', async () => {
    const image = mount(ImageBlockEditor, { props: {
      block: { id: 'x', kind: 'image', text: '', image: 'https://example.test/external.png' },
      readOnly: false, flashed: false, isActive: true,
    } })
    expect(image.find('img').exists()).toBe(false)
    await image.get('[aria-label="图片地址"]').trigger('keydown.enter')
    expect(image.emitted('update-block')).toBeUndefined()
    expect(image.get('[role="alert"]').text()).toContain('内嵌')
    image.unmount()
  })

  it('supports table editing, image insertion, and collapsible sidebar outline/page navigation', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: false,
        title: '合同草案',
        showRevisions: true,
      },
    })
    await flushPromises()

    // Switch sidebar to outline tab and jump to Page 2 heading
    const outlineTab = wrapper
      .findAll('[role="tab"]')
      .find((t) => t.text().includes('大纲'))!
    await outlineTab.trigger('click')
    const h2OutlineBtn = wrapper
      .findAll('.doc-outline-item')
      .find((b) => b.text().includes('二、保密与知识产权'))!
    await h2OutlineBtn.trigger('click')
    await nextTick()
    expect(wrapper.get('.doc-statusbar__page-text').text()).toContain('第 2 / 2 页')

    // Collapse and re-open sidebar
    await wrapper.get('[aria-label="切换缩略图与大纲"]').trigger('click')
    expect(wrapper.find('.doc-sidebar').exists()).toBe(false)

    // Edit table cell and add table row
    const cellInput = wrapper.get('[aria-label="表格第 2 行第 2 列"]')
    await cellInput.trigger('focus')
    await cellInput.setValue('15个工作日')
    const afterCellEdit = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    const updatedTable = afterCellEdit.blocks.find((b) => b.id === 'blk-table')!
    expect(updatedTable.cells?.[1]?.[1]).toBe('15个工作日')

    await wrapper.setProps({ content: afterCellEdit })
    await flushPromises()
    const addRowBtn = wrapper
      .findAll('.doc-table-toolbar__btn')
      .find((b) => b.text().includes('+ 插入行'))!
    await addRowBtn.trigger('click')
    const afterAddRow = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    expect(afterAddRow.blocks.find((b) => b.id === 'blk-table')?.cells).toHaveLength(3)

    // Insert image block via toolbar and set image URL
    await wrapper.setProps({ content: afterAddRow })
    await flushPromises()
    await wrapper.get('[aria-label="插入图片"]').trigger('click')
    const afterInsertImg = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    const imgBlock = afterInsertImg.blocks.find((b) => b.kind === 'image')!
    expect(imgBlock).toBeDefined()

    await wrapper.setProps({ content: afterInsertImg })
    await flushPromises()
    const urlInput = wrapper.get('[aria-label="图片地址"]')
    await urlInput.setValue('data:image/gif;base64,R0lGODlhAQABAAAAACw=')
    await wrapper.get('.doc-image-placeholder__confirm').trigger('click')
    const afterSetUrl = (wrapper.emitted('change') as Array<[DocContent]>).slice(-1)[0]![0]
    expect(afterSetUrl.blocks.find((b) => b.id === imgBlock.id)?.image).toBe(
      'data:image/gif;base64,R0lGODlhAQABAAAAACw=',
    )
  })

  it('enforces readOnly mode while preserving selection ask, navigation, and zoom', async () => {
    const content = buildFixtureContent()
    wrapper = mount(DocumentEditor, {
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
      props: {
        content,
        readOnly: true,
        title: '归档合同',
        showRevisions: true,
      },
    })
    await flushPromises()

    expect(wrapper.get('[data-block-id="blk-p1"].doc-editable-surface').attributes('contenteditable')).toBe('false')
    expect((wrapper.get('[aria-label="加粗"]').element as HTMLButtonElement).disabled).toBe(true)
    expect(wrapper.find('[aria-label="采纳修订"]').exists()).toBe(false)

    // Ctrl+Z in readOnly must not emit undo
    await wrapper.trigger('keydown', { key: 'z', ctrlKey: true })
    expect(wrapper.emitted('undo')).toBeUndefined()

    // Selection + Ask Agent still works in readOnly mode
    const p1Surface = wrapper.get('[data-block-id="blk-p1"].doc-editable-surface')
    restoreSelectionOffsetsInDom(p1Surface.element as HTMLElement, 0, 4)
    await p1Surface.trigger('mouseup')
    await nextTick()

    await wrapper.get('[aria-label="问智能体"]').trigger('click')
    expect(wrapper.emitted('ask')).toHaveLength(1)

    // Zoom step works in readOnly mode
    await wrapper.get('[aria-label="放大页面"]').trigger('click')
    await nextTick()
    expect((wrapper.get('[aria-label="缩放比例"]').element as HTMLSelectElement).value).toBe('1.1')
  })
})
