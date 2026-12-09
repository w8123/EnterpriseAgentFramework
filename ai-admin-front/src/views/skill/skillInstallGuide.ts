export type SkillInstallTool = 'claude' | 'codex' | 'cursor' | 'antigravity'

export interface SkillManifestFileRow {
  path: string
  kind: string
  size: number
  sha256: string
}

export interface ParsedSkillDocument {
  frontmatter: Array<{ key: string; value: string }>
  body: string
}

export interface SkillInstallSnippets {
  downloadUrl: string
  aiPrompt: string
  shellCommand: string
  targetDir: string
  toolLabel: string
}

export interface SkillInsertableCapability {
  id: string
  name: string
  title: string
  kind: 'METHOD' | 'HTTP_API'
  sideEffect: string
  params: string[]
}

const FILE_KIND_ORDER: Record<string, number> = {
  INSTRUCTIONS: 0,
  REFERENCE: 1,
  ASSET: 2,
  SCRIPT: 3,
  HOST_METADATA: 4,
  OTHER: 5,
}

export const SKILL_INSTALL_TOOLS: Array<{ id: SkillInstallTool; label: string; baseDir: string }> = [
  { id: 'claude', label: 'Claude Code', baseDir: '~/.claude/skills' },
  { id: 'codex', label: 'Codex', baseDir: '~/.codex/skills' },
  { id: 'cursor', label: 'Cursor', baseDir: '~/.cursor/skills' },
  { id: 'antigravity', label: 'Antigravity', baseDir: '~/.gemini/antigravity/skills' },
]

export function sortSkillFiles(files: SkillManifestFileRow[]): SkillManifestFileRow[] {
  return [...files].sort((left, right) => {
    const leftSkillMd = isRootSkillDoc(left.path) ? 0 : 1
    const rightSkillMd = isRootSkillDoc(right.path) ? 0 : 1
    if (leftSkillMd !== rightSkillMd) return leftSkillMd - rightSkillMd
    const leftRank = FILE_KIND_ORDER[left.kind] ?? 9
    const rightRank = FILE_KIND_ORDER[right.kind] ?? 9
    if (leftRank !== rightRank) return leftRank - rightRank
    return left.path.localeCompare(right.path)
  })
}

export function pickDefaultSkillFile(files: SkillManifestFileRow[]): SkillManifestFileRow | null {
  if (!files.length) return null
  const sorted = sortSkillFiles(files)
  return sorted.find(file => isRootSkillDoc(file.path))
    || sorted.find(file => file.kind === 'INSTRUCTIONS')
    || sorted[0]
    || null
}

export function isRootSkillDoc(path?: string | null): boolean {
  if (!path) return false
  const normalized = path.replace(/\\/g, '/').replace(/^\/+/, '')
  return normalized.toUpperCase() === 'SKILL.MD' || normalized.toUpperCase().endsWith('/SKILL.MD')
}

export function isMarkdownFile(path?: string | null): boolean {
  if (!path) return false
  return /\.(md|markdown)$/i.test(path.trim())
}

