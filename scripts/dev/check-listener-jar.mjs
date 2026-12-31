import { createHash } from 'node:crypto'
import { createReadStream } from 'node:fs'
import { stat } from 'node:fs/promises'
import path from 'node:path'

const normalize = value => path.win32.normalize(value).toLowerCase()

async function digest(file) {
  const hash = createHash('sha256')
  for await (const chunk of createReadStream(file)) hash.update(chunk)
  return hash.digest('hex')
}

// dev.ps1 stages a copy to avoid locking target/ during a subsequent Maven build.
export async function checkListenerJar(root, service, target, commandLine, startedMs) {
  const match = /(?:^|\s)-jar\s+(?:"([^"]+)"|([^"\s]+))(?=\s|$)/i.exec(commandLine || '')
  const actual = match && normalize(match[1] || match[2])
  if (actual === normalize(target)) return null
  const short = service.slice('reachai-'.length, -'-service'.length)
  const staged = path.join(root, '.reachai', 'run', `${short}.jar`)
  if (actual !== normalize(staged)) return `expected -jar ${target} or ${staged}`
  try {
    const { mtimeMs } = await stat(staged)
    if (mtimeMs > startedMs) return 'staged JAR changed after listener startup'
    const [original, copy] = await Promise.all([digest(target), digest(staged)])
    if (original !== copy) return 'staged JAR differs from target, restart the service'
  } catch (error) {
    return `could not verify staged JAR: ${error.message}`
  }
  return null
}
