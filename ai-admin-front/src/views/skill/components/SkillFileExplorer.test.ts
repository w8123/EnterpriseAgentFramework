import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import SkillFileExplorer from './SkillFileExplorer.vue'

let wrapper: ReturnType<typeof mount> | undefined
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
})

describe('SkillFileExplorer', () => {
  it('renders SKILL.md safely in reading mode and allows toggling to raw source', async () => {
    const files = [
      { path: 'references/api.md', kind: 'REFERENCE', size: 256, sha256: 'a' },
      { path: 'SKILL.md', kind: 'INSTRUCTIONS', size: 512, sha256: 'b' },
    ]
    const rawMd = [
      '---',
      'name: demo-skill',
      'license: MIT',
      '---',
      '# 操作步骤',
      '',
      '安全文本 <script>alert(1)</script>',
    ].join('\n')

    wrapper = mount(SkillFileExplorer, {
      props: {
        files,
        selectedPath: 'SKILL.md',
        loading: false,
        preview: {
          path: 'SKILL.md',
          kind: 'INSTRUCTIONS',
          size: 512,
          sha256: 'b',
          previewable: true,
          truncated: false,
          content: rawMd,
        },
      },
      global: { plugins: [ElementPlus] },
    })

    // SKILL.md is sorted first even though references/api.md appeared earlier in input.
    const options = wrapper.findAll('[role="option"]')
    expect(options[0].text()).toContain('SKILL.md')
    expect(wrapper.find('.skill-file-explorer__frontmatter').text()).toContain('demo-skill')
    expect(wrapper.find('.skill-markdown-body').html()).toContain('<h1>操作步骤</h1>')
    expect(wrapper.find('.skill-markdown-body').html()).not.toContain('<script>')

    const sourceBtn = wrapper.findAll('button').find(btn => btn.text() === '源码')
    await sourceBtn!.trigger('click')
    expect(wrapper.find('.skill-file-explorer__source').text()).toContain('name: demo-skill')

    await options[1].trigger('click')
    expect(wrapper.emitted('select')?.[0]).toEqual([files[0]])
  })
})
