import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { baseParse, compile as compileDom } from '@vue/compiler-dom'
import { compileScript, compileStyleAsync, compileTemplate, parse } from '@vue/compiler-sfc'
import * as sass from 'sass'
import ts from 'typescript'

const root = process.cwd()
const failures = []

function readNormalizedUtf8(path) {
  return readFileSync(path, 'utf8').replace(/\r\n?/g, '\n')
}

const componentFiles = [
  'src/components/common/glassWorkbench.ts',
  'src/components/common/PageHeader.vue',
  'src/components/common/MetricStrip.vue',
  'src/components/common/WorkbenchPanel.vue',
  'src/components/common/FilterBar.vue',
  'src/components/common/DataTableShell.vue',
  'src/components/common/StatusTag.vue',
  'src/components/common/MetricIconBg.vue',
  'src/components/CommonStatusTag.vue',
  'src/components/common/AppDialog.vue',
  'src/components/common/AppDrawer.vue',
]

const foundationTokenFiles = [
  'src/styles/tokens/_brand.scss',
  'src/styles/tokens/_semantic.scss',
  'src/styles/tokens/_density.scss',
  'src/styles/tokens/_layout.scss',
]
const foundationCssVariables = new Set()
for (const relativePath of foundationTokenFiles) {
  const absolutePath = resolve(root, relativePath)
  if (!existsSync(absolutePath)) {
    failures.push(`${relativePath} foundation token source is missing`)
    continue
  }
  const source = readNormalizedUtf8(absolutePath)
  for (const match of source.matchAll(/(?:^|[;{])\s*(--[-a-zA-Z0-9_]+)\s*:/g)) {
    foundationCssVariables.add(match[1])
  }
}

function formatCompilerError(error) {
  if (typeof error === 'string') return error
  if (error instanceof Error) return error.message
  if (error && typeof error.message === 'string') return error.message
  return JSON.stringify(error)
}

function normalizeWhitespace(value) {
  return value.replace(/\s+/g, ' ').trim()
}

function compiledSelectorHeaders(css) {
  const selectors = []
  for (const match of css.matchAll(/([^{}]+)\{/g)) {
    const header = normalizeWhitespace(match[1])
    if (header && !header.startsWith('@')) selectors.push(header)
  }
  return selectors
}

function compiledDeclarations(css) {
  const declarations = []
  const pattern =
    /(?:^|[;{])\s*((?:--|[-a-zA-Z_])[-a-zA-Z0-9_]*)\s*:\s*([^;{}]+?)\s*(?=;)/g
  for (const match of css.matchAll(pattern)) {
    declarations.push({
      property: match[1].toLowerCase(),
      value: normalizeWhitespace(match[2]),
    })
  }
  return declarations
}

function forbiddenColorLiterals(value) {
  const withoutAllowedTokenRgb = value.replace(
    /rgb\(\s*var\(\s*(--[-a-zA-Z0-9_]+)\s*\)\s*\/\s*(?:\d*\.?\d+%?|var\(\s*--[-a-zA-Z0-9_]+\s*\))\s*\)/gi,
    (literal, variable) => (foundationCssVariables.has(variable) ? '' : literal),
  )
  const literals = [
    ...withoutAllowedTokenRgb.matchAll(/#[0-9a-f]{3,8}\b/gi),
    ...withoutAllowedTokenRgb.matchAll(/\b(?:rgb|rgba|hsl|hsla)\s*\([^;{}]*?\)/gi),
  ].map((match) => normalizeWhitespace(match[0]))
  return [...new Set(literals)]
}

function isTokenBoxShadow(value) {
  return /^var\(\s*--[-a-zA-Z0-9_]+\s*\)$/i.test(value)
}

function isNamedPresentationReset(selector, value, presentationReset) {
  if (value !== 'none' || !presentationReset) return false
  const [className, presentation] = presentationReset
  const unscopedSelector = selector.replace(/\[data-v-[^\]]+\]/g, '')
  return [
    `.${className}[data-presentation='${presentation}']`,
    `.${className}[data-presentation="${presentation}"]`,
    `.${className}[data-presentation=${presentation}]`,
  ].includes(unscopedSelector)
}

function compileSassSyntax(style, label, localFailures) {
  if (style.lang !== 'scss' && style.lang !== 'sass') return
  try {
    sass.compileString(style.content, {
      syntax: style.lang === 'sass' ? 'indented' : 'scss',
      style: 'expanded',
    })
  } catch (error) {
    localFailures.push(`${label} Sass compile failed: ${formatCompilerError(error)}`)
  }
}

async function validateCommonSfc(source, label, options = {}) {
  const localFailures = []
  const allowedVariables = new Set(options.allowedVariables ?? [])
  const allowThemeSelectors = options.allowThemeSelectors === true
  const allowColorLiterals = options.allowColorLiterals === true
  const allowBackdropFilter = options.allowBackdropFilter === true
  const allowLiteralBoxShadow = options.allowLiteralBoxShadow === true
  let parsed
  try {
    parsed = parse(source, { filename: label })
  } catch (error) {
    localFailures.push(`${label} Vue parse failed: ${formatCompilerError(error)}`)
    return localFailures
  }

  for (const error of parsed.errors) {
    localFailures.push(`${label} Vue parse failed: ${formatCompilerError(error)}`)
  }
  if (parsed.errors.length > 0) return localFailures

  const { descriptor } = parsed
  if (descriptor.scriptSetup) {
    try {
      compileScript(descriptor, { id: `glass-component-${label}` })
    } catch (error) {
      localFailures.push(`${label} script compile failed: ${formatCompilerError(error)}`)
    }
  }

  if (descriptor.template) {
    const compiledTemplate = compileTemplate({
      source: descriptor.template.content,
      filename: label,
      id: `data-v-glass-component-${label}`,
      scoped: descriptor.styles.some((style) => style.scoped),
    })
    for (const error of compiledTemplate.errors) {
      localFailures.push(`${label} template compile failed: ${formatCompilerError(error)}`)
    }
  }

  for (const [index, style] of descriptor.styles.entries()) {
    const styleLabel = `${label} compiled style ${index + 1}`
    compileSassSyntax(style, styleLabel, localFailures)

    let compiled
    try {
      compiled = await compileStyleAsync({
        source: style.content,
        filename: label,
        id: `data-v-glass-component-${index + 1}`,
        scoped: style.scoped,
        preprocessLang: style.lang,
      })
    } catch (error) {
      localFailures.push(`${styleLabel} compile failed: ${formatCompilerError(error)}`)
      continue
    }

    for (const error of compiled.errors) {
      localFailures.push(`${styleLabel} compile failed: ${formatCompilerError(error)}`)
    }
    if (compiled.errors.length > 0) continue

    for (const selector of compiledSelectorHeaders(compiled.code)) {
      if (!allowThemeSelectors && /\[data-(?:theme|brand)\b/i.test(selector)) {
        localFailures.push(
          `${styleLabel} must not own page theme or brand selector ${selector}`,
        )
      }
    }

    const referencedVariables = new Set(
      [...compiled.code.matchAll(/var\(\s*(--[-a-zA-Z0-9_]+)/g)].map((match) => match[1]),
    )
    for (const variable of referencedVariables) {
      if (!foundationCssVariables.has(variable) && !allowedVariables.has(variable)) {
        localFailures.push(`${styleLabel} references undeclared CSS variable ${variable}`)
      }
    }

    for (const { selector, property, value } of compiledRules([compiled.code]).flatMap(
      ({ selector, declarations }) => declarations.map((declaration) => ({ selector, ...declaration })),
    )) {
      const isPresentationReset = isNamedPresentationReset(selector, value, options.presentationReset)
      if (!allowColorLiterals) {
        for (const literal of forbiddenColorLiterals(value)) {
          localFailures.push(`${styleLabel} must not contain color literal ${literal}`)
        }
      }
      if (
        !allowBackdropFilter &&
        (property === 'backdrop-filter' || property === '-webkit-backdrop-filter') &&
        !isPresentationReset
      ) {
        localFailures.push(`${styleLabel} must not declare ${property}`)
      }
      if (
        !allowLiteralBoxShadow &&
        (property === 'box-shadow' || property === '-webkit-box-shadow') &&
        !isTokenBoxShadow(value) &&
        !isPresentationReset
      ) {
        localFailures.push(`${styleLabel} must not contain literal ${property}: ${value}`)
      }
    }
  }

  return localFailures
}

function hasExportModifier(statement) {
  return statement.modifiers?.some((modifier) => modifier.kind === ts.SyntaxKind.ExportKeyword)
}

function exportedNames(statement) {
  if (!hasExportModifier(statement)) return []
  if (
    ts.isTypeAliasDeclaration(statement) ||
    ts.isFunctionDeclaration(statement) ||
    ts.isClassDeclaration(statement) ||
    ts.isInterfaceDeclaration(statement) ||
    ts.isEnumDeclaration(statement)
  ) {
    return statement.name ? [statement.name.text] : ['default']
  }
  if (ts.isVariableStatement(statement)) {
    return statement.declarationList.declarations.flatMap((declaration) =>
      ts.isIdentifier(declaration.name) ? [declaration.name.text] : [],
    )
  }
  return ['unsupported-export']
}

function typeAlias(sourceFile, name) {
  return sourceFile.statements.find(
    (statement) => ts.isTypeAliasDeclaration(statement) && statement.name.text === name,
  )
}

function interfaceDeclaration(sourceFile, name) {
  return sourceFile.statements.find(
    (statement) => ts.isInterfaceDeclaration(statement) && statement.name.text === name,
  )
}

function isTypeReference(node, name) {
  return Boolean(
    node &&
      ts.isTypeReferenceNode(node) &&
      ts.isIdentifier(node.typeName) &&
      node.typeName.text === name,
  )
}

function isNullTypeNode(node) {
  return Boolean(
    node && ts.isLiteralTypeNode(node) && node.literal.kind === ts.SyntaxKind.NullKeyword,
  )
}

function isStringOrNumberType(node) {
  return Boolean(
    node &&
      ts.isUnionTypeNode(node) &&
      node.types.length === 2 &&
      node.types[0].kind === ts.SyntaxKind.StringKeyword &&
      node.types[1].kind === ts.SyntaxKind.NumberKeyword,
  )
}

function validatesMetricStripItem(sourceFile) {
  const declaration = interfaceDeclaration(sourceFile, 'MetricStripItem')
  if (!declaration || !hasExportModifier(declaration) || declaration.members.length !== 6) return false
  const expected = [
    ['key', false, (node) => node?.kind === ts.SyntaxKind.StringKeyword],
    ['label', false, (node) => node?.kind === ts.SyntaxKind.StringKeyword],
    ['value', false, isStringOrNumberType],
    ['hint', true, (node) => node?.kind === ts.SyntaxKind.StringKeyword],
    ['tone', true, (node) => isTypeReference(node, 'MetricTone')],
    ['iconKey', true, (node) => node?.kind === ts.SyntaxKind.StringKeyword],
  ]
  return expected.every(([name, optional, matches]) => {
    const member = declaration.members.find(
      (candidate) =>
        ts.isPropertySignature(candidate) && candidate.name && nodeName(candidate.name) === name,
    )
    return Boolean(
      member &&
        ts.isPropertySignature(member) &&
        Boolean(member.questionToken) === optional &&
        matches(member.type),
    )
  })
}

function stringLiteralUnionValues(typeNode) {
  if (!typeNode || !ts.isUnionTypeNode(typeNode)) return null
  const values = []
  for (const member of typeNode.types) {
    if (!ts.isLiteralTypeNode(member) || !ts.isStringLiteral(member.literal)) return null
    values.push(member.literal.text)
  }
  return values
}

function arraysEqual(actual, expected) {
  return actual?.length === expected.length && actual.every((value, index) => value === expected[index])
}

async function validateGlassWorkbench(source, label) {
  const localFailures = []
  const sourceFile = ts.createSourceFile(label, source, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  for (const diagnostic of sourceFile.parseDiagnostics) {
    localFailures.push(`${label} TypeScript parse failed: ${formatCompilerError(diagnostic.messageText)}`)
  }
  if (sourceFile.parseDiagnostics.length > 0) return localFailures

  const actualExports = sourceFile.statements.flatMap(exportedNames).sort()
  const expectedExports = [
    'MetricStripItem',
    'MetricTone',
    'StatusTone',
    'WorkbenchDensity',
    'densityClass',
  ].sort()
  if (!arraysEqual(actualExports, expectedExports)) {
    localFailures.push(
      `${label} must preserve the shared glassWorkbench exports`,
    )
  }

  if (!validatesMetricStripItem(sourceFile)) {
    localFailures.push(
      `${label} must export the exact MetricStripItem key/label/value/hint/tone/iconKey interface`,
    )
  }

  const workbenchDensity = typeAlias(sourceFile, 'WorkbenchDensity')
  if (
    !workbenchDensity ||
    !arraysEqual(stringLiteralUnionValues(workbenchDensity.type), [
      'compact',
      'comfortable',
      'spacious',
    ])
  ) {
    localFailures.push(
      `${label} must export WorkbenchDensity = 'compact' | 'comfortable' | 'spacious'`,
    )
  }

  const statusTone = typeAlias(sourceFile, 'StatusTone')
  if (
    !statusTone ||
    !arraysEqual(stringLiteralUnionValues(statusTone.type), [
      'success',
      'warning',
      'danger',
      'info',
      'neutral',
    ])
  ) {
    localFailures.push(
      `${label} must export StatusTone = 'success' | 'warning' | 'danger' | 'info' | 'neutral'`,
    )
  }

  const metricTone = typeAlias(sourceFile, 'MetricTone')
  const metricMembers = metricTone && ts.isUnionTypeNode(metricTone.type) ? metricTone.type.types : []
  if (
    metricMembers.length !== 2 ||
    !ts.isTypeReferenceNode(metricMembers[0]) ||
    !ts.isIdentifier(metricMembers[0].typeName) ||
    metricMembers[0].typeName.text !== 'StatusTone' ||
    !ts.isLiteralTypeNode(metricMembers[1]) ||
    !ts.isStringLiteral(metricMembers[1].literal) ||
    metricMembers[1].literal.text !== 'brand'
  ) {
    localFailures.push(`${label} must export MetricTone = StatusTone | 'brand'`)
  }

  const helper = sourceFile.statements.find(
    (statement) => ts.isFunctionDeclaration(statement) && statement.name?.text === 'densityClass',
  )
  const helperParameter = helper?.parameters[0]
  const helperReturnType = helper?.type
  const helperReturn = helper?.body?.statements[0]
  if (
    !helper ||
    helper.parameters.length !== 1 ||
    !helperParameter ||
    !ts.isIdentifier(helperParameter.name) ||
    helperParameter.name.text !== 'density' ||
    !helperParameter.type ||
    !ts.isTypeReferenceNode(helperParameter.type) ||
    !ts.isIdentifier(helperParameter.type.typeName) ||
    helperParameter.type.typeName.text !== 'WorkbenchDensity' ||
    !helperReturnType ||
    !ts.isTemplateLiteralTypeNode(helperReturnType) ||
    helperReturnType.head.text !== 'density-' ||
    helperReturnType.templateSpans.length !== 1 ||
    !ts.isTypeReferenceNode(helperReturnType.templateSpans[0].type) ||
    !ts.isIdentifier(helperReturnType.templateSpans[0].type.typeName) ||
    helperReturnType.templateSpans[0].type.typeName.text !== 'WorkbenchDensity' ||
    helperReturnType.templateSpans[0].literal.text !== '' ||
    helper.body?.statements.length !== 1 ||
    !helperReturn ||
    !ts.isReturnStatement(helperReturn) ||
    !helperReturn.expression ||
    !ts.isTemplateExpression(helperReturn.expression) ||
    helperReturn.expression.head.text !== 'density-' ||
    helperReturn.expression.templateSpans.length !== 1 ||
    !ts.isIdentifier(helperReturn.expression.templateSpans[0].expression) ||
    helperReturn.expression.templateSpans[0].expression.text !== 'density' ||
    helperReturn.expression.templateSpans[0].literal.text !== ''
  ) {
    localFailures.push(
      `${label} densityClass must map WorkbenchDensity to \`density-${'${WorkbenchDensity}'}\``,
    )
    return localFailures
  }

  const transpiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
    reportDiagnostics: true,
  })
  for (const diagnostic of transpiled.diagnostics ?? []) {
    if (diagnostic.category === ts.DiagnosticCategory.Error) {
      localFailures.push(
        `${label} TypeScript compile failed: ${formatCompilerError(diagnostic.messageText)}`,
      )
    }
  }
  if (localFailures.length > 0) return localFailures

  try {
    const moduleUrl = `data:text/javascript;base64,${Buffer.from(transpiled.outputText).toString('base64')}`
    const module = await import(moduleUrl)
    for (const density of ['compact', 'comfortable', 'spacious']) {
      const actual = module.densityClass(density)
      if (actual !== `density-${density}`) {
        localFailures.push(
          `${label} densityClass('${density}') must return 'density-${density}', got '${actual}'`,
        )
      }
    }
  } catch (error) {
    localFailures.push(`${label} densityClass behavior probe failed: ${formatCompilerError(error)}`)
  }

  return localFailures
}

function unwrapExpression(node) {
  let current = node
  while (
    current &&
    (ts.isParenthesizedExpression(current) ||
      ts.isAsExpression(current) ||
      ts.isTypeAssertionExpression(current) ||
      ts.isNonNullExpression(current) ||
      ts.isSatisfiesExpression(current))
  ) {
    current = current.expression
  }
  return current
}

function parseTypeScript(source, label, localFailures) {
  const sourceFile = ts.createSourceFile(label, source, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  for (const diagnostic of sourceFile.parseDiagnostics) {
    localFailures.push(`${label} TypeScript AST parse failed: ${formatCompilerError(diagnostic.messageText)}`)
  }
  return sourceFile
}

function findVariableDeclaration(sourceFile, name) {
  for (const statement of sourceFile.statements) {
    if (!ts.isVariableStatement(statement)) continue
    for (const declaration of statement.declarationList.declarations) {
      if (ts.isIdentifier(declaration.name) && declaration.name.text === name) return declaration
    }
  }
  return undefined
}

function isNamedCall(node, name) {
  const expression = unwrapExpression(node)
  if (!expression) return false
  return (
    ts.isCallExpression(expression) &&
    ts.isIdentifier(unwrapExpression(expression.expression)) &&
    unwrapExpression(expression.expression).text === name
  )
}

function callExpression(node, name) {
  const expression = unwrapExpression(node)
  return isNamedCall(expression, name) ? expression : undefined
}

function nodeName(node) {
  return ts.isIdentifier(node) || ts.isStringLiteral(node) ? node.text : undefined
}

function propsContract(sourceFile) {
  const declaration = findVariableDeclaration(sourceFile, 'props')
  const defaultsCall = callExpression(declaration?.initializer, 'withDefaults')
  const definePropsCall = defaultsCall
    ? callExpression(defaultsCall.arguments[0], 'defineProps')
    : callExpression(declaration?.initializer, 'defineProps')
  const typeLiteral = definePropsCall?.typeArguments?.[0]
  const defaults = unwrapExpression(defaultsCall?.arguments[1])
  return {
    typeLiteral: typeLiteral && ts.isTypeLiteralNode(typeLiteral) ? typeLiteral : undefined,
    defaults: defaults && ts.isObjectLiteralExpression(defaults) ? defaults : undefined,
  }
}

function typeMember(typeLiteral, name) {
  return typeLiteral?.members.find(
    (member) => ts.isPropertySignature(member) && member.name && nodeName(member.name) === name,
  )
}

function typeNodeMatches(node, expected) {
  if (expected === 'string') return node?.kind === ts.SyntaxKind.StringKeyword
  if (expected === 'number') return node?.kind === ts.SyntaxKind.NumberKeyword
  if (expected === 'boolean') return node?.kind === ts.SyntaxKind.BooleanKeyword
  if (expected === 'string | number') return isStringOrNumberType(node)
  if (['WorkbenchDensity', 'StatusTone', 'MetricTone'].includes(expected)) {
    return isTypeReference(node, expected)
  }
  if (expected === 'MetricStripItem[]') {
    return Boolean(node && ts.isArrayTypeNode(node) && isTypeReference(node.elementType, 'MetricStripItem'))
  }
  if (expected === 'WizardStep[]') {
    return Boolean(node && ts.isArrayTypeNode(node) && isTypeReference(node.elementType, 'WizardStep'))
  }
  if (expected === 'number[]') {
    return Boolean(node && ts.isArrayTypeNode(node) && node.elementType.kind === ts.SyntaxKind.NumberKeyword)
  }
  if (expected === 'string | null') {
    return Boolean(
      node &&
        ts.isUnionTypeNode(node) &&
        node.types.length === 2 &&
        node.types[0].kind === ts.SyntaxKind.StringKeyword &&
        isNullTypeNode(node.types[1]),
    )
  }
  if (Array.isArray(expected)) return arraysEqual(stringLiteralUnionValues(node), expected)
  return false
}

function hasTypedProp(contract, name, expectedType, optional) {
  const member = typeMember(contract.typeLiteral, name)
  return Boolean(
    member && Boolean(member.questionToken) === optional && typeNodeMatches(member.type, expectedType),
  )
}

function hasExactTypedProps(contract, expected) {
  return Boolean(
    contract.typeLiteral &&
      contract.typeLiteral.members.length === expected.length &&
      expected.every(([name, type, optional]) => hasTypedProp(contract, name, type, optional)),
  )
}

function emitContract(sourceFile) {
  const declaration = findVariableDeclaration(sourceFile, 'emit')
  const defineEmitsCall = callExpression(declaration?.initializer, 'defineEmits')
  const typeLiteral = defineEmitsCall?.typeArguments?.[0]
  return typeLiteral && ts.isTypeLiteralNode(typeLiteral) ? typeLiteral : undefined
}

function tupleElementType(element) {
  return ts.isNamedTupleMember(element) ? element.type : element
}

function declaresExactEmits(sourceFile, expected) {
  const contract = emitContract(sourceFile)
  if (!contract || contract.members.length !== expected.length) return false
  return expected.every(([name, parameterTypes]) => {
    const member = typeMember(contract, name)
    return Boolean(
      member &&
        member.type &&
        ts.isTupleTypeNode(member.type) &&
        member.type.elements.length === parameterTypes.length &&
        member.type.elements.every((element, index) =>
          typeNodeMatches(tupleElementType(element), parameterTypes[index]),
        ),
    )
  })
}

function declaresInheritAttrsFalse(sourceFile) {
  const matches = sourceFile.statements.filter((statement) => {
    if (!ts.isExpressionStatement(statement)) return false
    const defineOptionsCall = callExpression(statement.expression, 'defineOptions')
    if (!defineOptionsCall || defineOptionsCall.arguments.length !== 1) return false
    const options = unwrapExpression(defineOptionsCall.arguments[0])
    if (!options || !ts.isObjectLiteralExpression(options) || options.properties.length !== 1) {
      return false
    }
    const inheritAttrs = options.properties[0]
    return Boolean(
      ts.isPropertyAssignment(inheritAttrs) &&
        nodeName(inheritAttrs.name) === 'inheritAttrs' &&
        unwrapExpression(inheritAttrs.initializer).kind === ts.SyntaxKind.FalseKeyword,
    )
  })
  return matches.length === 1
}

function defaultProperty(defaults, name) {
  return defaults?.properties.find(
    (property) => ts.isPropertyAssignment(property) && nodeName(property.name) === name,
  )
}

function defaultMatches(contract, name, expected) {
  const property = defaultProperty(contract.defaults, name)
  if (!property || !ts.isPropertyAssignment(property)) return false
  const initializer = unwrapExpression(property.initializer)
  if (typeof expected === 'string') {
    return ts.isStringLiteralLike(initializer) && initializer.text === expected
  }
  if (typeof expected === 'boolean') {
    return initializer.kind === (expected ? ts.SyntaxKind.TrueKeyword : ts.SyntaxKind.FalseKeyword)
  }
  return false
}

function declaresBackEmit(sourceFile) {
  const declaration = findVariableDeclaration(sourceFile, 'emit')
  const defineEmitsCall = callExpression(declaration?.initializer, 'defineEmits')
  const typeLiteral = defineEmitsCall?.typeArguments?.[0]
  if (!typeLiteral || !ts.isTypeLiteralNode(typeLiteral)) return false
  const backMember = typeMember(typeLiteral, 'back')
  return Boolean(
    backMember && backMember.type && ts.isTupleTypeNode(backMember.type) && backMember.type.elements.length === 0,
  )
}

function returnedExpression(node) {
  const expression = unwrapExpression(node)
  if (!expression || (!ts.isArrowFunction(expression) && !ts.isFunctionExpression(expression))) return undefined
  if (!ts.isBlock(expression.body)) return unwrapExpression(expression.body)
  if (expression.body.statements.length !== 1) return undefined
  const statement = expression.body.statements[0]
  return ts.isReturnStatement(statement) && statement.expression
    ? unwrapExpression(statement.expression)
    : undefined
}

function computedInitializer(sourceFile, name) {
  const declaration = findVariableDeclaration(sourceFile, name)
  const computedCall = callExpression(declaration?.initializer, 'computed')
  return computedCall ? returnedExpression(computedCall.arguments[0]) : undefined
}

function propertyChain(node) {
  const expression = unwrapExpression(node)
  if (!expression) return undefined
  if (ts.isIdentifier(expression)) return [expression.text]
  if (ts.isPropertyAccessExpression(expression)) {
    const parent = propertyChain(expression.expression)
    return parent ? [...parent, expression.name.text] : undefined
  }
  return undefined
}

function isPropertyChain(node, expected) {
  return arraysEqual(propertyChain(node), expected)
}

function isStringValue(node, expected) {
  const expression = unwrapExpression(node)
  if (!expression) return false
  return ts.isStringLiteralLike(expression) && expression.text === expected
}

function templateAst(template, label, localFailures) {
  try {
    return baseParse(template)
  } catch (error) {
    localFailures.push(`${label} template AST parse failed: ${formatCompilerError(error)}`)
    return undefined
  }
}

function transformedTemplateAst(template, label, localFailures) {
  try {
    return compileDom(template).ast
  } catch (error) {
    localFailures.push(`${label} transformed template AST parse failed: ${formatCompilerError(error)}`)
    return undefined
  }
}

function transformedTemplateNodes(ast) {
  const nodes = []
  const visit = (node) => {
    if (!node) return
    nodes.push(node)
    for (const child of node.children ?? []) visit(child)
  }
  visit(ast)
  return nodes
}

function transformedRootElement(ast) {
  const roots = ast?.children?.filter((node) => node.type === 1) ?? []
  return roots.length === 1 ? roots[0] : undefined
}

function staticConditionState(content) {
  const expression = parseTemplateExpression(content)
  if (!expression) return 'unknown'
  if (
    expression.kind === ts.SyntaxKind.FalseKeyword ||
    expression.kind === ts.SyntaxKind.NullKeyword ||
    (ts.isIdentifier(expression) && expression.text === 'undefined') ||
    (ts.isNumericLiteral(expression) && Number(expression.text) === 0) ||
    (ts.isStringLiteralLike(expression) && expression.text.length === 0)
  ) {
    return 'false'
  }
  if (
    expression.kind === ts.SyntaxKind.TrueKeyword ||
    (ts.isNumericLiteral(expression) && Number(expression.text) !== 0) ||
    (ts.isStringLiteralLike(expression) && expression.text.length > 0)
  ) {
    return 'true'
  }
  return 'unknown'
}

function templateElementEntries(ast) {
  const entries = []
  const visitChildren = (children, parent, ancestorReachable) => {
    let chainActive = false
    let priorBranchesCanBeFalse = true
    for (const child of children ?? []) {
      if (child.type !== 1) {
        const ignorable = child.type === 3 || (child.type === 2 && child.content.trim() === '')
        if (!ignorable) {
          chainActive = false
          priorBranchesCanBeFalse = true
        }
        continue
      }

      const ifDirective = directive(child, 'if', undefined)
      const elseIfDirective = directive(child, 'else-if', undefined)
      const elseDirective = directive(child, 'else', undefined)
      let reachable = ancestorReachable

      if (ifDirective) {
        const state = staticConditionState(ifDirective.exp?.content)
        reachable = ancestorReachable && state !== 'false'
        chainActive = true
        priorBranchesCanBeFalse = state !== 'true'
      } else if (elseIfDirective && chainActive) {
        const state = staticConditionState(elseIfDirective.exp?.content)
        reachable = ancestorReachable && priorBranchesCanBeFalse && state !== 'false'
        priorBranchesCanBeFalse = priorBranchesCanBeFalse && state !== 'true'
      } else if (elseDirective && chainActive) {
        reachable = ancestorReachable && priorBranchesCanBeFalse
        chainActive = false
        priorBranchesCanBeFalse = true
      } else {
        chainActive = false
        priorBranchesCanBeFalse = true
      }

      const entry = { element: child, parent, reachable }
      entries.push(entry)
      visitChildren(child.children, child, reachable)
    }
  }

  visitChildren(ast?.children, undefined, true)
  return entries
}

function templateElements(ast) {
  return templateElementEntries(ast)
    .filter((entry) => entry.reachable)
    .map((entry) => entry.element)
}

function allTemplateElements(ast) {
  const elements = []
  const visit = (node) => {
    if (!node) return
    if (node.type === 1) elements.push(node)
    for (const child of node.children ?? []) visit(child)
  }
  visit(ast)
  return elements
}

function rootTemplateElement(ast) {
  const rootElements = templateElementEntries(ast).filter(
    (entry) => entry.reachable && !entry.parent,
  )
  return rootElements.length === 1 ? rootElements[0].element : undefined
}

function reachableDirectChild(ast, parent, className) {
  return templateElementEntries(ast).find(
    (entry) =>
      entry.reachable && entry.parent === parent && hasStaticClass(entry.element, className),
  )?.element
}

function staticAttribute(element, name) {
  return element?.props.find((property) => property.type === 6 && property.name === name)
}

function staticAttributeValue(element, name) {
  return staticAttribute(element, name)?.value?.content
}

function directive(element, name, argument) {
  return element?.props.find(
    (property) =>
      property.type === 7 &&
      property.name === name &&
      (argument === undefined
        ? !property.arg
        : property.arg?.isStatic && property.arg.content === argument),
  )
}

function hasStaticClass(element, className) {
  const value = staticAttribute(element, 'class')?.value?.content ?? ''
  return value.split(/\s+/).includes(className)
}

function parseTemplateExpression(expression) {
  if (!expression) return undefined
  const sourceFile = ts.createSourceFile(
    'template-expression.ts',
    `const __templateExpression = (${expression})`,
    ts.ScriptTarget.Latest,
    true,
    ts.ScriptKind.TS,
  )
  if (sourceFile.parseDiagnostics.length > 0) return undefined
  const statement = sourceFile.statements[0]
  const declaration = ts.isVariableStatement(statement)
    ? statement.declarationList.declarations[0]
    : undefined
  return unwrapExpression(declaration?.initializer)
}

function directiveExpression(element, name, argument) {
  return parseTemplateExpression(directive(element, name, argument)?.exp?.content)
}

function hasNoDirectiveModifiers(element, name, argument) {
  const property = directive(element, name, argument)
  return Boolean(property && (property.modifiers?.length ?? 0) === 0)
}

function isIdentifierValue(node, expected) {
  const expression = unwrapExpression(node)
  return Boolean(expression && ts.isIdentifier(expression) && expression.text === expected)
}

function isNullishDefault(node, property, fallback) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isBinaryExpression(expression) &&
      expression.operatorToken.kind === ts.SyntaxKind.QuestionQuestionToken &&
      isPropertyChain(expression.left, property) &&
      isStringValue(expression.right, fallback),
  )
}

function interpolationProperties(element) {
  const properties = []
  const visit = (node) => {
    if (node?.type === 5) {
      const expression = parseTemplateExpression(node.content?.content)
      const chain = propertyChain(expression)
      if (chain) properties.push(chain)
    }
    for (const child of node?.children ?? []) visit(child)
  }
  visit(element)
  return properties
}

function hasInterpolationProperty(element, property) {
  return interpolationProperties(element).some((candidate) => arraysEqual(candidate, property))
}

function importDeclaration(sourceFile, moduleName) {
  return sourceFile.statements.find(
    (statement) =>
      ts.isImportDeclaration(statement) &&
      ts.isStringLiteral(statement.moduleSpecifier) &&
      statement.moduleSpecifier.text === moduleName,
  )
}

function importsDefault(sourceFile, localName, moduleName) {
  return importDeclaration(sourceFile, moduleName)?.importClause?.name?.text === localName
}

function importsNamed(sourceFile, names, moduleName) {
  const bindings = importDeclaration(sourceFile, moduleName)?.importClause?.namedBindings
  if (!bindings || !ts.isNamedImports(bindings)) return false
  const actual = bindings.elements
    .filter((element) => !element.isTypeOnly)
    .map((element) => element.name.text)
    .sort()
  return arraysEqual(actual, [...names].sort())
}

function callsNamedWithProperty(node, functionName, property) {
  const expression = unwrapExpression(node)
  return Boolean(
    isNamedCall(expression, functionName) &&
      expression.arguments.length === 1 &&
      isPropertyChain(expression.arguments[0], property),
  )
}

function computedTypeArgument(sourceFile, name) {
  const declaration = findVariableDeclaration(sourceFile, name)
  const computedCall = callExpression(declaration?.initializer, 'computed')
  return computedCall?.typeArguments?.[0]
}

function templateContainsBusinessEnum(ast) {
  const businessEnums = new Set(['ACTIVE', 'INACTIVE', 'DISABLED', 'DELETED'])
  const visit = (node) => {
    if (node?.type === 2 && businessEnums.has(node.content.trim())) return true
    if (node?.type === 6 && businessEnums.has(node.value?.content?.trim())) return true
    return (node?.children ?? []).some(visit)
  }
  return visit(ast)
}

function sourceContainsBusinessEnum(sourceFile) {
  const businessEnums = new Set(['ACTIVE', 'INACTIVE', 'DISABLED', 'DELETED'])
  let found = false
  const visit = (node) => {
    if (ts.isStringLiteralLike(node) && businessEnums.has(node.text)) found = true
    if (!found) ts.forEachChild(node, visit)
  }
  visit(sourceFile)
  return found
}

function isDensityClassCall(node) {
  const expression = unwrapExpression(node)
  return Boolean(
    isNamedCall(expression, 'densityClass') &&
      expression.arguments.length === 1 &&
      isPropertyChain(expression.arguments[0], ['props', 'density']),
  )
}

function classArrayElements(element) {
  const expression = directiveExpression(element, 'bind', 'class')
  return expression && ts.isArrayLiteralExpression(expression)
    ? expression.elements.map(unwrapExpression)
    : []
}

function classArrayMatchesExactly(element, expectedMatchers) {
  const remaining = [...classArrayElements(element)]
  if (remaining.length !== expectedMatchers.length) return false
  for (const matches of expectedMatchers) {
    const matchIndex = remaining.findIndex(matches)
    if (matchIndex < 0) return false
    remaining.splice(matchIndex, 1)
  }
  return remaining.length === 0
}

function slotElements(ast) {
  return templateElements(ast).filter((element) => element.tagType === 2 && element.tag === 'slot')
}

function hasNamedSlot(ast, name) {
  return slotElements(ast).some(
    (slot) => staticAttribute(slot, 'name')?.value?.content === name,
  )
}

function hasDefaultSlot(ast) {
  return slotElements(ast).some((slot) => !staticAttribute(slot, 'name'))
}

function emitsBack(node) {
  const expression = unwrapExpression(node)
  return Boolean(
    isNamedCall(expression, 'emit') &&
      expression.arguments.length === 1 &&
      isStringValue(expression.arguments[0], 'back'),
  )
}

function emitsNamed(node, eventName, argumentName) {
  const expression = unwrapExpression(node)
  if (!isNamedCall(expression, 'emit')) return false
  const expectedLength = argumentName === undefined ? 1 : 2
  return Boolean(
    expression.arguments.length === expectedLength &&
      isStringValue(expression.arguments[0], eventName) &&
      (argumentName === undefined || isIdentifierValue(expression.arguments[1], argumentName)),
  )
}

function hasDirectiveModifier(element, name, argument, modifier) {
  return Boolean(
    directive(element, name, argument)?.modifiers?.some((entry) => entry.content === modifier),
  )
}

function descendantElements(ast, ancestor) {
  const entries = templateElementEntries(ast)
  const parentByElement = new Map(entries.map((entry) => [entry.element, entry.parent]))
  return entries
    .filter((entry) => {
      if (!entry.reachable || entry.element === ancestor) return false
      let parent = entry.parent
      while (parent) {
        if (parent === ancestor) return true
        parent = parentByElement.get(parent)
      }
      return false
    })
    .map((entry) => entry.element)
}

function isSlotsProperty(node, name) {
  return isPropertyChain(node, ['$slots', name])
}

function isNegatedProperty(node, property) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isPrefixUnaryExpression(expression) &&
      expression.operator === ts.SyntaxKind.ExclamationToken &&
      isPropertyChain(expression.operand, property),
  )
}

function isEmptyVisibleCondition(node) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isBinaryExpression(expression) &&
      expression.operatorToken.kind === ts.SyntaxKind.AmpersandAmpersandToken &&
      isPropertyChain(expression.left, ['props', 'empty']) &&
      isNegatedProperty(expression.right, ['props', 'loading']),
  )
}

