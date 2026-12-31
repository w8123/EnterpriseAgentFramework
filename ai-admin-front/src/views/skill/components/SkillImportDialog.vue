<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Lock, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import PluginPicker from '@/views/plugins/PluginPicker.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import { importAgentSkill } from '@/api/skill'
import {
  importSkillMarketCandidate,
  probeSkillMarketSource,
} from '@/api/skillMarket'
import type {
  AgentSkillAccessCapabilities,
  AgentSkillBundleCandidate,
  AgentSkillSummary,
  AgentSkillVisibility,
} from '@/types/skill'
import type {
  SkillMarketImportOrigin,
  SkillMarketItem,
  SkillMarketProbeResult,
} from '@/types/skillMarket'
import type { ScanProject } from '@/types/scanProject'
import { useAgentSkillBundleImport } from '../composables/useAgentSkillBundleImport'
import {
  defaultMarketVersion,
  extractErrorMessage,
  shortSha,
  formatInstalls,
  normalizeGitHubPublisher,
  selectSuggestedCandidate,
} from '../skillMarketPresentation'
import SkillMarketBrowser from './SkillMarketBrowser.vue'

export type SkillImportTab = 'market' | 'zip' | 'github'

const props = withDefaults(defineProps<{
  modelValue: boolean
  scanProjects: ScanProject[]
  skillAccess: AgentSkillAccessCapabilities
  canCreateIndependent?: boolean
  targetSkill?: AgentSkillSummary
  defaultProjectCode?: string | null
  initialTab?: SkillImportTab
}>(), {
  initialTab: 'zip',
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  imported: [payload: { skillId: number; versionId?: number | null }]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const mode = ref<SkillImportTab>('zip')
const importing = ref(false)
const zipError = ref('')
let zipGeneration = 0
const canImportSkills = computed(() => Boolean(props.skillAccess.canImport))

// ZIP upload + multi-skill discovery
const {
  importFile,
  bundleDiscovery,
  selectedCandidateRoot,
  discoveryLoading,
  discoveryError,
  selectedBundleCandidate,
  canSubmitImport,
  reset: resetImportPackageSelection,
  selectFile: selectImportFile,
  retry: retryBundleDiscovery,
} = useAgentSkillBundleImport()

const importForm = reactive({
  publisher: 'community',
  version: '',
  displayName: '',
  visibility: 'PRIVATE' as AgentSkillVisibility,
  projectCode: '',
})

// GitHub repository probe + import
const githubRepoUrl = ref('')
const probingGithub = ref(false)
const githubProbeError = ref('')
const githubProbeResult = ref<SkillMarketProbeResult | null>(null)
const selectedGithubRoot = ref<string | null>(null)
let probeGeneration = 0
const importingGithub = ref(false)
const probeContext = reactive({
  provider: 'GITHUB',
  marketplaceSkillId: '',
  expectedSkillName: '',
})

const selectedGithubCandidate = computed(() =>
  githubProbeResult.value?.candidates.find(
    item => item.selectable && item.sourceRoot === selectedGithubRoot.value,
  ) || null,
)

const githubWarnings = computed(() => [
  ...(githubProbeResult.value?.warnings || []),
  ...(selectedGithubCandidate.value?.warnings || []),
])

const canSubmitGithubImport = computed(() => {
  if (!canImportSkills.value || importingGithub.value || !githubProbeResult.value) return false
  if (!selectedGithubCandidate.value?.selectable || !selectedGithubCandidate.value.selectedSourceSha256) return false
  if (!importForm.publisher.trim() || !importForm.version.trim()) return false
  if (importForm.visibility === 'PROJECT' && !importForm.projectCode) return false
  return true
})

watch(githubRepoUrl, () => {
  probeGeneration++
  probingGithub.value = false
  githubProbeResult.value = null
  githubProbeError.value = ''
  selectedGithubRoot.value = null
}, { flush: 'sync' })

watch([importFile, selectedCandidateRoot], () => { zipError.value = '' }, { flush: 'sync' })
watch(() => props.modelValue, (open) => {
  zipGeneration++
  importing.value = false
  zipError.value = ''
  probeGeneration++
  probingGithub.value = false
  if (!open) return
  mode.value = props.initialTab || 'zip'
  resetImportPackageSelection()
  githubRepoUrl.value = ''
  githubProbeError.value = ''
  githubProbeResult.value = null
  selectedGithubRoot.value = null
  Object.assign(probeContext, {
    provider: 'GITHUB',
    marketplaceSkillId: '',
    expectedSkillName: '',
  })
  Object.assign(importForm, {
    publisher: props.targetSkill?.publisher ?? 'community',
    version: '',
    displayName: props.targetSkill?.displayName ?? '',
    visibility: (props.targetSkill ? 'INDEPENDENT' : props.defaultProjectCode ? 'PROJECT' : 'PRIVATE') as AgentSkillVisibility,
    projectCode: props.defaultProjectCode || '',
  })
}, { immediate: true })

watch(mode, (nextMode) => {
  if (nextMode !== 'zip' && importForm.visibility === 'INDEPENDENT') importForm.visibility = 'PRIVATE'
})

function inspectMarketItem(item: SkillMarketItem) {
  if (!item.installUrl) return
  if (!canImportSkills.value) {
    ElMessage.warning('当前账号为只读访问，没有 skill:import 权限')
    return
  }
  githubRepoUrl.value = item.installUrl
  Object.assign(probeContext, {
    provider: 'SKILLS_SH',
    marketplaceSkillId: item.id,
    expectedSkillName: item.name,
  })
  mode.value = 'github'
  void runGithubProbe(true)
}

function inspectCuratedSource(sourceUrl: string, sourceKey: string) {
  if (!canImportSkills.value) {
    ElMessage.warning('当前账号为只读访问，没有 skill:import 权限')
    return
  }
  githubRepoUrl.value = sourceUrl
  Object.assign(probeContext, {
    provider: sourceKey || 'GITHUB',
    marketplaceSkillId: '',
    expectedSkillName: '',
  })
  mode.value = 'github'
  void runGithubProbe(true)
}

function openImportedSkill(origin: SkillMarketImportOrigin) {
  visible.value = false
  emit('imported', { skillId: origin.skillId, versionId: origin.skillVersionId })
}

function handleVisibilityChange() {
  if (importForm.visibility !== 'PROJECT') {
    importForm.projectCode = ''
  } else if (!importForm.projectCode && props.defaultProjectCode) {
    importForm.projectCode = props.defaultProjectCode
  }
}

async function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] || null
  if (file && file.size > props.skillAccess.maxPackageBytes) {
    resetImportPackageSelection()
    input.value = ''
    zipError.value = `Skill ZIP 不能超过 ${formatBytes(props.skillAccess.maxPackageBytes)}`
    return
  }
  await selectImportFile(file)
}

