import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { defineComponent, nextTick } from 'vue'
import type { PersonalMemory } from '@/types/memory'
import MemoryNoteEditor from './MemoryNoteEditor.vue'
import MemoryNoteReader from './MemoryNoteReader.vue'
import { memoryNoteSummary, renderMemoryNote } from './memoryMarkdown'

describe('memory Markdown', () => {
  it('renders a restricted document without images or active HTML', () => {
    const html = renderMemoryNote([
      '# 计划', '', '![附图](https://example.test/pixel.gif)', '',
      '<img src="https://example.test/pasted.png" onerror="alert()" alt="原图">', '',
      '<script>alert()</script>', '',
      '<a href="javascript:alert(1)">危险链接</a> [相对路径](/me) [文档](https://example.test/doc)',
    ].join('\n'))
    expect(html).toContain('<h1>计划</h1>')
    expect(html).toContain('附图')
    expect(html).toContain('原图')
    expect(html).not.toMatch(/img|onerror|script|alert|pixel|pasted/i)
    const doc = document.createElement('template')
    doc.innerHTML = html
    const links = doc.content.querySelectorAll('a')
    expect(links).toHaveLength(1)
    expect(links[0].getAttribute('href')).toBe('https://example.test/doc')
    expect(links[0].rel).toBe('noopener noreferrer')
  })

  it('extracts a short readable line from headings, lists, tables and plain text', () => {
    expect(memoryNoteSummary('## 计划\n- **任务**\n- [附件](https://example.test)')).toBe('计划 任务 附件')
    expect(memoryNoteSummary('|阶段|负责人|\n|---|---|\n|试用|李工|')).toBe('阶段 负责人 试用 李工')
    expect(memoryNoteSummary('旧文本  明天例会')).toBe('旧文本 明天例会')
    expect(memoryNoteSummary('📎附件明细', 3)).toBe('📎附件…')
  })
})

let wrapper: ReturnType<typeof mount> | undefined
const global = { plugins: [ElementPlus], stubs: { LiquidGlassLayer: true } }
afterEach(() => {
  wrapper?.unmount()
  document.body.innerHTML = ''
})

function editor(value = '') {
  wrapper = mount(defineComponent({
    components: { MemoryNoteEditor },
    data: () => ({ content: value }),
    template: '<MemoryNoteEditor v-model="content" />',
  }), { global, attachTo: document.body })
  return wrapper.get('textarea')
}

async function click(label: string) {
  const button = Array.from(document.body.querySelectorAll('button')).find(el => el.textContent?.trim() === label)
  expect(button, label).toBeDefined()
  button!.click()
  await flushPromises()
}

describe('MemoryNoteEditor', () => {
  it('preserves the selection and draft across preview and fullscreen changes', async () => {
    const field = editor()
    await field.setValue('周报格式')
    field.element.setSelectionRange(2, 4)
    await click('加粗')
    expect(field.element.value).toBe('周报**格式**')
    expect(field.element.selectionStart).toBe(4)
    await click('预览')
    expect(document.querySelector('.note-content strong')?.textContent).toBe('格式')
    await click('编辑')
    await click('全屏')
    expect(document.querySelector('.el-dialog.is-fullscreen textarea')).toBe(field.element)
    expect(field.element.selectionStart).toBe(4)
    await field.setValue('全屏输入')
    await click('返回表单')
    expect(document.querySelector('.note-editor textarea')).toBe(field.element)
    expect(field.element.value).toBe('全屏输入')
  })

  it.each([
    ['标题', 'h2', '标题内容'],
    ['列表', 'li', '事项'],
    ['引用', 'blockquote', '结论'],
    ['表格', 'table th', '主题'],
    ['代码', 'pre code', 'echo ```'],
  ])('inserts and previews %s using the selection', async (label, selector, content) => {
    const field = editor(content)
    field.element.select()
    await click(label)
    await click('预览')
    expect(document.querySelector('.note-content ' + selector)?.textContent?.trim()).toBe(content)
  })

  it('rejects a format action beyond the memory limit without truncating the original', async () => {
    const text = '字'.repeat(16_000)
    const field = editor(text)
    await field.trigger('keydown', { ctrlKey: true, key: 'b' })
    expect(field.element.value).toBe(text)
    expect(document.querySelector('[role=alert]')?.textContent).toContain('字数限制')
  })
})

it('reads a note in full and emits the original Markdown and revision for editing', async () => {
  const item: PersonalMemory = {
    id: 1, type: 'NOTE', title: '周报', content: '## 计划\n\n**周五**发送',
    sourceType: 'MANUAL', layer: 'PERSONAL', scope: 'personal', revision: 'v1',
  }
  wrapper = mount(MemoryNoteReader, {
    props: { modelValue: true, item, location: '个人记忆 / 笔记', source: '手动添加' },
    global, attachTo: document.body,
  })
  await nextTick()
  await flushPromises()
  expect(document.querySelector('.note-content strong')?.textContent).toBe('周五')
  await click('查看原文')
  expect(document.querySelector('.note-reader__source')?.textContent).toBe(item.content)
  await click('全屏')
  expect(document.querySelector('.el-drawer.note-reader--full')).toBeTruthy()
  await click('编辑笔记')
  expect(wrapper.emitted('update:modelValue')).toEqual([[false]])
  expect(wrapper.emitted('edit')).toEqual([[item]])
})
