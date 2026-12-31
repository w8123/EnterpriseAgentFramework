<template>
  <LiquidGlassPage class="skill-detail-page" density="compact">
    <div v-loading="loading" class="skill-detail-shell">
      <!-- Top Breadcrumb & Back Bar -->
      <div class="skill-detail-nav">
        <LiquidGlassButton source="wallpaper" size="small" :icon="ArrowLeft" @click="router.push('/skills')">
          返回 Skill 列表
        </LiquidGlassButton>
        <ResourceAccessButton v-if="detail?.skill.visibility === 'INDEPENDENT' && detail.actions?.canManage" resource-type="SKILL" :id="detail.skill.id" :name="detail.skill.displayName" />
        <LiquidGlassButton v-if="detail?.skill.visibility === 'INDEPENDENT' && detail.actions?.canImport"
          size="small" @click="openVersionUpload">上传新版本</LiquidGlassButton>
        <code v-if="detail" class="skill-detail-slug">{{ detail.skill.publisher }}/{{ detail.skill.name }}</code>
      </div>

      <!-- Glass Hero Card with Inline Metadata Editing -->
      <LiquidGlassCard v-if="detail" source="wallpaper" class="skill-hero-card">
        <div v-if="editingMeta" class="skill-meta-editor">
          <div class="skill-meta-editor__header">
            <strong>编辑展示名称与简介（不改动版本 ZIP 与校验摘要）</strong>
            <div class="skill-meta-editor__actions">
              <LiquidGlassButton size="small" @click="editingMeta = false">取消</LiquidGlassButton>
              <LiquidGlassButton size="small" type="primary" :loading="savingMeta" @click="saveMetadata">
                保存修改
              </LiquidGlassButton>
            </div>
          </div>
          <LiquidGlassInput
            v-model="metaForm.displayName"
            maxlength="128"
            placeholder="填写清晰的中文或英文显示名称"
          />
          <el-input
            v-model="metaForm.description"
            type="textarea"
            :rows="2"
            maxlength="1024"
            show-word-limit
            placeholder="写清这个 Skill 的适用场景与核心步骤"
          />
        </div>

        <div v-else class="skill-hero-content">
          <div class="skill-hero-main">
            <div class="skill-hero-title-row">
              <h1>{{ detail.skill.displayName || detail.skill.name }}</h1>
              <StatusTag
                v-if="selectedVersion"
                :label="skillStatusLabel(selectedVersion.status)"
                :tone="skillStatusTone(selectedVersion.status)"
              />
              <StatusTag :label="skillScopeLabel(detail.skill)" tone="neutral" />
              <span v-if="selectedVersion" class="skill-hero-source">
                {{ skillSourceLabel(selectedVersion.sourceType, detail.skill.publisher) }}
              </span>
            </div>
            <p class="skill-hero-desc">
              {{ detail.skill.description || '尚未填写简介说明，可点击右侧「编辑名称与简介」补充。' }}
            </p>
          </div>
          <div class="skill-hero-actions">
            <template v-if="selectedVersion">
              <LiquidGlassButton
                v-if="canReviewSelectedSkill && canPublishSelectedSkill && isReviewable(selectedVersion)"
                size="small"
                type="primary"
                :loading="actionLoading"
                @click="handleApproveAndPublish(selectedVersion)"
              >
                {{ selectedVersion.hasScripts ? '已核对脚本 · 审核并发布' : '审核通过并发布' }}
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="canReviewSelectedSkill && isReviewable(selectedVersion)"
                size="small"
                type="success"
                :loading="actionLoading"
                @click="openReviewDialog('APPROVE', selectedVersion)"
              >
                通过审核
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="canReviewSelectedSkill && isReviewable(selectedVersion)"
                size="small"
                :loading="actionLoading"
                @click="openReviewDialog('REJECT', selectedVersion)"
              >
                驳回
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="canPublishSelectedSkill && selectedVersion.status === 'APPROVED'"
                size="small"
                type="primary"
                :loading="actionLoading"
                @click="runVersionAction('publish', selectedVersion)"
              >
                立即发布
              </LiquidGlassButton>
              <LiquidGlassButton
                size="small"
                :icon="Download"
                v-if="canDownload" :loading="downloading"
                @click="downloadVersion(selectedVersion)"
              >
                下载 ZIP
              </LiquidGlassButton>
            </template>
            <LiquidGlassButton
              v-if="canEditMetadata"
              size="small"
              :icon="EditPen"
              @click="startEditMetadata"
            >
              编辑名称与简介
            </LiquidGlassButton>
          </div>
        </div>
      </LiquidGlassCard>

      <!-- Main Two-Column Layout: Left 68% Content + Right 32% Sticky ReachAI Scope & Governance -->
      <div v-if="detail && selectedVersion" class="skill-detail-grid">
        <!-- Left Main Glass Panel -->
        <LiquidGlassCard source="wallpaper" class="skill-main-panel">
          <div class="skill-main-header">
            <LiquidGlassTabs v-model="activeTab" class="skill-main-tabs">
              <el-tab-pane label="说明文档" name="readme" />
              <el-tab-pane :label="`包内文件 (${selectedFiles.length})`" name="files" />
              <el-tab-pane :label="`版本记录 (${detail.versions.length})`" name="versions" />
            </LiquidGlassTabs>

            <LiquidGlassSelect
              :model-value="selectedVersion.id"
              size="small"
              class="skill-version-select"
              aria-label="切换查看版本"
              @change="handleVersionSelect"
            >
              <el-option
                v-for="ver in detail.versions"
                :key="ver.id"
                :value="ver.id"
                :label="versionOptionLabel(ver)"
              />
            </LiquidGlassSelect>
          </div>

          <!-- Tab 1: README (SKILL.md Reading & Live Split Authoring + Capability Insertion) -->
          <div v-if="activeTab === 'readme'" class="skill-readme-pane">
            <div v-if="latestRejectReview && selectedVersion.status === 'REJECTED'" class="skill-banner is-danger">
              <strong>当前版本 v{{ selectedVersion.version }} 已被 {{ latestRejectReview.reviewer }} 驳回</strong>
              <span>驳回意见：{{ latestRejectReview.comment || '无说明' }}</span>
            </div>

            <div v-if="selectedVersion.status === 'REVOKED'" class="skill-banner is-danger">
              <strong>该版本已彻底撤销</strong>
              <span>所有绑定此版本的 Agent 运行将被阻断。</span>
            </div>

            <div v-if="selectedVersion.sourceType === 'RUN_CAPTURE'" class="skill-banner is-info">
              <span>来自员工真实成功调用记录脱敏沉淀（{{ selectedVersion.sourceRef || '运行沉淀' }}），仅保留步骤与参数名，不含真实业务数据。</span>
            </div>

            <!-- Live Split Markdown Editor -->
            <div v-if="editingReadme" class="skill-split-editor">
              <div class="skill-split-editor__bar">
                <div class="skill-split-editor__left">
                  <code>SKILL.md</code>
                  <StatusTag :label="`保存将生成 v${nextVersionHint}`" tone="info" />
                  <LiquidGlassButton
                    v-if="detail.skill.visibility === 'PROJECT' && detail.skill.projectCode"
                    size="small"
                    :loading="capabilitiesLoading"
                    @click="toggleCapabilityPicker"
                  >
                    ⚡ 插入本项目业务能力
                  </LiquidGlassButton>
                </div>
                <div class="skill-split-editor__right">
                  <LiquidGlassInput
                    v-model="readmeReleaseNote"
                    size="small"
                    class="skill-note-input"
                    placeholder="本次更新说明（选填）"
                  />
                  <LiquidGlassButton size="small" @click="cancelEditReadme">取消</LiquidGlassButton>
                  <LiquidGlassButton size="small" :loading="savingFile" @click="saveReadmeVersion(false)">
                    保存提交审核
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="canDirectPublish"
                    size="small"
                    type="primary"
                    :loading="savingFile"
                    @click="saveReadmeVersion(true)"
                  >
                    保存并立即发布
                  </LiquidGlassButton>
                </div>
              </div>

              <!-- Project Capability Picker Drawer Inline -->
              <section v-if="capabilityPickerVisible" class="skill-cap-picker">
                <header>
                  <strong>点击插入「{{ detail.skill.projectCode }}」已接入业务能力（与能力目录同源）</strong>
                  <div class="skill-cap-picker__controls">
                    <LiquidGlassInput
                      v-model="capabilitySearch"
                      size="small"
                      clearable
                      placeholder="筛选能力名或描述"
                      class="skill-cap-search"
                    />
                    <el-button link size="small" @click="capabilityPickerVisible = false">收起</el-button>
                  </div>
                </header>
                <div v-if="filteredCapabilities.length" class="skill-cap-grid">
                  <button
                    v-for="cap in filteredCapabilities"
                    :key="cap.id"
                    type="button"
                    class="skill-cap-item"
                    :disabled="insertingCapability"
                    @click="insertCapabilityIntoReadme(cap)"
                  >
                    <div class="skill-cap-item__top">
                      <code>{{ cap.name }}</code>
                      <StatusTag
                        :label="cap.api ? '插入时核实契约' : capabilityEffectLabel(cap.sideEffect)"
                        :tone="capabilityEffectLabel(cap.sideEffect) === '只读' ? 'success' : 'warning'"
                      />
                    </div>
                    <p>{{ cap.title }}</p>
                    <small v-if="cap.params.length">入参：{{ cap.params.join('、') }}</small>
                  </button>
                </div>
                <div v-else class="skill-cap-empty">
                  {{ capabilitiesLoading ? '正在加载项目业务能力…' : '当前项目暂未查到已开放的业务方法或 HTTP API。' }}
                </div>
              </section>

              <div class="skill-split-columns">
                <div class="skill-split-col">
                  <label>Markdown 源码</label>
                  <el-input
                    v-model="readmeDraft"
                    type="textarea"
                    :rows="18"
                    class="skill-mono-textarea"
                  />
                </div>
                <div class="skill-split-col">
                  <label>实时阅读效果</label>
                  <div class="skill-live-preview">
                    <article class="skill-markdown-prose" v-html="liveReadmePreviewHtml" />
                  </div>
                </div>
              </div>
            </div>

            <!-- Read Mode -->
            <template v-else>
              <div class="skill-readme-toolbar">
                <div class="skill-readme-toolbar__meta">
                  <code>{{ readmePreview?.path || 'SKILL.md' }}</code>
                  <span>共 {{ selectedFiles.length }} 个包内文件</span>
                  <el-button link type="primary" size="small" @click="activeTab = 'files'">浏览全部文件</el-button>
                </div>
                <div class="skill-readme-toolbar__actions">
                  <LiquidGlassButton
                    v-if="readmePreview?.content"
                    size="small"
                    :icon="CopyDocument"
                    @click="copyText(readmePreview.content, 'SKILL.md 原文')"
                  >
                    复制原文
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="canAuthorVersion && canReadFiles"
                    size="small"
                    type="primary"
                    :icon="EditPen"
                    @click="startEditReadme"
                  >
                    在线编辑发新版
                  </LiquidGlassButton>
                  <span v-else-if="detail.skill.publisher === 'reachai'" class="skill-readonly-hint">
                    官方内置内容只读
                  </span>
                </div>
              </div>

              <div v-loading="readmeLoading" class="skill-readme-body">
                <template v-if="readmePreview?.previewable">
                  <dl v-if="parsedReadme.frontmatter.length" class="skill-frontmatter-bar">
                    <div v-for="item in parsedReadme.frontmatter" :key="item.key">
                      <dt>{{ item.key }}</dt>
                      <dd>{{ item.value }}</dd>
                    </div>
                  </dl>
                  <article class="skill-markdown-prose" v-html="renderedReadmeHtml" />
                </template>
                <el-empty v-else :description="canReadFiles ? '当前版本暂未包含可预览的 SKILL.md' : '未获准查看此 Skill 的文件。'" :image-size="64" />
              </div>
            </template>
          </div>

          <!-- Tab 2: Package File Explorer -->
          <div v-else-if="activeTab === 'files'">
            <p v-if="!canReadFiles">未获准查看此 Skill 的文件。</p>
            <SkillFileExplorer v-else :can-download="canDownload"
              :files="selectedFiles"
              :selected-path="selectedFilePath"
              :preview="filePreview"
              :loading="filePreviewLoading"
              :can-author="canAuthorVersion"
              :can-direct-publish="canDirectPublish"
              :saving="savingFile"
              :next-version-hint="nextVersionHint"
              @select="loadFilePreview"
              @download="downloadVersion(selectedVersion)"
              @save-file="handleExplorerSaveFile"
            />
          </div>

          <!-- Tab 3: Version History -->
          <div v-else class="skill-versions-pane">
            <p class="skill-versions-hint">
              每个版本均为不可变快照。发布新版本不会改动已有 Agent 的绑定版本；撤销版本后，所有关联 Agent 绑定将立即失效。
            </p>
            <div class="skill-version-list">
              <article
                v-for="ver in detail.versions"
                :key="ver.id"
                :class="['skill-version-row', { 'is-current': ver.id === selectedVersion.id }]"
              >
                <div class="skill-version-row__info">
                  <div class="skill-version-row__top">
                    <strong>v{{ ver.version }}</strong>
                    <StatusTag v-if="isDefaultVersion(ver)" label="当前默认" tone="info" />
                    <StatusTag :label="skillStatusLabel(ver.status)" :tone="skillStatusTone(ver.status)" />
                    <StatusTag
                      v-if="agentBindingsForVersion(ver.id).length"
                      :label="`${agentBindingsForVersion(ver.id).length} 个 Agent 锁定此版`"
                      tone="neutral"
                    />
                  </div>
                  <div class="skill-version-row__meta">
                    <span>{{ skillSourceLabel(ver.sourceType, detail.skill.publisher) }}</span>
                    <span>·</span>
                    <span>{{ formatBytes(ver.artifactSize) }}</span>
                    <span>·</span>
                    <span>{{ ver.hasScripts ? '含脚本' : '仅说明与资源' }}</span>
                    <span>·</span>
                    <span>{{ formatDate(ver.updatedAt || ver.createdAt) }}</span>
                  </div>
                  <div v-if="ver.sourceRef" class="skill-version-row__ref">{{ ver.sourceRef }}</div>
                </div>

                <div class="skill-version-row__actions">
                  <LiquidGlassButton
                    v-if="ver.id !== selectedVersion.id"
                    size="small"
                    @click="switchVersionAndRead(ver)"
                  >
                    查看
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="canPublishSelectedSkill && ver.status === 'PUBLISHED' && !isDefaultVersion(ver)"
                    size="small"
                    :loading="actionLoading"
                    @click="runVersionAction('default', ver)"
                  >
                    设为默认
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="canPublishSelectedSkill && ver.status === 'PUBLISHED'"
                    size="small"
                    :loading="actionLoading"
                    @click="runVersionAction('deprecate', ver)"
                  >
                    停用
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="canPublishSelectedSkill && ver.status !== 'REVOKED'"
                    size="small"
                    type="danger"
                    :loading="actionLoading"
                    @click="runVersionAction('revoke', ver)"
                  >
                    撤销
                  </LiquidGlassButton>
                  <LiquidGlassButton v-if="canDownload" size="small" :icon="Download" @click="downloadVersion(ver)">
                    下载
                  </LiquidGlassButton>
                </div>
              </article>
            </div>
          </div>
        </LiquidGlassCard>

        <!-- Right Sticky Glass Sidebar -->
        <aside class="skill-detail-sidebar">
          <!-- Sidebar Card 1: Where this Skill works in ReachAI -->
          <LiquidGlassCard source="wallpaper" class="sidebar-card">
            <h2 class="sidebar-card__title">在 ReachAI 中的生效范围</h2>

            <!-- Employee Self-Service Status -->
            <div :class="['reach-status-box', employeeStatusTone]">
              <strong>{{ employeeStatusTitle }}</strong>
              <p>{{ employeeStatusDesc }}</p>
            </div>

            <!-- Agent Pinned Bindings -->
            <div class="agent-bindings-section">
              <div class="agent-bindings-section__header">
                <strong>平台 Agent 绑定（锁版本）</strong>
                <span>{{ agentBindings.length }} 个</span>
              </div>

              <div v-if="agentBindingsLoading" class="agent-bindings-empty">正在查询绑定情况…</div>
              <div v-else-if="agentBindings.length" class="agent-bindings-list">
                <div
                  v-for="binding in agentBindings"
                  :key="`${binding.agentId}:${binding.skillVersionId}`"
                  :class="['agent-binding-item', { 'is-outdated': isBindingOutdated(binding) }]"
                >
                  <div class="agent-binding-item__info">
                    <strong>{{ binding.agentName }}</strong>
                    <small>
                      <code>v{{ binding.version }}</code>
                      <span>·</span>
                      <span>{{ skillActivationLabel(binding.activationMode) }}</span>
                    </small>
                  </div>
                  <el-button
                    link
                    size="small"
                    :type="isBindingOutdated(binding) ? 'warning' : 'primary'"
                    @click="router.push(`/agent/${encodeURIComponent(binding.agentId)}/edit`)"
                  >
                    {{ isBindingOutdated(binding) ? `去升至 v${detail.skill.defaultVersion}` : '查看 Agent' }}
                  </el-button>
                </div>
              </div>
              <div v-else class="agent-bindings-empty">暂无活跃 Agent 绑定此 Skill。</div>

              <LiquidGlassButton
                v-if="canBindSelectedSkill && selectedVersion.status === 'PUBLISHED'"
                size="small"
                class="sidebar-full-btn"
                @click="router.push('/agent')"
              >
                前往 Agent 绑定此 Skill
              </LiquidGlassButton>
            </div>
          </LiquidGlassCard>

          <!-- Sidebar Card 2: Safety Signal & Tucked Technical Details -->
          <LiquidGlassCard source="wallpaper" class="sidebar-card">
            <div :class="['safety-signal', selectedVersion.hasScripts ? 'is-warning' : 'is-clean']">
              <div class="safety-signal__top">
                <strong>{{ selectedVersion.hasScripts ? '含脚本文件 · 需单独授权' : '仅说明与资源 · 无脚本' }}</strong>
                <el-button v-if="selectedVersion.hasScripts" link type="warning" size="small" @click="jumpToFirstScript">
                  看脚本
                </el-button>
              </div>
              <small>
                {{ selectedVersion.hasScripts
                  ? '请在「包内文件」核对代码。发布后仍需授权，Agent 和工作流才能在沙箱中执行脚本。'
                  : '不包含可执行脚本，发布与绑定均无脚本执行风险。' }}
              </small>
            </div>

            <details v-if="selectedVersion.hasScripts" open class="tech-details" data-testid="skill-sandbox-contract">
              <summary>沙箱运行要求</summary>
              <div class="tech-details__body">
                <span>运行时 · {{ sandboxInfo.inferredRuntimes.map(formatSandboxRuntimeLabel).join('、') || '未识别' }}</span>
                <span>依赖组件 · {{ sandboxInfo.required.join('、') || '未声明额外组件' }}</span>
                <div v-for="script in sandboxInfo.scriptOptions" :key="script.path" class="tech-digest-box">
                  <strong>{{ script.fromContract ? '声明入口' : '登记脚本' }}</strong>
                  <code>{{ script.path }}</code>
                  <small v-if="script.steps.length > 1">执行顺序 · {{ script.steps.join(' → ') }}</small>
                  <small v-if="Object.keys(script.inputs).length">输入 · {{ Object.keys(script.inputs).join('、') }}</small>
                  <small v-if="Object.keys(script.outputs).length">输出 · {{ Object.keys(script.outputs).join('、') }}</small>
                </div>
                <small v-if="!sandboxInfo.hasExecutableScripts">未发现可执行入口，请检查脚本路径和扩展名。</small>
              </div>
            </details>

            <details class="tech-details">
              <summary>技术摘要与审核记录</summary>
              <div class="tech-details__body">
                <div class="tech-digest-box">
                  <div>
                    <span>ZIP SHA-256</span>
                    <el-button link type="primary" size="small" @click="copyText(selectedVersion.sourceSha256, 'SHA-256')">
                      复制
                    </el-button>
                  </div>
                  <code>{{ selectedVersion.sourceSha256 }}</code>
                </div>
                <div class="tech-digest-box">
                  <div><span>文件树 SHA-256</span></div>
                  <code>{{ selectedVersion.contentTreeSha256 }}</code>
                </div>

                <div class="tech-reviews-block">
                  <strong>审核记录</strong>
                  <div v-loading="reviewsLoading" class="tech-review-list">
                    <article v-for="review in reviews" :key="review.id">
                      <div class="tech-review-top">
                        <span>{{ review.reviewer }} · {{ review.decision === 'APPROVE' ? '通过' : '驳回' }}</span>
                        <time>{{ formatDate(review.createdAt) }}</time>
                      </div>
                      <p>{{ review.comment || '无说明' }}</p>
                    </article>
                    <span v-if="!reviewsLoading && !reviews.length" class="tech-empty">暂无审核记录</span>
                  </div>
                </div>
              </div>
            </details>
          </LiquidGlassCard>
        </aside>
      </div>
    </div>

    <!-- Review / Reject Dialog -->
    <AppDialog v-model="reviewVisible" :title="reviewDecision === 'APPROVE' ? '审核通过' : '驳回版本'" width="480px">
      <el-form label-position="top">
        <el-form-item label="目标版本">
          <span>v{{ reviewTarget?.version }} · {{ detail?.skill.displayName || detail?.skill.name }}</span>
        </el-form-item>
        <el-form-item :label="reviewDecision === 'REJECT' ? '驳回意见（作者将在详情页顶部直接看到）' : '审核说明'">
          <el-input
            v-model="reviewComment"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            :placeholder="reviewDecision === 'REJECT' ? '写明需要修改的内容，方便作者调整重提' : '选填：记录核验说明'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="reviewVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton
          :type="reviewDecision === 'APPROVE' ? 'success' : 'danger'"
          :loading="actionLoading"
          @click="submitReview"
        >
          确认{{ reviewDecision === 'APPROVE' ? '通过' : '驳回' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>
    <SkillImportDialog v-if="versionUpload && uploadAccess && detail?.skill.visibility === 'INDEPENDENT'"
      v-model="versionUpload" :scan-projects="[]" :skill-access="uploadAccess" :target-skill="detail.skill"
      @imported="loadPage($event.versionId)" />
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import ResourceAccessButton from '@/components/common/ResourceAccessButton.vue'
import { formatSandboxRuntimeLabel, parseSkillSandboxContract } from '@/utils/sandboxConsumer'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ArrowLeft, CopyDocument, Download, EditPen } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import AppDialog from '@/components/common/AppDialog.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassInput,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import {
  approveAndPublishAgentSkill,
  deprecateAgentSkill,
  downloadAgentSkillPackage,
  editAgentSkillVersionFile,
  getAgentSkill,
  getAgentSkillAccess,
  getAgentSkillFilePreview,
  getAgentSkillReviews,
  listAgentSkillAgentBindings,
  publishAgentSkill,
  reviewAgentSkill,
  revokeAgentSkill,
  setDefaultAgentSkillVersion,
  updateAgentSkillMetadata,
} from '@/api/skill'
import { listAllBusinessMethods } from '@/api/businessMethod'
import { getHttpApi, listHttpApis } from '@/api/httpApi'
import { isSupportedHttpApiSource } from '@/views/workflow/httpApiWorkflow'
import { getScanProjects } from '@/api/scanProject'
import type {
  AgentSkillAgentBinding,
  AgentSkillAccessCapabilities,
  AgentSkillDetail,
  AgentSkillFilePreview,
  AgentSkillReview,
  AgentSkillVersion,
} from '@/types/skill'
import type { ScanProject } from '@/types/scanProject'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'
import {
  skillActivationLabel,
  skillScopeLabel,
  skillSourceLabel,
  skillStatusLabel,
  skillStatusTone,
} from '@/utils/skillLabels'
import SkillImportDialog from './components/SkillImportDialog.vue'
import SkillFileExplorer from './components/SkillFileExplorer.vue'
import {
  capabilityEffectLabel,
  formatCapabilityMarkdownSnippet,
  isRootSkillDoc,
  nextPatchVersion,
  pickDefaultSkillFile,
  splitMarkdownFrontmatter,
  type SkillInsertableCapability,
  type SkillManifestFileRow,
} from './skillPackageHelpers'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const detail = ref<AgentSkillDetail | null>(null)
const selectedVersion = ref<AgentSkillVersion | null>(null)
const activeTab = ref<'readme' | 'files' | 'versions'>('readme')
const scanProjects = ref<ScanProject[]>([])