function hasPageScopedElementPlusSkin(styles) {
  return compiledRules(styles).some(({ selector }) => /\.el-[a-z0-9_-]+/i.test(selector))
}

async function compiledStyleCodes(descriptor, label) {
  const codes = []
  for (const [index, style] of descriptor.styles.entries()) {
    try {
      const compiled = await compileStyleAsync({
        source: style.content,
        filename: label,
        id: `data-v-glass-component-detail-${index + 1}`,
        scoped: style.scoped,
        preprocessLang: style.lang,
      })
      if (compiled.errors.length === 0) codes.push(compiled.code)
    } catch {
      // validateCommonSfc owns compiler error reporting.
    }
  }
  return codes
}

function compiledRules(codes) {
  return codes.flatMap((code) =>
    [...code.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
      selector: normalizeWhitespace(match[1]),
      declarations: compiledDeclarations(`{${match[2]}}`),
    })),
  )
}

function rulesForClass(codes, className) {
  return compiledRules(codes).filter(({ selector }) => selector.includes(`.${className}`))
}

function hasAnyDeclaration(codes, properties) {
  return compiledRules(codes).some(({ declarations }) =>
    declarations.some(({ property }) => properties.includes(property)),
  )
}

function styleUsesVariable(codes, variable) {
  return codes.some((code) => code.includes(`var(${variable})`))
}

