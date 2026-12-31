import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { dirname, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { compileStyle, parse as parseSfc } from '@vue/compiler-sfc'
import { parse as parseTemplate } from '@vue/compiler-dom'

const projectRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const srcRoot = resolve(projectRoot, 'src')

const rawOverlayAllowlist = new Set([
  'src/components/common/AppDialog.vue',
  'src/components/common/AppDrawer.vue',
])

// SDK 在外部业务系统内使用独立主题；调用确认区是表单内的警示，而非浮层。
const isolatedDialogAllowlist = new Map([
  ['src/sdk/EmbedMemoryPanel.vue', 'eaf-memory'],
  ['src/sdk/EmbedAiToolPanel.vue', 'eaf-aitool'],
  ['src/sdk/EmbedPageSharing.vue', 'sharing-panel'],
  ['src/views/capability/components/BusinessMethodInvocationPanel.vue', 'invocation-confirmation'],
  // 侧栏外观/个人设置弹层自带 glass-surface-overlay + backdrop-filter 磨砂配方，套用全局配方会改掉模糊半径
  ['src/components/common/AppSidebar.vue', 'sidebar-footer-popover'],
])

function normalizePath(file) {
  return relative(projectRoot, file).replaceAll('\\', '/')
}

function collectVueFiles(directory) {
  const files = []
  for (const entry of readdirSync(directory)) {
    const path = resolve(directory, entry)
    if (statSync(path).isDirectory()) files.push(...collectVueFiles(path))
    else if (entry.endsWith('.vue')) files.push(path)
  }
  return files
}

const errors = []
const rawOverlayPattern = /<el-(dialog|drawer)\b/
let customDialogCount = 0

for (const file of collectVueFiles(srcRoot)) {
  const code = readFileSync(file, 'utf8')
  const path = normalizePath(file)

  if (rawOverlayPattern.test(code) && !rawOverlayAllowlist.has(path)) {
    errors.push(`${path}: 普通业务弹层必须使用 AppDialog / AppDrawer`)
  }

  if (/<AppDialog\b/.test(code) && !/import\s+AppDialog\s+from\s+['"](?:@\/components\/common\/AppDialog|\.\/AppDialog)\.vue['"]/.test(code)) {
    errors.push(`${path}: 使用了 AppDialog，但没有从共享组件入口导入`)
  }

  if (/<AppDrawer\b/.test(code) && !/import\s+AppDrawer\s+from\s+['"](?:@\/components\/common\/AppDrawer|\.\/AppDrawer)\.vue['"]/.test(code)) {
    errors.push(`${path}: 使用了 AppDrawer，但没有从共享组件入口导入`)
  }

  // Match a complete static class token: market-page-header is a page-specific
  // hook on the shared PageHeader, not the retired page-header component.
  const hasLegacyHeader = [...code.matchAll(/(?:^|\s)class\s*=\s*["']([^"']*)["']/g)]
    .some(([, classes]) => classes.split(/\s+/).includes('page-header'))
  if (hasLegacyHeader) {
    errors.push(`${path}: 旧 page-header 骨架必须迁移到共享 PageHeader`)
  }

  const { descriptor } = parseSfc(code, { filename: file })
  if (descriptor.template) {
    const inspect = (node) => {
      if (node.type === 1) {
        const attr = name => node.props.find(prop => prop.type === 6 && prop.name === name)?.value?.content || ''
        const boundRole = node.props.find(prop => prop.type === 7 && prop.name === 'bind'
          && prop.arg?.isStatic && prop.arg.content === 'role')?.exp?.content
        const mayOpenDialog = boundRole && /(['"])(?:dialog|alertdialog)\1/.test(boundRole)
        if (['dialog', 'alertdialog'].includes(attr('role')) || mayOpenDialog) {
          customDialogCount++
          const classes = `${attr('class')} ${attr('popper-class')}`.split(/\s+/)
          const isolatedClass = isolatedDialogAllowlist.get(path)
          if (!classes.includes('app-frosted-overlay') && !(isolatedClass && classes.includes(isolatedClass))) {
            errors.push(`${path}: 自定义弹层必须复用 app-frosted-overlay 磨砂材质，独立嵌入场景需显式登记`)
          }
        }
      }
      for (const child of node.children || []) inspect(child)
    }
    inspect(parseTemplate(descriptor.template.content))
  }
}

for (const path of rawOverlayAllowlist) {
  const file = resolve(projectRoot, path)
  if (!existsSync(file)) {
    errors.push(`${path}: 裸弹层允许项对应文件不存在`)
    continue
  }
  if (!rawOverlayPattern.test(readFileSync(file, 'utf8'))) {
    errors.push(`${path}: 裸弹层允许项已经不再需要，请从 allowlist 删除`)
  }
}

const theme = readFileSync(resolve(srcRoot, 'styles/theme.scss'), 'utf8')
if (/\.el-(dialog|drawer|overlay)\b/.test(theme)) {
  errors.push('src/styles/theme.scss: 主题文件不得重新接管弹窗、抽屉或遮罩层皮肤')
}

const overlayFile = 'src/styles/_overlays.scss'
const { rawResult, errors: styleErrors } = compileStyle({
  source: readFileSync(resolve(projectRoot, overlayFile), 'utf8'),
  filename: overlayFile,
  id: 'shared-overlays',
  preprocessLang: 'scss',
})
if (styleErrors.length) throw styleErrors[0]
const rules = []
rawResult.root.walkRules(rule => rules.push(rule))
const selectors = new Set(rules.flatMap(rule => rule.selectors))
for (const selector of [
  '.app-dialog.el-dialog',
  '.app-drawer.el-drawer',
  '.el-message-box',
  '.app-frosted-overlay.el-popper.is-light',
  '.el-overlay',
]) {
  if (!selectors.has(selector)) {
    errors.push(`src/styles/_overlays.scss: 缺少共享覆盖层契约 ${selector}`)
  }
}

function expectOverlayDeclaration(selector, property, expected, media) {
  const values = rules
    .filter(rule => rule.selectors.includes(selector) && (media
      ? rule.parent.name === 'media' && rule.parent.params === media
      : rule.parent === rawResult.root))
    .flatMap(rule => rule.nodes.filter(node => node.type === 'decl' && node.prop === property))
  if (values.length !== 1 || values[0].value !== expected || values[0].important) {
    errors.push(`${overlayFile}: ${media || '默认'} ${selector} 必须唯一声明 ${property}: ${expected}`)
  }
}

const dialogBody = '.app-dialog.el-dialog .el-dialog__body'
expectOverlayDeclaration(dialogBody, 'overflow', 'auto')
expectOverlayDeclaration(dialogBody, 'overscroll-behavior', 'contain')
expectOverlayDeclaration(dialogBody, 'max-block-size', 'min(70vh, 44rem)')
expectOverlayDeclaration(dialogBody, 'max-block-size', 'none', '(max-width: 600px)')
expectOverlayDeclaration('.app-dialog.el-dialog.is-fullscreen .el-dialog__body', 'max-block-size', 'none')
for (const selector of ['.app-dialog.el-dialog', '.app-drawer.el-drawer', '.el-message-box']) {
  expectOverlayDeclaration(selector, 'background', 'var(--surface-fallback-overlay)', '(prefers-reduced-transparency: reduce)')
  expectOverlayDeclaration(selector, 'background', 'Canvas', '(forced-colors: active)')
}
for (const area of ['.main-content', '.sidebar-aside']) {
  expectOverlayDeclaration('body.el-popup-parent--hidden ' + area, 'overflow', 'hidden')
}
if ([...selectors].some(selector => selector.includes('.app-dialog__body--delegated-scroll'))) {
  errors.push(`${overlayFile}: 不得恢复已退役的正文委托滚动样式`)
}

const components = readFileSync(resolve(srcRoot, 'styles/_components.scss'), 'utf8')
if (/\.el-message-box\s*\{/.test(components)) {
  errors.push('src/styles/_components.scss: 确认框材质必须由 _overlays.scss 统一管理')
}

if (errors.length > 0) {
  console.error('Overlay migration contract failed:')
  for (const error of errors) console.error(`- ${error}`)
  process.exit(1)
}

console.log(`Overlay migration contract passed (${rawOverlayAllowlist.size} native adapters, ${customDialogCount} custom dialog declarations checked).`)