async function submitZipImport() {
  if (importing.value || mode.value !== 'zip' || !visible.value) return
  if (!canImportSkills.value) {
    ElMessage.warning('当前账号没有 skill:import 权限')
    return
  }
  if (!importFile.value || !selectedBundleCandidate.value) {
    ElMessage.warning('请先选择一个可导入的 Skill')
    return
  }
  if (importForm.visibility === 'PROJECT' && !importForm.projectCode) {
    ElMessage.warning('请选择所属项目')
    return
  }
  const generation = ++zipGeneration
  importing.value = true
  zipError.value = ''
  try {
    const { data } = await importAgentSkill(importFile.value, {
      ...importForm,
      skillId: props.targetSkill ? String(props.targetSkill.id) : undefined,
      sourceRoot: selectedBundleCandidate.value.sourceRoot || undefined,
    })
    if (generation !== zipGeneration || !visible.value) return
    ElMessage.success(data.created ? 'Skill 包已导入，进入详情页审阅发布' : '相同版本已存在')
    visible.value = false
    emit('imported', { skillId: data.skill.id, versionId: data.version.id })
  } catch (error) {
    if (generation === zipGeneration && visible.value) {
      zipError.value = extractErrorMessage(error, 'ZIP 导入未完成，请检查包和版本后重试。')
    }
  } finally {
    if (generation === zipGeneration) importing.value = false
  }
}