// Metadata inline editing
const editingMeta = ref(false)
const savingMeta = ref(false)
const metaForm = reactive({ displayName: '', description: '' })

// README preview & split editor
const readmePreview = ref<AgentSkillFilePreview | null>(null)
const readmeLoading = ref(false)
const editingReadme = ref(false)
const readmeDraft = ref('')
const readmeReleaseNote = ref('')
const savingFile = ref(false)

// Project Capability insertion
const capabilityPickerVisible = ref(false)
const capabilitiesLoading = ref(false)
const capabilitySearch = ref('')
const projectCapabilities = ref<SkillInsertableCapability[]>([])
const loadedCapabilityProjectCode = ref('')
const insertingCapability = ref(false)
let capabilityLoadSeq = 0

// File explorer
const selectedFilePath = ref('')
const filePreview = ref<AgentSkillFilePreview | null>(null)
const filePreviewLoading = ref(false)

// Reviews & Agent bindings
const uploadAccess = ref<AgentSkillAccessCapabilities>()
const versionUpload = ref(false)
async function openVersionUpload() {
  const skill = detail.value?.skill
  if (skill?.visibility !== 'INDEPENDENT' || !detail.value?.actions?.canImport) return
  const { data } = await getAgentSkillAccess()
  if (skill !== detail.value?.skill) return
  if (!data?.canImport) { ElMessage.warning('没有上传 Skill 的权限'); return }
  uploadAccess.value = data
  versionUpload.value = true
}
const reviews = ref<AgentSkillReview[]>([])
const reviewsLoading = ref(false)
const agentBindings = ref<AgentSkillAgentBinding[]>([])
const agentBindingsLoading = ref(false)

