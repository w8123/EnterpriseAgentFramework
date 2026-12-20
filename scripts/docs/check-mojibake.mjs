import { existsSync, readdirSync, readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { extname, join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

export const DEFAULT_SCAN_ROOTS = [
  'ai-admin-front',
  'services/reachai-control-service',
  'services/reachai-runtime-service',
  'services/reachai-capability-service',
  'services/reachai-knowledge-service',
  'services/reachai-model-service',
  'shared/ai-runtime-contract',
  'sdks/java/reachai-capability-sdk',
  'sdks/java/reachai-spring-boot2-starter',
  'sql',
  'docs',
]

export const TEXT_EXTENSIONS = new Set([
  '.java',
  '.js',
  '.mjs',
  '.ts',
  '.tsx',
  '.vue',
  '.xml',
  '.yml',
  '.yaml',
  '.properties',
  '.sql',
  '.md',
  '.json',
])

export const MOJIBAKE_PATTERN = /[鏁鎺绠椤鍚鐢鍙涓鏆浣璇寮瀵杩缂鑳妯宸鏈閾鐩浜淇搴浼鍏鍒澶瀹綰]|鈥|銆|€\uFFFD|閻|闁|濡|婵|鈹/

const SKIPPED_DIRS = new Set(['.git', 'node_modules', 'target', 'dist', 'dist-sdk', '.venv'])

function walkTextFiles(root, relativeDir) {
  const fullDir = join(root, relativeDir)
  if (!existsSync(fullDir)) return []
  const collected = []
  for (const entry of readdirSync(fullDir, { withFileTypes: true })) {
    const relativePath = relativeDir ? `${relativeDir}/${entry.name}` : entry.name
    if (entry.isDirectory()) {
      if (!SKIPPED_DIRS.has(entry.name)) {
        collected.push(...walkTextFiles(root, relativePath))
      }
      continue
    }
    if (entry.isFile() && TEXT_EXTENSIONS.has(extname(entry.name))) {
      collected.push(relativePath)
    }
  }
  return collected
}

export function collectScanFiles(root, { scanRoots = DEFAULT_SCAN_ROOTS, execFileSyncFn = execFileSync } = {}) {
  const existingRoots = scanRoots.filter((scanRoot) => existsSync(join(root, scanRoot)))
  if (existingRoots.length === 0) return []

  try {
    return execFileSyncFn('rg', ['--files', ...existingRoots], {
      cwd: root,
      encoding: 'utf8',
    })
      .split(/\r?\n/)
      .filter(Boolean)
      .filter((file) => TEXT_EXTENSIONS.has(extname(file)))
  } catch (error) {
    if (error?.code !== 'ENOENT') throw error
  }

  try {
    return execFileSyncFn(
      'git',
      ['ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', ...existingRoots],
      {
        cwd: root,
        encoding: 'utf8',
        maxBuffer: 32 * 1024 * 1024,
      },
    )
      .split('\0')
      .filter(Boolean)
      .filter((file) => TEXT_EXTENSIONS.has(extname(file)) && existsSync(join(root, file)))
  } catch (error) {
    if (error?.code !== 'ENOENT' && error?.status !== 128) throw error
  }

  return existingRoots.flatMap((scanRoot) => walkTextFiles(root, scanRoot))
}

export function scanMojibake(root, options = {}) {
  const fileList = collectScanFiles(root, options)
  const failures = []

  for (const file of fileList) {
    const content = readFileSync(join(root, file), 'utf8')
    const lines = content.split(/\r?\n/)
    lines.forEach((line, index) => {
      if (MOJIBAKE_PATTERN.test(line)) {
        failures.push(`${file}:${index + 1}: ${line.trim()}`)
      }
    })
  }

  return { fileCount: fileList.length, failures }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const { failures } = scanMojibake(process.cwd())
  if (failures.length) {
    console.error(`Detected likely mojibake in ${failures.length} line(s):`)
    console.error(failures.join('\n'))
    process.exit(1)
  }
  console.log('No likely mojibake patterns detected.')
}
