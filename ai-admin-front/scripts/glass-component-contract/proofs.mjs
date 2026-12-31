import {
  syntheticAppDialog,
  syntheticAppDrawer,
  syntheticCommonStatusTag,
  syntheticComponent,
  syntheticConsumer,
  syntheticDataTableShell,
  syntheticElementPlusMappings,
  syntheticFilterBar,
  syntheticGlassWorkbench,
  syntheticMetricIconBg,
  syntheticMetricStrip,
  syntheticPageHeader,
  syntheticStatusTag,
  syntheticWorkbenchPanel
} from './fixtures.mjs'
import {
  arraysEqual,
  failures,
  validateAppDialog,
  validateAppDrawer,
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
} from './validators.mjs'

let mutationProofCount = 0
let safeVariantProofCount = 0

async function runMutationProof(name, mutate, expectedFailure) {
  const mutationFailures = await validateSyntheticComponent(
    mutate(syntheticComponent),
    `mutation:${name}`,
  )
  if (
    mutationFailures.length !== 1 ||
    mutationFailures[0] !== `mutation:${name} ${expectedFailure}`
  ) {
    failures.push(
      `mutation proof ${name} expected exactly "${expectedFailure}"; got ${mutationFailures.join(' | ') || '(none)'}`,
    )
    return
  }
  mutationProofCount += 1
  console.log(`Mutation proof ${name}: ${expectedFailure}`)
}

async function runContractMutationProof(name, source, validate, mutate, expectedFailure) {
  const label = `mutation:${name}`
  const mutationFailures = await validate(mutate(source), label)
  const expected = (Array.isArray(expectedFailure) ? expectedFailure : [expectedFailure])
    .map(message => `${label} ${message}`).sort()
  if (!arraysEqual([...mutationFailures].sort(), expected)) {
    failures.push(
      `mutation proof ${name} expected exactly "${expectedFailure}"; got ${mutationFailures.join(' | ') || '(none)'}`,
    )
    return
  }
  mutationProofCount += 1
  console.log(`Mutation proof ${name}: ${expectedFailure}`)
}

async function runPassingContractVariantProof(name, source, validate, mutate) {
  const label = `safe-variant:${name}`
  const variantFailures = await validate(mutate(source), label)
  if (variantFailures.length > 0) {
    failures.push(
      `safe variant proof ${name} must pass; got ${variantFailures.join(' | ')}`,
    )
    return
  }
  safeVariantProofCount += 1
  console.log(`Safe variant proof ${name}: pass`)
}

function replaceRequired(source, search, replacement, label) {
  const mutated = source.replace(search, replacement)
  if (mutated === source) throw new Error(`${label} could not locate its required source span`)
  return mutated
}