function validateRecipeOwnership(codes, label, localFailures, presentationReset) {
  if (
    compiledRules(codes).some(({ selector, declarations }) =>
      declarations.some(({ property, value }) =>
        (property === 'box-shadow' || property === '-webkit-box-shadow') &&
        !isNamedPresentationReset(selector, value, presentationReset),
      ),
    )
  ) {
    localFailures.push(`${label} must leave box-shadow ownership to the glass recipe`)
  }
}

function hasSemanticFocusRule(codes) {
  for (const code of codes) {
    for (const match of code.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      if (
        !match[1].includes('.app-page-header__back') ||
        !match[1].includes(':focus-visible')
      ) {
        continue
      }
      const declarations = compiledDeclarations(`{${match[2]}}`)
      if (
        declarations.some(
          ({ property, value }) =>
            property === 'outline' &&
            /var\(\s*--(?:border-focus|brand-[-a-zA-Z0-9_]+)\s*\)/.test(value),
        )
      ) {
        return true
      }
    }
  }
  return false
}

async function validatePageHeader(source, label) {
  const localFailures = await validateCommonSfc(source, label, {
    allowedVariables: [
      '--layout-page-header-padding-block',
      '--layout-page-header-padding-inline',
      '--layout-page-header-compact-padding-block',
      '--layout-page-header-compact-padding-inline',
      '--layout-page-header-height-compact',
      '--layout-page-header-height-standard',
      '--layout-page-header-height-emphasis',
      '--layout-page-header-leading-size',
      '--layout-page-header-action-gap',
      '--layout-page-header-tag-gap',
      '--layout-page-header-art-opacity',
      '--page-header-material',
      '--page-header-material-position',
      '--page-header-domain-tone',
      '--page-header-domain-rgb',
    ],
    allowThemeSelectors: true,
    allowColorLiterals: true,
    allowBackdropFilter: true,
    allowLiteralBoxShadow: true,
  })
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const script = descriptor.scriptSetup?.content ?? ''
  const sourceFile = parseTypeScript(script, `${label} script setup`, localFailures)
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!descriptor.scriptSetup || descriptor.scriptSetup.lang !== 'ts') {
    localFailures.push(`${label} must use <script setup lang="ts">`)
  }
  for (const [name, type, optional] of [
    ['title', 'string', false],
    ['eyebrow', 'string', true],
    ['description', 'string', true],
    ['density', 'WorkbenchDensity', true],
    ['presentation', ['panel', 'plain'], true],
    ['backLabel', 'string', true],
    ['showBack', 'boolean', true],
  ]) {
    if (!hasTypedProp(contract, name, type, optional)) {
      localFailures.push(`${label} must declare prop ${name}${optional ? '?' : ''}: ${type}`)
    }
  }
  if (!defaultMatches(contract, 'density', 'comfortable')) {
    localFailures.push(`${label} density must default to 'comfortable'`)
  }
  if (!defaultMatches(contract, 'presentation', 'panel')) {
    localFailures.push(`${label} presentation must default to 'panel'`)
  }
  if (!isPropertyChain(directiveExpression(rootElement, 'bind', 'data-presentation'), ['props', 'presentation'])) {
    localFailures.push(`${label} root must bind props.presentation to data-presentation`)
  }
  if (!defaultMatches(contract, 'backLabel', '返回')) {
    localFailures.push(`${label} backLabel must default to '返回'`)
  }
  if (!defaultMatches(contract, 'showBack', false)) {
    localFailures.push(`${label} showBack must default to false`)
  }
  for (const slot of ['leading', 'tags', 'meta', 'actions']) {
    if (!hasNamedSlot(ast, slot)) localFailures.push(`${label} must expose ${slot} slot`)
  }
  if (!declaresBackEmit(sourceFile)) localFailures.push(`${label} must declare back emit`)

  const rootClasses = classArrayElements(rootElement)
  const hasRootClass = rootClasses.some((entry) => isStringValue(entry, 'app-page-header'))
  if (!hasRootClass) {
    localFailures.push(`${label} root must include app-page-header`)
  }
  const recipeClasses = rootClasses
    .filter((entry) => ts.isStringLiteralLike(entry) && entry.text.startsWith('glass-surface-'))
    .map((entry) => entry.text)
  const hasPanelRecipe = arraysEqual(recipeClasses, ['glass-surface-panel'])
  if (!hasPanelRecipe) {
    localFailures.push(`${label} root must include glass-surface-panel recipe`)
  }
  const hasDensityClass = rootClasses.some(isDensityClassCall)
  if (!hasDensityClass) {
    localFailures.push(`${label} root must apply densityClass(props.density)`)
  }

  const backButton = elements.find(
    (element) => element.tag === 'button' && hasStaticClass(element, 'app-page-header__back'),
  )
  if (!backButton) {
    localFailures.push(`${label} back button must be reachable`)
  } else {
    const backCondition = directiveExpression(backButton, 'if', undefined)
    if (!isPropertyChain(backCondition, ['props', 'showBack'])) {
      localFailures.push(`${label} back button must render from props.showBack`)
    }
    if (!isPropertyChain(directiveExpression(backButton, 'bind', 'aria-label'), ['props', 'backLabel'])) {
      localFailures.push(`${label} back button must expose props.backLabel as its accessible label`)
    }
    if (!emitsBack(directiveExpression(backButton, 'on', 'click'))) {
      localFailures.push(`${label} back button must emit back on click`)
    }
  }
  if (!hasSemanticFocusRule(styles)) {
    localFailures.push(`${label} back button must have semantic :focus-visible treatment`)
  }
  if (
    !styleUsesVariable(styles, '--layout-page-header-padding-block') ||
    !styleUsesVariable(styles, '--layout-page-header-padding-inline') ||
    !styleUsesVariable(styles, '--section-gap')
  ) {
    localFailures.push(`${label} styles must consume layout header padding and section gap variables`)
  }
  return localFailures
}

