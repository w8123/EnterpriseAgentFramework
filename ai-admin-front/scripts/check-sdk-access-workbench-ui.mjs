import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

const wizardSource = readFileSync(join(process.cwd(), 'src/views/registry/SdkAccessWizard.vue'), 'utf8')
const resourceOnboardingSource = readFileSync(join(process.cwd(), 'src/views/registry/ProjectResourceOnboarding.vue'), 'utf8')
const resourceSource = readFileSync(join(process.cwd(), 'src/views/registry/ProjectBusinessResources.vue'), 'utf8')
const enrollmentSource = readFileSync(join(process.cwd(), 'src/views/registry/RegistryProjectList.vue'), 'utf8')
const installSource = readFileSync(join(process.cwd(), 'src/views/registry/components/SdkArtifactInstall.vue'), 'utf8')
const wizardStyle = readFileSync(join(process.cwd(), 'src/views/registry/styles/SdkAccessWizard.scss'), 'utf8')
const aiCodingFigmaStyle = readFileSync(join(process.cwd(), 'src/views/registry/styles/SdkAccessWizard.ai-coding.figma.scss'), 'utf8')
const capabilityBoardSource = readFileSync(
  join(process.cwd(), 'src/views/registry/components/SdkAccessCapabilityBoard.vue'),
  'utf8',
)
const capabilityModulesSource = readFileSync(
  join(process.cwd(), 'src/views/registry/composables/useSdkAccessCapabilityModules.ts'),
  'utf8',
)
const progressSource = readFileSync(join(process.cwd(), 'src/views/registry/composables/useSdkAccessWizardProgress.ts'), 'utf8')
const snippetSource = readFileSync(join(process.cwd(), 'src/views/registry/composables/useSdkAccessWizardSnippets.ts'), 'utf8')
const dataSource = readFileSync(join(process.cwd(), 'src/views/registry/composables/useSdkAccessWizardData.ts'), 'utf8')
const uiStateSource = readFileSync(join(process.cwd(), 'src/views/registry/composables/useSdkAccessWizardUiState.ts'), 'utf8')
const codeSnippetBlockSource = readFileSync(join(process.cwd(), 'src/components/common/CodeSnippetBlock.vue'), 'utf8')
const providerIconsSource = readFileSync(join(process.cwd(), 'src/components/ai-coding/aiCodingProviderIcons.ts'), 'utf8')
const mainLayoutSource = readFileSync(join(process.cwd(), 'src/views/layout/MainLayout.vue'), 'utf8')
const loadErrorStateSource = readFileSync(
  join(process.cwd(), 'src/views/registry/components/ProjectWorkbenchLoadErrorState.vue'),
  'utf8',
)
const skillRoot = join(process.cwd(), '..', 'services/reachai-control-service/src/main/resources/ai-assist/skills/reachai-onboarding')
const onboardingSkillSource = readFileSync(join(skillRoot, 'SKILL.md'), 'utf8')
const onboardingTemplateSource = readFileSync(join(skillRoot, 'templates/application-reachai.yml'), 'utf8')
const javaSdkAccessSource = readFileSync(join(skillRoot, 'references/java-sdk-access.md'), 'utf8')
const platformApisSource = readFileSync(join(skillRoot, 'references/platform-apis.md'), 'utf8')
const starterRoot = join(process.cwd(), '..', 'sdks/java/reachai-spring-boot2-starter/src/main/java/com/enterprise/ai/reach/spring')
const starterPropertiesSource = readFileSync(join(starterRoot, 'ReachAiRegistryProperties.java'), 'utf8')
const registrationSource = readFileSync(join(starterRoot, 'ReachAiDefinitionRegistration.java'), 'utf8')
const capabilityPropertiesSource = starterPropertiesSource.match(/public static class Capability \{([\s\S]*?)\n    }\n\n    public static class Embed/)?.[1] || ''