// Review modal & version actions
const actionLoading = ref(false)
const downloading = ref(false)
const reviewVisible = ref(false)
const reviewDecision = ref<'APPROVE' | 'REJECT'>('APPROVE')
const reviewComment = ref('')
const reviewTarget = ref<AgentSkillVersion | null>(null)

let versionLoadSeq = 0
let fileLoadSeq = 0

const canDownload = computed(() => detail.value?.actions?.canDownload === true)
const canReadFiles = computed(() => detail.value?.actions?.canReadFiles === true)
const canEditMetadata = computed(() => detail.value?.actions?.canEdit === true)
const canAuthorVersion = computed(() => detail.value?.actions?.canAuthor === true)
const canReviewSelectedSkill = computed(() => detail.value?.actions?.canReview === true)
const canPublishSelectedSkill = computed(() => detail.value?.actions?.canPublish === true)
const canBindSelectedSkill = computed(() => detail.value?.actions?.canBind === true)
const canDirectPublish = computed(() =>
  canReviewSelectedSkill.value
  && canPublishSelectedSkill.value
  && !selectedVersion.value?.hasScripts,
)

const sandboxInfo = computed(() => parseSkillSandboxContract(selectedVersion.value))
const selectedFiles = computed<SkillManifestFileRow[]>(() => {
  const files = selectedVersion.value?.packageManifest?.files
  if (!Array.isArray(files)) return []
  return files
    .filter((value): value is Record<string, unknown> => Boolean(value) && typeof value === 'object')
    .map(value => ({
      path: String(value.path || ''),
      kind: String(value.kind || 'OTHER'),
      size: Number(value.size || 0),
      sha256: String(value.sha256 || ''),
    }))
    .filter(value => Boolean(value.path))
})

