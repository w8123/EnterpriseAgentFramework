import ts from 'typescript'
import { createHash } from 'node:crypto'
import { packPlugin } from './index.mjs'

// Only walk syntax. No dynamic import, module resolution, build scripts, eval or source execution.
function requireShape(ok, reason) {
  if (!ok) throw Error('DSH 需要人工适配：' + reason)
}

function properties(node, keys) {
  requireShape(node && ts.isObjectLiteralExpression(node), '需要静态对象')
  const fields = new Map()
  for (const field of node.properties) {
    const key = field.name?.text
    requireShape(keys.includes(key) && !fields.has(key) &&
      (ts.isPropertyAssignment(field) || ts.isMethodDeclaration(field)), '未知、动态或重复字段 ' + key)
    fields.set(key, ts.isMethodDeclaration(field) ? field : field.initializer)
  }
  return Object.fromEntries(fields)
}
function literal(node) {
  requireShape(node && ts.isStringLiteral(node), '需要字符串字面量')
  return node.text
}

function call(node, name) {
  requireShape(node && ts.isCallExpression(node) && node.expression.getText() === name &&
    node.arguments.length === 1 && !node.questionDotToken, '需要 ' + name)
  return node.arguments[0]
}

function parameter(node) {
  requireShape(node?.parameters?.length === 1 && ts.isIdentifier(node.parameters[0].name) &&
    !node.parameters[0].initializer && !node.parameters[0].dotDotDotToken, '只支持一个普通参数')
  return node.parameters[0].name.text
}

// Re-emit a small expression language from values. Never concatenate untrusted source into the runner.
function expression(node, arg, params) {
  const emit = part => expression(part, arg, params)
  if (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node)) return JSON.stringify(node.text)
  if (ts.isNumericLiteral(node) && Number.isFinite(Number(node.text))) return JSON.stringify(Number(node.text))
  if (ts.isParenthesizedExpression(node)) return emit(node.expression)
  if (ts.isPropertyAccessExpression(node) && ts.isIdentifier(node.expression) &&
    node.expression.text === arg && !node.questionDotToken && Object.hasOwn(params, node.name.text)) {
    return 'args[' + JSON.stringify(node.name.text) + ']'
  }
  if (ts.isTemplateExpression(node)) {
    return '(' + JSON.stringify(node.head.text) + node.templateSpans.map(span =>
      ' + (' + emit(span.expression) + ') + ' + JSON.stringify(span.literal.text)).join('') + ')'
  }
  if (ts.isBinaryExpression(node)) {
    const op = ts.tokenToString(node.operatorToken.kind)
    requireShape(['+', '-', '*', '/', '%'].includes(op), '不支持该运算符')
    return '(' + emit(node.left) + ' ' + op + ' ' + emit(node.right) + ')'
  }
  throw Error('DSH 需要人工适配：execute 仅支持参数、常量、字符串模板和基本算术')
}

