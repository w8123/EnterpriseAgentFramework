import { existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { parse } from '@vue/compiler-sfc'

import {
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
  validateStatusTag,
  validateWorkbenchPanel
} from './glass-component-contract/validators.mjs'
import {
  runMutationProofs,
  mutationProofCount,
  safeVariantProofCount,
} from './glass-component-contract/proofs.mjs'

await runMutationProofs()
console.log(`MUTATION_PROOFS=${mutationProofCount}`)
console.log(`SAFE_VARIANT_PROOFS=${safeVariantProofCount}`)

const elementPlusPath = resolve(root, 'src/styles/_element-plus.scss')
if (!existsSync(elementPlusPath)) {
  failures.push('src/styles/_element-plus.scss is missing')
} else {
  failures.push(
    ...validateElementPlusMappings(
      readNormalizedUtf8(elementPlusPath),
      'src/styles/_element-plus.scss',
    ),
  )
}

for (const relativePath of componentFiles) {
  const absolutePath = resolve(root, relativePath)
  if (!existsSync(absolutePath)) {
    if (relativePath.endsWith('glassWorkbench.ts')) {
      failures.push(`${relativePath} is missing; Task 2 type contracts unavailable`)
    } else if (relativePath.endsWith('PageHeader.vue')) {
      failures.push(`${relativePath} is missing; PageHeader component recipe unavailable`)
    } else if (relativePath.endsWith('WorkbenchPanel.vue')) {
      failures.push(`${relativePath} is missing; WorkbenchPanel component recipe unavailable`)
    } else if (relativePath.endsWith('FilterBar.vue')) {
      failures.push(`${relativePath} is missing; FilterBar component contract unavailable`)
    } else if (relativePath.endsWith('DataTableShell.vue')) {
      failures.push(`${relativePath} is missing; DataTableShell component contract unavailable`)
    } else {
      failures.push(`${relativePath} is missing`)
    }
    continue
  }
  const source = readNormalizedUtf8(absolutePath)
  if (relativePath.endsWith('glassWorkbench.ts')) {
    failures.push(...(await validateGlassWorkbench(source, relativePath)))
  } else if (relativePath.endsWith('PageHeader.vue')) {
    failures.push(...(await validatePageHeader(source, relativePath)))
  } else if (relativePath.endsWith('MetricStrip.vue')) {
    failures.push(...(await validateMetricStrip(source, relativePath)))
  } else if (relativePath.endsWith('WorkbenchPanel.vue')) {
    failures.push(...(await validateWorkbenchPanel(source, relativePath)))
  } else if (relativePath.endsWith('FilterBar.vue')) {
    failures.push(...(await validateFilterBar(source, relativePath)))
  } else if (relativePath.endsWith('DataTableShell.vue')) {
    failures.push(...(await validateDataTableShell(source, relativePath)))
  } else if (relativePath.endsWith('StatusTag.vue') && relativePath.includes('/common/')) {
    failures.push(...(await validateStatusTag(source, relativePath)))
  } else if (relativePath.endsWith('MetricIconBg.vue')) {
    failures.push(...(await validateMetricIconBg(source, relativePath)))
  } else if (relativePath.endsWith('CommonStatusTag.vue')) {
    failures.push(...(await validateCommonStatusTag(source, relativePath)))
  } else if (relativePath.endsWith('AppDialog.vue')) {
    failures.push(...(await validateAppDialog(source, relativePath)))
  } else if (relativePath.endsWith('AppDrawer.vue')) {
    failures.push(...(await validateAppDrawer(source, relativePath)))
  } else if (relativePath.endsWith('.vue')) {
    failures.push(...(await validateCommonSfc(source, relativePath)))
  }
}

const toolListConsumerPath = resolve(root, 'src/views/tool/ToolList.vue')
if (existsSync(toolListConsumerPath)) {
  failures.push('src/views/tool/ToolList.vue must stay retired; generic Tool is not a product asset')
}

// The outer adapters own pagination and filter actions delegated by the shared shells.
const adapters = [
  ['src/components/common/LiquidGlassTable.vue', [
    '#toolbar', '<slot name="toolbar"', '#empty', '<slot name="empty"', '#pagination', '<slot name="pagination"',
    'props.showPagination && (props.total > 0 || props.showEmptyPagination || $slots.pagination)',
    '<LiquidGlassPagination', 'v-model:current-page="currentPage"', 'v-model:page-size="pageSize"',
    "@change=\"(page, size) => emit('change', page, size)\"",
  ]],
  ['src/components/common/LiquidGlassFilterBar.vue', [
    '<FilterBar', "@query=\"emit('query')\"", '#actions', '<slot name="actions">', 'native-type="button"',
    "@click=\"emit('reset')\"", 'native-type="submit"',
  ]],
]
for (const [label, required] of adapters) {
  const { descriptor, errors } = parse(readNormalizedUtf8(resolve(root, label)), { filename: label })
  if (errors.length) failures.push(label + ' must parse as a Vue component')
  const template = descriptor.template?.content.replace(/<!--[\s\S]*?-->/g, '') ?? ''
  for (const token of required) {
    if (!template.includes(token)) failures.push(label + ' template must include ' + token)
  }
}

const agentConsumers = [
  ['src/views/agent/AgentEdit.vue', ['<WorkbenchPage', 'domain="agent"', '<AgentDetailOverview', '<AgentBasicSection']],
  ['src/views/agent/edit/AgentBasicSection.vue', ['<AppDialog', 'id="agent-config-basic"', ':model="draft"', ':rules="rules"']],
]
for (const [label, required] of agentConsumers) {
  const file = resolve(root, label)
  if (!existsSync(file)) {
    failures.push(label + ' is missing')
    continue
  }
  const source = readNormalizedUtf8(file)
  failures.push(...(await validateCommonSfc(source, label)))
  for (const token of required) {
    if (!source.includes(token)) failures.push(label + ' must include ' + token)
  }
  if (/PAGE_ENTRY|agentDefinitionId/.test(source)) {
    failures.push(label + ' must not reintroduce retired PAGE_ENTRY or agentDefinitionId')
  }
}

const mcpOnboardingConsumerPath = resolve(root, 'src/views/mcp/McpOnboarding.vue')
if (existsSync(mcpOnboardingConsumerPath)) {
  failures.push('src/views/mcp/McpOnboarding.vue must stay retired; onboarding now belongs to MCP publication detail')
}

const toolRetrievalTestConsumerPath = resolve(root, 'src/views/tool/ToolRetrievalTest.vue')
if (existsSync(toolRetrievalTestConsumerPath)) {
  failures.push('src/views/tool/ToolRetrievalTest.vue must stay retired; the 实验室 retrieval page was removed')
}

if (failures.length > 0) {
  console.error(failures.join('\n'))
  process.exit(1)
}

console.log('ReachAI glass component contract is aligned.')