const nextVersionHint = computed(() =>
  nextPatchVersion((detail.value?.versions || []).map(item => item.version)),
)

const parsedReadme = computed(() => splitMarkdownFrontmatter(readmePreview.value?.content))
const renderedReadmeHtml = computed(() => {
  const body = parsedReadme.value.body || readmePreview.value?.content || ''
  return renderSafeMarkdown(body)
})
const liveReadmePreviewHtml = computed(() => {
  const parsed = splitMarkdownFrontmatter(readmeDraft.value)
  return renderSafeMarkdown(parsed.body || readmeDraft.value)
})

const latestRejectReview = computed(() =>
  reviews.value.find(item => item.decision === 'REJECT') || null,
)

const filteredCapabilities = computed(() => {
  const kw = capabilitySearch.value.trim().toLowerCase()
  if (!kw) return projectCapabilities.value
  return projectCapabilities.value.filter(cap =>
    cap.name.toLowerCase().includes(kw) || cap.title.toLowerCase().includes(kw),
  )
})

const employeeStatusTone = computed(() => {
  if (!detail.value || !selectedVersion.value) return 'is-neutral'
  if (detail.value.skill.visibility === 'PROJECT') {
    return selectedVersion.value.status === 'PUBLISHED' ? 'is-success' : 'is-warning'
  }
  return detail.value.skill.visibility === 'PRIVATE' ? 'is-neutral' : 'is-info'
})