export function splitMarkdownFrontmatter(raw: string | null | undefined): ParsedSkillDocument {
  if (!raw) return { frontmatter: [], body: '' }
  const normalized = raw.replace(/\r\n/g, '\n')
  const match = normalized.match(/^---\n([\s\S]*?)\n---(?:\n|$)/)
  if (!match) {
    return { frontmatter: [], body: normalized }
  }
  const frontmatter: Array<{ key: string; value: string }> = []
  for (const line of match[1].split('\n')) {
    const entry = line.match(/^\s*([A-Za-z0-9_-]+)\s*:\s*(.+?)\s*$/)
    if (!entry) continue
    const value = entry[2].replace(/^['"]|['"]$/g, '').trim()
    if (value && value !== '|' && value !== '>') {
      frontmatter.push({ key: entry[1], value })
    }
  }
  return {
    frontmatter,
    body: normalized.slice(match[0].length).trimStart(),
  }
}

export function buildSkillInstallSnippets(params: {
  skillName: string
  displayName?: string | null
  version: string
  downloadUrl: string
  tool?: SkillInstallTool
}): SkillInstallSnippets {
  const safeName = params.skillName.replace(/[^A-Za-z0-9._-]/g, '-') || 'skill'
  const toolInfo = SKILL_INSTALL_TOOLS.find(item => item.id === (params.tool || 'claude')) || SKILL_INSTALL_TOOLS[0]
  const targetDir = `${toolInfo.baseDir}/${safeName}`
  const title = params.displayName && params.displayName !== params.skillName
    ? `${params.displayName}（${params.skillName}）`
    : params.skillName
  const url = params.downloadUrl.trim()

  const aiPrompt = [
    `请帮我下载并安装 Skill「${title}」（版本 ${params.version}）：`,
    url,
    '',
    `要求：先检查包内 SKILL.md 内容确认无异常，再将 ZIP 解压安装到 ${targetDir}，完成后告诉我如何触发使用。`,
  ].join('\n')

  const shellCommand = [
    `mkdir -p ${targetDir}`,
    `curl -fsSL "${url}" -o /tmp/${safeName}.zip && unzip -o /tmp/${safeName}.zip -d ${targetDir} && rm -f /tmp/${safeName}.zip`,
  ].join(' && \\\n')

  return {
    downloadUrl: url,
    aiPrompt,
    shellCommand,
    targetDir,
    toolLabel: toolInfo.label,
  }
}

export function nextPatchVersion(versions: Array<string | null | undefined>): string {
  let best: [number, number, number] | null = null
  const existing = new Set<string>()
  for (const raw of versions) {
    const value = (raw || '').trim()
    if (!value) continue
    existing.add(value)
    const match = value.match(/^(\d+)\.(\d+)\.(\d+)$/)
    if (!match) continue
    const parts: [number, number, number] = [Number(match[1]), Number(match[2]), Number(match[3])]
    if (!best || parts[0] > best[0] || (parts[0] === best[0] && parts[1] > best[1])
      || (parts[0] === best[0] && parts[1] === best[1] && parts[2] > best[2])) {
      best = parts
    }
  }
  if (!best) {
    let patch = 1
    while (existing.has(`1.0.${patch}`)) patch += 1
    return `1.0.${patch}`
  }
  let patch = best[2] + 1
  while (existing.has(`${best[0]}.${best[1]}.${patch}`)) patch += 1
  return `${best[0]}.${best[1]}.${patch}`
}

export function formatCapabilityMarkdownSnippet(cap: SkillInsertableCapability): string {
  const paramNote = cap.params.length ? `；入参：${cap.params.join('、')}` : ''
  const writeNote = cap.sideEffect && cap.sideEffect.toUpperCase() !== 'READ'
    ? '；**写操作，执行前须先向用户确认并按系统审批策略放行**'
    : ''
  return `- 调用 \`${cap.name}\`（${cap.title || cap.name}${paramNote}${writeNote}）`
}

export function buildSkillTemplate(template: 'sop' | 'coding' | 'blank', displayName: string, description: string): string {
  const intro = description.trim() || `${displayName}的标准工作指引。`
  if (template === 'sop') {
    return [
      `# ${displayName}`,
      '',
      intro,
      '',
      '## 适用场景',
      '',
      '- 当用户提出相关业务查询或办理请求时触发本工作手册。',
      '',
      '## 标准执行步骤',
      '',
      '1. 先确认关键查询条件或业务单号，缺失时主动追问。',
      '2. 按顺序调用本项目已开放的业务能力获取真实结果，不编造未查到的数据。',
      '3. 若涉及创建、修改或删除等写操作，先汇总明细请用户确认后再提交审批或执行。',
      '',
      '## 回复口径',
      '',
      '- 首行给出一句话结论，再附简洁明细。',
    ].join('\n')
  }
  if (template === 'coding') {
    return [
      `# ${displayName}`,
      '',
      intro,
      '',
      '## 适用范围',
      '',
      '- 面向研发与实施人员的代码规范、接口接入或排障步骤。',
      '',
      '## 关键约定',
      '',
      '1. 改动前先核对现有接口契约与权限边界。',
      '2. 变更后补充针对性单元测试并验证编译通过。',
    ].join('\n')
  }
  return `# ${displayName}\n\n${intro}\n`
}
