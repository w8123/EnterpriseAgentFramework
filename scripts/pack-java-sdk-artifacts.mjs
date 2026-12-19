import { createHash } from 'node:crypto'
import { copyFile, mkdir, readFile, stat, writeFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const scriptDir = dirname(fileURLToPath(import.meta.url))
const repositoryRoot = resolve(scriptDir, '..')
const checkOnly = process.argv[2] === '--check'
if (process.argv.length > (checkOnly ? 4 : 2)) {
  throw new Error('Usage: node scripts/pack-java-sdk-artifacts.mjs [--check [build-directory]]')
}
const buildRoot = checkOnly && process.argv[3] ? resolve(process.argv[3]) : repositoryRoot
const version = '1.0.0-SNAPSHOT'
const outputDir = resolve(
  repositoryRoot,
  'reachai-control-service',
  'src',
  'main',
  'resources',
  'ai-assist',
  'artifacts',
  'java-sdk',
)

const artifacts = [
  'reachai-capability-sdk',
  'reachai-workflow-jvm',
  'reachai-spring-boot2-starter',
].map(artifactId => ({
  artifactId,
  sourceJar: resolve(buildRoot, artifactId, 'target', `${artifactId}-${version}.jar`),
}))

function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex')
}

async function assertJar(path) {
  const details = await stat(path)
  if (!details.isFile() || details.size < 100) {
    throw new Error(`Java SDK JAR is missing or too small: ${path}`)
  }
  const bytes = await readFile(path)
  if (bytes[0] !== 0x50 || bytes[1] !== 0x4b) {
    throw new Error(`Java SDK artifact is not a ZIP/JAR: ${path}`)
  }
  return bytes
}

if (!checkOnly) await mkdir(outputDir, { recursive: true })

for (const artifact of artifacts) {
  const jarFileName = `${artifact.artifactId}-${version}.jar`
  const pomFileName = `${artifact.artifactId}-${version}.pom`
  const outputJar = resolve(outputDir, jarFileName)
  const outputPom = resolve(outputDir, pomFileName)

  const sourceBytes = await assertJar(artifact.sourceJar)
  const pomBytes = await readFile(outputPom)
  if (checkOnly) {
    // JARs are generated at build time. A clean checkout contains only their digests.
    for (const [file, bytes] of [[outputJar, sourceBytes], [outputPom, pomBytes]]) {
      const digest = (await readFile(`${file}.sha256`, 'utf8')).trim()
      if (sha256(bytes) !== digest) throw new Error(`Java SDK digest is stale: ${file}`)
    }
    const localJar = await readFile(outputJar).catch(error => {
      if (error.code !== 'ENOENT') throw error
    })
    if (localJar && !localJar.equals(sourceBytes)) throw new Error(`Java SDK download is stale: ${outputJar}`)
    console.log(`[check-java-sdk-artifacts] ${artifact.artifactId} OK`)
    continue
  }
  await copyFile(artifact.sourceJar, outputJar)
  await writeFile(`${outputJar}.sha256`, `${sha256(sourceBytes)}\n`, 'utf8')
  await writeFile(`${outputPom}.sha256`, `${sha256(pomBytes)}\n`, 'utf8')

  console.log(
    `[pack-java-sdk-artifacts] ${artifact.artifactId}:${version} jarSha256=${sha256(sourceBytes)} pomSha256=${sha256(pomBytes)}`,
  )
}