function isConditionalEmptyClass(node) {
  const expression = unwrapExpression(node)
  if (!expression || !ts.isObjectLiteralExpression(expression) || expression.properties.length !== 1) return false
  const property = expression.properties[0]
  return ts.isPropertyAssignment(property) && isStringValue(property.name, 'is-empty') &&
    isEmptyVisibleCondition(property.initializer)
}

function isConditionalEmptyBodyClass(node) {
  const expression = unwrapExpression(node)
  if (!expression || !ts.isObjectLiteralExpression(expression) || expression.properties.length !== 1) return false
  const property = expression.properties[0]
  return ts.isPropertyAssignment(property) && isStringValue(property.name, 'data-table-shell--preserve-empty-body') &&
    isPropertyChain(property.initializer, ['props', 'preserveEmptyBody'])
}

function isConditionalPanelSurfaceClass(node) {
  const expression = unwrapExpression(node)
  if (!expression || !ts.isObjectLiteralExpression(expression) || expression.properties.length !== 1) return false
  const property = expression.properties[0]
  return Boolean(
    ts.isPropertyAssignment(property) &&
      isStringValue(property.name, 'glass-surface-panel') &&
      isBinary(
        property.initializer,
        ts.SyntaxKind.EqualsEqualsEqualsToken,
        (left) => isPropertyChain(left, ['props', 'surface']),
        (right) => isStringValue(right, 'panel'),
      ),
  )
}

function isConditionalLoadingEmptyClass(node) {
  const expression = unwrapExpression(node)
  if (!expression || !ts.isObjectLiteralExpression(expression) || expression.properties.length !== 1) return false
  const property = expression.properties[0]
  const cond = ts.isPropertyAssignment(property) ? unwrapExpression(property.initializer) : undefined
  return Boolean(
    ts.isPropertyAssignment(property) &&
      isStringValue(property.name, 'data-table-shell--loading-empty') &&
      cond &&
      ts.isBinaryExpression(cond) &&
      cond.operatorToken.kind === ts.SyntaxKind.AmpersandAmpersandToken &&
      isPropertyChain(cond.left, ['props', 'empty']) &&
      isPropertyChain(cond.right, ['props', 'loading']),
  )
}

function isConditionalWallpaperSampleClass(node) {
  const expression = unwrapExpression(node)
  if (!expression || !ts.isObjectLiteralExpression(expression) || expression.properties.length !== 1) return false
  const property = expression.properties[0]
  return Boolean(
    ts.isPropertyAssignment(property) &&
      isStringValue(property.name, 'samples-wallpaper') &&
      isBinary(
        property.initializer,
        ts.SyntaxKind.EqualsEqualsEqualsToken,
        (left) => isPropertyChain(left, ['props', 'source']),
        (right) => isStringValue(right, 'wallpaper'),
      ),
  )
}

async function validateWorkbenchPanel(source, label) {
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const script = descriptor.scriptSetup?.content ?? ''
  const sourceFile = parseTypeScript(script, `${label} script setup`, localFailures)
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!descriptor.scriptSetup || descriptor.scriptSetup.lang !== 'ts') {
    localFailures.push(`${label} must use <script setup lang="ts">`)
  }
  for (const [name, type] of [
    ['title', 'string'],
    ['description', 'string'],
    ['density', 'WorkbenchDensity'],
  ]) {
    if (!hasTypedProp(contract, name, type, true)) {
      localFailures.push(`${label} must declare prop ${name}?: ${type}`)
    }
  }
  if (!hasExactTypedProps(contract, [['title', 'string', true], ['description', 'string', true], ['density', 'WorkbenchDensity', true]])) {
    localFailures.push(label + ' must accept only title, description and density')
  }
  if (!defaultMatches(contract, 'density', 'comfortable')) {
    localFailures.push(`${label} density must default to 'comfortable'`)
  }
  for (const slot of ['header', 'actions', 'footer']) {
    if (!hasNamedSlot(ast, slot)) localFailures.push(`${label} must expose ${slot} slot`)
  }
  if (!hasDefaultSlot(ast)) localFailures.push(`${label} must expose default slot`)

  const rootClasses = classArrayElements(rootElement)
  const hasRootClass = rootClasses.some((entry) => isStringValue(entry, 'workbench-panel'))
  if (!hasRootClass) {
    localFailures.push(`${label} root must include workbench-panel`)
  }
  const hasSurfaceClass = rootClasses.some(entry => isStringValue(entry, 'glass-surface-panel'))
  if (!hasSurfaceClass) localFailures.push(label + ' root must use glass-surface-panel')
  const hasDensityClass = rootClasses.some(isDensityClassCall)
  if (!hasDensityClass) {
    localFailures.push(`${label} root must apply densityClass(props.density)`)
  }
  if (
    hasRootClass &&
    hasSurfaceClass &&
    hasDensityClass &&
    !classArrayMatchesExactly(rootElement, [
      (entry) => isStringValue(entry, 'workbench-panel'),
      (entry) => isStringValue(entry, 'glass-surface-panel'),
      isDensityClassCall,
    ])
  ) {
    localFailures.push(
      `${label} root class binding must contain only workbench-panel, glass-surface-panel, and densityClass(props.density)`,
    )
  }
  for (const element of ['header', 'body', 'footer']) {
    if (!reachableDirectChild(ast, rootElement, `workbench-panel__${element}`)) {
      localFailures.push(`${label} must expose coherent ${element} structure`)
    }
  }
  if (!elements.some((entry) => hasStaticClass(entry, 'workbench-panel__actions'))) {
    localFailures.push(`${label} must expose coherent actions structure`)
  }
  if (!styleUsesVariable(styles, '--panel-padding') || !styleUsesVariable(styles, '--section-gap')) {
    localFailures.push(`${label} styles must consume panel padding and section gap density variables`)
  }
  validateRecipeOwnership(styles, label, localFailures)
  return localFailures
}

async function validateFilterBar(source, label) {
  const presentationReset = ['filter-bar', 'inline']
  const localFailures = await validateCommonSfc(source, label, { presentationReset })
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const entries = templateElementEntries(ast).filter((entry) => entry.reachable)
  const elements = entries.map((entry) => entry.element)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!hasExactTypedProps(contract, [['density', 'WorkbenchDensity', true]])) {
    localFailures.push(label + ' must accept only density')
  }
  if (!defaultMatches(contract, 'density', 'comfortable')) {
    localFailures.push(label + ' must use the shared density default')
  }
  if (!declaresExactEmits(sourceFile, [['query', []]])) {
    localFailures.push(label + ' must emit only query')
  }
  const slots = slotElements(ast)
  const slotNames = slots.map((slot) => staticAttributeValue(slot, 'name') ?? 'default').sort()
  if (!arraysEqual(slotNames, ['actions', 'default'])) {
    localFailures.push(`${label} must expose exactly default and actions slots`)
  }

  if (!rootElement || rootElement.tag !== 'form') {
    localFailures.push(`${label} root must be a semantic form`)
  } else {
    if (
      !classArrayMatchesExactly(rootElement, [
        (entry) => isStringValue(entry, 'filter-bar'),
        (entry) => isStringValue(entry, 'glass-surface-control'),
        isDensityClassCall,
      ])
    ) {
      localFailures.push(
        `${label} root must bind only filter-bar, glass-surface-control, and densityClass(props.density)`,
      )
    }
    if (staticAttributeValue(rootElement, 'data-presentation') !== 'inline') {
      localFailures.push(`${label} root must declare inline presentation`)
    }
    if (
      !emitsNamed(directiveExpression(rootElement, 'on', 'submit'), 'query') ||
      !hasDirectiveModifier(rootElement, 'on', 'submit', 'prevent')
    ) {
      localFailures.push(`${label} form submit must prevent navigation and emit query`)
    }
  }

  const fields = reachableDirectChild(ast, rootElement, 'filter-bar__fields')
  const defaultSlot = slots.find((slot) => !staticAttribute(slot, 'name'))
  if (!fields || !entries.some((entry) => entry.element === defaultSlot && entry.parent === fields)) {
    localFailures.push(`${label} filter-bar__fields must directly own the default slot`)
  }

  const actionsSlot = slots.find((slot) => staticAttributeValue(slot, 'name') === 'actions')
  const actions = reachableDirectChild(ast, rootElement, 'filter-bar__actions')
  if (!actions || !entries.some(entry => entry.element === actionsSlot && entry.parent === actions)
      || descendantElements(ast, actions).some(element => element !== actionsSlot)) {
    localFailures.push(label + ' actions must contain only the actions slot')
  }
  if (hasPageScopedElementPlusSkin(styles)) {
    localFailures.push(`${label} must not contain page-scoped Element Plus skin`)
  }
  if (!styleUsesVariable(styles, '--section-gap')) {
    localFailures.push(`${label} styles must consume shared density variables`)
  }
  validateRecipeOwnership(styles, label, localFailures, presentationReset)
  return localFailures
}

