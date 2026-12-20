<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Lock, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import PluginPicker from '@/views/plugins/PluginPicker.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import { importAgentSkill } from '@/api/skill'
import { importSkillMarketCandidate, probeSkillMarketSource } from '@/api/skillMarket'
import type {
  AgentSkillAccessCapabilities,
  AgentSkillBundleCandidate,
  AgentSkillVisibility,
} from '@/types/skill'
import type { SkillMarketProbeResult } from '@/types/skillMarket'
import type { ScanProject } from '@/types/scanProject'
import { useAgentSkillBundleImport } from '../composables/useAgentSkillBundleImport'

const props = defineProps<{
  modelValue: boolean
  scanProjects: ScanProject[]
  skillAccess: AgentSkillAccessCapabilities
  defaultProjectCode?: string | null
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  imported: [payload: { skillId: number; versionId?: number | null }]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const mode = ref<'zip' | 'github'>('zip')
const importing = ref(false)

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
const selectedGithubRoot = ref('')
const importingGithub = ref(false)

const selectedGithubCandidate = computed(() =>
  githubProbeResult.value?.candidates.find(
    item => item.selectable && item.sourceRoot === selectedGithubRoot.value,
  ) || null,
)

watch(() => props.modelValue, (open) => {
  if (!open) return
  mode.value = 'zip'
  resetImportPackageSelection()
  githubRepoUrl.value = ''
  githubProbeError.value = ''
  githubProbeResult.value = null
  selectedGithubRoot.value = ''
  Object.assign(importForm, {
    publisher: 'community',
    version: '',
    displayName: '',
    visibility: (props.defaultProjectCode ? 'PROJECT' : 'PRIVATE') as AgentSkillVisibility,
    projectCode: props.defaultProjectCode || '',
  })
})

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
    ElMessage.warning(`Skill ZIP 不能超过 ${formatBytes(props.skillAccess.maxPackageBytes)}`)
    return
  }
  await selectImportFile(file)
}

async function submitZipImport() {
  if (!importFile.value || !selectedBundleCandidate.value) {
    ElMessage.warning('请先选择一个可导入的 Skill')
    return
  }
  if (importForm.visibility === 'PROJECT' && !importForm.projectCode) {
    ElMessage.warning('请选择所属项目')
    return
  }
  importing.value = true
  try {
    const { data } = await importAgentSkill(importFile.value, {
      ...importForm,
      sourceRoot: selectedBundleCandidate.value.sourceRoot || undefined,
    })
    ElMessage.success(data.created ? 'Skill 包已导入，进入详情页审阅发布' : '相同版本已存在')
    visible.value = false
    emit('imported', { skillId: data.skill.id, versionId: data.version.id })
  } finally {
    importing.value = false
  }
}

async function runGithubProbe() {
  const sourceUrl = githubRepoUrl.value.trim()
  if (!sourceUrl) {
    ElMessage.warning('请填写公开 GitHub 仓库地址（如 https://github.com/owner/repo）')
    return
  }
  probingGithub.value = true
  githubProbeError.value = ''
  githubProbeResult.value = null
  selectedGithubRoot.value = ''
  try {
    const { data } = await probeSkillMarketSource({
      sourceUrl,
      marketplaceProvider: 'GITHUB',
    })
    githubProbeResult.value = data
    const suggested = (data.suggestedSourceRoot
      ? data.candidates.find(item => item.selectable && item.sourceRoot === data.suggestedSourceRoot)
      : null) || data.candidates.find(item => item.selectable)
    selectedGithubRoot.value = suggested?.sourceRoot ?? ''
    const ownerSlug = data.repository.owner.toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '')
    if (ownerSlug && importForm.publisher === 'community') {
      importForm.publisher = ownerSlug
    }
    if (suggested?.name && !importForm.displayName) {
      importForm.displayName = suggested.name
    }
  } catch (error: unknown) {
    githubProbeError.value = error instanceof Error ? error.message : 'GitHub 仓库检查失败，请核对地址后重试'
  } finally {
    probingGithub.value = false
  }
}

async function submitGithubImport() {
  if (!githubProbeResult.value || !selectedGithubCandidate.value?.selectedSourceSha256) {
    ElMessage.warning('请先检查仓库并选择一个可导入的 Skill')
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
      marketplaceProvider: githubProbeResult.value.provider || 'GITHUB',
      publisher: importForm.publisher.trim() || undefined,
      version: importForm.version.trim() || undefined,
      displayName: importForm.displayName.trim() || undefined,
      visibility: importForm.visibility,
      projectCode: importForm.visibility === 'PROJECT' ? importForm.projectCode : undefined,
    })
    ElMessage.success(data.imported.created ? '已从 GitHub 引入 Skill，进入详情页审阅' : '相同版本已存在')
    visible.value = false
    emit('imported', { skillId: data.imported.skill.id, versionId: data.imported.version.id })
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
  const size = Number(value || 0)
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}
</script>