async function runGithubProbe(preserveContext = false) {
  const sourceUrl = githubRepoUrl.value.trim()
  if (!sourceUrl) {
    ElMessage.warning('请填写公开 GitHub 仓库地址（如 https://github.com/owner/repo）')
    return
  }
  if (!preserveContext) {
    Object.assign(probeContext, {
      provider: 'GITHUB',
      marketplaceSkillId: '',
      expectedSkillName: '',
    })
  }
  const generation = ++probeGeneration
  probingGithub.value = true
  githubProbeError.value = ''
  githubProbeResult.value = null
  selectedGithubRoot.value = null
  try {
    const { data } = await probeSkillMarketSource({
      sourceUrl,
      marketplaceProvider: probeContext.provider || 'GITHUB',
      marketplaceSkillId: probeContext.marketplaceSkillId || undefined,
      expectedSkillName: probeContext.expectedSkillName || undefined,
    })
    if (generation !== probeGeneration) return
    githubProbeResult.value = data
    const suggested = selectSuggestedCandidate(data.candidates, data.suggestedSourceRoot)
    importForm.publisher = normalizeGitHubPublisher(data.repository.owner)
    if (suggested) {
      selectGithubCandidate(suggested)
    } else {
      importForm.version = defaultMarketVersion(null, data.repository.commitSha)
      importForm.displayName = probeContext.expectedSkillName || ''
    }
  } catch (error: unknown) {
    if (generation !== probeGeneration) return
    githubProbeError.value = extractErrorMessage(error, 'GitHub 仓库检查失败，请核对地址后重试')
  } finally {
    if (generation === probeGeneration) probingGithub.value = false
  }
}

function selectGithubCandidate(candidate: AgentSkillBundleCandidate) {
  if (!candidate.selectable) return
  selectedGithubRoot.value = candidate.sourceRoot
  if (githubProbeResult.value) {
    importForm.version = defaultMarketVersion(candidate.declaredVersion, githubProbeResult.value.repository.commitSha)
  }
  importForm.displayName = candidate.name || probeContext.expectedSkillName || importForm.displayName
}

function handleGithubCandidateChange(root: unknown) {
  const matched = githubProbeResult.value?.candidates.find(
    item => item.selectable && item.sourceRoot === String(root ?? ''),
  )
  if (matched) selectGithubCandidate(matched)
}

async function submitGithubImport() {
  if (!canImportSkills.value) {
    ElMessage.warning('当前账号没有 skill:import 权限')
    return
  }
  if (!githubProbeResult.value || !selectedGithubCandidate.value?.selectedSourceSha256) {
    ElMessage.warning('请先检查仓库并选择一个可导入的 Skill')
    return
  }
  if (!importForm.publisher.trim()) {
    ElMessage.warning('请填写发布者标识')
    return
  }
  if (!importForm.version.trim()) {
    ElMessage.warning('请填写版本号（可锁定上游声明版本或 commit 摘要）')
    return
  }
  if (importForm.visibility === 'PROJECT' && !importForm.projectCode) {
    ElMessage.warning('请选择所属项目')
    return
  }
  importingGithub.value = true
  try {
    const { data } = await importSkillMarketCandidate({
      sourceUrl: githubRepoUrl.value.trim(),
      commitSha: githubProbeResult.value.repository.commitSha,
      sourceRoot: selectedGithubCandidate.value.sourceRoot,
      expectedSelectedSourceSha256: selectedGithubCandidate.value.selectedSourceSha256,
      marketplaceProvider: probeContext.provider || githubProbeResult.value.provider || 'GITHUB',
      marketplaceSkillId: probeContext.marketplaceSkillId || undefined,
      publisher: importForm.publisher.trim(),
      version: importForm.version.trim(),
      displayName: importForm.displayName.trim() || undefined,
      visibility: importForm.visibility,
      projectCode: importForm.visibility === 'PROJECT' ? importForm.projectCode : undefined,
    })
    ElMessage.success(data.imported.created ? '已从 GitHub 引入 Skill，进入详情页审阅' : '相同制品已存在，已打开对应版本')
    visible.value = false
    emit('imported', { skillId: data.imported.skill.id, versionId: data.imported.version.id })
  } catch (error) {
    ElMessage.error(extractErrorMessage(error, '引入 GitHub Skill 失败'))
  } finally {
    importingGithub.value = false
  }
}