export function adaptDsh(source, id, version, target = 'skill') {
  requireShape(['skill', 'tool', 'extensions'].includes(target), '未知适配目标')
  requireShape(Buffer.byteLength(source) <= 128 * 1024, '单文件不能超过 128 KiB')
  const file = ts.createSourceFile('tool.ts', source, ts.ScriptTarget.ESNext, true)
  requireShape(!file.parseDiagnostics.length, 'TypeScript 语法不正确')
  let apply, injected, toolImport, pluginName
  for (const stmt of file.statements) {
    if (ts.isImportDeclaration(stmt)) {
      const pkg = literal(stmt.moduleSpecifier)
      if (stmt.importClause?.isTypeOnly && pkg === '@deepseek-ai/cordis') continue
      const binding = stmt.importClause?.namedBindings
      requireShape(!toolImport && pkg === '@deepseek-ai/dsh-tools' && binding && ts.isNamedImports(binding) &&
        !stmt.importClause.name && binding.elements.length === 1 && binding.elements[0].getText() === 'defineTool',
      '依赖外部模块或其他 DSH 组件')
      toolImport = true
    } else if (ts.isFunctionDeclaration(stmt) && stmt.name?.text === 'apply' && !apply) {
      apply = stmt
    } else if (ts.isVariableStatement(stmt) && stmt.declarationList.declarations.length === 1) {
      const decl = stmt.declarationList.declarations[0]
      if (decl.name.text === 'name' && !pluginName) pluginName = literal(decl.initializer)
      else if (decl.name.text === 'inject' && !injected) {
        const deps = decl.initializer
        requireShape(deps && ts.isArrayLiteralExpression(deps) && deps.elements.length === 1 &&
          literal(deps.elements[0]) === 'tools', '仅允许依赖 tools 服务')
        injected = true
      } else throw Error('DSH 需要人工适配：未知顶层声明')
    } else throw Error('DSH 需要人工适配：不支持顶层执行或额外声明')
  }
  requireShape(injected && toolImport && apply?.body?.statements.length === 1, '需要单个工具注册函数')
  const registration = call(apply.body.statements[0].expression, parameter(apply) + '.tools.register')
  const tool = properties(call(registration, 'defineTool'), ['name', 'description', 'parameters', 'output', 'execute'])
  const name = literal(tool.name)
  requireShape(/^[a-z][a-z0-9-]{0,47}$/.test(name), '工具名必须是小写短横线标识')
  const description = literal(tool.description)
  requireShape(description.trim() && description.length <= 360 && !/[\r\n]/.test(description), '说明过长或为空')
  const params = Object.create(null)
  const labels = Object.create(null)
  requireShape(tool.parameters && ts.isObjectLiteralExpression(tool.parameters), '需要参数定义')
  for (const field of tool.parameters.properties) {
    const key = field.name?.text
    requireShape(ts.isPropertyAssignment(field) && /^[a-zA-Z][a-zA-Z0-9_]{0,47}$/.test(key ?? '') &&
      !Object.hasOwn(params, key) && !['constructor', 'prototype'].includes(key), '参数名无效或重复')
    const spec = properties(field.initializer, ['type', 'required', 'description'])
    const type = literal(spec.type)
    requireShape(['string', 'number', 'boolean'].includes(type) && spec.required?.kind === ts.SyntaxKind.TrueKeyword,
      '只支持必填的字符串、数字和布尔值')
    params[key] = type
    if (target === 'extensions') {
      const label = spec.description ? literal(spec.description).trim() : ''
      labels[key] = label && label.length <= 48 && !/[\u0000-\u001f\u007f-\u009f]/.test(label) ? label : key
    }
  }
  const output = properties(tool.output, ['schema', 'render'])
  const type = literal(properties(output.schema, ['type']).type)
  requireShape(['string', 'number'].includes(type), '只支持字符串或数字结果')
  if (output.render) {
    const render = output.render
    requireShape(ts.isArrowFunction(render) && render.parameters.length === 2 && ts.isArrayLiteralExpression(render.body)
      && render.body.elements.length === 1, '不支持自定义渲染')
    const rendered = properties(render.body.elements[0], ['type', 'text'])
    requireShape(literal(rendered.type) === 'text' && rendered.text && ts.isIdentifier(rendered.text)
      && rendered.text.text === render.parameters[1].name.text, '不支持自定义渲染')
  }
  const arg = parameter(tool.execute)
  const statement = tool.execute.body?.statements?.[0]
  requireShape(statement && ts.isReturnStatement(statement) && statement.expression &&
    tool.execute.body.statements.length === 1 && !tool.execute.asteriskToken, 'execute 必须只返回一个表达式')
  const code = expression(statement.expression, arg, params)
  const digest = createHash('sha256').update(source).digest('hex')
  if (target === 'tool' || target === 'extensions') {
    const example = Object.fromEntries(Object.entries(params).map(([key, t]) =>
      [key, t === 'number' ? 1 : t === 'string' ? '' : false]))
    const main = [
      '// DSH SHA-256 ' + digest,
      'function main(args) {',
      ...Object.entries(params).map(([key, t]) =>
        '  if (typeof args[' + JSON.stringify(key) + '] !== "' + t + '") throw Error("Invalid input")'),
      '  var result = ' + code,
      '  if (typeof result !== "' + type + '" || (typeof result === "number" && !isFinite(result))) throw Error("Invalid result")',
      '  return { result: result }',
      '}', '',
    ].join('\n')
    const contributes = [
      { id: name, kind: 'tool', title: name, content: { runtime: 'javascript', example, output: type, code: main } },
    ]
    if (target === 'extensions') {
      contributes.push(
        { id: name === 'agent-tool' ? 'call-tool' : 'agent-tool', kind: 'agentTool', title: name + ' · Agent 工具',
          content: { tool: name, name: 'plugin_' + name.replaceAll('-', '_'), description } },
        { id: name === 'tool-page' ? 'open-page' : 'tool-page', kind: 'page', title: name + ' · 计算表单',
          content: { tool: name, description, fields: labels, resultLabel: '计算结果' } },
      )
    }
    return packPlugin({ id, name, version, description, contributes })
  }
  const runner = [
    "'use strict'",
    'const args = JSON.parse(require("node:fs").readFileSync(0, "utf8"))',
    'const params = ' + JSON.stringify(params),
    'if (!args || Array.isArray(args) || typeof args !== "object" || Object.keys(args).length !== Object.keys(params).length ||',
    '    Object.entries(params).some(([k, t]) => !Object.hasOwn(args, k) || typeof args[k] !== t)) throw Error("Invalid arguments")',
    'const result = ' + code,
    'if (typeof result !== "' + type + '" || (typeof result === "number" && !Number.isFinite(result))) throw Error("Invalid result")',
    'console.log(JSON.stringify({ result }))', '',
  ].join('\n')
  const guide = ['---', 'name: ' + name, 'description: ' + JSON.stringify(description), 'metadata:',
    '  version: "' + version + '"', '---', '', '通过 execute_skill_script 运行已审核的 scripts/tool.cjs。只向 stdin 传入一个 JSON 对象。',
    '必填参数和类型为 ' + JSON.stringify(params) + '。读取返回的 result 字段。缺少参数时先询问。',
    '', 'DSH 源文件 SHA-256 ' + digest, ''].join('\n')
  return packPlugin({ id, name, version, description, contributes: [
    { id: name, kind: 'skill', title: name, content: { 'SKILL.md': guide, 'scripts/tool.cjs': runner } },
  ] })
}