async function validateDataTableShell(source, label) {
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  const surfaceAwareProps = [
    ['density', 'WorkbenchDensity', true],
    ['surface', ['panel', 'none'], true],
    ['loading', 'boolean', true],
    ['loadingText', 'string', true],
    ['empty', 'boolean', true],
    ['preserveEmptyBody', 'boolean', true],
    ['emptyDescription', 'string', true],
  ]
  if (!hasExactTypedProps(contract, surfaceAwareProps)) {
    localFailures.push(`${label} must declare exactly the controlled table-shell props`)
  }
  if (!defaultMatches(contract, 'surface', 'panel')) {
    localFailures.push(`${label} surface must default to 'panel'`)
  }
  if (!defaultMatches(contract, 'loadingText', '正在加载')) {
    localFailures.push(`${label} loadingText must default to '正在加载'`)
  }
  if (!defaultMatches(contract, 'density', 'comfortable')) {
    localFailures.push(`${label} density must default to 'comfortable'`)
  }
  if (!defaultMatches(contract, 'preserveEmptyBody', false)) {
    localFailures.push(`${label} persistent empty body must default to false`)
  }
  if (sourceFile.statements.some(stmt => /\bdefineEmits\b/.test(stmt.getText(sourceFile)))) localFailures.push(label + ' shell must not emit pagination events')

  const slots = slotElements(ast)
  const slotNames = slots.map((slot) => staticAttributeValue(slot, 'name') ?? 'default').sort()
  if (!arraysEqual(slotNames, ['default', 'empty', 'pagination', 'toolbar'])) {
    localFailures.push(`${label} must expose exactly toolbar/default/empty/pagination slots`)
  }
  const matchesSurfaceAwareRootClasses =
    rootElement &&
    classArrayMatchesExactly(rootElement, [
      (entry) => isStringValue(entry, 'data-table-shell'),
      (entry) => isStringValue(entry, 'glass-loading-surface'),
      isConditionalPanelSurfaceClass,
      isDensityClassCall,
      isConditionalEmptyClass,
      isConditionalLoadingEmptyClass,
      isConditionalEmptyBodyClass,
    ])
  if (!matchesSurfaceAwareRootClasses) {
    localFailures.push(
      `${label} root must bind only data-table-shell, one glass-surface-panel, densityClass(props.density), and is-empty for empty && !loading`,
    )
  }
  if (!isPropertyChain(directiveExpression(rootElement, 'loading', undefined), ['props', 'loading'])) {
    localFailures.push(`${label} root must bind loading state`)
  }
  if (!isPropertyChain(directiveExpression(rootElement, 'bind', 'element-loading-text'), ['props', 'loadingText'])) {
    localFailures.push(label + ' root must bind props.loadingText')
  }
  const recipeClasses = elements.flatMap((element) => [
    ...(staticAttributeValue(element, 'class')?.split(/\s+/) ?? []),
    ...classArrayElements(element).flatMap((entry) => {
      if (ts.isStringLiteralLike(entry)) return [entry.text]
      if (ts.isObjectLiteralExpression(entry)) {
        return entry.properties
          .filter(ts.isPropertyAssignment)
          .map((prop) => (ts.isStringLiteralLike(prop.name) || ts.isIdentifier(prop.name) ? prop.name.text : ''))
      }
      return []
    }),
  ]).filter((name) => name.startsWith('glass-surface-'))
  if (!arraysEqual(recipeClasses, ['glass-surface-panel'])) {
    localFailures.push(`${label} must own exactly one glass-surface-panel recipe`)
  }
  if (elements.some((element) => element.tag.toLowerCase() === 'el-table')) {
    localFailures.push(`${label} must never create an el-table`)
  }

  const toolbar = reachableDirectChild(ast, rootElement, 'data-table-shell__toolbar')
  const toolbarSlot = slots.find((slot) => staticAttributeValue(slot, 'name') === 'toolbar')
  if (
    !toolbar ||
    !isSlotsProperty(directiveExpression(toolbar, 'if', undefined), 'toolbar') ||
    !descendantElements(ast, toolbar).includes(toolbarSlot)
  ) {
    localFailures.push(`${label} toolbar region must own the conditional toolbar slot`)
  }
  const body = reachableDirectChild(ast, rootElement, 'data-table-shell__body')
  const defaultSlot = slots.find((slot) => !staticAttribute(slot, 'name'))
  if (!body || !descendantElements(ast, body).includes(defaultSlot)) {
    localFailures.push(`${label} body region must own the default table slot`)
  }

  const emptyRegion = reachableDirectChild(ast, rootElement, 'data-table-shell__empty')
  const emptySlot = slots.find((slot) => staticAttributeValue(slot, 'name') === 'empty')
  const emptyFallback = emptySlot
    ? descendantElements(ast, emptySlot).find((element) => element.tag.toLowerCase() === 'el-empty')
    : undefined
  if (
    !emptyRegion ||
    !isEmptyVisibleCondition(directiveExpression(emptyRegion, 'if', undefined)) ||
    !descendantElements(ast, emptyRegion).includes(emptySlot) ||
    !emptyFallback ||
    !isPropertyChain(directiveExpression(emptyFallback, 'bind', 'description'), ['props', 'emptyDescription'])
  ) {
    localFailures.push(`${label} empty region must render its slot/fallback only for empty && !loading`)
  }

  const paginationRegion = reachableDirectChild(ast, rootElement, 'data-table-shell__pagination')
  const paginationSlot = slots.find((slot) => staticAttributeValue(slot, 'name') === 'pagination')
  if (!paginationRegion || !isSlotsProperty(directiveExpression(paginationRegion, 'if', undefined), 'pagination')
      || !descendantElements(ast, paginationRegion).includes(paginationSlot)
      || elements.some(element => element.tag.toLowerCase() === 'el-pagination')) {
    localFailures.push(label + ' pagination must be a conditional slot without a native paginator')
  }
  if (hasPageScopedElementPlusSkin(styles)) {
    localFailures.push(`${label} must not contain page-scoped Element Plus skin`)
  }
  if (!styleUsesVariable(styles, '--panel-padding') || !styleUsesVariable(styles, '--section-gap')) {
    localFailures.push(`${label} styles must consume shared density variables`)
  }
  validateRecipeOwnership(styles, label, localFailures)
  return localFailures
}

function hasHomegrownOverlayScript(sourceFile) {
  let found = false
  const visit = (node) => {
    if (found) return
    if (
      ts.isImportDeclaration(node) &&
      ts.isStringLiteral(node.moduleSpecifier) &&
      /(?:focus-trap|teleport|overlay)/i.test(node.moduleSpecifier.text)
    ) {
      found = true
      return
    }
    if (ts.isIdentifier(node) && /^(?:Teleport|ElFocusTrap|FocusTrap)$/.test(node.text)) {
      found = true
      return
    }
    if (
      ts.isPropertyAccessExpression(node) &&
      /^(?:addEventListener|removeEventListener)$/.test(node.name.text)
    ) {
      found = true
      return
    }
    if (isNamedCall(node, 'emit')) {
      found = true
      return
    }
    if (ts.isStringLiteralLike(node) && /^(?:Escape|Esc|keydown|keyup)$/.test(node.text)) {
      found = true
      return
    }
    ts.forEachChild(node, visit)
  }
  visit(sourceFile)
  return found
}

function hasOnlyAllowedOverlayScriptStatements(sourceFile) {
  const seen = new Set()
  for (const statement of sourceFile.statements) {
    if (
      ts.isImportDeclaration(statement) &&
      ts.isStringLiteral(statement.moduleSpecifier) &&
      statement.moduleSpecifier.text === './LiquidGlassLayer.vue' &&
      statement.importClause?.name?.text === 'LiquidGlassLayer' &&
      !statement.importClause.namedBindings
    ) {
      if (seen.has('import:LiquidGlassLayer')) return false
      seen.add('import:LiquidGlassLayer')
      continue
    }
    if (ts.isExpressionStatement(statement) && callExpression(statement.expression, 'defineOptions')) {
      if (seen.has('defineOptions')) return false
      seen.add('defineOptions')
      continue
    }
    if (ts.isVariableStatement(statement) && statement.declarationList.declarations.length === 1) {
      const declaration = statement.declarationList.declarations[0]
      const name = ts.isIdentifier(declaration.name) ? declaration.name.text : undefined
      if ((name === 'props' || name === 'emit') && !seen.has(name)) {
        seen.add(name)
        continue
      }
    }
    return false
  }
  return seen.has('import:LiquidGlassLayer')
}

function exactCompiledDeclarations(declarations, expected) {
  const entries = Object.entries(expected)
  return Boolean(
    declarations.length === entries.length &&
      entries.every(([property, value]) =>
        declarations.some(
          (declaration) => declaration.property === property && declaration.value === value,
        ),
      ),
  )
}

function hasPrivateOverlayStyle(codes, rootClass) {
  if (hasPageScopedElementPlusSkin(codes)) return true
  const rules = compiledRules(codes)
  const expectedRules = [
    {
      className: `${rootClass}__description`,
      declarations: {
        margin: '0',
        color: 'var(--text-secondary)',
        'line-height': '1.6',
      },
    },
    {
      className: `${rootClass}__divider`,
      declarations: {
        margin: 'var(--section-gap) 0',
        border: '0',
        'border-block-start': '1px solid var(--border-divider)',
      },
    },
  ]
  if (rules.length !== expectedRules.length) return true
  return expectedRules.some(({ className, declarations }) => {
    const expectedSelector = `.${className}[data-v-glass-component-detail-1]`
    const matches = rules.filter(({ selector }) => selector === expectedSelector)
    return (
      matches.length !== 1 ||
      !exactCompiledDeclarations(matches[0].declarations, declarations)
    )
  })
}

function hasOnlyAllowedOverlayNestedProps(elements, rootElement, rootClass) {
  return elements.every((element) => {
    if (element === rootElement) return true
    if (element.tag === 'LiquidGlassLayer') {
      return (
        element.props.length === 1 &&
        element.props[0].type === 6 &&
        element.props[0].name === 'host-selector' &&
        element.props[0].value?.content === `.${rootClass}`
      )
    }
    return element.props.every((property) => {
      if (property.type === 6) {
        if (property.name.startsWith('data-')) return true
        if (property.name === 'class') return element.tag === 'p' || element.tag === 'hr'
        if (property.name === 'name') return element.tag === 'slot'
        return false
      }
      if (property.type !== 7) return false
      const isHeaderPropsSpread = Boolean(
        element.tag === 'slot' &&
          staticAttributeValue(element, 'name') === 'header' &&
          property.name === 'bind' &&
          !property.arg,
      )
      if ((property.modifiers?.length ?? 0) > 0 && !isHeaderPropsSpread) return false
      if (property.name === 'if') {
        return element.tag === 'template' || element.tag === 'p' || element.tag === 'hr'
      }
      if (property.name === 'slot') return element.tag === 'template'
      if (property.name === 'bind' && !property.arg) {
        return Boolean(
          element.tag === 'slot' &&
            staticAttributeValue(element, 'name') === 'header' &&
            isIdentifierValue(parseTemplateExpression(property.exp?.content), 'headerProps'),
        )
      }
      return false
    })
  })
}

function hasExactOverlayTemplateTopology(ast, rootElement, rootTag, rootClass) {
  const entries = templateElementEntries(ast)
  if (entries.length !== 9 || entries[1]?.parent !== rootElement
      || entries[1]?.element.tag !== 'LiquidGlassLayer'
      || staticAttributeValue(entries[1].element, 'host-selector') !== `.${rootClass}`) return false
  const normalized = [entries[0], ...entries.slice(2)]
  const [
    rootEntry,
    headerProviderEntry,
    headerSlotEntry,
    descriptionEntry,
    dividerEntry,
    defaultSlotEntry,
    footerProviderEntry,
    footerSlotEntry,
  ] = normalized
  return Boolean(
    rootEntry.element === rootElement &&
      !rootEntry.parent &&
      rootEntry.element.tag.toLowerCase() === rootTag &&
      headerProviderEntry.parent === rootElement &&
      headerProviderEntry.element.tag === 'template' &&
      directive(headerProviderEntry.element, 'slot', 'header') &&
      headerSlotEntry.parent === headerProviderEntry.element &&
      headerSlotEntry.element.tag === 'slot' &&
      staticAttributeValue(headerSlotEntry.element, 'name') === 'header' &&
      descriptionEntry.parent === rootElement &&
      descriptionEntry.element.tag === 'p' &&
      hasStaticClass(descriptionEntry.element, `${rootClass}__description`) &&
      dividerEntry.parent === rootElement &&
      dividerEntry.element.tag === 'hr' &&
      hasStaticClass(dividerEntry.element, `${rootClass}__divider`) &&
      defaultSlotEntry.parent === rootElement &&
      defaultSlotEntry.element.tag === 'slot' &&
      !staticAttribute(defaultSlotEntry.element, 'name') &&
      footerProviderEntry.parent === rootElement &&
      footerProviderEntry.element.tag === 'template' &&
      directive(footerProviderEntry.element, 'slot', 'footer') &&
      footerSlotEntry.parent === footerProviderEntry.element &&
      footerSlotEntry.element.tag === 'slot' &&
      staticAttributeValue(footerSlotEntry.element, 'name') === 'footer',
  )
}