function candidateTitle(candidate: AgentSkillBundleCandidate) {
  if (candidate.name) return candidate.name
  if (!candidate.sourceRoot) return '归档根目录 Skill'
  return candidate.sourceRoot.substring(candidate.sourceRoot.lastIndexOf('/') + 1)
}

function formatBytes(value?: number | null) {
  const size = Math.max(0, Number(value || 0))
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

</script>

<template>
  <AppDialog
    v-model="visible"
    :title="targetSkill ? '上传新版本 · ' + targetSkill.name + ' #' + targetSkill.id : mode === 'market' ? 'Skill 精选市场与外部导入' : '导入外部 Skill'"
    width="min(920px, 95vw)"
    top="4vh"
    class="skill-import-dialog"
    destroy-on-close
    @closed="resetImportPackageSelection"
  >
    <LiquidGlassTabs v-model="mode" :before-leave="() => !importing && !importingGithub" class="import-mode-tabs">
      <el-tab-pane v-if="!targetSkill" label="精选市场" name="market">
        <SkillMarketBrowser v-if="visible" :active="mode === 'market'" :can-import-skills="canImportSkills"
          @inspect="inspectMarketItem" @source="inspectCuratedSource"
          @github="mode = 'github'" @open="openImportedSkill" />
      </el-tab-pane>

      <el-tab-pane label="上传 ZIP 包" name="zip" :disabled="!canImportSkills">
        <el-form label-position="top" :disabled="importing">
          <el-form-item label="ZIP 包" required>
            <PluginPicker
              v-if="visible && mode === 'zip' && !importing && canImportSkills"
              :scope="importForm.projectCode"
              :kinds="['skill']"
              @select="selectImportFile"
            />
            <label class="file-picker">
              <input type="file" accept=".zip,application/zip" :disabled="!canImportSkills || importing" @change="handleFileChange" />
              <el-icon><Upload /></el-icon>
              <span>
                <strong>{{ importFile?.name || '选择 Skill 或仓库 ZIP' }}</strong>
                <small>支持单 Skill、多 Skill 仓库与插件包自动发现；最大 {{ formatBytes(skillAccess.maxPackageBytes) }}</small>
              </span>
            </label>
          </el-form-item>

          <section v-if="importFile" v-loading="discoveryLoading" class="bundle-discovery">
            <template v-if="bundleDiscovery">
              <header>
                <div>
                  <strong>
                    {{ bundleDiscovery.multiSkill
                      ? `发现 ${bundleDiscovery.candidateCount} 个候选 Skill，请选择一个`
                      : '已识别 1 个标准 Skill' }}
                  </strong>
                  <small>{{ bundleDiscovery.archiveFileCount }} 个归档文件 · 仅封装所选子目录</small>
                </div>
                <StatusTag
                  :label="bundleDiscovery.multiSkill ? '仓库 / 插件包' : '单 Skill 包'"
                  :tone="bundleDiscovery.multiSkill ? 'info' : 'success'"
                />
              </header>
              <el-radio-group v-model="selectedCandidateRoot" class="bundle-candidate-list">
                <el-radio
                  v-for="candidate in bundleDiscovery.candidates"
                  :key="candidate.sourceRoot || '__archive_root__'"
                  :value="candidate.sourceRoot"
                  :disabled="!candidate.selectable"
                  class="bundle-candidate"
                >
                  <div class="bundle-candidate-body">
                    <div class="bundle-candidate-heading">
                      <strong>{{ candidateTitle(candidate) }}</strong>
                      <span>
                        <el-tag v-if="candidate.declaredVersion" size="small" effect="plain">v{{ candidate.declaredVersion }}</el-tag>
                        <el-tag v-if="candidate.selectable" size="small" effect="plain">{{ candidate.fileCount }} 个文件</el-tag>
                        <el-tag v-if="candidate.hasScripts" size="small" type="warning" effect="plain">含脚本</el-tag>
                        <el-tag v-if="!candidate.selectable" size="small" type="danger" effect="plain">不可导入</el-tag>
                      </span>
                    </div>
                    <code>{{ candidate.sourceRoot || '<archive-root>' }}</code>
                    <p :class="{ 'candidate-error': !candidate.selectable }">
                      {{ candidate.selectable ? candidate.description : candidate.errorMessage }}
                    </p>
                  </div>
                </el-radio>
              </el-radio-group>
            </template>
            <div v-else-if="discoveryError" class="bundle-discovery-error">
              <span>{{ discoveryError }}</span>
              <el-button link type="primary" @click="retryBundleDiscovery">重新解析</el-button>
            </div>
            <div v-else class="bundle-discovery-placeholder">正在解析 ZIP 中的 SKILL.md…</div>
          </section>
          <p v-if="zipError" class="zip-error" role="alert">{{ zipError }}</p>
        </el-form>
      </el-tab-pane>

      <el-tab-pane v-if="!targetSkill" label="从 GitHub 仓库导入" name="github" :disabled="!canImportSkills">
        <LiquidGlassButton link type="primary" :disabled="importingGithub" @click="mode = 'market'">返回精选市场</LiquidGlassButton>
        <div class="github-probe-bar">
          <LiquidGlassInput
            v-model="githubRepoUrl"
            placeholder="粘贴公开 GitHub 仓库、tree 目录或 SKILL.md 地址，如 https://github.com/anthropics/skills"
            class="github-repo-input"
            :disabled="!canImportSkills"
            @keydown.enter="!$event.isComposing && $event.keyCode !== 229 && runGithubProbe(false)"
          />
          <LiquidGlassButton
            type="primary"
            :icon="Search"
            :loading="probingGithub"
            :disabled="!canImportSkills"
            @click="runGithubProbe(false)"
          >
            检查仓库
          </LiquidGlassButton>
        </div>

        <LiquidGlassNotice
          v-if="githubProbeError"
          type="error"
          :title="githubProbeError"
          source="backdrop"
          class="github-error"
        />

        <section v-if="githubProbeResult" class="bundle-discovery">
          <header>
            <div>
              <strong>{{ githubProbeResult.repository.owner }}/{{ githubProbeResult.repository.repository }} · 发现 {{ githubProbeResult.candidates.length }} 个候选 Skill</strong>
              <small>
                已锁定 Commit {{ githubProbeResult.repository.commitSha }}
                · Stars {{ formatInstalls(githubProbeResult.repository.stars) }}
                · 许可 {{ githubProbeResult.repository.license || '未声明' }}
                · 仓库包 {{ formatBytes(githubProbeResult.bundleSize) }}
              </small>
            </div>
            <div class="github-header-actions">
              <a
                v-if="githubProbeResult.repository.repositoryUrl"
                :href="githubProbeResult.repository.repositoryUrl"
                target="_blank"
                rel="noopener noreferrer"
              >打开 GitHub</a>
              <StatusTag :label="`commit ${shortSha(githubProbeResult.repository.commitSha)}`" tone="success" />
            </div>
          </header>

          <LiquidGlassNotice
            v-if="githubProbeResult.repository.archived"
            type="warning"
            title="该上游仓库已归档；除非有明确维护计划，否则不建议引入。"
            source="backdrop"
            class="github-notice"
          />

          <el-radio-group
            :model-value="selectedGithubRoot"
            class="bundle-candidate-list"
            @update:model-value="handleGithubCandidateChange"
          >
            <el-radio
              v-for="candidate in githubProbeResult.candidates"
              :key="candidate.sourceRoot || '__gh_root__'"
              :value="candidate.sourceRoot"
              :disabled="!candidate.selectable"
              class="bundle-candidate"
            >
              <div class="bundle-candidate-body">
                <div class="bundle-candidate-heading">
                  <strong>{{ candidateTitle(candidate) }}</strong>
                  <span>
                    <el-tag v-if="candidate.declaredVersion" size="small" effect="plain">v{{ candidate.declaredVersion }}</el-tag>
                    <el-tag v-if="candidate.selectable" size="small" effect="plain">{{ candidate.fileCount }} 个文件</el-tag>
                    <el-tag v-if="candidate.hasScripts" size="small" type="warning" effect="plain">含脚本</el-tag>
                    <el-tag v-if="!candidate.selectable" size="small" type="danger" effect="plain">不可导入</el-tag>
                  </span>
                </div>
                <code>{{ candidate.sourceRoot || '<repo-root>' }}</code>
                <p :class="{ 'candidate-error': !candidate.selectable }">
                  {{ candidate.selectable ? candidate.description : candidate.errorMessage }}
                </p>
              </div>
            </el-radio>
          </el-radio-group>

          <div v-if="selectedGithubCandidate" class="github-evidence-panel">
            <div class="selected-evidence">
              <div>
                <span>选中包 SHA-256</span>
                <code>{{ selectedGithubCandidate.selectedSourceSha256 || '—' }}</code>
              </div>
              <div>
                <span>文件树 SHA-256</span>
                <code>{{ selectedGithubCandidate.contentTreeSha256 || '—' }}</code>
              </div>
            </div>
            <LiquidGlassNotice
              v-if="selectedGithubCandidate.hasScripts"
              type="warning"
              title="此 Skill 含 scripts/。ReachAI 仅记录并提示风险，不会因导入或发布自动允许脚本执行。"
              source="backdrop"
              class="github-notice"
            />
            <ul v-if="githubWarnings.length" class="warning-list">
              <li v-for="warning in githubWarnings" :key="warning">{{ warning }}</li>
            </ul>
          </div>
        </section>
      </el-tab-pane>
    </LiquidGlassTabs>

    <el-form v-if="mode !== 'market'" label-position="top" class="import-common-form" :disabled="!canImportSkills || importing || importingGithub">
      <div class="dialog-grid">
        <el-form-item label="归属范围">
          <LiquidGlassSelect v-model="importForm.visibility" :disabled="!!targetSkill" @change="handleVisibilityChange">
            <el-option v-if="mode === 'zip' && (targetSkill || canCreateIndependent)" label="独立授权" value="INDEPENDENT" />
            <el-option label="私有（仅自己）" value="PRIVATE" />
            <el-option label="项目内" value="PROJECT" />
            <el-option label="全平台公开" value="PUBLIC" :disabled="!skillAccess.canImportSharedOrPublic" />
          </LiquidGlassSelect>
        </el-form-item>
        <el-form-item v-if="importForm.visibility === 'PROJECT'" label="所属项目" required>
          <LiquidGlassSelect v-model="importForm.projectCode" filterable placeholder="选择可访问项目">
            <el-option
              v-for="project in scanProjects"
              :key="project.id"
              :label="`${project.name} / ${project.projectCode || project.id}`"
              :value="project.projectCode"
              :disabled="!project.projectCode"
            />
          </LiquidGlassSelect>
        </el-form-item>
        <el-form-item label="显示名称">
          <LiquidGlassInput v-model="importForm.displayName" placeholder="可选，支持中文" />
        </el-form-item>
        <el-form-item label="发布者标识" :required="mode === 'github'">
          <LiquidGlassInput v-model="importForm.publisher" :disabled="!!targetSkill" placeholder="community" />
        </el-form-item>
        <el-form-item label="版本号" :required="mode === 'github'">
          <LiquidGlassInput
            v-model="importForm.version"
            :placeholder="mode === 'github' ? '必填，优先使用 SKILL.md 声明或锁定 commit' : '默认读取包内版本号'"
          />
        </el-form-item>
      </div>

      <div class="import-guardrail">
        <el-icon><Lock /></el-icon>
        <span>
          导入仅做静态解析，绝不执行脚本；导入后进入「待审核」状态，确认内容与摘要后可一键发布。
        </span>
      </div>
    </el-form>

    <template #footer>
      <LiquidGlassButton @click="visible = false">{{ mode === 'market' ? '关闭' : '取消' }}</LiquidGlassButton>
      <LiquidGlassButton
        v-if="mode === 'zip'"
        type="primary"
        :loading="importing"
        :disabled="!canImportSkills || !canSubmitImport"
        @click="submitZipImport"
      >
        确认导入 ZIP
      </LiquidGlassButton>
      <LiquidGlassButton
        v-else-if="mode === 'github'"
        type="primary"
        :loading="importingGithub"
        :disabled="!canSubmitGithubImport"
        @click="submitGithubImport"
      >
        引入所选 GitHub Skill
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.import-mode-tabs {
  margin-bottom: 12px;
}

.github-probe-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 14px;
}