async function runMutationProofs() {
  let baselineFailed = false
  const baselineFailures = await validateSyntheticComponent(
    syntheticComponent,
    'synthetic component baseline',
  )
  if (baselineFailures.length > 0) {
    failures.push(`synthetic component baseline must pass: ${baselineFailures.join(' | ')}`)
    baselineFailed = true
  }

  const consumerBaselineFailures = validateRepresentativeConsumer(
    syntheticConsumer,
    'synthetic consumer baseline',
  )
  if (consumerBaselineFailures.length > 0) {
    failures.push(`synthetic consumer baseline must pass: ${consumerBaselineFailures.join(' | ')}`)
    baselineFailed = true
  }

  for (const [name, source, validate] of [
    ['glass workbench', syntheticGlassWorkbench, validateGlassWorkbench],
    ['PageHeader', syntheticPageHeader, validatePageHeader],
    ['WorkbenchPanel', syntheticWorkbenchPanel, validateWorkbenchPanel],
    ['FilterBar', syntheticFilterBar, validateFilterBar],
    ['DataTableShell', syntheticDataTableShell, validateDataTableShell],
    ['AppDialog', syntheticAppDialog, validateAppDialog],
    ['AppDrawer', syntheticAppDrawer, validateAppDrawer],
    ['Element Plus Task 4 mappings', syntheticElementPlusMappings, validateElementPlusMappings],
    ['MetricStrip', syntheticMetricStrip, validateMetricStrip],
    ['StatusTag', syntheticStatusTag, validateStatusTag],
    ['MetricIconBg', syntheticMetricIconBg, validateMetricIconBg],
    ['CommonStatusTag', syntheticCommonStatusTag, validateCommonStatusTag],
  ]) {
    const baselineFailures = await validate(source, `synthetic ${name} baseline`)
    if (baselineFailures.length > 0) {
      failures.push(`synthetic ${name} baseline must pass: ${baselineFailures.join(' | ')}`)
      baselineFailed = true
    }
  }

  if (baselineFailed) return

  for (const [name, fixture, check] of [
    ['dialog', syntheticAppDialog, validateAppDialog],
    ['drawer', syntheticAppDrawer, validateAppDrawer],
  ]) {
    await runContractMutationProof(name + '-missing-glass-layer', fixture, check,
      source => source.replace(/<LiquidGlassLayer [^>]+\/>/, ''),
      'must leave mask, teleport, Escape, focus trap, close, title IDs, and lifecycle behavior to Element Plus')
  }
  await runContractMutationProof('data-table-loading-message', syntheticDataTableShell, validateDataTableShell,
    source => source.replace(':element-loading-text="props.loadingText"', ''),
    'root must bind props.loadingText')
  await runContractMutationProof('metric-strip-frost', syntheticMetricStrip, validateMetricStrip,
    source => source.replace('glass-surface-frost', 'glass-surface-panel'),
    'root must bind metric-strip, glass-surface-frost, and densityClass(props.density)')


  await runMutationProof(
    'remove-glass-surface',
    (source) => source.replace(' glass-surface-panel', ''),
    'must include a glass-surface-* class',
  )
  await runMutationProof(
    'hard-coded-color',
    (source) => source.replace('var(--text-primary)', '#111827'),
    'compiled style 1 must not contain color literal #111827',
  )
  await runMutationProof(
    'backdrop-filter',
    (source) =>
      source.replace(
        'color: var(--text-primary);',
        'color: var(--text-primary);\n  backdrop-filter: blur(20px);',
      ),
    'compiled style 1 must not declare backdrop-filter',
  )
  await runMutationProof(
    'remove-density',
    (source) => source.replace(' density-comfortable', ''),
    'must include a density class',
  )
  await runMutationProof(
    'data-glass-surface',
    (source) =>
      source
        .replace(' glass-surface-panel', '')
        .replace('<section class=', '<section data-recipe="glass-surface-panel" class='),
    'must include a glass-surface-* class',
  )

  const rawElementCardConsumer = syntheticConsumer
    .replace(
      "import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'",
      "import { ElCard } from 'element-plus'",
    )
    .replace('<WorkbenchPanel>', '<el-card>')
    .replace('</WorkbenchPanel>', '</el-card>')
  const consumerMutationFailures = validateRepresentativeConsumer(
    rawElementCardConsumer,
    'mutation:raw-el-card',
  )
  const expectedConsumerFailure =
    'mutation:raw-el-card must import and render WorkbenchPanel instead of raw el-card'
  if (
    consumerMutationFailures.length !== 1 ||
    consumerMutationFailures[0] !== expectedConsumerFailure
  ) {
    failures.push(
      `mutation proof raw-el-card expected exactly "${expectedConsumerFailure}"; got ${consumerMutationFailures.join(' | ') || '(none)'}`,
    )
  } else {
    mutationProofCount += 1
    console.log(
      'Mutation proof raw-el-card: must import and render WorkbenchPanel instead of raw el-card',
    )
  }

  const commentedConsumer = syntheticConsumer.replace(
    '<WorkbenchPanel>Representative content</WorkbenchPanel>',
    '<!-- <WorkbenchPanel>Representative content</WorkbenchPanel> -->',
  )
  const commentedConsumerFailures = validateRepresentativeConsumer(
    commentedConsumer,
    'mutation:commented-workbench-panel',
  )
  const expectedCommentedConsumerFailure =
    'mutation:commented-workbench-panel must import and render WorkbenchPanel instead of raw el-card'
  if (
    commentedConsumerFailures.length !== 1 ||
    commentedConsumerFailures[0] !== expectedCommentedConsumerFailure
  ) {
    failures.push(
      `mutation proof commented-workbench-panel expected exactly "must import and render WorkbenchPanel instead of raw el-card"; got ${commentedConsumerFailures.join(' | ') || '(none)'}`,
    )
  } else {
    mutationProofCount += 1
    console.log(
      'Mutation proof commented-workbench-panel: must import and render WorkbenchPanel instead of raw el-card',
    )
  }

  await runContractMutationProof(
    'remove-density-type-member',
    syntheticGlassWorkbench,
    validateGlassWorkbench,
    (source) => source.replace(" | 'spacious'", ''),
    "must export WorkbenchDensity = 'compact' | 'comfortable' | 'spacious'",
  )
  await runContractMutationProof(
    'change-density-helper',
    syntheticGlassWorkbench,
    validateGlassWorkbench,
    (source) => source.replace('return `density-${density}`', 'return `size-${density}`'),
    'densityClass must map WorkbenchDensity to `density-${WorkbenchDensity}`',
  )
  await runContractMutationProof(
    'page-header-remove-prop',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('  title: string\n', ''),
    'must declare prop title: string',
  )
  await runContractMutationProof(
    'page-header-remove-slot',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace(' name="leading"', ''),
    'must expose leading slot',
  )
  await runContractMutationProof(
    'page-header-remove-emit',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('const emit = defineEmits<{ back: [] }>()', 'const emit = () => undefined'),
    'must declare back emit',
  )
  await runContractMutationProof(
    'page-header-remove-root-recipe',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace("'glass-surface-panel', ", ''),
    'root must include glass-surface-panel recipe',
  )
  await runContractMutationProof(
    'page-header-remove-density-binding',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace(', densityClass(props.density)', ''),
    'root must apply densityClass(props.density)',
  )
  await runContractMutationProof(
    'workbench-panel-retired-level-prop',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    source => source.replace('  density?: WorkbenchDensity', '  level?: string\n  density?: WorkbenchDensity'),
    'must accept only title, description and density',
  )
  await runContractMutationProof(
    'workbench-panel-remove-slot',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) => source.replace(' name="footer"', ''),
    'must expose footer slot',
  )
  await runContractMutationProof(
    'workbench-panel-remove-root-recipe',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    source => source.replace("'glass-surface-panel'", "'glass-surface-control'"),
    'root must use glass-surface-panel',
  )
  await runContractMutationProof(
    'workbench-panel-remove-density-binding',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) => source.replace(', densityClass(props.density)', ''),
    'root must apply densityClass(props.density)',
  )
  await runContractMutationProof(
    'page-header-commented-prop',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('  title: string\n', '  /*\n  title: string\n  */\n'),
    'must declare prop title: string',
  )
  await runContractMutationProof(
    'page-header-commented-slot',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('<slot name="leading" />', '<!-- <slot name="leading" /> -->'),
    'must expose leading slot',
  )
  await runContractMutationProof(
    'page-header-commented-emit',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source.replace(
        'const emit = defineEmits<{ back: [] }>()',
        'const emit = () => undefined\n/* defineEmits<{ back: [] }>() */',
      ),
    'must declare back emit',
  )
  await runContractMutationProof(
    'page-header-commented-click',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source
        .replace('      @click="emit(\'back\')"\n', '')
        .replace('      Back', '      <!-- @click="emit(\'back\')" -->\n      Back'),
    'back button must emit back on click',
  )
  await runContractMutationProof(
    'page-header-data-root-recipe',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source
        .replace("'glass-surface-panel', ", '')
        .replace('<header :class=', '<header data-recipe="glass-surface-panel" :class='),
    'root must include glass-surface-panel recipe',
  )
  await runContractMutationProof(
    'page-header-data-density-binding',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source
        .replace(', densityClass(props.density)', '')
        .replace('<header :class=', '<header data-density="densityClass(props.density)" :class='),
    'root must apply densityClass(props.density)',
  )
  await runContractMutationProof(
    'workbench-panel-no-computed-recipe',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    source => source.replace("'glass-surface-panel'", "surfaceClass"),
    'root must use glass-surface-panel',
  )
  await runContractMutationProof(
    'workbench-panel-dual-root-recipes',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace("'glass-surface-panel'", "'glass-surface-panel', 'glass-surface-control'"),
    'root class binding must contain only workbench-panel, glass-surface-panel, and densityClass(props.density)',
  )
  await runContractMutationProof(
    'workbench-panel-data-footer-structure',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        'class="workbench-panel__footer"',
        'data-contract="workbench-panel__footer"',
      ),
    'must expose coherent footer structure',
  )
  await runContractMutationProof(
    'page-header-private-css-variable',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source.replace(
        'padding: var(--layout-page-header-padding-block) var(--layout-page-header-padding-inline);',
        'padding: var(--layout-page-header-padding-block) var(--layout-page-header-padding-inline);\n  color: var(--page-header-private-text);',
      ),
    'compiled style 1 references undeclared CSS variable --page-header-private-text',
  )
  await runContractMutationProof(
    'workbench-panel-private-css-variable',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        'padding: var(--panel-padding);',
        'padding: var(--panel-padding);\n  color: var(--workbench-panel-private-text);',
      ),
    'compiled style 1 references undeclared CSS variable --workbench-panel-private-text',
  )
  await runContractMutationProof(
    'page-header-remove-show-back-prop',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('  showBack?: boolean\n', ''),
    'must declare prop showBack?: boolean',
  )
  await runContractMutationProof(
    'page-header-remove-show-back-default',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('  showBack: false,\n', ''),
    'showBack must default to false',
  )
  await runContractMutationProof(
    'page-header-ignore-show-back-condition',
    syntheticPageHeader,
    validatePageHeader,
    (source) => source.replace('v-if="props.showBack"', 'v-if="true"'),
    'back button must render from props.showBack',
  )
  await runContractMutationProof(
    'workbench-panel-extra-root-class-object',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        'densityClass(props.density)]',
        "densityClass(props.density), { 'glass-surface-control': true }]",
      ),
    'root class binding must contain only workbench-panel, glass-surface-panel, and densityClass(props.density)',
  )
  await runContractMutationProof(
    'page-header-unreachable-leading-slot',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source.replace(
        '<slot name="leading" />',
        '<template v-if="false"><slot name="leading" /></template>',
      ),
    'must expose leading slot',
  )
  await runContractMutationProof(
    'page-header-unreachable-back-button',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source
        .replace('    <button\n', '    <template v-if="false">\n    <button\n')
        .replace('    </button>\n', '    </button>\n    </template>\n'),
    'back button must be reachable',
  )
  await runContractMutationProof(
    'page-header-unreachable-conditional-slot',
    syntheticPageHeader,
    validatePageHeader,
    (source) =>
      source.replace(
        '<slot name="tags" />',
        '<template v-if="true" /><template v-else-if="true"><slot name="tags" /></template>',
      ),
    'must expose tags slot',
  )
  await runContractMutationProof(
    'workbench-panel-unreachable-header',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        '<header class="workbench-panel__header">',
        '<header><div v-if="undefined" class="workbench-panel__header" />',
      ),
    'must expose coherent header structure',
  )
  await runContractMutationProof(
    'workbench-panel-unreachable-body',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        '<div class="workbench-panel__body"><slot /></div>',
        '<div><div v-if="0" class="workbench-panel__body" /><slot /></div>',
      ),
    'must expose coherent body structure',
  )
  await runContractMutationProof(
    'workbench-panel-unreachable-footer',
    syntheticWorkbenchPanel,
    validateWorkbenchPanel,
    (source) =>
      source.replace(
        '<footer class="workbench-panel__footer">',
        '<footer><div v-if="null" class="workbench-panel__footer" />',
      ),
    'must expose coherent footer structure',
  )
  await runContractMutationProof(
    'filter-bar-inline-only',
    syntheticFilterBar,
    validateFilterBar,
    source => source.replace('data-presentation="inline"', 'data-presentation="panel"'),
    'root must declare inline presentation',
  )
  await runContractMutationProof(
    'filter-bar-no-inner-reset',
    syntheticFilterBar,
    validateFilterBar,
    source => source.replace('query: []', 'query: []; reset: []'),
    'must emit only query',
  )
  await runContractMutationProof(
    'filter-bar-prop-shape',
    syntheticFilterBar,
    validateFilterBar,
    source => source.replace('  density?:', '  loading?: boolean\n  density?:'),
    'must accept only density',
  )
  await runContractMutationProof(
    'filter-bar-default-slot-ownership',
    syntheticFilterBar,
    validateFilterBar,
    (source) => source.replace(
      '<div class="filter-bar__fields"><slot /></div>',
      '<div class="filter-bar__fields" /><slot />',
    ),
    'filter-bar__fields must directly own the default slot',
  )
  await runContractMutationProof(
    'filter-bar-submit-navigation',
    syntheticFilterBar,
    validateFilterBar,
    (source) => source.replace('@submit.prevent="emit(\'query\')"', '@submit="emit(\'query\')"'),
    'form submit must prevent navigation and emit query',
  )
  await runContractMutationProof(
    'filter-bar-wrong-surface',
    syntheticFilterBar,
    validateFilterBar,
    (source) => source.replace("'glass-surface-control'", "'glass-surface-panel'"),
    'root must bind only filter-bar, glass-surface-control, and densityClass(props.density)',
  )
  await runContractMutationProof(
    'filter-bar-no-inner-buttons',
    syntheticFilterBar,
    validateFilterBar,
    source => source.replace('<slot name="actions" />', '<slot name="actions"><el-button /></slot>'),
    'actions must contain only the actions slot',
  )
  await runContractMutationProof(
    'filter-bar-page-scoped-element-skin',
    syntheticFilterBar,
    validateFilterBar,
    (source) => source.replace(
      '</style>',
      ':deep(.el-button) { color: var(--text-primary); }\n</style>',
    ),
    'must not contain page-scoped Element Plus skin',
  )
  for (const [name, source, validate, alternate, propFailure, expectedUnion] of [
    ['page-header', syntheticPageHeader, validatePageHeader, 'plain', 'must declare prop presentation?: panel,plain', "'panel' | 'plain'"],
    ['metric-strip', syntheticMetricStrip, validateMetricStrip, 'inline', 'must declare prop presentation?: panel,inline', "'panel' | 'inline'"],
  ]) {
    await runPassingContractVariantProof(
      `${name}-presentation-expression-parentheses`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        ':data-presentation="props.presentation"',
        ':data-presentation="(props.presentation)"',
        `${name} presentation safe expression variant`,
      ),
    )
    await runContractMutationProof(
      `${name}-presentation-widened-type`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        `presentation?: ${expectedUnion}`,
        `presentation?: ${expectedUnion} | 'hidden'`,
        `${name} presentation widened type mutation`,
      ),
      propFailure,
    )
    await runContractMutationProof(
      `${name}-presentation-wrong-default`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        "presentation: 'panel'",
        `presentation: '${alternate}'`,
        `${name} presentation default mutation`,
      ),
      name === 'filter-bar' ? 'presentation must use its shared default' : "presentation must default to 'panel'",
    )
    await runContractMutationProof(
      `${name}-presentation-static-root`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        ':data-presentation="props.presentation"',
        'data-presentation="panel"',
        `${name} presentation binding mutation`,
      ),
      'root must bind props.presentation to data-presentation',
    )
  }
  for (const [name, source, validate, className] of [
    ['filter-bar', syntheticFilterBar, validateFilterBar, 'filter-bar'],
    ['metric-strip', syntheticMetricStrip, validateMetricStrip, 'metric-strip'],
  ]) {
    const inlineSelector = `.${className}[data-presentation='inline']`
    await runPassingContractVariantProof(
      `${name}-inline-reset-selector-double-quotes`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        inlineSelector,
        `.${className}[data-presentation="inline"]`,
        `${name} inline reset selector safe quote variant`,
      ),
    )
    for (const [suffix, replacement] of [
      ['default-root', `.${className}`],
      ['panel-root', `.${className}[data-presentation='panel']`],
      ['descendant', `${inlineSelector} .${className}__content`],
    ]) {
      await runContractMutationProof(
        `${name}-inline-reset-${suffix}`,
        source,
        validate,
        (candidate) => replaceRequired(candidate, inlineSelector, replacement, `${name} reset ${suffix} mutation`),
        [
          'compiled style 1 must not contain literal box-shadow: none',
          ...(name === 'filter-bar'
            ? ['must leave box-shadow ownership to the glass recipe']
            : [
                'compiled style 1 must not declare backdrop-filter',
                ...(suffix === 'default-root' ? ['root must own exactly border-radius: var(--radius-lg)'] : []),
              ]),
        ],
      )
    }
    await runContractMutationProof(
      `${name}-inline-reset-restored-shadow`,
      source,
      validate,
      (candidate) => replaceRequired(
        candidate,
        '  box-shadow: none;',
        '  box-shadow: 0 1px 4px currentColor;',
        `${name} inline reset shadow mutation`,
      ),
      [
        'compiled style 1 must not contain literal box-shadow: 0 1px 4px currentColor',
        ...(name === 'filter-bar' ? ['must leave box-shadow ownership to the glass recipe'] : []),
      ],
    )
  }
  await runContractMutationProof(
    'metric-strip-inline-reset-restored-backdrop-filter',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => replaceRequired(
      source,
      '  backdrop-filter: none;',
      '  backdrop-filter: blur(12px);',
      'MetricStrip inline reset backdrop mutation',
    ),
    'compiled style 1 must not declare backdrop-filter',
  )
  await runPassingContractVariantProof(
    'metric-strip-inline-icon-safe-condition',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => replaceRequired(
      source,
      '<MetricIconBg :icon-key=',
      '<MetricIconBg v-if="props.presentation !== \'inline\'" :icon-key=',
      'MetricStrip inline icon condition safe variant',
    ),
  )
  for (const [name, condition] of [
    ['hidden-icon', 'false'],
    ['reversed-icon', "props.presentation === 'inline'"],
    ['unrelated-icon', "props.density !== 'compact'"],
  ]) {
    await runContractMutationProof(
      `metric-strip-inline-${name}`,
      syntheticMetricStrip,
      validateMetricStrip,
      (source) => replaceRequired(
        source,
        '<MetricIconBg :icon-key=',
        `<MetricIconBg v-if="${condition}" :icon-key=`,
        `MetricStrip inline ${name} mutation`,
      ),
      'each item must render MetricIconBg from item.iconKey and item.tone',
    )
  }
  await runContractMutationProof(
    'data-table-shell-prop-shape',
    syntheticDataTableShell,
    validateDataTableShell,
    source => source.replace('  loading?:', '  currentPage?: number\n  loading?:'),
    'must declare exactly the controlled table-shell props',
  )
  await runContractMutationProof('data-table-shell-persistent-body-default', syntheticDataTableShell, validateDataTableShell,
    source => replaceRequired(source, 'preserveEmptyBody: false', 'preserveEmptyBody: true', 'persistent body default'),
    'persistent empty body must default to false')
  await runContractMutationProof('data-table-shell-persistent-body-binding', syntheticDataTableShell, validateDataTableShell,
    source => replaceRequired(source, "{ 'data-table-shell--preserve-empty-body': props.preserveEmptyBody }", "{ 'data-table-shell--preserve-empty-body': props.empty }", 'persistent body binding'),
    'root must bind only data-table-shell, one glass-surface-panel, densityClass(props.density), and is-empty for empty && !loading')
  await runContractMutationProof(
    'data-table-shell-raw-table',
    syntheticDataTableShell,
    validateDataTableShell,
    (source) => source.replace('<div class="data-table-shell__body"><slot /></div>', '<div class="data-table-shell__body"><slot /><el-table /></div>'),
    'must never create an el-table',
  )
  await runContractMutationProof(
    'data-table-shell-loading-empty',
    syntheticDataTableShell,
    validateDataTableShell,
    (source) => source.replace('v-if="props.empty && !props.loading"', 'v-if="props.empty"'),
    'empty region must render its slot/fallback only for empty && !loading',
  )
  await runContractMutationProof(
    'data-table-shell-pagination-gate',
    syntheticDataTableShell,
    validateDataTableShell,
    source => source.replace('v-if="$slots.pagination"', 'v-if="props.total > 0"'),
    'pagination must be a conditional slot without a native paginator',
  )
  await runContractMutationProof(
    'data-table-shell-no-inner-paginator',
    syntheticDataTableShell,
    validateDataTableShell,
    source => source.replace('<slot name="pagination" />', '<slot name="pagination"><el-pagination /></slot>'),
    'pagination must be a conditional slot without a native paginator',
  )
  await runContractMutationProof(
    'data-table-shell-extra-glass-recipe',
    syntheticDataTableShell,
    validateDataTableShell,
    (source) => source.replace('</section>', '<span class="glass-surface-control" /></section>'),
    'must own exactly one glass-surface-panel recipe',
  )
  for (const [name, needle, replacement] of [
    ['data-table-shell-extra-root-class', "'data-table-shell',", "'data-table-shell', 'rogue-class',"],
    ['data-table-shell-duplicate-root-recipe', "'glass-loading-surface',", "'glass-loading-surface', 'glass-surface-panel',"],
    ['data-table-shell-wrong-empty-class', "{ 'is-empty': props.empty && !props.loading }", "{ 'is-empty': props.empty }"],
    ['data-table-shell-loading-empty-class', "{ 'is-empty': props.empty && !props.loading }", "{ 'is-empty': props.empty && props.loading }"],
  ]) {
    await runContractMutationProof(name, syntheticDataTableShell, validateDataTableShell,
      source => replaceRequired(source, needle, replacement, name),
      name === 'data-table-shell-duplicate-root-recipe'
        ? ['root must bind only data-table-shell, one glass-surface-panel, densityClass(props.density), and is-empty for empty && !loading', 'must own exactly one glass-surface-panel recipe']
        : 'root must bind only data-table-shell, one glass-surface-panel, densityClass(props.density), and is-empty for empty && !loading')
  }
  await runPassingContractVariantProof('data-table-shell-conditional-class-order', syntheticDataTableShell, validateDataTableShell,
    source => replaceRequired(source, "densityClass(props.density), { 'is-empty': props.empty && !props.loading }",
      "{ 'is-empty': props.empty && !props.loading }, densityClass(props.density)", 'DataTableShell safe conditional class reorder'))
  await runContractMutationProof(
    'app-dialog-prop-shape',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('  width?: string | number\n', '  width?: string\n'),
    'must declare exactly modelValue/title/description/width props',
  )
  await runContractMutationProof(
    'app-drawer-prop-shape',
    syntheticAppDrawer,
    validateAppDrawer,
    (source) => source.replace('  size?: string | number\n', '  size?: number\n'),
    'must declare exactly modelValue/title/description/size props',
  )
  await runContractMutationProof(
    'overlay-exact-emits',
    syntheticAppDialog,
    validateAppDialog,
    (source) =>
      source.replace(
        "  'update:modelValue': [value: boolean]\n",
        "  'update:modelValue': [value: boolean]\n  open: []\n",
      ),
    'must declare only update:modelValue(boolean)',
  )
  await runContractMutationProof(
    'overlay-inherit-attrs',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('defineOptions({ inheritAttrs: false })', 'defineOptions({ inheritAttrs: true })'),
    'must call defineOptions({ inheritAttrs: false })',
  )
  await runContractMutationProof(
    'overlay-commented-inherit-attrs',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('defineOptions({ inheritAttrs: false })', '/* defineOptions({ inheritAttrs: false }) */'),
    'must call defineOptions({ inheritAttrs: false })',
  )
  await runContractMutationProof(
    'app-dialog-root-kind',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('<el-dialog', '<el-drawer').replace('</el-dialog>', '</el-drawer>'),
    'root must be el-dialog',
  )
  await runContractMutationProof(
    'app-drawer-root-kind',
    syntheticAppDrawer,
    validateAppDrawer,
    (source) => source.replace('<el-drawer', '<el-dialog').replace('</el-drawer>', '</el-dialog>'),
    'root must be el-drawer',
  )
  await runContractMutationProof(
    'overlay-data-attrs-forwarding',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('    v-bind="$attrs"', '    data-attrs-contract="$attrs"'),
    'must bind $attrs directly to the Element Plus root',
  )
  await runContractMutationProof(
    'overlay-attrs-spread-modifier',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('v-bind="$attrs"', 'v-bind.prop="$attrs"'),
    'must bind $attrs directly to the Element Plus root',
  )
  await runContractMutationProof(
    'overlay-direct-model-update',
    syntheticAppDialog,
    validateAppDialog,
    (source) =>
      source.replace(
        "@update:model-value=\"emit('update:modelValue', $event)\"",
        "@update:model-value=\"emit('update:modelValue', Boolean($event))\"",
      ),
    'must forward the root model update directly',
  )
  await runContractMutationProof(
    'overlay-model-update-once-modifier',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('@update:model-value=', '@update:model-value.once='),
    'must forward the root model update directly',
  )
  await runContractMutationProof(
    'overlay-model-update-stop-modifier',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('@update:model-value=', '@update:model-value.stop='),
    'must forward the root model update directly',
  )
  await runContractMutationProof(
    'overlay-title-attr-modifier',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace(':title="props.title"', ':title.attr="props.title"'),
    'must forward modelValue/title/width props directly',
  )
  await runContractMutationProof(
    'overlay-dead-source-model-update',
    syntheticAppDialog,
    validateAppDialog,
    (source) =>
      source
        .replace(
          'defineOptions({ inheritAttrs: false })',
          '/* dead update:modelValue source text */\ndefineOptions({ inheritAttrs: false })',
        )
        .replace("    @update:model-value=\"emit('update:modelValue', $event)\"\n", ''),
    'must forward the root model update directly',
  )
  await runContractMutationProof(
    'overlay-header-slot-props',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('name="header" v-bind="headerProps"', 'name="header" data-props="headerProps"'),
    'header slot must conditionally forward all Element Plus header props',
  )
  await runContractMutationProof(
    'overlay-header-slot-spread-modifier',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('v-bind="headerProps"', 'v-bind.prop="headerProps"'),
    'header slot must conditionally forward all Element Plus header props',
  )
  await runContractMutationProof(
    'overlay-exact-slots',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('<slot name="footer" />', '<slot name="after" />'),
    'must expose exactly header/default/footer slots',
  )
  await runContractMutationProof(
    'overlay-unreachable-header-slot',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('v-if="$slots.header" #header', 'v-if="false" #header'),
    'must expose exactly header/default/footer slots',
  )
  await runContractMutationProof(
    'overlay-extra-glass-recipe',
    syntheticAppDialog,
    validateAppDialog,
    (source) =>
      source.replace(
        'class="app-dialog glass-surface-overlay liquid-glass-host"',
        'class="app-dialog glass-surface-overlay liquid-glass-host glass-surface-control"',
      ),
    'root must own exactly one glass-surface-overlay recipe',
  )
  await runContractMutationProof(
    'overlay-semantic-description',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('      {{ props.description }}\n', ''),
    'must render semantic optional description text',
  )
  await runContractMutationProof(
    'overlay-semantic-divider',
    syntheticAppDialog,
    validateAppDialog,
    (source) => source.replace('    <hr v-if="props.description" class="app-dialog__divider" />\n', ''),
    'must render a semantic description divider',
  )
  for (const [name, mutate] of [
    [
      'overlay-homegrown-teleport',
      (source) => source.replace('    <slot />', '    <Teleport /><slot />'),
    ],
    [
      'overlay-homegrown-close-button',
      (source) => source.replace('    <slot />', '    <button type="button">Close</button><slot />'),
    ],
    [
      'overlay-homegrown-escape',
      (source) => source.replace('    :width="props.width"', '    :width="props.width"\n    @keydown.esc="emit(\'update:modelValue\', false)"'),
    ],
    [
      'overlay-homegrown-mask',
      (source) => source.replace('    :width="props.width"', '    :width="props.width"\n    :modal="false"'),
    ],
    [
      'overlay-homegrown-title-id',
      (source) => source.replace('class="app-dialog__description"', 'id="custom-overlay-title" class="app-dialog__description"'),
    ],
    [
      'overlay-lifecycle-re-emission',
      (source) =>
        source.replace(
          '</script>',
          "\n;(emit as any)('open')\n</script>",
        ),
    ],
  ]) {
    await runContractMutationProof(
      name,
      syntheticAppDialog,
      validateAppDialog,
      mutate,
      'must leave mask, teleport, Escape, focus trap, close, title IDs, and lifecycle behavior to Element Plus',
    )
  }
  for (const [name, mutate] of [
    [
      'overlay-root-focus-lock-directive',
      (source) => source.replace('    v-bind="$attrs"', '    v-bind="$attrs"\n    v-focus-lock'),
    ],
    [
      'overlay-inner-escape-handler',
      (source) =>
        source.replace(
          'class="app-dialog__description"',
          'class="app-dialog__description" tabindex="0" @keydown.esc="$emit(\'update:modelValue\', false)"',
        ),
    ],
    [
      'overlay-inner-close-control',
      (source) =>
        source.replace(
          'class="app-dialog__description"',
          'class="app-dialog__description" role="button" @click="$emit(\'update:modelValue\', false)"',
        ),
    ],
    [
      'overlay-inline-fixed-mask',
      (source) =>
        source.replace(
          'class="app-dialog__description"',
          'class="app-dialog__description" style="position: fixed; inset: 0; background: var(--surface-solid-overlay)"',
        ),
    ],
    [
      'overlay-nested-object-style-bind',
      (source) =>
        source.replace(
          'class="app-dialog__description"',
          'class="app-dialog__description" v-bind="{ style: { position: \'fixed\', inset: 0, background: \'var(--surface-solid-overlay)\' } }"',
        ),
    ],
    [
      'overlay-nested-object-event-bind',
      (source) =>
        source.replace(
          'class="app-dialog__description"',
          'class="app-dialog__description" v-bind="{ onKeydown: (event) => event.keyCode === 27 && $emit(\'update:modelValue\', false) }"',
        ),
    ],
    [
      'overlay-script-focus-trap',
      (source) =>
        source.replace(
          '</script>',
          '\ndocument.onkeydown = (event) => { if (event.keyCode === 9) { event.preventDefault(); document.body.focus() } }\n</script>',
        ),
    ],
    [
      'overlay-lifecycle-interpolation',
      (source) => source.replace('    <slot />', "    {{ $emit('open') }}\n    <slot />"),
    ],
    [
      'overlay-focus-trap-interpolation',
      (source) =>
        source.replace(
          '    <slot />',
          "    {{ (document.onkeydown = (event) => event.keyCode === 9 && document.body.focus(), '') }}\n    <slot />",
        ),
    ],
    [
      'overlay-extra-side-effect-element',
      (source) =>
        source.replace(
          '    <slot />',
          '    <p v-if="(sideEffect(), false)" class="app-dialog__description">Hidden</p>\n    <slot />',
        ),
    ],
    [
      'overlay-extra-nested-drawer',
      (source) => source.replace('    <slot />', '    <el-drawer />\n    <slot />'),
    ],
  ]) {
    await runContractMutationProof(
      name,
      syntheticAppDialog,
      validateAppDialog,
      mutate,
      'must leave mask, teleport, Escape, focus trap, close, title IDs, and lifecycle behavior to Element Plus',
    )
  }
  for (const [name, mutate] of [
    [
      'overlay-private-fixed-layer',
      (source) => source.replace('  margin: 0;', '  margin: 0;\n  position: fixed;'),
    ],
    [
      'overlay-private-token-shadow',
      (source) => source.replace('  margin: 0;', '  margin: 0;\n  box-shadow: var(--shadow-overlay);'),
    ],
    [
      'overlay-page-scoped-element-skin',
      (source) => source.replace('</style>', ':deep(.el-dialog) { color: var(--text-primary); }\n</style>'),
    ],
    [
      'overlay-private-root-surface-recipe',
      (source) =>
        source.replace(
          '</style>',
          '.app-dialog { background: var(--surface-solid-overlay); border: 1px solid var(--border-readable); }\n</style>',
        ),
    ],
    [
      'overlay-private-root-background-image',
      (source) =>
        source.replace(
          '</style>',
          '.app-dialog { background-image: linear-gradient(var(--surface-solid-overlay), var(--surface-solid-control)); }\n</style>',
        ),
    ],
    [
      'overlay-private-root-element-variable',
      (source) =>
        source.replace(
          '</style>',
          '.app-dialog { --el-dialog-bg-color: var(--surface-solid-overlay); }\n</style>',
        ),
    ],
    [
      'overlay-private-root-drop-shadow',
      (source) =>
        source.replace(
          '</style>',
          '.app-dialog { filter: drop-shadow(0 2px 4px var(--border-readable)); }\n</style>',
        ),
    ],
    [
      'overlay-selector-list-element-skin',
      (source) =>
        source.replace(
          '.app-dialog__description {',
          '.app-dialog__description, :deep(.el-dialog) {',
        ),
    ],
  ]) {
    await runContractMutationProof(
      name,
      syntheticAppDialog,
      validateAppDialog,
      mutate,
      'must not own a fixed overlay, blur, shadow, Element Plus skin, or private glass recipe',
    )
  }
  await runContractMutationProof(
    'element-plus-pagination-mapping',
    syntheticElementPlusMappings,
    validateElementPlusMappings,
    (source) => source.replace(
      `.el-pagination {
  --el-fill-color-blank: var(--surface-solid-control);
  --el-pagination-button-color: var(--text-secondary);
  --el-pagination-button-disabled-color: var(--text-disabled);
  --el-pagination-button-disabled-bg-color: var(--surface-solid-disabled);
  --el-color-primary: var(--brand-primary);
  --el-border-color: var(--border-readable);
}

`,
      '',
    ),
    'must contain exactly one global .el-pagination mapping',
  )
  await runContractMutationProof(
    'element-plus-tabs-text-role',
    syntheticElementPlusMappings,
    validateElementPlusMappings,
    (source) => source.replace(
      '--el-text-color-regular: var(--text-secondary);',
      '--el-text-color-regular: var(--text-muted);',
    ),
    '.el-tabs must map --el-text-color-regular to var(--text-secondary)',
  )
  await runContractMutationProof(
    'element-plus-shared-focus-role',
    syntheticElementPlusMappings,
    validateElementPlusMappings,
    (source) => source.replace(
      'outline: 2px solid var(--border-focus);',
      'outline: 2px solid var(--brand-primary);',
    ),
    'pagination and tabs must share the semantic focus-visible ring',
  )
  await runContractMutationProof(
    'element-plus-low-specificity-pagination-focus',
    syntheticElementPlusMappings,
    validateElementPlusMappings,
    (source) => source.replace(
      '.el-pagination .btn-prev:focus-visible,\n.el-pagination .btn-next:focus-visible,',
      '.el-pagination button:focus-visible,',
    ),
    'pagination focus mapping must explicitly target btn-prev and btn-next at Element Plus specificity',
  )
  await runContractMutationProof(
    'metric-strip-item-missing-interface-member',
    syntheticGlassWorkbench,
    validateGlassWorkbench,
    (source) => source.replace('  hint?: string\n', ''),
    'must export the exact MetricStripItem key/label/value/hint/tone/iconKey interface',
  )
  await runContractMutationProof(
    'metric-strip-missing-icon',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => source.replace(
      '      <MetricIconBg :icon-key="item.iconKey" :tone="item.tone ?? \'brand\'" />\n',
      '',
    ),
    'each item must render MetricIconBg from item.iconKey and item.tone',
  )
  await runContractMutationProof(
    'metric-strip-independent-item-shadow',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => source.replace(
      '  border-inline-start: 1px solid var(--border-divider);',
      '  border-inline-start: 1px solid var(--border-divider);\n  box-shadow: var(--shadow-panel);',
    ),
    'items must not own an independent shadow/card glass recipe',
  )
  await runContractMutationProof(
    'metric-strip-missing-aria-label',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => source.replace('    :aria-label="props.ariaLabel"\n', ''),
    'root must bind props.ariaLabel to aria-label',
  )
  await runContractMutationProof(
    'metric-strip-wrong-root-radius',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) => source.replace(
      '  border-radius: var(--radius-lg);',
      '  border-radius: var(--radius-md);',
    ),
    'root must own exactly border-radius: var(--radius-lg)',
  )
  await runContractMutationProof(
    'metric-strip-root-logical-radius-longhand',
    syntheticMetricStrip,
    validateMetricStrip,
    (source) =>
      replaceRequired(
        source,
        '  border-radius: var(--radius-lg);',
        '  border-radius: var(--radius-lg);\n  border-start-start-radius: 0;',
        'metric-strip-root-logical-radius-longhand',
      ),
    'root must own exactly border-radius: var(--radius-lg)',
  )
  await runContractMutationProof(
    'status-tag-business-enum',
    syntheticStatusTag,
    validateStatusTag,
    (source) => source.replace('    {{ props.label }}', '    ACTIVE {{ props.label }}'),
    'must not embed business status enum text',
  )
  await runContractMutationProof(
    'status-tag-neutral-mapping-removal',
    syntheticStatusTag,
    validateStatusTag,
    (source) => source.replace("props.tone === 'neutral' ? 'info' : props.tone", 'props.tone'),
    'must map neutral to Element Plus info and preserve semantic tag types',
  )
  await runContractMutationProof(
    'common-status-tag-adapter-bypass',
    syntheticCommonStatusTag,
    validateCommonStatusTag,
    (source) => source.replace('commonStatusTagType(props.status)', "'info'"),
    'tone must adapt commonStatusTagType(props.status) to StatusTone',
  )
  await runContractMutationProof(
    'metric-icon-hard-coded-shadow',
    syntheticMetricIconBg,
    validateMetricIconBg,
    (source) => source.replace(
      'box-shadow: var(--inner-highlight);',
      'box-shadow: var(--inner-highlight), 0 2px 4px var(--status-info);',
    ),
    'compiled style 1 must not contain literal box-shadow: var(--inner-highlight), 0 2px 4px var(--status-info)',
  )
}

export { runMutationProofs, mutationProofCount, safeVariantProofCount }