const employeeStatusTitle = computed(() => {
  const skill = detail.value?.skill
  const ver = selectedVersion.value
  if (!skill || !ver) return ''
  if (skill.visibility === 'PROJECT') {
    return ver.status === 'PUBLISHED' ? '员工个人页与助手已开放下载' : '员工暂不可见'
  }
  if (skill.visibility === 'INDEPENDENT') return '按人员、团队和应用独立授权'
  if (skill.visibility === 'PUBLIC') return '全平台公开 · 面向开发者与 Agent'
  if (skill.visibility === 'SHARED') return '平台内部共享'
  return '仅本人私有可见'
})

const employeeStatusDesc = computed(() => {
  const skill = detail.value?.skill
  const ver = selectedVersion.value
  if (!skill || !ver) return ''
  if (skill.visibility === 'PROJECT') {
    const projectName = scanProjects.value.find(p => p.projectCode === skill.projectCode)?.name || skill.projectCode
    return ver.status === 'PUBLISHED'
      ? `有权访问「${projectName}」的员工，已在个人页「我能办的事」和助手面板中看到此 Skill（v${skill.defaultVersion || ver.version}）。`
      : `审核发布后，「${projectName}」授权员工将自动在个人页看到并下载，无需逐个转发。`
  }
  if (skill.visibility === 'INDEPENDENT') return '引用已发布版本、查看文件和下载包需要分别授权。'
  if (skill.visibility === 'PUBLIC') {
    return '全平台公开可见，可直接下载 ZIP 包，也可被全平台 Agent 精确锁定版本引用。'
  }
  if (skill.visibility === 'SHARED') {
    return '全平台各项目的 Agent 均可绑定复用，有权成员可直接下载 ZIP 包。'
  }
  return '仅创建者本人与平台管理员可见，可直接下载 ZIP 包。'
})

function isDefaultVersion(ver: AgentSkillVersion | null) {
  return Boolean(ver && detail.value?.skill.defaultVersionId === ver.id)
}

function versionOptionLabel(ver: AgentSkillVersion) {
  const parts = [`v${ver.version}`]
  if (isDefaultVersion(ver)) parts.push('默认')
  parts.push(skillStatusLabel(ver.status))
  return parts.join(' · ')
}

function isReviewable(ver: AgentSkillVersion) {
  return ['REVIEW_PENDING', 'REJECTED'].includes(ver.status)
}

function agentBindingsForVersion(versionId: number) {
  return agentBindings.value.filter(item => item.skillVersionId === versionId)
}

function isBindingOutdated(binding: AgentSkillAgentBinding) {
  const defaultVersionId = detail.value?.skill.defaultVersionId
  return Boolean(defaultVersionId && binding.skillVersionId && binding.skillVersionId !== defaultVersionId)
}

function pickInitialVersion(data: AgentSkillDetail, preferredVersionId?: number | null) {
  if (preferredVersionId) {
    const exact = data.versions.find(v => v.id === preferredVersionId)
    if (exact) return exact
  }
  if (data.skill.defaultVersionId) {
    const def = data.versions.find(v => v.id === data.skill.defaultVersionId)
    if (def) return def
  }
  return data.versions[0] || null
}

async function loadPage(preferredVersionId?: number | null, autoEdit = false) {
  const skillId = Number(route.params.skillId)
  if (!Number.isInteger(skillId) || skillId <= 0) {
    ElMessage.error('无效的 Skill ID')
    router.replace('/skills')
    return
  }
  loading.value = true
  try {
    const [{ data }] = await Promise.all([
      getAgentSkill(skillId),
      loadAgentBindings(skillId),
    ])
    detail.value = data
    const queryVersionId = Number(route.query.versionId)
    const target = pickInitialVersion(
      data,
      preferredVersionId ?? (Number.isInteger(queryVersionId) && queryVersionId > 0 ? queryVersionId : null),
    )
    await selectVersion(target)
    if (autoEdit && canAuthorVersion.value) {
      startEditReadme()
    }
  } catch {
    ElMessage.error('无法加载该 Skill 详情')
    router.replace('/skills')
  } finally {
    loading.value = false
  }
}

async function loadAgentBindings(skillId: number) {
  agentBindingsLoading.value = true
  try {
    const { data } = await listAgentSkillAgentBindings(skillId)
    agentBindings.value = Array.isArray(data) ? data : []
  } catch {
    agentBindings.value = []
  } finally {
    agentBindingsLoading.value = false
  }
}

async function selectVersion(version: AgentSkillVersion | null) {
  const seq = ++versionLoadSeq
  capabilityLoadSeq++
  capabilitiesLoading.value = false
  insertingCapability.value = false
  loadedCapabilityProjectCode.value = ''
  projectCapabilities.value = []
  selectedVersion.value = version
  editingReadme.value = false
  capabilityPickerVisible.value = false
  readmePreview.value = null
  filePreview.value = null
  selectedFilePath.value = ''
  reviews.value = []
  if (!version || !detail.value) return

  const skillId = detail.value.skill.id
  const skillMdFile = canReadFiles.value && (selectedFiles.value.find(item => isRootSkillDoc(item.path)) || pickDefaultSkillFile(selectedFiles.value))

  readmeLoading.value = Boolean(skillMdFile)
  reviewsLoading.value = true

  const previewTask = skillMdFile
    ? getAgentSkillFilePreview(skillId, version.id, skillMdFile.path)
      .then(({ data }) => {
        if (seq !== versionLoadSeq) return
        readmePreview.value = data
        filePreview.value = data
        selectedFilePath.value = skillMdFile.path
      })
      .finally(() => {
        if (seq === versionLoadSeq) readmeLoading.value = false
      })
    : Promise.resolve()

  const reviewsTask = getAgentSkillReviews(skillId, version.id)
    .then(({ data }) => {
      if (seq === versionLoadSeq) reviews.value = Array.isArray(data) ? data : []
    })
    .finally(() => {
      if (seq === versionLoadSeq) reviewsLoading.value = false
    })

  await Promise.all([previewTask, reviewsTask])
}

async function handleVersionSelect(versionId: number) {
  const target = detail.value?.versions.find(v => v.id === versionId) || null
  await selectVersion(target)
}

async function switchVersionAndRead(version: AgentSkillVersion) {
  activeTab.value = 'readme'
  await selectVersion(version)
}

async function loadFilePreview(file: SkillManifestFileRow) {
  if (!canReadFiles.value || !detail.value || !selectedVersion.value || !file?.path) return
  const seq = ++fileLoadSeq
  selectedFilePath.value = file.path
  filePreviewLoading.value = true
  filePreview.value = null
  try {
    const { data } = await getAgentSkillFilePreview(
      detail.value.skill.id,
      selectedVersion.value.id,
      file.path,
    )
    if (seq !== fileLoadSeq) return
    filePreview.value = data
  } catch {
    if (seq === fileLoadSeq) ElMessage.error('文件内容加载失败')
  } finally {
    if (seq === fileLoadSeq) filePreviewLoading.value = false
  }
}