.github-repo-input {
  flex: 1 1 260px;
}

.github-error,
.github-notice {
  margin-bottom: 10px;
}

.github-header-actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;

  a {
    color: var(--brand-on-surface);
    font-size: 12px;
    font-weight: 600;
    text-decoration: none;
  }
}

.github-evidence-panel {
  display: grid;
  gap: 8px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--border-subtle);
}

.selected-evidence {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 8px;

  > div {
    display: grid;
    gap: 2px;
    padding: 8px 10px;
    border-radius: var(--radius-sm);
    background: var(--surface-glass-control);
    border: 1px solid var(--border-subtle);
  }

  span {
    font-size: 11px;
    color: var(--text-muted);
  }

  code {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 11px;
    color: var(--text-primary);
  }
}

.warning-list {
  margin: 0;
  padding-left: 18px;
  color: var(--status-warning);
  font-size: 12px;
  line-height: 1.5;
}

.import-common-form {
  margin-top: 8px;
}

.zip-error { color: var(--status-danger); overflow-wrap: anywhere; }
.file-picker {
  position: relative;
  display: flex;
  width: 100%;
  box-sizing: border-box;
  gap: 12px;
  align-items: center;
  padding: 16px;
  border: 1px dashed var(--border-readable);
  border-radius: var(--radius-md);
  cursor: pointer;
  background: var(--surface-glass-inset);

  input {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    opacity: 0;
    cursor: pointer;
  }
  &:focus-within { outline: 2px solid var(--border-focus); outline-offset: 2px; }
  .el-icon { font-size: 24px; color: var(--brand-on-surface); }
  span { display: grid; gap: 3px; }
  small { color: var(--text-muted); }
}