function templateInterpolationEntries(ast) {
  const interpolations = []
  const visit = (node, parentElement) => {
    if (!node) return
    const nextParent = node.type === 1 ? node : parentElement
    if (node.type === 5) interpolations.push({ node, parent: parentElement })
    for (const child of node.children ?? []) visit(child, nextParent)
  }
  visit(ast, undefined)
  return interpolations
}

function hasExactOverlayInterpolation(ast, description) {
  const interpolations = templateInterpolationEntries(ast)
  if (interpolations.length !== 1 || interpolations[0].parent !== description) return false
  return isPropertyChain(
    parseTemplateExpression(interpolations[0].node.content?.content),
    ['props', 'description'],
  )
}

async function validateOverlayAdapter(source, label, options) {
  const { rootTag, rootClass, sizeProp } = options
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const entries = templateElementEntries(ast).filter((entry) => entry.reachable)
  const elements = entries.map((entry) => entry.element)
  const allElements = allTemplateElements(ast)
  const rootElement = rootTemplateElement(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!descriptor.scriptSetup || descriptor.scriptSetup.lang !== 'ts') {
    localFailures.push(`${label} must use <script setup lang="ts">`)
  }
  if (
    !hasExactTypedProps(contract, [
      ['modelValue', 'boolean', false],
      ['title', 'string', false],
      ['description', 'string', true],
      [sizeProp, 'string | number', true],
    ])
  ) {
    localFailures.push(
      `${label} must declare exactly modelValue/title/description/${sizeProp} props`,
    )
  }
  if (!declaresExactEmits(sourceFile, [['update:modelValue', ['boolean']]])) {
    localFailures.push(`${label} must declare only update:modelValue(boolean)`)
  }
  if (!declaresInheritAttrsFalse(sourceFile)) {
    localFailures.push(`${label} must call defineOptions({ inheritAttrs: false })`)
  }

  if (!rootElement || rootElement.tag.toLowerCase() !== rootTag) {
    localFailures.push(`${label} root must be ${rootTag}`)
  } else {
    if (
      !hasNoDirectiveModifiers(rootElement, 'bind', undefined) ||
      !isPropertyChain(directiveExpression(rootElement, 'bind', undefined), ['$attrs'])
    ) {
      localFailures.push(`${label} must bind $attrs directly to the Element Plus root`)
    }
    const transparentBindings = [
      ['model-value', 'modelValue'],
      ['title', 'title'],
      [sizeProp, sizeProp],
    ]
    if (
      !transparentBindings.every(([attribute, property]) =>
        Boolean(
          hasNoDirectiveModifiers(rootElement, 'bind', attribute) &&
            isPropertyChain(directiveExpression(rootElement, 'bind', attribute), [
              'props',
              property,
            ]),
        ),
      )
    ) {
      localFailures.push(`${label} must forward modelValue/title/${sizeProp} props directly`)
    }
    if (
      !hasNoDirectiveModifiers(rootElement, 'on', 'update:model-value') ||
      !emitsNamed(
          directiveExpression(rootElement, 'on', 'update:model-value'),
          'update:modelValue',
          '$event',
        )
    ) {
      localFailures.push(`${label} must forward the root model update directly`)
    }
  }

  const reachableSlots = slotElements(ast)
  const slotNames = reachableSlots
    .map((slot) => staticAttributeValue(slot, 'name') ?? 'default')
    .sort()
  const slotsAreExact = arraysEqual(slotNames, ['default', 'footer', 'header'])
  if (!slotsAreExact) {
    localFailures.push(`${label} must expose exactly header/default/footer slots`)
  }

  const entryFor = (element) => entries.find((entry) => entry.element === element)
  if (slotsAreExact) {
    const headerSlot = reachableSlots.find(
      (slot) => staticAttributeValue(slot, 'name') === 'header',
    )
    const headerProvider = entryFor(headerSlot)?.parent
    const headerProviderEntry = entryFor(headerProvider)
    if (
      !headerProvider ||
      headerProvider.tag !== 'template' ||
      headerProviderEntry?.parent !== rootElement ||
      !directive(headerProvider, 'slot', 'header') ||
      !hasNoDirectiveModifiers(headerProvider, 'slot', 'header') ||
      !isIdentifierValue(directiveExpression(headerProvider, 'slot', 'header'), 'headerProps') ||
      !isSlotsProperty(directiveExpression(headerProvider, 'if', undefined), 'header') ||
      !hasNoDirectiveModifiers(headerSlot, 'bind', undefined) ||
      !isIdentifierValue(directiveExpression(headerSlot, 'bind', undefined), 'headerProps')
    ) {
      localFailures.push(
        `${label} header slot must conditionally forward all Element Plus header props`,
      )
    }

    const defaultSlot = reachableSlots.find((slot) => !staticAttribute(slot, 'name'))
    if (entryFor(defaultSlot)?.parent !== rootElement) {
      localFailures.push(`${label} default slot must be forwarded directly to the root`)
    }

    const footerSlot = reachableSlots.find(
      (slot) => staticAttributeValue(slot, 'name') === 'footer',
    )
    const footerProvider = entryFor(footerSlot)?.parent
    const footerProviderEntry = entryFor(footerProvider)
    if (
      !footerProvider ||
      footerProvider.tag !== 'template' ||
      footerProviderEntry?.parent !== rootElement ||
      !directive(footerProvider, 'slot', 'footer') ||
      !isSlotsProperty(directiveExpression(footerProvider, 'if', undefined), 'footer')
    ) {
      localFailures.push(`${label} footer slot must be conditionally forwarded to the root`)
    }
  }

  const recipeClasses = elements
    .flatMap((element) => [
      ...(staticAttributeValue(element, 'class')?.split(/\s+/) ?? []),
      ...classArrayElements(element)
        .filter((entry) => ts.isStringLiteralLike(entry))
        .map((entry) => entry.text),
    ])
    .filter((name) => name.startsWith('glass-surface-'))
  const rootClasses = staticAttributeValue(rootElement, 'class')?.split(/\s+/) ?? []
  const ownsDynamicClassBinding = elements.some((element) =>
    Boolean(directive(element, 'bind', 'class')),
  )
  if (
    !rootClasses.includes(rootClass) ||
    ownsDynamicClassBinding ||
    !arraysEqual(recipeClasses, ['glass-surface-overlay'])
  ) {
    localFailures.push(`${label} root must own exactly one glass-surface-overlay recipe`)
  }

  const description = elements.find(
    (element) => element.tag === 'p' && hasStaticClass(element, `${rootClass}__description`),
  )
  const descriptionIsValid = Boolean(
    description &&
    entryFor(description)?.parent === rootElement &&
    isPropertyChain(directiveExpression(description, 'if', undefined), [
      'props',
      'description',
    ]) &&
    hasInterpolationProperty(description, ['props', 'description']),
  )
  if (!descriptionIsValid) {
    localFailures.push(`${label} must render semantic optional description text`)
  }
  const divider = elements.find(
    (element) => element.tag === 'hr' && hasStaticClass(element, `${rootClass}__divider`),
  )
  const dividerIsValid = Boolean(
    divider &&
    entryFor(divider)?.parent === rootElement &&
    isPropertyChain(directiveExpression(divider, 'if', undefined), [
      'props',
      'description',
    ]),
  )
  if (!dividerIsValid) {
    localFailures.push(`${label} must render a semantic description divider`)
  }

  const allowedTags = new Set(['el-dialog', 'el-drawer', 'liquidglasslayer', 'template', 'slot', 'p', 'hr'])
  const ownsForbiddenElement = allElements.some(
    (element) => !allowedTags.has(element.tag.toLowerCase()),
  )
  const ownsId = allElements.some(
    (element) => staticAttribute(element, 'id') || directive(element, 'bind', 'id'),
  )
  const ownsCustomDirective = allElements.some((element) =>
    element.props.some(
      (property) =>
        property.type === 7 &&
        !['bind', 'on', 'if', 'else-if', 'else', 'slot'].includes(property.name),
    ),
  )
  const ownsNestedEvent = allElements.some(
    (element) =>
      element !== rootElement &&
      element.props.some((property) => property.type === 7 && property.name === 'on'),
  )
  const ownsInteractiveSemantics = allElements.some((element) => {
    const role = staticAttributeValue(element, 'role')
    return Boolean(
      staticAttribute(element, 'tabindex') ||
        directive(element, 'bind', 'tabindex') ||
        role === 'button' ||
        role === 'dialog',
    )
  })
  const ownsInlineStyle = allElements.some((element) =>
    Boolean(staticAttribute(element, 'style') || directive(element, 'bind', 'style')),
  )
  const ownsUnexpectedNestedProps = !hasOnlyAllowedOverlayNestedProps(
    allElements,
    rootElement,
    rootClass,
  )
  const topologyEligible = Boolean(
    rootElement?.tag.toLowerCase() === rootTag &&
      slotsAreExact &&
      descriptionIsValid &&
      dividerIsValid,
  )
  const ownsUnexpectedTopology = Boolean(
    topologyEligible &&
      !hasExactOverlayTemplateTopology(ast, rootElement, rootTag, rootClass),
  )
  const ownsUnexpectedInterpolation = Boolean(
    descriptionIsValid && !hasExactOverlayInterpolation(ast, description),
  )
  const rootOwnsExtraBehavior = rootElement?.props.some((property) => {
    if (property.type === 6) {
      if (rootTag === 'el-dialog' && property.name === 'append-to-body' && !property.value) return false
      return property.name !== 'class' && !property.name.startsWith('data-')
    }
    if (property.type !== 7) return false
    if (property.name === 'on') {
      return !(
        property.arg?.isStatic &&
        property.arg.content === 'update:model-value'
      )
    }
    if (property.name === 'bind') {
      if (!property.arg) return !isPropertyChain(parseTemplateExpression(property.exp?.content), ['$attrs'])
      if (
        rootTag === 'el-drawer' &&
        property.arg.isStatic &&
        property.arg.content === 'append-to-body' &&
        isBinary(
          parseTemplateExpression(property.exp?.content),
          ts.SyntaxKind.ExclamationEqualsEqualsToken,
          (left) => isPropertyChain(left, ['$attrs', 'modal']),
          (right) => unwrapExpression(right)?.kind === ts.SyntaxKind.FalseKeyword,
        )
      ) {
        return false
      }
      return !(
        property.arg.isStatic &&
        ['model-value', 'title', sizeProp].includes(property.arg.content)
      )
    }
    return true
  })
  if (
    ownsForbiddenElement ||
    ownsId ||
    ownsCustomDirective ||
    ownsNestedEvent ||
    ownsInteractiveSemantics ||
    ownsInlineStyle ||
    ownsUnexpectedNestedProps ||
    ownsUnexpectedTopology ||
    ownsUnexpectedInterpolation ||
    rootOwnsExtraBehavior ||
    hasHomegrownOverlayScript(sourceFile) ||
    !hasOnlyAllowedOverlayScriptStatements(sourceFile)
  ) {
    localFailures.push(
      `${label} must leave mask, teleport, Escape, focus trap, close, title IDs, and lifecycle behavior to Element Plus`,
    )
  }
  if (hasPrivateOverlayStyle(styles, rootClass)) {
    localFailures.push(
      `${label} must not own a fixed overlay, blur, shadow, Element Plus skin, or private glass recipe`,
    )
  }
  return localFailures
}

async function validateAppDialog(source, label) {
  return validateOverlayAdapter(source, label, {
    rootTag: 'el-dialog',
    rootClass: 'app-dialog',
    sizeProp: 'width',
  })
}

async function validateAppDrawer(source, label) {
  return validateOverlayAdapter(source, label, {
    rootTag: 'el-drawer',
    rootClass: 'app-drawer',
    sizeProp: 'size',
  })
}

function isBinary(node, operator, leftMatches, rightMatches) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isBinaryExpression(expression) &&
      expression.operatorToken.kind === operator &&
      leftMatches(expression.left) &&
      rightMatches(expression.right),
  )
}

