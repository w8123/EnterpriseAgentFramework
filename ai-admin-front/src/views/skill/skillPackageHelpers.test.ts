import { describe, expect, it } from 'vitest'
import {
  buildSkillTemplate,
  formatCapabilityMarkdownSnippet,
  isMarkdownFile,
  nextPatchVersion,
  pickDefaultSkillFile,
  sortSkillFiles,
  splitMarkdownFrontmatter,
} from './skillPackageHelpers'

describe('skillPackageHelpers', () => {
  it('always places SKILL.md first and picks it as default file', () => {
    const files = [
      { path: 'scripts/run.sh', kind: 'SCRIPT', size: 120, sha256: 'a' },
      { path: 'references/guide.md', kind: 'REFERENCE', size: 300, sha256: 'b' },
      { path: 'SKILL.md', kind: 'INSTRUCTIONS', size: 800, sha256: 'c' },
      { path: 'assets/logo.png', kind: 'ASSET', size: 2048, sha256: 'd' },
    ]
    const sorted = sortSkillFiles(files)
    expect(sorted.map(item => item.path)).toEqual([
      'SKILL.md',
      'references/guide.md',
      'assets/logo.png',
      'scripts/run.sh',
    ])
    expect(pickDefaultSkillFile(files)?.path).toBe('SKILL.md')
  })

  it('splits YAML frontmatter from markdown body cleanly', () => {
    const raw = [
      '---',
      'name: erp-inventory',
      'description: "查询 ERP 库存"',
      'license: MIT',
      '---',
      '# 使用说明',
      '',
      '1. 先查商品编号',
    ].join('\n')
    const parsed = splitMarkdownFrontmatter(raw)
    expect(parsed.frontmatter).toEqual([
      { key: 'name', value: 'erp-inventory' },
      { key: 'description', value: '查询 ERP 库存' },
      { key: 'license', value: 'MIT' },
    ])
    expect(parsed.body).toBe('# 使用说明\n\n1. 先查商品编号')
    expect(isMarkdownFile('SKILL.md')).toBe(true)
    expect(isMarkdownFile('scripts/run.sh')).toBe(false)
  })

  it('takes side effects only from the accepted declaration', () => {
    const snippet = (sideEffect?: string) => formatCapabilityMarkdownSnippet({
      id: 'method:1', name: 'query', title: '查询', kind: 'METHOD', params: [], sideEffect,
    })
    expect(snippet('READ_ONLY')).not.toContain('写操作')
    expect(snippet('NONE')).not.toContain('写操作')
    expect(snippet()).toContain('不得执行')
    expect(snippet('REVIEW')).toContain('不得执行')
    expect(snippet('IDEMPOTENT_WRITE')).toContain('写操作')
  })

  it('computes next patch version, capability snippets, and starter templates', () => {
    expect(nextPatchVersion(['1.0.0', '1.2.3', '1.1.9'])).toBe('1.2.4')
    const writeSnippet = formatCapabilityMarkdownSnippet({
      id: 'method:1',
      name: 'erp.purchase.createDraft',
      title: '创建采购草稿',
      kind: 'METHOD',
      sideEffect: 'WRITE',
      params: ['productId', 'quantity'],
    })
    expect(writeSnippet).toContain('erp.purchase.createDraft')
    expect(writeSnippet).toContain('写操作')
    expect(buildSkillTemplate('sop', '库存核对', '')).toContain('## 标准执行步骤')
  })
})
