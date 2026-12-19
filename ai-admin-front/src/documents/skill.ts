import { strFromU8, unzipSync } from 'fflate'
export interface SkillContext {
  name: string
  instruction: string
  scripts: boolean
}
export async function readSkill(file: File): Promise<SkillContext> {
  if (file.size > 8 * 1024 * 1024) throw Error('Skill 文件不能超过 8 MiB')
  let instruction = '',
    scripts = false
  if (/\.zip$/i.test(file.name)) {
    let found = false
    const entries = unzipSync(new Uint8Array(await file.arrayBuffer()), {
      filter: (entry) => {
        const name = entry.name
        if (/(^|\/)scripts\//i.test(name)) scripts = true
        if (!/^(?:[^/]+\/)?SKILL\.md$/i.test(name)) return false
        if (found || entry.originalSize > 65536 || entry.originalSize < 1)
          throw Error('请提供仅含一个有效 SKILL.md 的包')
        found = true
        return true
      },
    })
    const data = Object.values(entries)[0]
    if (data) instruction = strFromU8(data)
  } else if (/\.md$/i.test(file.name)) instruction = await file.text()
  if (!instruction.trim() || instruction.length > 24000) throw Error('缺少 SKILL.md 或指令超过 24000 字')
  const name =
    instruction
      .match(/^name:\s*(.+)/im)?.[1]
      ?.trim()
      .slice(0, 64) || file.name
  return { name, instruction, scripts }
}