function jumpToFirstScript() {
  const script = selectedFiles.value.find(item => item.kind === 'SCRIPT')
  activeTab.value = 'files'
  if (script) {
    loadFilePreview(script)
  }
}

function startEditMetadata() {
  if (!detail.value) return
  metaForm.displayName = detail.value.skill.displayName || detail.value.skill.name
  metaForm.description = detail.value.skill.description || ''
  editingMeta.value = true
}

async function saveMetadata() {
  if (!detail.value) return
  const displayName = metaForm.displayName.trim()
  if (!displayName) {
    ElMessage.warning('请填写显示名称')
    return
  }
  savingMeta.value = true
  try {
    const { data } = await updateAgentSkillMetadata(detail.value.skill.id, {
      displayName,
      description: metaForm.description.trim(),
    })
    detail.value = { ...detail.value, skill: data }
    editingMeta.value = false
    ElMessage.success('展示名称与简介已更新')
  } finally {
    savingMeta.value = false
  }
}

function startEditReadme() {
  if (!canAuthorVersion.value || !canReadFiles.value) return
  readmeDraft.value = readmePreview.value?.content || ''
  readmeReleaseNote.value = ''
  editingReadme.value = true
}

function cancelEditReadme() {
  editingReadme.value = false
  capabilityPickerVisible.value = false
}

async function toggleCapabilityPicker() {
  capabilityPickerVisible.value = !capabilityPickerVisible.value
  if (!capabilityPickerVisible.value) return
  const projectCode = detail.value?.skill.projectCode
  if (!projectCode || loadedCapabilityProjectCode.value === projectCode) return
  await loadProjectCapabilities(projectCode)
}

async function loadAcceptedApis(projectId: number): Promise<SkillInsertableCapability[]> {
  const items: SkillInsertableCapability[] = []
  const ids = new Set<number>()
  for (let current = 1; current <= 100; current++) {
    const { data } = await listHttpApis({ projectId, sourceStatus: 'ACCEPTED', current, size: 100 })
    if (data.current !== current || !Number.isSafeInteger(data.pages)) break
    for (const api of data.records) {
      if (api.projectId !== projectId || ids.has(api.id)) throw new Error('接口目录已变化')
      ids.add(api.id)
      if (!isSupportedHttpApiSource(api) || api.sourceStatus !== 'ACCEPTED' || !api.sourceConfirmed || !api.acceptedContractHash) continue
      const name = api.httpMethod + ' ' + api.routeTemplate
      items.push({
        id: 'api:' + api.id,
        api: { id: api.id, projectId, acceptedContractHash: api.acceptedContractHash },
        name,
        title: api.qualifiedName || name,
        kind: 'HTTP_API',
        params: [],
      })
    }
    if (current >= data.pages && ids.size === data.total) return items
    if (current >= data.pages) break
  }
  throw new Error('接口目录未完整加载')
}

async function loadProjectCapabilities(projectCode: string) {
  const project = scanProjects.value.find(item => item.projectCode === projectCode)
  if (!project?.id) return
  const seq = ++capabilityLoadSeq
  capabilitiesLoading.value = true
  try {
    const [methods, apis] = await Promise.allSettled([
      listAllBusinessMethods(project.id),
      loadAcceptedApis(project.id),
    ])
    if (seq !== capabilityLoadSeq || detail.value?.skill.projectCode !== projectCode) return
    const items: SkillInsertableCapability[] = []
    if (methods.status === 'fulfilled') {
      for (const method of methods.value) {
        if (method.projectCode !== projectCode || !method.enabled || method.status !== 'ACCEPTED') continue
        items.push({
          id: 'method:' + method.assetId,
          name: method.name,
          title: method.title || method.description || method.name,
          kind: 'METHOD',
          sideEffect: method.sideEffect,
          params: method.parameters.map(param => param.name).filter(Boolean).slice(0, 6),
        })
      }
    }
    if (apis.status === 'fulfilled') items.push(...apis.value)
    projectCapabilities.value = items
    if (methods.status === 'fulfilled' && apis.status === 'fulfilled') loadedCapabilityProjectCode.value = projectCode
    else ElMessage.warning('项目能力目录未完整加载，请收起后重新打开。')
  } finally {
    if (seq === capabilityLoadSeq) capabilitiesLoading.value = false
  }
}

async function insertCapabilityIntoReadme(cap: SkillInsertableCapability) {
  if (insertingCapability.value || !editingReadme.value) return
  const seq = capabilityLoadSeq
  insertingCapability.value = true
  try {
    let sideEffect = cap.sideEffect
    if (cap.api) {
      const { data } = await getHttpApi(cap.api.id)
      if (seq !== capabilityLoadSeq || !editingReadme.value || !capabilityPickerVisible.value) return
      const { summary, acceptedContract } = data
      if (!isSupportedHttpApiSource(summary) || summary.id !== cap.api.id || summary.projectId !== cap.api.projectId
        || summary.sourceStatus !== 'ACCEPTED' || !summary.sourceConfirmed
        || summary.acceptedContractHash !== cap.api.acceptedContractHash || !acceptedContract) {
        loadedCapabilityProjectCode.value = ''
        ElMessage.warning('接口契约已变化，请重新加载后再插入。')
        return
      }
      sideEffect = acceptedContract.sideEffect
    }
    const line = formatCapabilityMarkdownSnippet({ ...cap, sideEffect })
    readmeDraft.value = readmeDraft.value.trimEnd() + '\n' + line + '\n'
    ElMessage.success('已插入能力 ' + cap.name)
  } catch {
    if (seq === capabilityLoadSeq) ElMessage.warning('未能核实接口契约，未插入能力。')
  } finally {
    if (seq === capabilityLoadSeq) insertingCapability.value = false
  }
}

async function saveReadmeVersion(publishImmediately: boolean) {
  if (!detail.value || !selectedVersion.value) return
  await persistEditedFile({
    path: 'SKILL.md',
    content: readmeDraft.value,
    releaseNote: readmeReleaseNote.value.trim(),
    publishImmediately,
  })
}

async function handleExplorerSaveFile(payload: {
  path: string
  content: string
  releaseNote: string
  publishImmediately: boolean
}) {
  await persistEditedFile(payload)
}

async function persistEditedFile(payload: {
  path: string
  content: string
  releaseNote: string
  publishImmediately: boolean
}) {
  if (!detail.value || !selectedVersion.value) return
  savingFile.value = true
  try {
    const { data } = await editAgentSkillVersionFile(
      detail.value.skill.id,
      selectedVersion.value.id,
      {
        path: payload.path,
        content: payload.content,
        releaseNote: payload.releaseNote || undefined,
        publishImmediately: payload.publishImmediately,
      },
    )
    editingReadme.value = false
    capabilityPickerVisible.value = false
    ElMessage.success(data.version.status === 'PUBLISHED'
      ? `已发布新版本 v${data.version.version}（已设为默认，已有 Agent 绑定保持原版）`
      : `已保存为新版本 v${data.version.version}，等待审核`)
    await loadPage(data.version.id, false)
  } finally {
    savingFile.value = false
  }
}