const requiredElementPlusMappings = [
  {
    selector: '.el-table',
    declarations: {
      '--el-table-header-bg-color': 'var(--surface-reading-header)',
      '--el-table-header-text-color': 'var(--text-muted)',
      '--el-table-text-color': 'var(--text-secondary)',
      '--el-table-border-color': 'var(--border-divider)',
    },
  },
  {
    selector: '.el-pagination',
    declarations: {
      '--el-fill-color-blank': 'var(--surface-solid-control)',
      '--el-pagination-button-color': 'var(--text-secondary)',
      '--el-pagination-button-disabled-color': 'var(--text-disabled)',
      '--el-pagination-button-disabled-bg-color': 'var(--surface-solid-disabled)',
      '--el-color-primary': 'var(--brand-primary)',
      '--el-border-color': 'var(--border-readable)',
    },
  },
  {
    selector: '.el-tabs',
    declarations: {
      '--el-text-color-primary': 'var(--text-primary)',
      '--el-text-color-regular': 'var(--text-secondary)',
      '--el-border-color-light': 'var(--border-subtle)',
      '--el-color-primary': 'var(--brand-primary)',
    },
  },
  {
    selector: '.el-dialog',
    declarations: {
      '--el-dialog-bg-color': 'var(--surface-solid-overlay)',
      '--el-text-color-primary': 'var(--text-primary)',
      '--el-border-color': 'var(--border-readable)',
    },
  },
  {
    selector: '.el-drawer',
    declarations: {
      '--el-drawer-bg-color': 'var(--surface-solid-overlay)',
      '--el-text-color-primary': 'var(--text-primary)',
      '--el-border-color': 'var(--border-readable)',
    },
  },
]

const requiredElementPlusFocusSelector =
  '.el-pagination .btn-prev:focus-visible, .el-pagination .btn-next:focus-visible, .el-pagination .el-pager li:focus-visible, .el-tabs__item:focus-visible'

function validateElementPlusMappings(source, label) {
  const localFailures = []
  let css
  try {
    css = sass.compileString(source, { style: 'expanded' }).css
  } catch (error) {
    return [`${label} Sass compile failed: ${formatCompilerError(error)}`]
  }
  const rules = compiledRules([css])
  for (const { selector, declarations } of requiredElementPlusMappings) {
    const exactRules = rules.filter((rule) => rule.selector === selector)
    if (exactRules.length !== 1) {
      localFailures.push(`${label} must contain exactly one global ${selector} mapping`)
      continue
    }
    for (const [property, expectedValue] of Object.entries(declarations)) {
      const matches = exactRules[0].declarations.filter(
        (declaration) => declaration.property === property && declaration.value === expectedValue,
      )
      if (matches.length !== 1) {
        localFailures.push(`${label} ${selector} must map ${property} to ${expectedValue}`)
      }
    }
    for (const { value } of exactRules[0].declarations) {
      for (const literal of forbiddenColorLiterals(value)) {
        localFailures.push(`${label} ${selector} must not contain raw product color ${literal}`)
      }
    }
  }
  const focusRules = rules.filter(({ selector }) => selector === requiredElementPlusFocusSelector)
  if (focusRules.length !== 1) {
    localFailures.push(
      `${label} pagination focus mapping must explicitly target btn-prev and btn-next at Element Plus specificity`,
    )
  } else if (
    !focusRules[0].declarations.some(
      ({ property, value }) =>
        property === 'outline' && /^2px solid var\(--border-focus\)$/.test(value),
    )
  ) {
    localFailures.push(`${label} pagination and tabs must share the semantic focus-visible ring`)
  }
  return localFailures
}

function validatesStatusTagType(sourceFile) {
  const body = computedInitializer(sourceFile, 'tagType')
  if (!body || !ts.isConditionalExpression(body)) return false
  const condition = unwrapExpression(body.condition)
  return Boolean(
    condition &&
      ts.isBinaryExpression(condition) &&
      condition.operatorToken.kind === ts.SyntaxKind.EqualsEqualsEqualsToken &&
      isPropertyChain(condition.left, ['props', 'tone']) &&
      isStringValue(condition.right, 'neutral') &&
      isStringValue(body.whenTrue, 'info') &&
      isPropertyChain(body.whenFalse, ['props', 'tone']),
  )
}

function isToneClassTemplate(node, sourceProperty) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isTemplateExpression(expression) &&
      expression.head.text === 'status-tag--' &&
      expression.templateSpans.length === 1 &&
      isPropertyChain(expression.templateSpans[0].expression, sourceProperty) &&
      expression.templateSpans[0].literal.text === '',
  )
}

async function validateMetricStrip(source, label) {
  const localFailures = await validateCommonSfc(source, label, {
    presentationReset: ['metric-strip', 'inline'],
    allowedVariables: [
      '--workbench-metric-icon-size',
      '--workbench-metric-label-size',
      '--workbench-metric-value-size',
    ],
  })
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const transformedAst = transformedTemplateAst(
    descriptor.template?.content ?? '',
    label,
    localFailures,
  )
  const rootElement = rootTemplateElement(ast)
  const transformedRoot = transformedRootElement(transformedAst)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!descriptor.scriptSetup || descriptor.scriptSetup.lang !== 'ts') {
    localFailures.push(`${label} must use <script setup lang="ts">`)
  }
  for (const [name, type, optional] of [
    ['items', 'MetricStripItem[]', false],
    ['density', 'WorkbenchDensity', true],
    ['presentation', ['panel', 'inline'], true],
    ['source', ['backdrop', 'wallpaper'], true],
    ['ariaLabel', 'string', true],
  ]) {
    if (!hasTypedProp(contract, name, type, optional)) {
      localFailures.push(`${label} must declare prop ${name}${optional ? '?' : ''}: ${type}`)
    }
  }
  if (!defaultMatches(contract, 'density', 'comfortable')) {
    localFailures.push(`${label} density must default to 'comfortable'`)
  }
  if (!defaultMatches(contract, 'presentation', 'panel')) {
    localFailures.push(`${label} presentation must default to 'panel'`)
  }
  if (!isPropertyChain(directiveExpression(rootElement, 'bind', 'data-presentation'), ['props', 'presentation'])) {
    localFailures.push(`${label} root must bind props.presentation to data-presentation`)
  }
  if (!defaultMatches(contract, 'source', 'backdrop')) {
    localFailures.push(label + ' source must default to backdrop')
  }
  if (!defaultMatches(contract, 'ariaLabel', '指标概览')) {
    localFailures.push(`${label} ariaLabel must default to '指标概览'`)
  }
  if (!importsDefault(sourceFile, 'MetricIconBg', './MetricIconBg.vue')) {
    localFailures.push(`${label} must import MetricIconBg from ./MetricIconBg.vue`)
  }

  const rootClasses = classArrayElements(rootElement)
  const isMetricSurfaceRecipe = (entry) =>
    isStringValue(entry, 'glass-surface-frost')
  const hasRootClass = rootClasses.some((entry) => isStringValue(entry, 'metric-strip'))
  const hasPanelRecipe = rootClasses.some(isMetricSurfaceRecipe)
  const hasDensityClass = rootClasses.some(isDensityClassCall)
  if (!hasRootClass || !hasPanelRecipe || !hasDensityClass) {
    localFailures.push(
      `${label} root must bind metric-strip, glass-surface-frost, and densityClass(props.density)`,
    )
  } else if (
    !classArrayMatchesExactly(rootElement, [
      (entry) => isStringValue(entry, 'metric-strip'),
      isMetricSurfaceRecipe,
      isDensityClassCall,
      isConditionalWallpaperSampleClass,
    ])
  ) {
    localFailures.push(`${label} root class binding must contain only the shared metric strip recipe`)
  }
  if (staticAttributeValue(rootElement, 'role') !== 'list') {
    localFailures.push(`${label} root must render role="list"`)
  }
  if (
    !isPropertyChain(directiveExpression(rootElement, 'bind', 'aria-label'), [
      'props',
      'ariaLabel',
    ])
  ) {
    localFailures.push(`${label} root must bind props.ariaLabel to aria-label`)
  }

  const directForNodes = transformedRoot?.children?.filter((node) => node.type === 11) ?? []
  const forNode = directForNodes.length === 1 ? directForNodes[0] : undefined
  const forSource = parseTemplateExpression(forNode?.source?.content)
  const itemElement =
    forNode?.children?.length === 1 && forNode.children[0].type === 1
      ? forNode.children[0]
      : undefined
  if (
    !forNode ||
    forNode.valueAlias?.content !== 'item' ||
    !isPropertyChain(forSource, ['props', 'items']) ||
    !itemElement ||
    staticAttributeValue(itemElement, 'role') !== 'listitem' ||
    !isPropertyChain(directiveExpression(itemElement, 'bind', 'key'), ['item', 'key'])
  ) {
    localFailures.push(`${label} must render one direct keyed role="listitem" per props.items entry`)
  }

  const itemNodes = itemElement ? transformedTemplateNodes(itemElement) : []
  const presentationIconNodes = itemNodes
    .filter((node) => node.type === 9 && node.branches.length === 1)
    .flatMap((node) => {
      const branch = node.branches[0]
      const condition = parseTemplateExpression(branch.condition?.content)
      if (
        !condition ||
        !ts.isBinaryExpression(condition) ||
        condition.operatorToken.kind !== ts.SyntaxKind.ExclamationEqualsEqualsToken ||
        !isPropertyChain(condition.left, ['props', 'presentation']) ||
        !isStringValue(condition.right, 'inline')
      ) return []
      return transformedTemplateNodes(branch)
    })
  const metricIcons = [...itemNodes, ...presentationIconNodes]
    .filter((node) => node.type === 1 && node.tag === 'MetricIconBg')
  const metricIcon = metricIcons.length === 1 ? metricIcons[0] : undefined
  if (
    !metricIcon ||
    !isPropertyChain(directiveExpression(metricIcon, 'bind', 'icon-key'), ['item', 'iconKey']) ||
    !isNullishDefault(
      directiveExpression(metricIcon, 'bind', 'tone'),
      ['item', 'tone'],
      'brand',
    )
  ) {
    localFailures.push(`${label} each item must render MetricIconBg from item.iconKey and item.tone`)
  }

  for (const [className, property] of [
    ['metric-strip__label', 'label'],
    ['metric-strip__value', 'value'],
  ]) {
    const element = elements.find((candidate) => hasStaticClass(candidate, className))
    if (!element || !hasInterpolationProperty(element, ['item', property])) {
      localFailures.push(`${label} must render item.${property} in ${className}`)
    }
  }
  const hint = elements.find((candidate) => hasStaticClass(candidate, 'metric-strip__hint'))
  if (
    !hint ||
    !isPropertyChain(directiveExpression(hint, 'if', undefined), ['item', 'hint']) ||
    !hasInterpolationProperty(hint, ['item', 'hint'])
  ) {
    localFailures.push(`${label} must render optional item.hint`)
  }

  const itemHasGlassClass = elements.some((element) => {
    const classNames = staticAttributeValue(element, 'class')?.split(/\s+/) ?? []
    return hasStaticClass(element, 'metric-strip__item') && classNames.some((name) => name.startsWith('glass-surface-'))
  })
  const itemRules = rulesForClass(styles, 'metric-strip__item')
  const itemOwnsCardRecipe = itemRules.some(({ declarations }) =>
    declarations.some(({ property }) =>
      [
        'background',
        'background-color',
        'box-shadow',
        '-webkit-box-shadow',
        'backdrop-filter',
        '-webkit-backdrop-filter',
      ].includes(property),
    ),
  )
  if (itemHasGlassClass || itemOwnsCardRecipe) {
    localFailures.push(`${label} items must not own an independent shadow/card glass recipe`)
  }
  const hasDivider = compiledRules(styles).some(
    ({ selector, declarations }) =>
      selector.includes('.metric-strip__item + .metric-strip__item') &&
      declarations.some(
        ({ property, value }) =>
          ['border-inline-start', 'border-left'].includes(property) &&
          /var\(\s*--border-divider\s*\)/.test(value),
      ),
  )
  if (!hasDivider) localFailures.push(`${label} must render tokenized internal item dividers`)
  if (!styleUsesVariable(styles, '--panel-padding') || !styleUsesVariable(styles, '--section-gap')) {
    localFailures.push(`${label} styles must consume foundation density variables`)
  }
  const rootRadiusProperties = new Set([
    'border-radius',
    'border-top-left-radius',
    'border-top-right-radius',
    'border-bottom-right-radius',
    'border-bottom-left-radius',
    'border-start-start-radius',
    'border-start-end-radius',
    'border-end-start-radius',
    'border-end-end-radius',
  ])
  const rootRadiusDeclarations = compiledRules(styles)
    .filter(({ selector }) => /^\.metric-strip(?:\[data-v-[^\]]+\])?$/.test(selector))
    .flatMap(({ declarations }) =>
      declarations.filter(({ property }) => rootRadiusProperties.has(property)),
    )
  if (
    rootRadiusDeclarations.length !== 1 ||
    rootRadiusDeclarations[0].property !== 'border-radius' ||
    rootRadiusDeclarations[0].value !== 'var(--radius-lg)'
  ) {
    localFailures.push(`${label} root must own exactly border-radius: var(--radius-lg)`)
  }
  return localFailures
}