assert.match(wizardSource, /项目接入工作台/, 'SdkAccessWizard should be framed as the project access workbench')
assert.match(wizardSource, /accessMode/, 'SdkAccessWizard should expose a manual vs AI Coding access mode')
assert.match(wizardSource, /manual-access-pane/, 'Manual SDK access pane should remain addressable')
assert.match(wizardSource, /ai-coding-access-pane/, 'AI Coding access pane should be a first-class page pane')
assert.match(wizardSource, /import CodeSnippetBlock from '@\/components\/common\/CodeSnippetBlock\.vue'/, 'SdkAccessWizard should reuse the shared code snippet block')
assert.match(installSource, /<CodeSnippetBlock/, 'SDK installation should use the shared snippet block')
assert.match(wizardSource, /<SdkArtifactInstall[\s\S]*?:language="sdkLanguage"/, 'The workbench should install the selected SDK')
assert.match(enrollmentSource, /<SdkArtifactInstall[\s\S]*?:language="enrollmentLanguage"/, 'The same SDK instructions must be available before registration')
assert.match(installSource, /javaReady[\s\S]*?integritySha256[\s\S]*?pomIntegritySha256/, 'Java installers must require both artifact digests')
assert.match(installSource, /packageArtifact[\s\S]*?item.downloadUrl[\s\S]*?sha256.test\(item.integritySha256/, 'Other language installers must require a verified platform artifact')
assert.match(wizardSource, /aria-label="业务系统语言"/, 'The SDK language selector must have an accessible name')
assert.match(wizardSource, /v-if="accessMode === 'manual'" v-model="sdkLanguage"/, 'Only manual access should show the language selector')
assert.match(wizardSource, /v-else-if="detectedSdkLanguageLabel" class="sdk-detected-language"/, 'AI access should display the detected language when available')
assert.match(snippetSource, /method: 'POST',[\s\S]*?body: JSON.stringify/, 'The browser example must use the SDK Token Broker POST contract')
assert.match(wizardSource, /AI Coding 接入/, 'AI Coding should be visible as a primary access mode')
assert.match(wizardSource, /手动接入/, 'Manual access should be visible as a primary access mode')
assert.match(wizardSource, /ProjectWorkbenchLoadErrorState/, 'SdkAccessWizard should reuse the shared blocking load-error state')
assert.match(wizardSource, /v-else-if="loadError"/, 'SdkAccessWizard should distinguish load failures from missing projects and valid content')
assert.match(wizardSource, /@retry="loadAll"/, 'SdkAccessWizard load failure should offer a real retry')
assert.match(dataSource, /const loadError = ref\(''\)/, 'SDK access data should expose truthful initial-load failure state')
assert.match(dataSource, /clearWorkbenchData\(\)/, 'SDK access data should clear stale project data before retrying')
assert.match(loadErrorStateSource, /重新加载/, 'Shared project-workbench load failure state should expose retry')
assert.doesNotMatch(wizardSource, /class="header-actions"/, 'SdkAccessWizard header should not render legacy action buttons above the tabs')
assert.doesNotMatch(wizardSource, /使用 AI 快速接入/, 'SdkAccessWizard header should not render the legacy quick AI access button')
assert.doesNotMatch(wizardSource, /刷新状态/, 'SdkAccessWizard header should not render the legacy refresh button')
assert.doesNotMatch(wizardSource, /class="access-mode-header"/, 'SdkAccessWizard should not render a separate tab switch card below the title card')

const pageHeader = wizardSource.match(/<PageHeader\b[\s\S]*?<\/PageHeader>/)?.[0] || ''
assert.match(pageHeader, /variant="workbench"/, 'SdkAccessWizard should use the shared Workbench title role')
assert.match(pageHeader, /domain="project"/, 'SdkAccessWizard should use the project title domain')
assert.doesNotMatch(pageHeader, /taskGuidance|TIMED_OUT/, 'AI handoff state should stay out of the project header')
assert.match(pageHeader, /<template #mode>[\s\S]*?<HeaderModeSwitch/, 'Manual and AI Coding modes should live in the shared title action dock')
assert.match(pageHeader, /<HeaderModeSwitch\b/, 'The mode switch must remain in the page header')
assert.doesNotMatch(pageHeader, /<HeaderModeSwitch\b[^>]*\bappearance=/, 'The shared switch owns its appearance')
const headerSwitch = readFileSync(join(process.cwd(), 'src/components/common/HeaderModeSwitch.vue'), 'utf8')
assert.match(headerSwitch, /\.header-mode-switch\s*\{[^}]*border-radius:\s*var\(--radius-pill\)[^}]*background:\s*var\(--surface-glass-inset\)/)
assert.match(headerSwitch, /\.header-mode-switch__item\s*\{[^}]*min-height:\s*32px/)
assert.match(headerSwitch, /\.header-mode-switch__item\.is-active\s*\{[^}]*background:\s*var\(--surface-solid-control\)/)
assert.match(pageHeader, /高级开发[\s\S]*?SDK 资源授权/, 'SDK grants should remain reachable in both access modes')
assert.doesNotMatch(wizardSource, /项目资源授权/, 'Retire the old project detail grant instructions')
assert.doesNotMatch(pageHeader, /返回项目详情/, 'SdkAccessWizard title card should not duplicate the global breadcrumb back action')
assert.match(wizardSource, /<span class="page-ambient-center" aria-hidden="true"\s*\/>/, 'Both access modes should share the ambient layer')
assert.doesNotMatch(aiCodingFigmaStyle, /\.sdk-access-page--ai\s*\{[^}]*\bbackground\s*:/, 'AI Coding should inherit the same page background as manual access')

const manualPane = wizardSource.match(/<section v-show="accessMode === 'manual'" class="manual-access-pane wizard-shell">([\s\S]*?)<section v-show="accessMode === 'ai-coding'"/)?.[1] || ''
assert.ok(manualPane, 'Manual access pane should be present')
assert.match(manualPane, /业务代码直调[\s\S]*?SDK 资源授权[\s\S]*?javaUnifiedClientSnippet/, 'The Java client example should link to direct SDK grants')
assert.doesNotMatch(manualPane, /ai-session-card/, 'Manual access pane should not render the AI access session card')
assert.doesNotMatch(manualPane, /manual-status-strip/, 'Manual access pane should not render the redundant pre-access status card')
assert.doesNotMatch(manualPane, /<pre class="code-panel">/, 'Manual access pane should not render raw code panels directly')
assert.doesNotMatch(manualPane, /接入前状态/, 'Manual access pane should not render the redundant pre-access status heading')
assert.doesNotMatch(manualPane, /activeStep === 'overview'/, 'Manual access pane should not render project identification as a wizard step')
assert.doesNotMatch(manualPane, /<h2>项目识别<\/h2>/, 'Manual access pane should not render project identification as the first step title')

assert.doesNotMatch(progressSource, /key:\s*'overview'/, 'Manual step model should not include the project identification step')
assert.doesNotMatch(progressSource, /title:\s*'项目识别'/, 'Manual step model should not include project identification as a step title')
assert.match(progressSource, /key:\s*'starter'[\s\S]*?title:\s*'后端 SDK'/, 'Manual steps should start with backend SDK')
assert.match(progressSource, /key:\s*'identity'[\s\S]*?key:\s*'gateway'[\s\S]*?key:\s*'backend-check'[\s\S]*?key:\s*'frontend'/,
  'The workbench must guide identity, routing, self-check and embedding')
assert.doesNotMatch(progressSource, /key:\s*'(acceptance|capabilities)'|SDK_SYNC_CALLBACK/, 'Business resources must not gate system setup')
assert.match(manualPane, /核对项目注册和所选语言的实例心跳/, 'Manual self-check should review the selected instance')
assert.match(progressSource, /checks\.connection/, 'Manual checks should retain an explicit review')
assert.doesNotMatch(wizardSource, /OnboardingModuleClosedLoopPanel|声明业务方法|同步 SDK|workBatch|onboardingStage/, 'Resource tasks must stay out of system setup')
assert.match(uiStateSource, /activeStep\s*=\s*ref<SdkAccessWizardStepKey>\('starter'\)/, 'Manual wizard should start with the SDK')
assert.match(pageHeader, /<HeaderModeSwitch[^>]*aria-label="SDK 接入方式"/)
assert.match(resourceSource, /ProjectResourceOnboarding[\s\S]*手动接入[\s\S]*AI 接入业务资源/)
assert.match(resourceOnboardingSource, /aria-label="接入阶段"[\s\S]*<OnboardingModuleClosedLoopPanel[\s\S]*business-resource-onboarding/)
const aiCodingPane = wizardSource.match(/<section v-show="accessMode === 'ai-coding'" class="ai-coding-access-pane">([\s\S]*?)<\/main>/)?.[1] || ''
assert.ok(aiCodingPane, 'AI Coding access pane should be present')
assert.doesNotMatch(aiCodingPane, /<span class="step-kicker">AI Coding 接入<\/span>/, 'AI Coding pane should not repeat the mode name above the main heading')
assert.doesNotMatch(aiCodingPane, /ai-coding-key-panel/, 'AI Coding pane should not render the access key card inline')
assert.doesNotMatch(aiCodingPane, /AI Coding 接入秘钥/, 'AI Coding pane should not render the access key card title inline')
assert.match(aiCodingPane, /<h2>{{ overview\.title }}<\/h2>[\s\S]*?overview\.description/, 'The project overview should show the resolved SDK and business service state')
assert.doesNotMatch(aiCodingPane, /taskGuidance\.title|taskGuidance\.description/, 'The connection overview should not substitute an AI task state for project status')
assert.match(aiCodingPane, /overview\.action === 'check'[\s\S]*?@click="handleRecheck"[^\n]*\s*>.*重新检查/, 'Recheck should refresh both SDK state and module facts')
assert.match(aiCodingPane, /<SdkAccessCapabilityBoard[\s\S]*?:connected-modules="connectedModules"[\s\S]*?:available-modules="availableModules"/, 'AI Coding pane should render connected and on-demand capability cards')
assert.match(capabilityBoardSource, /已接入模块[\s\S]*?可按需接入[\s\S]*?复制提示词/, 'Capability board should partition connected vs on-demand modules with copyable prompts')
assert.match(capabilityModulesSource, /backend-sdk[\s\S]*?gateway-callback[\s\S]*?business-identity[\s\S]*?embed-chat[\s\S]*?page-bridge[\s\S]*?business-capabilities/, 'Capability board should cover the six core integration building blocks')
assert.doesNotMatch(wizardSource, /sdk-windows-handoff|Windows 备用接入|ai-onboarding-dialog/, 'Project onboarding should not expose the legacy Windows handoff')
assert.doesNotMatch(dataSource, /prepareAiOnboardingTask|reissueOnboardingHandoff|backupSdkLanguage/, 'Project onboarding should not generate or reissue handoffs')
assert.match(manualPane, /activeStep === 'frontend'[\s\S]*?登录后测试收发消息/, 'Embedding instructions should retain the technical browser check')
assert.doesNotMatch(wizardSource, /运行状态|平台接入检查|业务服务心跳|接入排查详情|runtimeVisible|checkDetailsVisible|SdkBusinessHeartbeatSignal/, 'Project health checks and heartbeat details belong on project details, not the onboarding workbench')
assert.match(wizardSource, /#breadcrumb-actions[\s\S]*?@click="goToResources">业务资源管理/)
assert.match(resourceOnboardingSource, /ProjectRetrofitRecords[\s\S]*?改造记录/)
assert.match(aiCodingPane, /@click="openTaskEntry"[\s\S]*?任务记录/, 'Historical AI work should be accessible via the task record entry')
assert.match(wizardSource, /v-model="taskDrawerVisible"[\s\S]*?aiReportAvailable && taskDrawerDetail\?\.task\.taskId === onboardingTask\?\.taskId[\s\S]*?v-for="item in aiDisplaySteps"[\s\S]*?<AiCodingTaskDetailPanel/, 'The task drawer should show the matching onboarding report alongside the common task details')
assert.doesNotMatch(aiCodingPane, /<details\b|<summary\b|查看全部检查|readinessSource\(item\)|checkResult\.checks|ai-report-panel/, 'Keep raw check details out of the onboarding workbench')
assert.doesNotMatch(wizardSource, /可选 API 调用|参数 JSON/, 'SDK self-check must not render request fields ignored by the backend')
assert.doesNotMatch(aiCodingPane, /把 SDK 接入任务交给外部 AI 编程工具/, 'AI Coding pane should not use the old verbose heading')
assert.doesNotMatch(aiCodingPane, /切换工具后复制同一套接入任务，AI 会按步骤向平台回传进度。/, 'AI Coding prompt card should not render the explanatory sentence')
assert.doesNotMatch(aiCodingPane, /打开完整提示词/, 'AI Coding pane should not render the full prompt dialog button')
assert.doesNotMatch(wizardSource, /AiCodingProviderSelector/, 'Project onboarding should use the connected MCP tool')
assert.doesNotMatch(aiCodingPane, /\{\{\s*option\.label\s*\}\}/, 'AI Coding provider selector should not render text tabs')
assert.doesNotMatch(wizardSource, /ai-tool-tabs-track/, 'SDK access should remove the legacy text-tab underline')
for (const iconName of ['codex', 'cursor', 'trae', 'claude-code']) {
  assert.match(
    providerIconsSource,
    new RegExp(`@/assets/ai-coding-providers/${iconName}\\.svg`),
    `AI Coding provider icons should use the local ${iconName} asset`,
  )
}
assert.match(
  dataSource,
  /loadOnboardingTask\(detail\.id\)\.catch\(\(\) => undefined\)/,
  'AI Coding task-state failure must not make the manual SDK workbench unavailable',
)
assert.match(wizardSource, /AiCodingTaskDetailPanel/, 'SdkAccessWizard should reuse the common task detail panel')
assert.match(wizardSource, /<AiCodingTaskDetailPanel\b[^>]*:read-only="taskRecordMode"/, 'Historical tasks should reuse the read-only detail view')
assert.match(wizardSource, /<AiCodingTaskDetailPanel[\s\S]*?@reissue="handleOnboardingTaskReissue"/, 'Project task details should allow a person to reissue an MCP claim code')
assert.match(wizardSource, /<AiHandoffDialog[\s\S]*?scenario="ai-coding-task"/, 'Project task recovery should use the shared MCP dialog')
assert.match(wizardSource, /issueAiCodingHandoff\(taskId\)/, 'Recovery must request the one-time MCP claim code')
assert.match(wizardSource, /originProjectCode !== projectCode\.value/, 'Recovery must discard a response after project navigation')

assert.match(
  wizardSource,
  /class="sdk-access-page project-workbench-page(?: workbench-page--list)?"/,
  'SdkAccessWizard should consume the shared project-workbench page rhythm',
)
assert.doesNotMatch(
  wizardStyle,
  /:global\(\.main-layout[^)]*:has\(\.sdk-access-page\)/,
  'SdkAccessWizard must not infer or override its MainLayout shell through :has()',
)
assert.match(
  mainLayoutSource,
  /\.main-content\s*\{[\s\S]*?overflow-y:\s*auto/,
  'MainLayout main content must remain the shared vertical scroll container for long workbench pages',
)
assert.match(
  wizardStyle,
  /\.sdk-access-page,[\s\S]*?\.sdk-access-page\.is-dark-skin[\s\S]*?height:\s*auto/,
  'SdkAccessWizard page should grow with content instead of clipping scroll',
)
assert.match(
  wizardStyle,
  /\.sdk-access-page,[\s\S]*?\.sdk-access-page\.is-dark-skin[\s\S]*?min-height:\s*100%/,
  'SdkAccessWizard background should reach the bottom of the registry content area',
)
assert.match(
  wizardStyle,
  /\.manual-access-pane\.wizard-shell[\s\S]*?align-items:\s*start/,
  'Manual progress rail should not stretch to the height of the step content',
)
assert.match(
  wizardStyle,
  /\.step-progress[\s\S]*?height:\s*440px/,
  'Manual progress rail should use a compact fixed height for the manual setup steps',
)
assert.match(
  wizardStyle,
  /\.manual-access-pane\s*\{[\s\S]*?flex:\s*1 1 auto/,
  'The manual pane should still grow with the workbench',
)
assert.match(
  aiCodingFigmaStyle,
  /\.ai-coding-access-pane\s*\{[^}]*flex:\s*1 0 auto;[^}]*flex-direction:\s*column;[^}]*container:\s*sdk-access\s*\/\s*inline-size/,
  'The AI pane should fill available height and use its own width for responsive layout',
)
assert.doesNotMatch(aiCodingFigmaStyle, /\.sdk-runtime\b|\.ai-diagnostic-panels\b/, 'Removed diagnostic drawers should not leave behind a runtime layout')
assert.doesNotMatch(
  aiCodingFigmaStyle,
  /\.ai-coding-(?:side|main)\b/,
  'The AI workbench should not retain the old split-pane height and scrolling rules',
)
assert.match(
  wizardSource,
  /workbench-page--list/,
  'SdkAccessWizard should retain the shared bottom inset',
)
assert.doesNotMatch(
  aiCodingFigmaStyle,
  /:global\(\.main-layout[^)]*:has\(\.sdk-access-page\)/,
  'SdkAccessWizard visual skin must not infer or override MainLayout through :has()',
)
assert.doesNotMatch(wizardStyle, /\.manual-status-strip\b/, 'Manual pre-access status card styles should be removed')
assert.doesNotMatch(wizardStyle, /\.code-shell\b/, 'Code snippet shell styles should live in the shared component')
assert.match(codeSnippetBlockSource, /defineProps<[\s\S]*?title:\s*string[\s\S]*?code:\s*string[\s\S]*?highlightedCode\?:\s*string/, 'Shared code snippet block should accept title, code, and optional highlighted HTML')
assert.match(codeSnippetBlockSource, /defineEmits<[\s\S]*?copy:\s*\[code:\s*string\]/, 'Shared code snippet block should emit the copied code')
assert.match(codeSnippetBlockSource, /\.code-shell/, 'Shared code snippet block should own the dark code-shell styling')
assert.match(
  codeSnippetBlockSource,
  /\.code-panel\s*\{[\s\S]*?padding:\s*18px 0 0;/,
  'Shared code snippet block should only keep top padding in the code panel',
)
assert.doesNotMatch(
  codeSnippetBlockSource,
  /padding:\s*18px 20px;/,
  'Shared code snippet block should not keep left, right, or bottom padding around code content',
)

for (const [name, source] of [
  ['SDK access prompt snippets', snippetSource],
  ['ReachAI onboarding skill', onboardingSkillSource],
  ['ReachAI onboarding application template', onboardingTemplateSource],
  ['ReachAI Java SDK reference', javaSdkAccessSource],
  ['ReachAI platform API reference', platformApisSource],
]) {
  assert.doesNotMatch(source, /capability-scan/, `${name} should not report SDK onboarding progress as capability-scan`)
}

assert.match(capabilityPropertiesSource, /syncOnStartup == null \? scanMode == ScanMode\.ANNOTATED_ONLY : syncOnStartup/,
  'Explicit annotations should default to discovery after registration and honor an explicit override')
assert.match(registrationSource, /getCapability\(\)\.isScanBeans\(\) && properties\.getCapability\(\)\.isSyncOnStartup\(\)[\s\S]*?scanAndSyncCapabilities\(\)/,
  'Startup discovery must honor the capability scanning settings')
assert.match(
  starterPropertiesSource,
  /enum ScanMode[\s\S]*ALL_CONTROLLERS[\s\S]*ANNOTATED_ONLY/,
  'ReachAi Starter should expose explicit all-controller and annotated-only scan modes',
)
for (const [name, source] of [
  ['SDK access prompt snippets', snippetSource],
  ['ReachAI onboarding application template', onboardingTemplateSource],
  ['ReachAI Java SDK reference', javaSdkAccessSource],
]) {
  assert.match(
    source,
    /scan-mode:\s*ANNOTATED_ONLY/,
    `${name} should recommend the curated annotated-only capability surface`,
  )
}
for (const source of [snippetSource, enrollmentSource, onboardingTemplateSource]) {
  assert.match(source, /sync-on-startup:\s*false/, 'A new SDK connection should not synchronize resources at startup')
}
const resourceGuide = readFileSync(join(skillRoot, 'references/business-resource-onboarding.md'), 'utf8')
assert.match(onboardingSkillSource, /business-resource-onboarding\.md/)
for (const source of [resourceGuide, javaSdkAccessSource]) {
  assert.match(source, /业务能力[^\n。]{0,90}同步 SDK/, 'SDK access guidance must point to 业务能力 → 同步 SDK')
  assert.doesNotMatch(source, /业务能力\s*→\s*接入与变更/, 'Retired SDK navigation must stay removed')
}
assert.match(
  onboardingSkillSource,
  /\/reachai\/registry\/capabilities\/sync[\s\S]*normal business login\/JWT filters and CSRF[\s\S]*Starter must still validate the ReachAI registry signature/,
  'The onboarding task guidance should prepare the signed inbound SDK sync callback without weakening Starter authentication',
)
assert.match(
  snippetSource,
  /Path=\/reachai\/capabilities\/\*\*,\/reachai\/registry\/\*\*/,
  'Gateway example should route both capability invocation and registry callback traffic',
)
assert.match(
  snippetSource,
  /Path=\/api\/reachai\/embed\/\*\*[\s\S]*?RewritePath=\/api\/reachai\/embed\/\?\(\?<segment>\.\*\), \/api\/embed\/\$\\\\\{segment\}/,
  'Gateway example should proxy the browser Embed API to ReachAI without changing its token',
)
assert.match(
  snippetSource,
  /Path=\/reachai\/embed\/token[\s\S]*?Method=POST/,
  'Gateway example should keep the authenticated business Token Broker separately addressable',
)
assert.match(
  snippetSource,
  /Starter validates the registry signature or invocation token/,
  'Gateway example should keep Starter-owned callback and invocation authentication explicit',
)
assert.match(
  snippetSource,
  /\/reachai\/embed\/token remains on the normal business login and CSRF chain/,
  'Gateway example should not whitelist the business-authenticated Token Broker',
)
assert.match(
  snippetSource,
  /embedPathPrefix: '\$\{embedPathPrefix\}'/,
  'Browser SDK example should declare the business gateway Embed prefix explicitly',
)
assert.match(
  snippetSource,
  /credentials: 'include'/,
  'Generic Token Broker fetch should preserve cookie-based business identity',
)
assert.match(
  snippetSource,
  /base-url[\s\S]*ReachAI 服务端实际可访问[\s\S]*localhost/,
  'AI Coding prompt should explain that the registered business base URL is server-reachable rather than blindly localhost',
)
for (const [name, source] of [
  ['ReachAI onboarding skill', onboardingSkillSource],
  ['ReachAI Java SDK reference', javaSdkAccessSource],
  ['ReachAI platform API reference', platformApisSource],
]) {
  assert.match(source, /\/reachai\/registry\/capabilities\/sync/, `${name} should document the inbound SDK sync callback`)
  assert.match(source, /X-ReachAI-App-Key[\s\S]*X-ReachAI-Timestamp[\s\S]*X-ReachAI-Nonce[\s\S]*X-ReachAI-Signature/, `${name} should preserve registry signature headers`)
  assert.match(source, /CSRF/, `${name} should cover the business CSRF boundary`)
}
assert.match(
  onboardingTemplateSource,
  /ReachAI must reach that Starter\. Loopback requires a shared network namespace\.[\s\S]*?base-url:\s*\$\{REACHAI_PROJECT_BASE_URL:/,
  'Onboarding application template should warn that project base URL must be reachable from ReachAI',
)

for (const retainedCopy of [
  'onboardingTask',
  'AiCodingTaskDetailPanel',
  'manualSdkCheck',
]) {
  assert.match(wizardSource, new RegExp(retainedCopy), `SdkAccessWizard lost existing content: ${retainedCopy}`)
}