.bundle-discovery {
  min-height: 72px;
  margin: 0 0 14px;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  > header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 10px;

    > div:first-child { display: grid; gap: 3px; min-width: 0; }
    small { color: var(--text-muted); overflow-wrap: anywhere; }
  }
}

.bundle-discovery-placeholder { color: var(--text-muted); }

.bundle-candidate-list {
  display: grid;
  width: 100%;
  max-height: 220px;
  gap: 8px;
  overflow: auto;
}

.bundle-candidate {
  width: 100%;
  height: auto;
  box-sizing: border-box;
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-control);
  white-space: normal;

  &.is-checked {
    border-color: var(--brand-primary);
    background: var(--surface-glass-selected);
  }

  :deep(.el-radio__label) {
    width: 100%;
    min-width: 0;
    padding-left: 10px;
  }
}

.bundle-candidate-body {
  display: grid;
  min-width: 0;
  gap: 4px;

  code {
    overflow: hidden;
    color: var(--text-muted);
    font-size: 11px;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  p { margin: 0; color: var(--text-secondary); line-height: 1.45; }
  .candidate-error { color: var(--status-danger); }
}

.bundle-candidate-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;

  > span {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 5px;
  }
}

.bundle-discovery-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  color: var(--status-danger);
}

.dialog-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 14px;
}

.import-guardrail {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  span {
    color: var(--text-secondary);
    font-size: 12.5px;
    line-height: 1.55;
  }
}

:global(.skill-import-dialog .el-dialog__body) {
  max-height: calc(92vh - 142px);
  overflow-y: auto;
}

@media (max-width: 640px) {
  .dialog-grid {
    grid-template-columns: 1fr;
  }
}
</style>