async function handleApproveAndPublish(ver: AgentSkillVersion) {
  if (!detail.value) return
  actionLoading.value = true
  try {
    const { data } = await approveAndPublishAgentSkill(detail.value.skill.id, ver.id, {
      setDefault: true,
    })
    ElMessage.success(`v${data.version} 已审核通过并发布为默认版本`)
    await loadPage(ver.id, false)
  } finally {
    actionLoading.value = false
  }
}

function openReviewDialog(decision: 'APPROVE' | 'REJECT', ver: AgentSkillVersion) {
  reviewDecision.value = decision
  reviewTarget.value = ver
  reviewComment.value = ''
  reviewVisible.value = true
}

async function submitReview() {
  if (!detail.value || !reviewTarget.value) return
  actionLoading.value = true
  try {
    await reviewAgentSkill(detail.value.skill.id, reviewTarget.value.id, {
      decision: reviewDecision.value,
      comment: reviewComment.value.trim() || undefined,
    })
    ElMessage.success(reviewDecision.value === 'APPROVE' ? '审核已通过' : '已驳回，作者打开时将看到驳回意见')
    reviewVisible.value = false
    await loadPage(reviewTarget.value.id, false)
  } finally {
    actionLoading.value = false
  }
}

async function runVersionAction(command: 'publish' | 'default' | 'deprecate' | 'revoke', ver: AgentSkillVersion) {
  if (!detail.value) return
  if (command === 'revoke' || command === 'deprecate') {
    const label = command === 'revoke' ? '彻底撤销' : '停用'
    try {
      await ElMessageBox.confirm(
        command === 'revoke'
          ? '撤销后，所有锁定该版本的 Agent 运行将被阻断。'
          : '停用后不允许新 Agent 绑定，但已有发布配置仍可稳定运行。',
        `确认${label} v${ver.version}？`,
        { type: 'warning', confirmButtonText: `确认${label}` },
      )
    } catch {
      return
    }
  }
  actionLoading.value = true
  try {
    const skillId = detail.value.skill.id
    if (command === 'publish') await publishAgentSkill(skillId, ver.id)
    if (command === 'default') await setDefaultAgentSkillVersion(skillId, ver.id)
    if (command === 'deprecate') await deprecateAgentSkill(skillId, ver.id)
    if (command === 'revoke') await revokeAgentSkill(skillId, ver.id)
    ElMessage.success('版本状态已更新')
    await loadPage(ver.id, false)
  } finally {
    actionLoading.value = false
  }
}

async function downloadVersion(ver: AgentSkillVersion) {
  if (!detail.value || !canDownload.value || downloading.value) return
  downloading.value = true
  try {
    const { data } = await downloadAgentSkillPackage(detail.value.skill.id, ver.id)
    const url = URL.createObjectURL(data)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = `${detail.value.skill.name}-${ver.version}.zip`
    anchor.click()
    URL.revokeObjectURL(url)
  } finally {
    downloading.value = false
  }
}

async function copyText(text: string, label: string) {
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const textarea = document.createElement('textarea')
      textarea.value = text
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      textarea.remove()
    }
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.error('复制失败，请手动选中复制')
  }
}

function formatDate(value?: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}

function formatBytes(value?: number | null) {
  const size = Number(value || 0)
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

watch(() => route.params.skillId, () => {
  versionUpload.value = false
  loadPage(null, route.query.edit === '1')
})

onMounted(async () => {
  try {
    const { data } = await getScanProjects()
    scanProjects.value = Array.isArray(data) ? data : []
  } catch {
    scanProjects.value = []
  }
  await loadPage(null, route.query.edit === '1')
})
</script>

<style scoped lang="scss">
.skill-detail-page {
  min-width: 0;
}

.skill-detail-shell {
  display: grid;
  gap: 16px;
}

.skill-detail-nav {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.skill-detail-slug {
  color: var(--text-muted);
  font-family: var(--font-family-mono);
  font-size: 12px;
}

.skill-hero-card {
  padding: 20px 22px;
}

.skill-hero-content {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.skill-hero-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.skill-hero-main {
  flex: 1;
  min-width: 0;
  display: grid;
  gap: 8px;
}

.skill-hero-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;

  h1 {
    margin: 0;
    color: var(--text-primary);
    font-size: 21px;
    font-weight: 700;
    line-height: 1.3;
  }
}

.skill-hero-source {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 11.5px;
}

.skill-hero-desc {
  margin: 0;
  max-width: 820px;
  color: var(--text-secondary);
  font-size: 13.5px;
  line-height: 1.65;
  white-space: pre-wrap;
}

.skill-meta-editor {
  display: grid;
  gap: 10px;
}

.skill-meta-editor__header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12.5px;
  color: var(--brand-on-surface);
}

.skill-meta-editor__actions {
  display: flex;
  gap: 8px;
}

.skill-detail-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 352px;
  gap: 16px;
  align-items: start;
}

.skill-main-panel {
  padding: 18px 20px;
  display: grid;
  gap: 16px;
  min-width: 0;
}

.skill-main-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.skill-main-tabs {
  flex: 1;
  min-width: 240px;

  :deep(.el-tabs__header) {
    margin-bottom: 0;
  }
}

.skill-version-select {
  width: 205px;
}

.skill-readme-pane {
  display: grid;
  gap: 14px;
}

.skill-banner {
  display: grid;
  gap: 3px;
  padding: 10px 14px;
  border-radius: var(--radius-md);
  font-size: 12.5px;
  line-height: 1.55;

  &.is-danger {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }

  &.is-info {
    background: var(--status-info-soft);
    color: var(--status-info);
  }
}

.skill-readme-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.skill-readme-toolbar__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  color: var(--text-muted);

  code {
    color: var(--text-primary);
    font-weight: 600;
  }
}

.skill-readme-toolbar__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.skill-readonly-hint {
  padding: 4px 10px;
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 12px;
}

.skill-frontmatter-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 0 0 14px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  font-size: 12px;

  > div {
    display: inline-flex;
    gap: 6px;
    align-items: baseline;
  }

  dt { color: var(--text-muted); font-family: var(--font-family-mono); }
  dd { margin: 0; color: var(--text-primary); overflow-wrap: anywhere; }
}