<template>
  <AppDialog
    v-model="visible"
    title="导入外部 Skill"
    width="min(740px, 94vw)"
    top="5vh"
    class="skill-import-dialog"
    destroy-on-close
    @closed="resetImportPackageSelection"
  >
    <LiquidGlassTabs v-model="mode" class="import-mode-tabs">
      <el-tab-pane label="上传 ZIP 包（支持多 Skill 发现）" name="zip">
        <el-form label-position="top">
          <el-form-item label="ZIP 包" required>
            <PluginPicker v-if="visible && mode === 'zip' && !importing" :scope="importForm.projectCode"
              :kinds="['skill']" @select="selectImportFile" />
            <label class="file-picker">
              <input type="file" accept=".zip,application/zip" @change="handleFileChange" />
              <el-icon><Upload /></el-icon>
              <span>
                <strong>{{ importFile?.name || '选择 Skill 或仓库 ZIP' }}</strong>
                <small>支持单 Skill、市场仓库与插件包；最大 {{ formatBytes(skillAccess.maxPackageBytes) }}</small>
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
        </el-form>
      </el-tab-pane>

      <el-tab-pane label="从 GitHub 仓库检查导入" name="github">
        <div class="github-probe-bar">
          <LiquidGlassInput
            v-model="githubRepoUrl"
            placeholder="粘贴公开 GitHub 仓库或目录地址，如 https://github.com/anthropics/skills"
            class="github-repo-input"
            @keyup.enter="runGithubProbe"
          />
          <LiquidGlassButton type="primary" :icon="Search" :loading="probingGithub" @click="runGithubProbe">
            检查仓库
          </LiquidGlassButton>
        </div>

        <div v-if="githubProbeError" class="bundle-discovery-error github-error">
          <span>{{ githubProbeError }}</span>
        </div>

        <section v-if="githubProbeResult" class="bundle-discovery">
          <header>
            <div>
              <strong>{{ githubProbeResult.repository.owner }}/{{ githubProbeResult.repository.repository }} · 发现 {{ githubProbeResult.candidates.length }} 个 Skill</strong>
              <small>已锁定 Commit {{ githubProbeResult.repository.commitSha.slice(0, 12) }}</small>
            </div>
            <StatusTag label="GitHub 快照" tone="info" />
          </header>
          <el-radio-group v-model="selectedGithubRoot" class="bundle-candidate-list">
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
        </section>
      </el-tab-pane>
    </LiquidGlassTabs>

    <el-form label-position="top" class="import-common-form">
      <div class="dialog-grid">
        <el-form-item label="归属范围">
          <LiquidGlassSelect v-model="importForm.visibility" @change="handleVisibilityChange">
            <el-option label="私有（仅自己可见）" value="PRIVATE" />
            <el-option label="项目（指定项目成员）" value="PROJECT" />
            <el-option label="共享（全平台内部可见）" value="SHARED" :disabled="!skillAccess.canImportSharedOrPublic" />
            <el-option label="公开（全平台可见）" value="PUBLIC" :disabled="!skillAccess.canImportSharedOrPublic" />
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
        <el-form-item label="发布者标识">
          <LiquidGlassInput v-model="importForm.publisher" placeholder="community" />
        </el-form-item>
        <el-form-item label="版本号">
          <LiquidGlassInput v-model="importForm.version" placeholder="默认读取包内版本号" />
        </el-form-item>
      </div>

      <div class="import-guardrail">
        <el-icon><Lock /></el-icon>
        <span>
          导入仅做静态解析，绝不执行脚本；导入后进入「待审核」状态，确认内容后可一键发布。
        </span>
      </div>
    </el-form>

    <template #footer>
      <LiquidGlassButton @click="visible = false">取消</LiquidGlassButton>
      <LiquidGlassButton
        v-if="mode === 'zip'"
        type="primary"
        :loading="importing"
        :disabled="!canSubmitImport"
        @click="submitZipImport"
      >
        确认导入 ZIP
      </LiquidGlassButton>
      <LiquidGlassButton
        v-else
        type="primary"
        :loading="importingGithub"
        :disabled="!selectedGithubCandidate"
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

.github-error {
  margin-bottom: 12px;
}

.import-common-form {
  margin-top: 8px;
}

.file-picker {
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

  input { display: none; }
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

    > div { display: grid; gap: 3px; min-width: 0; }
    small { color: var(--text-muted); }
  }
}

.bundle-discovery-placeholder { color: var(--text-muted); }

.bundle-candidate-list {
  display: grid;
  width: 100%;
  max-height: 240px;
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
  max-height: calc(90vh - 142px);
  overflow-y: auto;
}

@media (max-width: 640px) {
  .dialog-grid {
    grid-template-columns: 1fr;
  }
}
</style>
