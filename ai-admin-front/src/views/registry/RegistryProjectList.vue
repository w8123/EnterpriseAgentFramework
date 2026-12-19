<template>
  <div class="registry-project-page project-workbench-page workbench-page--list">
    <CollapsibleHeaderRegion :collapsed="isProjectHeaderCollapsed">
      <PageHeader
        variant="overview"
        domain="project"
        presentation="plain"
        action-presentation="inline"
        title="项目管理"
        description="管理项目接入、SDK 注册与 API 扫描。"
        :collapsed="isProjectHeaderCollapsed"
      >
        <template #actions>
          <LiquidGlassButton v-if="canCreateProject" type="primary" :icon="Plus" source="wallpaper" @click="openAccessDialog('ai')">接入项目</LiquidGlassButton>
        </template>
      </PageHeader>

      <template #summary>
        <MetricStrip :items="metrics" class="glass-workspace-adaptive" source="wallpaper" aria-label="项目接入概况" />
      </template>
    </CollapsibleHeaderRegion>

    <section class="project-card workbench-list-surface" aria-label="项目列表">
      <LiquidGlassTable
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        class="project-list-panel"
        :loading="loading"
        :total="filteredProjects.length"
        :page-sizes="[5, 10, 20, 50]"
        pagination-label="项目分页"
      >
        <template #toolbar>
          <div class="toolbar">
            <LiquidGlassInput
              v-model="keyword"
              class="search-input"
              clearable
              aria-label="搜索项目"
              :prefix-icon="Search"
              placeholder="搜索项目名称、描述、负责人"
              @keyup.enter="handleSearch"
            />
            <LiquidGlassSelect v-model="kindFilter" dropdown-title="接入方式" clearable placeholder="接入方式" aria-label="接入方式">
              <el-option label="SDK 接入" value="REGISTERED" />
              <el-option label="API / 扫描接入" value="SCAN" />
              <el-option label="混合接入" value="HYBRID" />
            </LiquidGlassSelect>
            <LiquidGlassSelect v-model="statusFilter" dropdown-title="项目状态" clearable placeholder="项目状态" aria-label="项目状态">
              <el-option label="待接入" value="PENDING" />
              <el-option label="已注册" value="REGISTERED" />
              <el-option label="已创建" value="created" />
              <el-option label="扫描中" value="scanning" />
              <el-option label="已接入" value="scanned" />
              <el-option label="异常" value="failed" />
            </LiquidGlassSelect>
            <div class="toolbar-actions">
              <LiquidGlassButton
                :icon="RefreshRight"
                circle
                aria-label="重置"
                title="重置"
                @click="resetFilters"
              />
              <LiquidGlassButton type="primary" :icon="Search" :loading="loading" @click="handleSearch">搜索</LiquidGlassButton>
            </div>
          </div>
        </template>

        <div class="project-table-shell">
          <el-table
            :data="pagedProjects"
            row-key="id"
            class="project-table"
            :max-height="projectTableMaxHeight"
          >
            <el-table-column label="项目名称" min-width="175">
              <template #default="{ row }">
                <button type="button" class="project-name-cell project-name-cell-btn" @click="goDetail(row)">
                  <div class="project-avatar" :class="avatarClass(row.projectKind)">{{ projectInitial(row.name) }}</div>
                  <div>
                    <strong>{{ row.name }}</strong>
                    <span>{{ row.projectCode || `ID ${row.id}` }}</span>
                    <small v-if="row.sdkRegistrationStatus === 'PENDING'" class="project-continue-label">继续接入</small>
                  </div>
                </button>
              </template>
            </el-table-column>
            <el-table-column label="项目描述" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="muted">{{ projectDescription(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="接入方式" width="112">
              <template #default="{ row }">
                <el-tag :type="kindTagType(row.projectKind)" effect="light">
                  {{ formatProjectKindLabel(row.projectKind || 'SCAN') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="96">
              <template #default="{ row }">
                <span class="status-pill" :class="`status-${row.sdkRegistrationStatus?.toLowerCase() || row.status || 'created'}`">
                  <i />
                  {{ statusLabel(row) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="API 数量" width="86" align="center">
              <template #default="{ row }">{{ apiCountOf(row) }}</template>
            </el-table-column>
            <el-table-column label="SDK 版本" width="96" align="center">
              <template #default="{ row }">{{ sdkVersionLabel(row) }}</template>
            </el-table-column>
            <el-table-column label="最近扫描时间" width="124">
              <template #default="{ row }">
                <span class="muted">{{ formatDate(row.lastScannedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="负责人" width="104">
              <template #default="{ row }">
                <div class="owner-cell">
                  <el-avatar v-if="row.owner" :size="22">{{ projectInitial(row.owner) }}</el-avatar>
                  <span :class="{ muted: !row.owner }">{{ row.owner || '未分配' }}</span>
                </div>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="!loading && filteredProjects.length === 0" class="empty-state" role="status">
            <div class="empty-main">
              <div class="empty-illustration" aria-hidden="true">
                <img class="empty-illustration-img" src="/智能化.svg" alt="" />
              </div>
              <div class="empty-body">
                <div class="empty-copy">
                  <h3>{{ hasActiveFilters ? '没有找到匹配项目' : '还没有接入任何 AI 项目' }}</h3>
                  <p>{{ hasActiveFilters ? '试试其他关键词，或清除筛选查看全部项目。' : '通过 SDK 注册或 API 扫描接入你的第一个项目。' }}</p>
                </div>
                <div class="empty-actions">
                  <LiquidGlassButton v-if="hasActiveFilters" @click="resetFilters">清除筛选</LiquidGlassButton>
                  <LiquidGlassButton v-else-if="canCreateProject" type="primary" :icon="Plus" @click="openAccessDialog('ai')">接入项目</LiquidGlassButton>
                </div>
              </div>
            </div>
          </div>
        </div>

      </LiquidGlassTable>
    </section>

    <AppDialog
      v-model="accessDialogVisible"
      title="接入项目"
      class="project-access-dialog"
      :width="accessDialogMode === 'ai' ? '680px' : '760px'"
      align-center
      destroy-on-close
      :close-on-click-modal="!saving"
      :close-on-press-escape="!saving"
      :show-close="!saving"
    >
      <template #header="{ titleId }">
        <div class="project-dialog-header">
          <span :id="titleId" class="el-dialog__title">{{ accessDialogTitle }}</span>
          <div class="project-dialog-header__actions">
            <template v-if="accessDialogMode === 'ai'">
              <LiquidGlassButton
                link
                size="small"
                source="backdrop"
                class="project-dialog-header__action"
                data-testid="project-access-manual"
                @click="switchAccessDialogMode('manual', 'sdk')"
              >手动接入</LiquidGlassButton>
              <span class="project-dialog-header__sep" aria-hidden="true" />
              <LiquidGlassButton
                link
                size="small"
                source="backdrop"
                class="project-dialog-header__action"
                data-testid="project-access-openapi"
                @click="switchAccessDialogMode('manual', 'scan')"
              >导入 OpenAPI</LiquidGlassButton>
            </template>
            <LiquidGlassButton
              v-else
              link
              size="small"
              source="backdrop"
              :icon="MagicStick"
              :disabled="saving"
              class="project-dialog-header__action"
              data-testid="project-access-back-ai"
              @click="switchAccessDialogMode('ai')"
            >返回 AI 接入</LiquidGlassButton>
          </div>
        </div>
      </template>

      <AiHandoffPanel
        v-if="accessDialogMode === 'ai'"
        :active="accessDialogVisible && accessDialogMode === 'ai'"
        scenario="project-onboarding"
      />

      <template v-else>
        <p class="project-dialog-subtitle">选择手动方式，配置项目与业务系统的连接信息。</p>
        <LiquidGlassTabs v-model="accessDialogTab" class="access-dialog-tabs">
          <el-tab-pane label="SDK 接入" name="sdk">
            <el-form :model="sdkForm" label-position="top" :disabled="saving" novalidate class="project-access-form">
              <div class="app-overlay-form-grid">
                <el-form-item label="项目名称" required>
                  <el-input v-model="sdkForm.name" placeholder="如：智能客服平台" />
                </el-form-item>
                <el-form-item label="项目编码" required>
                  <el-input v-model="sdkForm.projectCode" placeholder="如：customer-service" />
                </el-form-item>
                <el-form-item label="环境">
                  <el-input v-model="sdkForm.environment" placeholder="dev / test / prod" />
                </el-form-item>
                <el-form-item label="负责人">
                  <el-input v-model="sdkForm.owner" placeholder="负责人姓名" />
                </el-form-item>
                <el-form-item label="可见性">
                  <LiquidGlassSelect v-model="sdkForm.visibility" dropdown-title="项目可见性" aria-label="项目可见性">
                    <el-option v-for="opt in VISIBILITY_SELECT_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                  </LiquidGlassSelect>
                </el-form-item>
                <el-form-item label="业务系统后端地址" required>
                  <el-input v-model="sdkForm.baseUrl" placeholder="http://localhost:8080" />
                  <small>填写 ReachAI 服务端可以访问的业务系统后端地址。</small>
                </el-form-item>
                <el-form-item label="业务技术栈">
                  <LiquidGlassSelect v-model="sdkForm.sdkLanguage" aria-label="业务技术栈" dropdown-title="业务技术栈">
                    <el-option v-for="option in sdkAccessLanguageOptions" :key="option.value" v-bind="option" />
                  </LiquidGlassSelect>
                </el-form-item>
                <div class="app-overlay-form-grid__full project-access-background-item">
                  <ProjectBackgroundField
                    v-model="sdkForm.projectBackground"
                    :disabled="saving"
                    :min-rows="3"
                    :max-rows="8"
                  />
                </div>
              </div>
              <LiquidGlassNotice
                title="创建后可在列表中继续接入"
                type="info"
                description="项目创建后显示为「待接入」。接入令牌在 72 小时内可成功使用一次，业务服务首次注册成功后，项目会变为「已注册」。"
                source="backdrop"
              />
              <LiquidGlassNotice
                v-if="enrollmentError"
                :title="enrollmentError"
                type="error"
                source="backdrop"
              />
            </el-form>
          </el-tab-pane>

          <el-tab-pane label="OpenAPI 导入" name="scan">
            <el-form label-position="top" :disabled="saving" class="project-access-form">
              <div class="app-overlay-form-grid">
                <el-form-item label="项目名称" required>
                  <el-input v-model="scanForm.name" placeholder="如 legacy-crm" />
                </el-form-item>
                <el-form-item label="项目编码">
                  <el-input v-model="scanForm.projectCode" placeholder="如 order-service" />
                </el-form-item>
                <el-form-item label="环境">
                  <el-input v-model="scanForm.environment" placeholder="dev / test / prod" />
                </el-form-item>
                <el-form-item label="负责人">
                  <el-input v-model="scanForm.owner" placeholder="负责人姓名" />
                </el-form-item>
                <el-form-item label="业务系统后端地址" required>
                  <el-input v-model="scanForm.baseUrl" placeholder="http://localhost:18602" />
                  <small>填写 ReachAI 服务端可以访问的业务系统后端地址。</small>
                </el-form-item>
                <el-form-item label="可见性">
                  <LiquidGlassSelect v-model="scanForm.visibility" dropdown-title="项目可见性" aria-label="扫描项目可见性">
                    <el-option v-for="opt in VISIBILITY_SELECT_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                  </LiquidGlassSelect>
                </el-form-item>
                <el-form-item label="OpenAPI 文档" class="app-overlay-form-grid__full" required>
                  <div class="openapi-document-picker">
                    <input
                      ref="openapiFileInput"
                      type="file"
                      class="openapi-document-input"
                      :accept="OPENAPI_DOCUMENT_ACCEPT"
                      aria-label="选择 OpenAPI 文档"
                      @change="handleOpenApiFileChange"
                    />
                    <LiquidGlassButton @click="openapiFileInput?.click()">选择文件</LiquidGlassButton>
                    <span class="form-hint">{{ scanForm.specFile || '未选择，支持 .json / .yaml / .yml，最大 5MB' }}</span>
                  </div>
                  <div class="form-hint">Java / Spring 项目推荐改用 SDK 接入；没有 SDK 的系统上传 Swagger / OpenAPI 导出的文档即可。</div>
                </el-form-item>
                <div class="app-overlay-form-grid__full project-access-background-item">
                  <ProjectBackgroundField
                    v-model="scanForm.projectBackground"
                    :disabled="saving"
                    :min-rows="3"
                    :max-rows="8"
                  />
                </div>
              </div>
            </el-form>
          </el-tab-pane>
        </LiquidGlassTabs>
      </template>
      <template v-if="accessDialogMode === 'manual'" #footer>
        <LiquidGlassButton :disabled="saving" @click="accessDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton
          v-if="accessDialogTab === 'sdk'"
          type="primary"
          :loading="saving"
          @click="saveSdkProject"
        >
          创建项目并生成接入令牌
        </LiquidGlassButton>
        <LiquidGlassButton
          v-else
          type="primary"
          :loading="saving"
          @click="saveScanProject"
        >
          保存项目
        </LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog
      v-model="enrollmentDialogVisible"
      :title="enrollmentDialogTitle"
      :width="enrollmentDialogMode === 'ai' && !enrollmentRegistered ? '680px' : '720px'"
      align-center
      destroy-on-close
      :close-on-click-modal="!regenerating"
      :close-on-press-escape="!regenerating"
      :show-close="!regenerating"
      @close="clearEnrollment"
    >
      <template #header="{ titleId }">
        <div class="project-dialog-header">
          <span :id="titleId" class="el-dialog__title">{{ enrollmentDialogTitle }}</span>
          <div v-if="!enrollmentRegistered" class="project-dialog-header__actions">
            <LiquidGlassButton
              v-if="enrollmentDialogMode === 'ai'"
              link
              size="small"
              source="backdrop"
              class="project-dialog-header__action"
              data-testid="enrollment-switch-manual"
              @click="enrollmentDialogMode = 'manual'"
            >手动接入与令牌</LiquidGlassButton>
            <LiquidGlassButton
              v-else
              link
              size="small"
              source="backdrop"
              :icon="MagicStick"
              :disabled="regenerating"
              class="project-dialog-header__action"
              data-testid="enrollment-switch-ai"
              @click="enrollmentDialogMode = 'ai'"
            >返回 AI 接入</LiquidGlassButton>
          </div>
        </div>
      </template>

      <LiquidGlassNotice
        v-if="enrollmentRegistered"
        type="success"
        title="业务服务已完成首次注册"
        description="项目状态已更新为「已注册」，可以进入项目详情继续核对能力同步与页面对话。"
        source="backdrop"
      />

      <AiHandoffPanel
        v-else-if="enrollmentDialogMode === 'ai'"
        :active="enrollmentDialogVisible && enrollmentDialogMode === 'ai' && !enrollmentRegistered"
        scenario="project-workbench-onboarding"
        :context="{ projectCode: enrollmentProject?.projectCode }"
      >
        <template #notice>
          <LiquidGlassNotice
            type="info"
            source="backdrop"
            title="项目当前待接入"
            description="在业务仓库把任务说明发给 AI，完成 SDK 安装、令牌配置并启动服务后，状态会自动更新为「已注册」。"
          />
        </template>
      </AiHandoffPanel>

      <el-form v-else label-width="120px" novalidate class="enrollment-dialog-form">
        <p class="project-dialog-subtitle">
          项目已保存在项目管理，当前待接入。业务服务首次注册成功后，状态会自动更新为「已注册」。
        </p>
        <LiquidGlassNotice v-if="retryEnrollmentError" :title="retryEnrollmentError" type="error" source="backdrop" />
        <p v-if="!issuedEnrollment">
          已保存且仍有效的令牌可以继续使用。{{ canCreateProject ? '重新生成会使此前尚未使用的令牌失效。' : '需要新令牌时，请联系有项目写权限的管理员。' }}
        </p>
        <h3>1. 安装业务 SDK</h3>
        <el-form-item label="业务技术栈">
          <LiquidGlassSelect v-model="enrollmentLanguage" aria-label="业务技术栈" dropdown-title="业务技术栈">
            <el-option v-for="option in sdkAccessLanguageOptions" :key="option.value" v-bind="option" />
          </LiquidGlassSelect>
        </el-form-item>
        <p v-if="loadingSdkArtifacts" role="status">正在读取平台 SDK 制品…</p>
        <LiquidGlassNotice v-else-if="sdkArtifactError" type="warning" :title="sdkArtifactError" source="backdrop">
          <template #actions><LiquidGlassButton size="small" @click="loadSdkArtifacts">重新加载</LiquidGlassButton></template>
        </LiquidGlassNotice>
        <SdkArtifactInstall v-else-if="sdkArtifactManifest" :language="enrollmentLanguage"
          :artifacts="sdkArtifactManifest.sdkArtifacts" :package-url="sdkArtifactManifest.skillPackageUrl" />
        <h3>2. 配置并启动</h3>
        <el-form-item label="项目编码">
          <el-input :model-value="enrollmentProject?.projectCode" readonly />
        </el-form-item>
        <template v-if="issuedEnrollment">
          <el-form-item label="失效时间">
            <el-input :model-value="formatDate(issuedEnrollment.expiresAt)" readonly />
          </el-form-item>
          <el-form-item label="接入令牌">
            <el-input :model-value="issuedEnrollment.enrollmentToken"
              :type="enrollmentTokenVisible ? 'text' : 'password'" readonly />
          </el-form-item>
        </template>
        <p>将接入令牌通过环境变量 <code>{{ enrollmentTokenEnv }}</code> 提供给业务服务。一次性注册时使用应用包外的受保护凭据存储，以便服务重启后沿用注册凭据。</p>
        <el-form-item v-if="enrollmentLanguage === 'java'" label="Starter 配置">
          <el-input
            type="textarea"
            :rows="12"
            resize="none"
            :model-value="enrollmentSnippet"
            readonly
            class="enrollment-config-textarea"
          />
        </el-form-item>
        <template v-else-if="enrollmentProject">
          <p>将项目编码、平台地址 <code>{{ registryPublicUrl() }}</code> 和业务后端地址填入所选 SDK 的项目配置。</p>
          <p v-if="enrollmentProject.baseUrl">业务后端地址 <code>{{ enrollmentProject.baseUrl }}</code></p>
        </template>
        <p><el-link :href="sdkGuideUrls[enrollmentLanguage]" type="primary" target="_blank" rel="noopener noreferrer">查看当前技术栈的配置与启动指南</el-link></p>
        <h3>3. 回到项目管理</h3>
        <p>显示「已注册」后，进入「项目详情 → 项目接入工作台」，继续声明业务方法、配置身份与网关、同步能力并验收。</p>
      </el-form>
      <template v-if="enrollmentRegistered || enrollmentDialogMode === 'manual'" #footer>
        <template v-if="enrollmentRegistered">
          <LiquidGlassButton v-if="enrollmentProject?.projectCode" type="primary" @click="goRegisteredDetail">进入项目详情</LiquidGlassButton>
          <LiquidGlassButton @click="enrollmentDialogVisible = false">关闭</LiquidGlassButton>
        </template>
        <template v-else>
          <template v-if="issuedEnrollment">
            <LiquidGlassButton @click="enrollmentTokenVisible = !enrollmentTokenVisible">
              {{ enrollmentTokenVisible ? '隐藏接入令牌' : '显示接入令牌' }}
            </LiquidGlassButton>
            <LiquidGlassButton @click="copyEnrollmentToken">复制接入令牌</LiquidGlassButton>
          </template>
          <LiquidGlassButton v-if="enrollmentLanguage === 'java'" :type="issuedEnrollment ? 'primary' : undefined" @click="copyEnrollmentSnippet">复制 Starter 配置</LiquidGlassButton>
          <LiquidGlassButton v-if="!issuedEnrollment && canCreateProject" type="primary" :loading="regenerating" @click="regenerateEnrollment">重新生成接入令牌</LiquidGlassButton>
          <LiquidGlassButton :disabled="regenerating" @click="enrollmentDialogVisible = false">关闭</LiquidGlassButton>
        </template>
      </template>
    </AppDialog>
  </div>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import {
  MagicStick,
  Plus,
  RefreshRight,
  Search,
} from '@element-plus/icons-vue'
import CollapsibleHeaderRegion from '@/components/common/CollapsibleHeaderRegion.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect, LiquidGlassTable, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import AiHandoffPanel from '@/components/ai-access/AiHandoffPanel.vue'
import { projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'
import SdkArtifactInstall from '@/views/registry/components/SdkArtifactInstall.vue'
import ProjectBackgroundField from '@/views/registry/components/ProjectBackgroundField.vue'
import { resolveProjectBackgroundForCreate } from '@/views/registry/projectBackground'
import { sdkGuideUrls } from '@/views/registry/sdkAccessWizardViewModel'
import { sdkAccessLanguageOptions, type SdkAccessLanguage } from '@/views/registry/composables/useSdkAccessWizardUiState'
import { useSdkAccessWizardActions } from '@/views/registry/composables/useSdkAccessWizardActions'
import { useCollapsiblePageHeader } from '@/composables/useCollapsiblePageHeader'
import {
  createScanProject,
  getScanProjectDetail,
  getScanProjects,
  getSdkArtifactManifest,
  type ScanProjectListQuery,
} from '@/api/scanProject'
import { issueRegistryEnrollment } from '@/api/registry'
import type { ScanProject, ScanProjectUpsertRequest } from '@/types/scanProject'
import type { RegistryEnrollmentToken, RegistryProjectRegisterRequest } from '@/types/registry'
import {
  VISIBILITY_SELECT_OPTIONS,
  formatProjectKindLabel,
  formatScanStatusLabel,
} from '@/utils/projectLabels'
import { OPENAPI_DOCUMENT_ACCEPT, readOpenApiDocumentFile } from '@/utils/openapiDocument'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const canCreateProject = computed(() => can(PLATFORM_PERMISSION_WRITE))

const router = useRouter()

const loading = ref(false)
const saving = ref(false)
const projects = ref<ScanProject[]>([])
const keyword = ref('')
const kindFilter = ref<ScanProjectListQuery['projectKind']>('')
const statusFilter = ref<ScanProjectListQuery['status'] | ScanProjectListQuery['sdkRegistrationStatus']>('')
const currentPage = ref(1)
const pageSize = ref(10)
const accessDialogVisible = ref(false)
const accessDialogMode = ref<'ai' | 'manual'>('ai')
const accessDialogTab = ref<'sdk' | 'scan'>('sdk')
const enrollmentDialogVisible = ref(false)
const enrollmentDialogMode = ref<'ai' | 'manual'>('ai')
const issuedEnrollment = ref<RegistryEnrollmentToken | null>(null)
const enrollmentProject = ref<(RegistryProjectRegisterRequest & { projectId?: number }) | null>(null)
const enrollmentTokenVisible = ref(false)
const enrollmentError = ref('')
const retryEnrollmentError = ref('')
const regenerating = ref(false)
const enrollmentRegistrationConfirmed = ref(false)
const enrollmentLanguage = ref<SdkAccessLanguage>('java')
const sdkArtifactManifest = ref<Awaited<ReturnType<typeof getSdkArtifactManifest>>['data'] | null>(null)
const loadingSdkArtifacts = ref(false)
const sdkArtifactError = ref('')
const { copyText } = useSdkAccessWizardActions()

const enrollmentRegistered = computed(() => {
  const activeProject = enrollmentProject.value
  return !!activeProject && (enrollmentRegistrationConfirmed.value || projects.value.some(project =>
    project.sdkRegistrationStatus === 'REGISTERED'
    && (activeProject.projectId ? project.id === activeProject.projectId : project.projectCode === activeProject.projectCode),
  ))
})

const enrollmentTokenEnv = computed(() => {
  if (enrollmentLanguage.value === 'java') return 'REACHAI_REGISTRY_ENROLLMENT_TOKEN'
  if (enrollmentLanguage.value === 'csharp') return 'ReachAI__EnrollmentToken'
  return 'REACHAI_ENROLLMENT_TOKEN'
})

async function loadSdkArtifacts() {
  if (loadingSdkArtifacts.value) return
  loadingSdkArtifacts.value = true
  sdkArtifactError.value = ''
  try {
    const { data } = await getSdkArtifactManifest()
    sdkArtifactManifest.value = data
  } catch {
    sdkArtifactError.value = '无法读取平台 SDK 制品，请检查服务后重试。'
  } finally {
    loadingSdkArtifacts.value = false
  }
}

const accessDialogTitle = computed(() => {
  if (accessDialogMode.value === 'ai') return '接入项目'
  return accessDialogTab.value === 'scan' ? '导入 OpenAPI' : '手动接入项目'
})

const enrollmentDialogTitle = computed(() => {
  if (!enrollmentProject.value) return '继续接入'
  if (enrollmentDialogMode.value === 'ai' && !enrollmentRegistered.value) {
    return `继续接入 · ${enrollmentProject.value.name}`
  }
  return `SDK 接入 · ${enrollmentProject.value.name}`
})

watch([enrollmentDialogVisible, enrollmentDialogMode], ([visible, mode]) => {
  if (visible && mode === 'manual' && !sdkArtifactManifest.value) void loadSdkArtifacts()
})

/** 限制表格主体高度，使横向滚动条落在视口内（靠近浏览器窗口底部），无需先滚到卡片最底 */
const projectTableMaxHeight = ref(480)

let tableHeightRaf = 0
function scheduleUpdateProjectTableMaxHeight() {
  if (typeof window === 'undefined') return
  if (tableHeightRaf) return
  tableHeightRaf = requestAnimationFrame(() => {
    tableHeightRaf = 0
    updateProjectTableMaxHeight()
  })
}

const {
  collapsed: isProjectHeaderCollapsed,
  refreshScrollTargets: refreshProjectHeaderScrollTargets,
} = useCollapsiblePageHeader({
  rootSelector: '.registry-project-page',
  scrollSelectors: [
    '.project-table .el-scrollbar__wrap',
    '.project-table .el-table__body-wrapper',
  ],
  onScroll: scheduleUpdateProjectTableMaxHeight,
  onLayoutChange: scheduleUpdateProjectTableMaxHeight,
})

function updateProjectTableMaxHeight() {
  if (typeof window === 'undefined') return
  const root = document.querySelector('.registry-project-page')
  const tableEl = root?.querySelector('.project-table') as HTMLElement | undefined
  const footerEl = root?.querySelector('.table-footer') as HTMLElement | undefined
  if (!tableEl) {
    projectTableMaxHeight.value = Math.max(280, window.innerHeight - 420)
    return
  }
  const tableTop = tableEl.getBoundingClientRect().top
  const viewportPad = 14
  // The footer follows the rows. Using its current top would lock a short list's
  // height after a search; reserve only its height when computing available room.
  const footerHeight = footerEl?.offsetHeight || 0
  const bottomLimit = window.innerHeight - viewportPad - footerHeight
  const h = bottomLimit - tableTop
  projectTableMaxHeight.value = Math.max(260, Math.floor(h))
}

const sdkForm = reactive<RegistryProjectRegisterRequest & { sdkLanguage: SdkAccessLanguage; projectBackground: string }>({
  projectCode: '',
  name: '',
  environment: 'dev',
  owner: '',
  visibility: 'PRIVATE',
  baseUrl: '',
  contextPath: '',
  projectBackground: '',
  sdkLanguage: 'java',
})

const scanForm = reactive<ScanProjectUpsertRequest>(createEmptyScanForm())

const filteredProjects = computed(() => projects.value)
const hasActiveFilters = computed(() => Boolean(keyword.value.trim() || kindFilter.value || statusFilter.value))

const enrollmentSnippet = computed(() => {
  const project = enrollmentProject.value
  if (!project) return ''
  return [
    'reachai:',
    '  registry:',
    '    enabled: true',
    `    url: \${REACHAI_REGISTRY_URL:${registryPublicUrl()}}`,
    '    enrollment-token: ${REACHAI_REGISTRY_ENROLLMENT_TOKEN}',
    '    credential-store-path: ${REACHAI_REGISTRY_CREDENTIAL_STORE_PATH:}',
    '  project:',
    `    code: ${JSON.stringify(project.projectCode)}`,
    `    name: ${JSON.stringify(project.name)}`,
    `    environment: ${JSON.stringify(project.environment)}`,
    `    owner: ${JSON.stringify(project.owner)}`,
    `    visibility: ${JSON.stringify(project.visibility)}`,
    `    base-url: ${JSON.stringify(project.baseUrl)}`,
    '    # 填写 ReachAI 服务端可访问的业务地址；localhost 仅适用于同机联调。',
    `    context-path: ${JSON.stringify(project.contextPath)}`,
    '  capability:',
    '    scan-beans: true',
    '    scan-mode: ANNOTATED_ONLY',
    '    # ANNOTATED_ONLY 只同步 @ReachCapability 业务方法；要把 Controller 接口同步为 HTTP API，',
    '    # 改为 ALL_CONTROLLERS 并用 scan-packages 限定包名。注解模式注册后自动同步，手动回调可在项目内触发。',
  ].join('\n')
})

function registryPublicUrl() {
  // 业务系统要访问的是用户当前打开的 ReachAI 公网入口，而不是开发机的 Control 端口
  return typeof window === 'undefined' ? 'http://localhost:18603' : window.location.origin
}

function clearEnrollment() {
  issuedEnrollment.value = null
  enrollmentProject.value = null
  enrollmentTokenVisible.value = false
  retryEnrollmentError.value = ''
  enrollmentRegistrationConfirmed.value = false
  enrollmentDialogMode.value = 'ai'
}

async function copyEnrollmentToken() {
  if (issuedEnrollment.value) await copyText(issuedEnrollment.value.enrollmentToken)
}

async function copyEnrollmentSnippet() {
  if (!enrollmentSnippet.value) return
  await copyText(enrollmentSnippet.value)
}

const pagedProjects = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredProjects.value.slice(start, start + pageSize.value)
})

const metrics = computed<MetricStripItem[]>(() => {
  const total = projects.value.length
  const apiCount = projects.value.reduce((sum, project) => sum + apiCountOf(project), 0)
  const sdkCount = projects.value.filter((project) => ['REGISTERED', 'HYBRID'].includes(project.projectKind || '')).length
  const failedCount = projects.value.filter((project) => project.status === 'failed').length
  const scannedCount = projects.value.filter((project) => project.lastScannedAt).length
  return [
    { key: 'registered', label: '项目总数', value: total, iconKey: 'project', tone: 'brand' },
    { key: 'api', label: '已接入 API', value: apiCount, iconKey: 'api', tone: 'brand' },
    { key: 'sdk', label: 'SDK 接入项目', value: sdkCount, iconKey: 'sdk', tone: 'brand' },
    {
      key: 'scanned',
      label: '已扫描 / 异常',
      value: `${scannedCount} / ${failedCount}`,
      hint: failedCount ? `异常 ${failedCount}` : undefined,
      iconKey: 'scan',
      tone: failedCount ? 'danger' : 'brand',
    },
  ]
})

let refreshPendingTimer: number | undefined
let refreshingPending = false
let listRequestId = 0
let loadedQuery: ScanProjectListQuery = {}

async function refreshPendingProjects() {
  if (document.hidden || loading.value || saving.value || regenerating.value || refreshingPending) return
  const activeProject = enrollmentProject.value
  const activeProjectId = enrollmentDialogVisible.value && !enrollmentRegistered.value ? activeProject?.projectId : undefined
  if (!activeProjectId && !projects.value.some(project => project.sdkRegistrationStatus === 'PENDING')) return
  refreshingPending = true
  try {
    const refreshed = await loadProjects(loadedQuery, true)
    if (refreshed && activeProjectId && !projects.value.some(project => project.id === activeProjectId)) {
      // A registered project can disappear from a pending-only list before the dialog is closed.
      const { data } = await getScanProjectDetail(activeProjectId, { errorFeedback: 'local' })
      if (enrollmentDialogVisible.value && enrollmentProject.value === activeProject) {
        enrollmentRegistrationConfirmed.value = data.sdkRegistrationStatus === 'REGISTERED'
      }
    }
  } catch {
    // A background check must not interrupt the visible enrollment instructions.
  } finally {
    refreshingPending = false
  }
}

onMounted(() => {
  loadProjects().finally(() => {
    nextTick(() => {
      refreshProjectHeaderScrollTargets()
      scheduleUpdateProjectTableMaxHeight()
    })
  })
  nextTick(() => {
    refreshProjectHeaderScrollTargets()
    scheduleUpdateProjectTableMaxHeight()
  })
  window.addEventListener('resize', scheduleUpdateProjectTableMaxHeight)
  document.addEventListener('visibilitychange', refreshPendingProjects)
  refreshPendingTimer = window.setInterval(refreshPendingProjects, 15000)
})

onUnmounted(() => {
  listRequestId++
  window.removeEventListener('resize', scheduleUpdateProjectTableMaxHeight)
  document.removeEventListener('visibilitychange', refreshPendingProjects)
  window.clearInterval(refreshPendingTimer)
  if (tableHeightRaf) {
    cancelAnimationFrame(tableHeightRaf)
    tableHeightRaf = 0
  }
})

watch(pageSize, () => {
  currentPage.value = 1
})

watch([() => filteredProjects.value.length], () => {
  nextTick(scheduleUpdateProjectTableMaxHeight)
})

function createEmptyScanForm(): ScanProjectUpsertRequest {
  return {
    name: '',
    projectCode: '',
    projectKind: 'SCAN',
    environment: 'dev',
    owner: '',
    visibility: 'PRIVATE',
    baseUrl: '',
    contextPath: '',
    specFile: '',
    specContent: '',
    projectBackground: '',
  }
}

function resetSdkForm() {
  sdkForm.projectCode = ''
  sdkForm.name = ''
  sdkForm.environment = 'dev'
  sdkForm.owner = ''
  sdkForm.visibility = 'PRIVATE'
  sdkForm.baseUrl = ''
  sdkForm.contextPath = ''
  sdkForm.projectBackground = ''
  sdkForm.sdkLanguage = 'java'
}

function applyScanForm(project: ScanProjectUpsertRequest) {
  scanForm.name = project.name
  scanForm.projectCode = project.projectCode ?? ''
  scanForm.projectKind = project.projectKind || 'SCAN'
  scanForm.environment = project.environment || 'dev'
  scanForm.owner = project.owner ?? ''
  scanForm.visibility = project.visibility || 'PRIVATE'
  scanForm.baseUrl = project.baseUrl
  scanForm.contextPath = project.contextPath || ''
  scanForm.specFile = project.specFile || ''
  scanForm.specContent = project.specContent || ''
  scanForm.projectBackground = project.projectBackground ?? ''
}

function buildProjectListQuery(): ScanProjectListQuery {
  const keywordText = keyword.value.trim()
  const status = statusFilter.value
  const sdkStatus = status === 'PENDING' || status === 'REGISTERED'
  return {
    keyword: keywordText || undefined,
    projectKind: kindFilter.value || undefined,
    status: sdkStatus ? undefined : status || undefined,
    sdkRegistrationStatus: sdkStatus ? status : undefined,
  }
}

async function loadProjects(query: ScanProjectListQuery = buildProjectListQuery(), background = false) {
  const requestId = ++listRequestId
  if (!background) loading.value = true
  try {
    const { data } = await getScanProjects(query, { errorFeedback: 'local' })
    if (requestId !== listRequestId) return false
    projects.value = Array.isArray(data) ? data : []
    loadedQuery = query
    currentPage.value = Math.min(currentPage.value, Math.max(1, Math.ceil(projects.value.length / pageSize.value)))
    return true
  } catch {
    if (requestId === listRequestId && !background) ElMessage.error('加载项目失败')
    return false
  } finally {
    if (requestId === listRequestId) {
      loading.value = false
      nextTick(scheduleUpdateProjectTableMaxHeight)
    }
  }
}

function handleSearch() {
  currentPage.value = 1
  loadProjects()
}

function openAccessDialog(target: 'ai' | 'sdk' | 'scan' = 'ai') {
  enrollmentError.value = ''
  resetSdkForm()
  applyScanForm(createEmptyScanForm())
  if (target === 'ai') {
    accessDialogMode.value = 'ai'
    accessDialogTab.value = 'sdk'
  } else {
    accessDialogMode.value = 'manual'
    accessDialogTab.value = target
  }
  accessDialogVisible.value = true
}

function switchAccessDialogMode(mode: 'ai' | 'manual', tab?: 'sdk' | 'scan') {
  if (saving.value) return
  accessDialogMode.value = mode
  if (tab) accessDialogTab.value = tab
}

async function saveSdkProject() {
  if (saving.value) return
  if (!sdkForm.name.trim() || !sdkForm.projectCode.trim() || !sdkForm.baseUrl.trim()) {
    ElMessage.warning('请填写项目名称、项目编码和业务系统后端地址')
    return
  }
  const backgroundResult = resolveProjectBackgroundForCreate(sdkForm.projectBackground)
  if (!backgroundResult.ok) {
    ElMessage.warning(backgroundResult.error)
    return
  }
  const project = {
    projectCode: sdkForm.projectCode.trim(),
    name: sdkForm.name.trim(),
    environment: sdkForm.environment?.trim() || 'dev',
    owner: sdkForm.owner?.trim() || '',
    visibility: sdkForm.visibility || 'PRIVATE',
    baseUrl: sdkForm.baseUrl.trim(),
    contextPath: sdkForm.contextPath?.trim() || '',
    sdkLanguage: sdkForm.sdkLanguage,
  }
  enrollmentError.value = ''
  saving.value = true
  try {
    const { data } = await issueRegistryEnrollment({
      ...project, createOnly: true,
      ...(backgroundResult.value !== undefined ? { projectBackground: backgroundResult.value } : {}),
    })
    enrollmentProject.value = { ...project, projectCode: data.projectCode }
    enrollmentLanguage.value = project.sdkLanguage
    issuedEnrollment.value = data
    enrollmentTokenVisible.value = false
    ElMessage.success('已保存为待接入项目，接入令牌已生成')
    accessDialogVisible.value = false
    enrollmentDialogMode.value = 'manual'
    enrollmentDialogVisible.value = true
    await showCreatedProject(data.projectCode)
  } catch (error) {
    enrollmentError.value = enrollmentFailure(error, '项目创建失败，填写的信息已保留，请重试。')
  } finally {
    saving.value = false
  }
}

async function showCreatedProject(projectCode: string) {
  if (!await loadProjects()) return
  let index = projects.value.findIndex(project => project.projectCode === projectCode)
  if (index < 0 && hasActiveFilters.value) {
    clearFilters()
    if (!await loadProjects()) return
    index = projects.value.findIndex(project => project.projectCode === projectCode)
  }
  if (index < 0) return
  currentPage.value = Math.floor(index / pageSize.value) + 1
  if (enrollmentProject.value?.projectCode === projectCode) enrollmentProject.value.projectId = projects.value[index].id
}

function continueEnrollment(project: ScanProject) {
  if (!project.projectCode) return
  clearEnrollment()
  enrollmentProject.value = {
    projectId: project.id,
    projectCode: project.projectCode,
    name: project.name,
    environment: project.environment || 'dev',
    owner: project.owner || '',
    visibility: project.visibility || 'PRIVATE',
    baseUrl: project.baseUrl || '',
    contextPath: project.contextPath || '',
  }
  enrollmentLanguage.value = project.sdkLanguage || 'java'
  enrollmentDialogMode.value = 'ai'
  enrollmentDialogVisible.value = true
}

function goRegisteredDetail() {
  const projectCode = enrollmentProject.value?.projectCode
  enrollmentDialogVisible.value = false
  if (projectCode) {
    router.push(`/registry/projects/${encodeURIComponent(projectCode)}`)
  }
}

async function regenerateEnrollment() {
  const project = enrollmentProject.value
  if (regenerating.value || !project?.projectId || !canCreateProject.value || enrollmentRegistered.value) return
  retryEnrollmentError.value = ''
  regenerating.value = true
  try {
    const { data } = await issueRegistryEnrollment({ projectCode: project.projectCode, projectId: project.projectId })
    if (!enrollmentDialogVisible.value || enrollmentProject.value !== project) return
    issuedEnrollment.value = data
    enrollmentTokenVisible.value = false
    ElMessage.success('已重新生成接入令牌')
  } catch (error) {
    if (enrollmentDialogVisible.value && enrollmentProject.value === project) {
      retryEnrollmentError.value = enrollmentFailure(error, '接入令牌生成失败，请重试。')
    }
  } finally {
    regenerating.value = false
  }
}

function enrollmentFailure(error: unknown, fallback: string) {
  if (!isAxiosError(error)) return fallback
  switch (error.response?.status) {
    case 400: return '请核对项目编码、地址和技术栈后重试。'
    case 403: return '当前账号没有签发接入令牌的权限。'
    case 409: return '项目名称或编码已使用，或项目状态已变化。请刷新项目列表，待接入项目可从列表继续接入。'
    default: return fallback
  }
}

const openapiFileInput = ref<HTMLInputElement | null>(null)

async function handleOpenApiFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    const document = await readOpenApiDocumentFile(file)
    scanForm.specFile = document.specFile
    scanForm.specContent = document.specContent
  } catch (error) {
    ElMessage.warning((error as Error).message)
  }
}

async function saveScanProject() {
  if (saving.value) return
  if (!scanForm.name.trim() || !scanForm.baseUrl.trim() || !scanForm.specContent) {
    ElMessage.warning('请填写项目名称、业务系统后端地址，并上传 OpenAPI 文档')
    return
  }
  const backgroundResult = resolveProjectBackgroundForCreate(scanForm.projectBackground)
  if (!backgroundResult.ok) {
    ElMessage.warning(backgroundResult.error)
    return
  }
  saving.value = true
  try {
    const { projectBackground: _rawBackground, ...restScanForm } = scanForm
    const payload: ScanProjectUpsertRequest = {
      ...restScanForm,
      ...(backgroundResult.value !== undefined ? { projectBackground: backgroundResult.value } : {}),
      projectKind: 'SCAN' as const,
      specFile: scanForm.specFile || null,
      specContent: scanForm.specContent,
      contextPath: scanForm.contextPath || '',
    }
    await createScanProject(payload)
    ElMessage.success('OpenAPI 项目已创建')
    accessDialogVisible.value = false
    await loadProjects()
  } catch (error) {
    ElMessage.error((error as Error).message || '保存失败')
  } finally {
    saving.value = false
  }
}

function clearFilters() {
  keyword.value = ''
  kindFilter.value = ''
  statusFilter.value = ''
  currentPage.value = 1
}

function resetFilters() {
  clearFilters()
  loadProjects()
}

function kindTagType(kind?: string) {
  if (kind === 'REGISTERED') return 'success'
  if (kind === 'HYBRID') return 'warning'
  return 'info'
}

function formatProjectStatusLabel(status?: string | null) {
  if (!status) return '-'
  const normalized = String(status).trim()
  const labels: Record<string, string> = {
    REGISTERED: '已注册',
    HYBRID: '混合接入',
    SCAN: '扫描接入',
    CREATED: '已创建',
    SCANNING: '扫描中',
    SCANNED: '已接入',
    FAILED: '异常',
    created: '已创建',
    scanning: '扫描中',
    scanned: '已接入',
    failed: '异常',
  }
  return labels[normalized] ?? labels[normalized.toUpperCase()] ?? formatScanStatusLabel(normalized)
}

function statusLabel(project: ScanProject) {
  if (project.sdkRegistrationStatus === 'PENDING') return '待接入'
  if (project.sdkRegistrationStatus === 'REGISTERED') return '已注册'
  if (project.registryStatusSummary) return formatProjectStatusLabel(project.registryStatusSummary)
  return formatProjectStatusLabel(project.status)
}

function apiCountOf(project: ScanProject) {
  return project.apiCount ?? project.toolCount ?? 0
}

function avatarClass(kind?: string) {
  if (kind === 'REGISTERED') return 'sdk'
  if (kind === 'HYBRID') return 'hybrid'
  return 'scan'
}

function projectInitial(value?: string | null) {
  return (value || 'P').trim().slice(0, 1).toUpperCase()
}

function projectDescription(project: ScanProject) {
  if (project.description) return project.description
  const env = project.environment ? `${project.environment} 环境` : '未标注环境'
  return `${env} · ${project.baseUrl || '未配置业务系统后端地址'}`
}

function sdkVersionLabel(project: ScanProject) {
  if (project.sdkRegistrationStatus === 'PENDING') return '-'
  return project.sdkVersion || (['REGISTERED', 'HYBRID'].includes(project.projectKind || '') ? 'Starter' : '-')
}

function formatDate(value?: string | null) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return date.toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

function goDetail(project: ScanProject) {
  if (project.sdkRegistrationStatus === 'PENDING') {
    continueEnrollment(project)
    return
  }
  if (project.projectCode) {
    router.push(`/registry/projects/${encodeURIComponent(project.projectCode)}`)
    return
  }
  router.push(projectCapabilityWorkspaceLocation(project))
}
</script>

<style scoped lang="scss">
.openapi-document-picker {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.openapi-document-input {
  display: none;
}

.registry-project-page {
  min-width: 0;
  background: transparent;
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 100%;
}

.project-card {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.toolbar {
  display: grid;
  grid-template-columns: minmax(200px, 1fr) repeat(2, minmax(136px, 170px)) auto;
  align-items: center;
  gap: var(--layout-control-gap);
}

.toolbar .search-input,
.toolbar .el-select {
  width: 100%;
  min-width: 0;
}

.toolbar :deep(.el-input__wrapper),
.toolbar :deep(.el-select__wrapper) {
  min-height: var(--control-height);
  padding-inline: 12px;
  border-radius: var(--radius-pill);
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: var(--layout-control-gap);
}

.toolbar-actions .el-button {
  min-height: var(--control-height);
  margin: 0;
  border-radius: var(--radius-pill);
}

.project-table-shell {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: transparent;
}

.project-table :deep(.el-table__empty-block) {
  display: none;
}

.project-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-width: 0;
}

.project-name-cell strong,
.project-name-cell span {
  display: block;
}

.project-continue-label {
  display: block;
  color: var(--brand-on-surface);
  font-size: 12px;
  line-height: 18px;
}

.project-name-cell strong {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
}

.project-name-cell span {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 18px;
}

.project-name-cell-btn {
  margin: 0;
  padding: 0;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;

  &:hover strong {
    color: var(--brand-on-surface);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 3px;
  }
}

.project-avatar {
  display: grid;
  place-items: center;
  flex: 0 0 32px;
  height: 32px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  color: var(--brand-on-surface);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
  font-size: 14px;
  font-weight: 600;
}

.muted,
.form-hint {
  color: var(--text-muted);
}

.form-hint {
  margin-top: 4px;
  font-size: 12px;
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;

  i {
    width: 6px;
    height: 6px;
    border-radius: var(--radius-pill);
    background: currentColor;
  }
}

.status-scanned,
.status-registered,
.status-created {
  color: var(--status-success);
}

.status-scanning {
  color: var(--brand-on-surface);
}

.status-pending {
  color: var(--status-warning);
}

.status-failed {
  color: var(--status-danger);
}

.owner-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.owner-cell span {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.owner-cell :deep(.el-avatar) {
  color: var(--text-muted);
  background: var(--surface-hover);
  font-size: 11px;
}

.empty-state {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  padding: 28px var(--layout-panel-padding) 36px;
}

.empty-main {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 28px;
}

.empty-illustration {
  flex: 0 0 160px;
  width: 160px;
}

.empty-illustration-img {
  display: block;
  width: 100%;
  height: 128px;
  object-fit: contain;
}

.empty-body {
  min-width: 0;
}

.empty-copy h3 {
  margin: 0 0 8px;
  color: var(--text-primary);
  font-size: 16px;
  font-weight: 600;
}

.empty-copy p {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.empty-actions {
  margin-top: 16px;
}

@media (max-width: 1200px) {
  .toolbar {
    grid-template-columns: repeat(2, minmax(0, 1fr)) auto;
  }

  .toolbar .search-input {
    grid-column: 1 / -1;
  }
}

@media (max-width: 760px) {
  .toolbar {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .toolbar-actions {
    grid-column: 1 / -1;
    justify-content: flex-end;
  }

  .empty-main {
    flex-direction: column;
    gap: 16px;
    text-align: center;
  }

  .empty-illustration {
    flex-basis: auto;
  }
}

.project-dialog-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
}

.project-dialog-header__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.project-dialog-header__action {
  font-size: 13px;
}

.project-dialog-header__sep {
  inline-size: 1px;
  block-size: 12px;
  background: var(--border-divider);
}

.project-dialog-subtitle {
  margin: 0 0 16px;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.access-dialog-tabs {
  margin-block-end: 0;
}

.project-access-form :deep(.el-form-item__label) {
  height: auto;
  margin-bottom: 6px;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.5;
}

.project-access-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.project-access-background-item {
  margin-bottom: 18px;
}

.project-access-form .liquid-glass-select {
  width: 100%;
}

.project-access-form :deep(.el-radio-group) {
  flex-wrap: wrap;
}

.enrollment-config-textarea :deep(.el-textarea__inner) {
  font-family: var(--font-family-mono, monospace);
  font-size: 12px;
  line-height: 1.6;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  color: var(--text-primary);
  background: var(--surface-glass-inset);
  box-shadow: 0 0 0 1px var(--border-glass-edge) inset;
}
</style>