.skill-markdown-prose {
  color: var(--text-secondary);
  font-size: 14px;
  line-height: 1.78;
  overflow-wrap: anywhere;

  :deep(h1) {
    margin: 0 0 14px;
    padding-bottom: 8px;
    border-bottom: 1px solid var(--border-subtle);
    color: var(--text-primary);
    font-size: 19px;
  }

  :deep(h2) {
    margin: 20px 0 8px;
    color: var(--text-primary);
    font-size: 15.5px;
  }

  :deep(h3) {
    margin: 14px 0 6px;
    color: var(--text-primary);
    font-size: 14px;
  }

  :deep(p) { margin: 0 0 10px; }
  :deep(ul), :deep(ol) { margin: 0 0 12px; padding-left: 1.45em; }
  :deep(li + li) { margin-top: 4px; }
  :deep(strong) { color: var(--text-primary); }

  :deep(code) {
    padding: 1px 5px;
    border-radius: 5px;
    background: var(--code-surface);
    color: var(--code-text);
    font-family: var(--font-family-mono);
    font-size: 12px;
  }

  :deep(pre) {
    margin: 10px 0 14px;
    padding: 12px 14px;
    overflow-x: auto;
    border-radius: var(--radius-md);
    background: var(--code-surface);
    color: var(--code-text);
    font-size: 12.5px;
    line-height: 1.58;

    code { padding: 0; background: transparent; }
  }

  :deep(blockquote) {
    margin: 10px 0 14px;
    padding: 8px 12px;
    border-left: 3px solid var(--brand-primary);
    background: var(--surface-glass-selected);
    color: var(--text-primary);
  }

  :deep(table) {
    width: 100%;
    margin: 10px 0 14px;
    border-collapse: collapse;
    font-size: 12.5px;
  }

  :deep(th), :deep(td) {
    padding: 7px 10px;
    border: 1px solid var(--border-subtle);
    text-align: left;
  }

  :deep(th) {
    background: var(--surface-glass-inset);
    color: var(--text-primary);
    font-weight: 600;
  }
}

/* Split Editor + Capability Picker */
.skill-split-editor {
  display: grid;
  gap: 12px;
}

.skill-split-editor__bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.skill-split-editor__left,
.skill-split-editor__right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.skill-note-input {
  width: 190px;
}

.skill-cap-picker {
  display: grid;
  gap: 10px;
  padding: 12px 14px;
  border: 1px solid rgb(var(--brand-primary-rgb) / 0.28);
  border-radius: var(--radius-md);
  background: var(--surface-glass-selected);

  header {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    font-size: 12.5px;
    color: var(--brand-on-surface);
  }
}

.skill-cap-picker__controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.skill-cap-search {
  width: 190px;
}

.skill-cap-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 8px;
  max-height: 210px;
  overflow-y: auto;
}

.skill-cap-item {
  display: grid;
  gap: 4px;
  padding: 9px 11px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-control);
  text-align: left;
  cursor: pointer;

  &:hover {
    border-color: var(--brand-primary);
  }

  p {
    margin: 0;
    color: var(--text-primary);
    font-size: 12px;
    line-height: 1.4;
  }

  small {
    color: var(--text-muted);
    font-family: var(--font-family-mono);
    font-size: 11px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.skill-cap-item__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;

  code {
    color: var(--brand-on-surface);
    font-size: 11.5px;
    font-weight: 600;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.skill-cap-empty {
  color: var(--text-muted);
  font-size: 12px;
}

.skill-split-columns {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

.skill-split-col {
  display: grid;
  gap: 6px;
  min-width: 0;

  > label {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.skill-mono-textarea :deep(textarea) {
  font-family: var(--font-family-mono);
  font-size: 12.5px;
  line-height: 1.6;
}

.skill-live-preview {
  max-height: 430px;
  padding: 14px 16px;
  overflow-y: auto;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

/* Version history */
.skill-versions-pane {
  display: grid;
  gap: 12px;
}

.skill-versions-hint {
  margin: 0;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 12px;
}

.skill-version-list {
  display: grid;
  gap: 10px;
}

.skill-version-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);

  &.is-current {
    border-color: rgb(var(--brand-primary-rgb) / 0.4);
  }
}

.skill-version-row__info {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.skill-version-row__top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;

  strong {
    font-family: var(--font-family-mono);
    font-size: 14px;
    color: var(--text-primary);
  }
}

.skill-version-row__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--text-muted);
  font-size: 12px;
}

.skill-version-row__ref {
  color: var(--text-secondary);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.skill-version-row__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

/* Right Sidebar */
.skill-detail-sidebar {
  display: grid;
  gap: 14px;
  position: sticky;
  top: 16px;
}

.sidebar-card {
  padding: 16px 18px;
  display: grid;
  gap: 12px;
}

.sidebar-card__title {
  margin: 0;
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
}

.reach-status-box {
  display: grid;
  gap: 4px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  font-size: 12px;

  strong { font-size: 12.5px; }
  p { margin: 0; color: var(--text-secondary); line-height: 1.5; }

  &.is-success { background: var(--status-success-soft); strong { color: var(--status-success); } }
  &.is-warning { background: var(--status-warning-soft); strong { color: var(--status-warning); } }
  &.is-info { background: var(--status-info-soft); strong { color: var(--status-info); } }
  &.is-neutral { background: var(--surface-glass-inset); border: 1px solid var(--border-subtle); }
}

.agent-bindings-section {
  display: grid;
  gap: 8px;
  padding-top: 10px;
  border-top: 1px solid var(--border-subtle);
}

.agent-bindings-section__header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;

  strong { color: var(--text-primary); }
  span { color: var(--text-muted); }
}

.agent-bindings-list {
  display: grid;
  gap: 6px;
}

.agent-binding-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);

  &.is-outdated {
    border-color: var(--status-warning);
  }
}

.agent-binding-item__info {
  display: grid;
  gap: 2px;
  min-width: 0;

  strong {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 12.5px;
    color: var(--text-primary);
  }

  small {
    display: inline-flex;
    gap: 5px;
    color: var(--text-muted);
    font-size: 11px;
  }
}

.agent-bindings-empty {
  color: var(--text-muted);
  font-size: 12px;
}

.sidebar-full-btn {
  width: 100%;
}

.safety-signal {
  display: grid;
  gap: 4px;
  padding: 10px 12px;
  border-radius: var(--radius-md);

  &.is-clean {
    background: var(--status-success-soft);
    strong { color: var(--status-success); }
  }

  &.is-warning {
    background: var(--status-warning-soft);
    strong { color: var(--status-warning); }
  }

  small {
    color: var(--text-secondary);
    font-size: 11.5px;
    line-height: 1.45;
  }
}

.safety-signal__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
}

.tech-details {
  summary {
    cursor: pointer;
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 500;
    user-select: none;
  }
}

.tech-details__body {
  display: grid;
  gap: 10px;
  padding-top: 10px;
}

.tech-digest-box {
  display: grid;
  gap: 4px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background: var(--surface-glass-inset);
  font-size: 11px;

  > div {
    display: flex;
    align-items: center;
    justify-content: space-between;
    color: var(--text-muted);
  }

  code {
    overflow-wrap: anywhere;
    color: var(--text-primary);
    font-family: var(--font-family-mono);
    font-size: 10.5px;
  }
}

.tech-reviews-block {
  display: grid;
  gap: 6px;
  font-size: 12px;

  > strong { color: var(--text-primary); }
}

.tech-review-list {
  display: grid;
  gap: 6px;

  article {
    display: grid;
    gap: 3px;
    padding: 8px 10px;
    border-radius: var(--radius-sm);
    background: var(--surface-glass-inset);
  }

  p {
    margin: 0;
    color: var(--text-secondary);
    font-size: 11.5px;
  }
}

.tech-review-top {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  font-weight: 500;
  color: var(--text-primary);

  time {
    color: var(--text-muted);
    font-weight: 400;
  }
}

.tech-empty {
  color: var(--text-muted);
  font-size: 11.5px;
}

@media (max-width: 1040px) {
  .skill-detail-grid {
    grid-template-columns: 1fr;
  }

  .skill-detail-sidebar {
    position: static;
  }
}

@media (max-width: 780px) {
  .skill-split-columns {
    grid-template-columns: 1fr;
  }
}
</style>