async function validateStatusTag(source, label) {
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!descriptor.scriptSetup || descriptor.scriptSetup.lang !== 'ts') {
    localFailures.push(`${label} must use <script setup lang="ts">`)
  }
  for (const [name, type, optional] of [
    ['label', 'string', false],
    ['tone', 'StatusTone', true],
    ['size', ['small', 'default', 'large'], true],
    ['pulse', 'boolean', true],
  ]) {
    if (!hasTypedProp(contract, name, type, optional)) {
      const renderedType = Array.isArray(type) ? type.map((value) => `'${value}'`).join(' | ') : type
      localFailures.push(`${label} must declare prop ${name}${optional ? '?' : ''}: ${renderedType}`)
    }
  }
  if (!defaultMatches(contract, 'tone', 'neutral')) {
    localFailures.push(`${label} tone must default to 'neutral'`)
  }
  if (!defaultMatches(contract, 'size', 'small')) {
    localFailures.push(`${label} size must default to 'small'`)
  }
  if (!defaultMatches(contract, 'pulse', false)) {
    localFailures.push(`${label} pulse must default to false`)
  }
  if (!validatesStatusTagType(sourceFile)) {
    localFailures.push(`${label} must map neutral to Element Plus info and preserve semantic tag types`)
  }

  if (!rootElement || rootElement.tag.toLowerCase() !== 'el-tag' || !hasStaticClass(rootElement, 'status-tag')) {
    localFailures.push(`${label} must render exactly one root el-tag.status-tag`)
  }
  if (!isIdentifierValue(directiveExpression(rootElement, 'bind', 'type'), 'tagType')) {
    localFailures.push(`${label} el-tag must bind the semantic tagType`)
  }
  if (!isPropertyChain(directiveExpression(rootElement, 'bind', 'size'), ['props', 'size'])) {
    localFailures.push(`${label} el-tag must bind props.size`)
  }
  if (!isToneClassTemplate(directiveExpression(rootElement, 'bind', 'class'), ['props', 'tone'])) {
    localFailures.push(`${label} el-tag must bind the semantic status-tag tone class`)
  }
  if (!hasInterpolationProperty(rootElement, ['props', 'label'])) {
    localFailures.push(`${label} el-tag must render props.label`)
  }
  const pulseMarkers = elements.filter((element) => hasStaticClass(element, 'status-tag__pulse'))
  const pulseMarker = pulseMarkers.length === 1 ? pulseMarkers[0] : undefined
  if (
    !pulseMarker ||
    !isPropertyChain(directiveExpression(pulseMarker, 'if', undefined), ['props', 'pulse']) ||
    staticAttributeValue(pulseMarker, 'aria-hidden') !== 'true'
  ) {
    localFailures.push(`${label} pulse marker must be aria-hidden and render only from props.pulse`)
  }
  if (sourceContainsBusinessEnum(sourceFile) || templateContainsBusinessEnum(ast)) {
    localFailures.push(`${label} must not embed business status enum text`)
  }
  if (elements.some((element) => (staticAttributeValue(element, 'class') ?? '').includes('glass-surface-'))) {
    localFailures.push(`${label} must not own a private glass recipe`)
  }
  if (hasAnyDeclaration(styles, ['box-shadow', '-webkit-box-shadow', 'backdrop-filter', '-webkit-backdrop-filter'])) {
    localFailures.push(`${label} styles must not own glass shadows or backdrop filters`)
  }
  const requiredStatusVariables = ['success', 'warning', 'danger', 'info', 'neutral'].flatMap(
    (tone) => [`--status-${tone}`, `--status-${tone}-soft`],
  )
  if (!requiredStatusVariables.every((variable) => styleUsesVariable(styles, variable))) {
    localFailures.push(`${label} styles must use all semantic status color roles`)
  }
  return localFailures
}

function objectLiteralStringMap(sourceFile, name) {
  const declaration = findVariableDeclaration(sourceFile, name)
  const initializer = unwrapExpression(declaration?.initializer)
  if (!initializer || !ts.isObjectLiteralExpression(initializer)) return undefined
  const entries = []
  for (const property of initializer.properties) {
    if (!ts.isPropertyAssignment(property)) return undefined
    const key = nodeName(property.name)
    const value = unwrapExpression(property.initializer)
    if (!key || !value || !ts.isStringLiteralLike(value)) return undefined
    entries.push([key, value.text])
  }
  return Object.fromEntries(entries)
}

function validatesSemanticTone(sourceFile) {
  const body = computedInitializer(sourceFile, 'semanticTone')
  if (!body || !ts.isBinaryExpression(body)) return false
  const left = unwrapExpression(body.left)
  return Boolean(
    body.operatorToken.kind === ts.SyntaxKind.QuestionQuestionToken &&
      left &&
      ts.isElementAccessExpression(left) &&
      isIdentifierValue(left.expression, 'toneAliases') &&
      isPropertyChain(left.argumentExpression, ['props', 'tone']) &&
      isStringValue(body.right, 'brand'),
  )
}

function isMetricToneClassTemplate(node) {
  const expression = unwrapExpression(node)
  return Boolean(
    expression &&
      ts.isTemplateExpression(expression) &&
      expression.head.text === 'metric-icon-bg--' &&
      expression.templateSpans.length === 1 &&
      isIdentifierValue(expression.templateSpans[0].expression, 'semanticTone') &&
      expression.templateSpans[0].literal.text === '',
  )
}

async function validateMetricIconBg(source, label) {
  const localFailures = await validateCommonSfc(source, label, {
    allowedVariables: [
      '--metric-icon-bg-size',
      '--metric-icon-bg-radius',
      '--metric-icon-glyph-size',
      '--metric-icon-stroke-width',
    ],
  })
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const elements = templateElements(ast)
  const styles = await compiledStyleCodes(descriptor, label)

  if (!hasTypedProp(contract, 'iconKey', 'string', true) || !hasTypedProp(contract, 'tone', 'string', true)) {
    localFailures.push(`${label} must keep permissive optional string iconKey and tone props`)
  }
  if (!defaultMatches(contract, 'iconKey', 'scan') || !defaultMatches(contract, 'tone', 'brand')) {
    localFailures.push(`${label} must preserve scan/brand prop defaults`)
  }
  const actualToneAliases = objectLiteralStringMap(sourceFile, 'toneAliases')
  const expectedToneAliases = {
    brand: 'brand',
    success: 'success',
    warning: 'warning',
    danger: 'danger',
    info: 'info',
    neutral: 'neutral',
  }
  if (JSON.stringify(actualToneAliases) !== JSON.stringify(expectedToneAliases)) {
    localFailures.push(`${label} must map exactly the six semantic tones`)
  }
  if (!validatesSemanticTone(sourceFile)) {
    localFailures.push(`${label} semanticTone must normalize aliases and unknown strings to brand`)
  }
  if (
    !rootElement ||
    rootElement.tag !== 'span' ||
    !hasStaticClass(rootElement, 'metric-icon-bg') ||
    !isMetricToneClassTemplate(directiveExpression(rootElement, 'bind', 'class'))
  ) {
    localFailures.push(`${label} root must render the normalized semantic tone class`)
  }
  const slot = elements.find((element) => element.tagType === 2 && element.tag === 'slot')
  const hasSvgFallback = elements.some(
    (element) => element.tag === 'svg' && (directive(element, 'else-if', undefined) || directive(element, 'else', undefined)),
  )
  if (
    !slot ||
    !isPropertyChain(directiveExpression(slot, 'if', undefined), ['$slots', 'default']) ||
    !hasSvgFallback
  ) {
    localFailures.push(`${label} must preserve slot-first SVG fallback behavior`)
  }
  for (const tone of ['brand', 'success', 'warning', 'danger', 'info', 'neutral']) {
    if (rulesForClass(styles, `metric-icon-bg--${tone}`).length === 0) {
      localFailures.push(`${label} compiled styles must provide semantic class ${tone}`)
    }
  }
  const requiredVariables = [
    '--surface-glass-control',
    '--surface-glass-selected',
    '--inner-highlight',
    ...['success', 'warning', 'danger', 'info', 'neutral'].flatMap((tone) => [
      `--status-${tone}`,
      `--status-${tone}-soft`,
    ]),
  ]
  const hasBrandToken =
    styleUsesVariable(styles, '--brand-active') || styleUsesVariable(styles, '--brand-on-surface')
  if (!hasBrandToken || !requiredVariables.every((variable) => styleUsesVariable(styles, variable))) {
    localFailures.push(`${label} styles must use the foundation brand/status/surface roles`)
  }
  for (const { property, value } of compiledRules(styles).flatMap(({ declarations }) => declarations)) {
    if (property === 'filter' && /drop-shadow\s*\(/i.test(value)) {
      localFailures.push(`${label} compiled styles must not contain literal drop-shadow filters`)
    }
  }
  return localFailures
}

async function validateCommonStatusTag(source, label) {
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures
  const { descriptor } = parsed
  const sourceFile = parseTypeScript(
    descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const contract = propsContract(sourceFile)
  const ast = templateAst(descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)

  if (
    contract.typeLiteral?.members.length !== 1 ||
    !hasTypedProp(contract, 'status', 'string | null', true)
  ) {
    localFailures.push(`${label} must keep the exact status?: string | null public prop`)
  }
  if (!importsDefault(sourceFile, 'StatusTag', './common/StatusTag.vue')) {
    localFailures.push(`${label} must import the shared StatusTag adapter target`)
  }
  if (
    !importsNamed(
      sourceFile,
      ['commonStatusTagType', 'formatCommonStatusLabel'],
      '@/utils/uiLabels',
    )
  ) {
    localFailures.push(`${label} must preserve the uiLabels compatibility helpers`)
  }
  const labelBody = computedInitializer(sourceFile, 'label')
  if (!callsNamedWithProperty(labelBody, 'formatCommonStatusLabel', ['props', 'status'])) {
    localFailures.push(`${label} label must derive from formatCommonStatusLabel(props.status)`)
  }
  const toneBody = computedInitializer(sourceFile, 'tone')
  if (
    !isTypeReference(computedTypeArgument(sourceFile, 'tone'), 'StatusTone') ||
    !callsNamedWithProperty(toneBody, 'commonStatusTagType', ['props', 'status'])
  ) {
    localFailures.push(`${label} tone must adapt commonStatusTagType(props.status) to StatusTone`)
  }
  if (
    !rootElement ||
    rootElement.tag !== 'StatusTag' ||
    !isIdentifierValue(directiveExpression(rootElement, 'bind', 'label'), 'label') ||
    !isIdentifierValue(directiveExpression(rootElement, 'bind', 'tone'), 'tone')
  ) {
    localFailures.push(`${label} must delegate rendering to StatusTag with label and tone`)
  }
  if (templateElements(ast).some((element) => element.tag.toLowerCase() === 'el-tag')) {
    localFailures.push(`${label} must not bypass StatusTag with a raw el-tag`)
  }
  return localFailures
}

async function validateSyntheticComponent(source, label) {
  const localFailures = await validateCommonSfc(source, label)
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) return localFailures

  const ast = templateAst(parsed.descriptor.template?.content ?? '', label, localFailures)
  const rootElement = rootTemplateElement(ast)
  const classNames = staticAttribute(rootElement, 'class')?.value?.content.split(/\s+/) ?? []
  if (!classNames.some((className) => className.startsWith('glass-surface-'))) {
    localFailures.push(`${label} must include a glass-surface-* class`)
  }
  if (!classNames.some((className) => ['density-compact', 'density-comfortable', 'density-spacious'].includes(className))) {
    localFailures.push(`${label} must include a density class`)
  }
  return localFailures
}

function validateRepresentativeConsumer(source, label) {
  const localFailures = []
  const parsed = parse(source, { filename: label })
  if (parsed.errors.length > 0) {
    return [`${label} must import and render WorkbenchPanel instead of raw el-card`]
  }
  const sourceFile = parseTypeScript(
    parsed.descriptor.scriptSetup?.content ?? '',
    `${label} script setup`,
    localFailures,
  )
  const importsWorkbenchPanel = sourceFile.statements.some(
    (statement) =>
      ts.isImportDeclaration(statement) &&
      ts.isStringLiteral(statement.moduleSpecifier) &&
      statement.moduleSpecifier.text === '@/components/common/WorkbenchPanel.vue' &&
      statement.importClause?.name?.text === 'WorkbenchPanel',
  )
  const ast = templateAst(parsed.descriptor.template?.content ?? '', label, localFailures)
  const elements = templateElements(ast)
  const rendersWorkbenchPanel = elements.some((element) => element.tag === 'WorkbenchPanel')
  const rendersRawElementCard = elements.some((element) => element.tag.toLowerCase() === 'el-card')

  if (!importsWorkbenchPanel || !rendersWorkbenchPanel || rendersRawElementCard) {
    return [`${label} must import and render WorkbenchPanel instead of raw el-card`]
  }
  return localFailures
}
export {
  arraysEqual,
  componentFiles,
  failures,
  readNormalizedUtf8,
  root,
  validateAppDialog,
  validateAppDrawer,
  validateCommonSfc,
  validateCommonStatusTag,
  validateDataTableShell,
  validateElementPlusMappings,
  validateFilterBar,
  validateGlassWorkbench,
  validateMetricIconBg,
  validateMetricStrip,
  validatePageHeader,
  validateRepresentativeConsumer,
  validateStatusTag,
  validateSyntheticComponent,
  validateWorkbenchPanel
}
