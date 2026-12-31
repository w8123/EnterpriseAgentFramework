<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { Box, DocumentCopy, EditPen, Key, Link, Notebook, QuestionFilled } from '@element-plus/icons-vue'
import type { PageActionRegistryView, PageRegistryView } from '@/api/embedOps'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassTabs } from '@/components/common/liquid-glass'
import type { ScanProject, ScanProjectUpsertRequest } from '@/types/scanProject'
import { OPENAPI_DOCUMENT_ACCEPT } from '@/utils/openapiDocument'
import { formatProjectKindLabel, VISIBILITY_SELECT_OPTIONS } from '@/utils/projectLabels'
import type { ProjectEditSection } from '../composables/useRegistryProjectDetailActions'
import ProjectBackgroundDraft from './ProjectBackgroundDraft.vue'
import ProjectBackgroundField from './ProjectBackgroundField.vue'

const visible = defineModel<boolean>({ required: true })
const props = defineProps<{
  initialSection: ProjectEditSection
  project: ScanProject
  form: ScanProjectUpsertRequest
  credentials: { appKey: string; appSecret: string }
  sdk: boolean
  saving: boolean
  backgroundUnavailable: boolean
  pages: PageRegistryView[]
  actions: PageActionRegistryView[]
  upload: (event: Event) => Promise<void>
  save: () => Promise<ProjectEditSection | undefined>
}>()
const emit = defineEmits<{ copyCode: [code: string] }>()
const section = ref<ProjectEditSection>('basic')
const fileInput = ref<HTMLInputElement>()
const reading = ref(false)
const busy = computed(() => props.saving || reading.value)
const discard = ref(false)
const initial = shallowRef<ScanProjectUpsertRequest>()
const dirty = computed(() => {
  const saved = initial.value
  if (!saved) return false
  if (props.credentials.appKey || props.credentials.appSecret) return true
  return (Object.keys(props.form) as (keyof ScanProjectUpsertRequest)[]).some(key => saved[key] !== props.form[key])
})

watch(visible, open => {
  discard.value = false
  initial.value = open ? { ...props.form } : undefined
  if (open) section.value = props.initialSection
}, { immediate: true })

function beforeClose(done: () => void) {
  if (busy.value) return
  if (dirty.value) discard.value = true
  else done()
}

function close() {
  discard.value = false
  visible.value = false
}

async function saveChanges() {
  if (busy.value || !dirty.value || !visible.value) return
  const invalidSection = await props.save()
  if (invalidSection) section.value = invalidSection
}

async function selectDocument(event: Event) {
  if (busy.value || !visible.value) return
  reading.value = true
  try {
    await props.upload(event)
  } finally {
    reading.value = false
  }
}
</script>

<template>
  <AppDrawer
    v-model="visible"
    title="编辑项目"
    size="568px"
    destroy-on-close
    :before-close="beforeClose"
    :close-on-press-escape="!discard && !busy"
  >
    <template #header="{ titleId }">
      <div class="edit-heading">
        <el-icon class="edit-heading__icon glass-surface-control" :size="24"><EditPen /></el-icon>
        <div>
          <h2 :id="titleId">编辑项目</h2>
          <p>{{ project.name }}<template v-if="project.projectCode"> · {{ project.projectCode }}</template></p>
        </div>
      </div>
    </template>

    <el-form class="edit-form" label-position="top" :disabled="saving" @submit.prevent>
      <LiquidGlassTabs v-model="section" presentation="underline">
        <el-tab-pane name="basic" lazy>
          <template #label><el-icon><Box /></el-icon>基本信息</template>
          <div class="edit-pair">
            <el-form-item label="项目名称" required>
              <LiquidGlassInput v-model="form.name" placeholder="项目名称" />
            </el-form-item>
            <el-form-item label="负责人">
              <LiquidGlassInput v-model="form.owner" placeholder="负责人" />
            </el-form-item>
          </div>
          <el-form-item label="项目编码">
            <LiquidGlassInput :model-value="form.projectCode" readonly>
              <template v-if="form.projectCode" #suffix>
                <LiquidGlassButton
                  link
                  aria-label="复制项目编码"
                  :icon="DocumentCopy"
                  @click="emit('copyCode', form.projectCode || '')"
                />
              </template>
            </LiquidGlassInput>
            <small>创建后无法修改，删除后不能复用。</small>
          </el-form-item>
          <el-form-item label="可见性">
            <el-segmented v-model="form.visibility" :options="VISIBILITY_SELECT_OPTIONS" block aria-label="可见性" />
          </el-form-item>
          <div class="edit-summary glass-surface-control">
            <span>运行环境 <strong>{{ form.environment }}</strong></span>
            <span>接入方式 <strong>{{ form.projectKind ? formatProjectKindLabel(form.projectKind) : '未标注' }}</strong></span>
          </div>
        </el-tab-pane>

        <el-tab-pane name="connect" lazy>
          <template #label><el-icon><Link /></el-icon>系统连接</template>
          <el-form-item required>
            <template #label>
              业务系统后端地址
              <el-tooltip content="填写 ReachAI 服务端能够访问的后端地址。微服务架构通常填写网关地址，单体应用填写后端服务地址。" placement="top">
                <button type="button" class="address-help" aria-label="业务系统后端地址填写说明"><el-icon><QuestionFilled /></el-icon></button>
              </el-tooltip>
            </template>
            <LiquidGlassInput v-model="form.baseUrl" placeholder="http://localhost:8080" />
            <small>填写 ReachAI 服务端可访问的后端服务或网关地址。</small>
          </el-form-item>
          <el-form-item>
            <template #label>
              业务系统页面地址
              <el-tooltip content="填写用户在浏览器中打开业务系统的前端页面地址，例如系统首页。保存后可从项目详情直接跳转。" placement="top">
                <button type="button" class="address-help" aria-label="业务系统页面地址填写说明"><el-icon><QuestionFilled /></el-icon></button>
              </el-tooltip>
            </template>
            <LiquidGlassInput v-model="form.businessPageUrl" placeholder="例如 https://erp.example.com" maxlength="2048" />
            <small>用于「打开业务系统」。保存后，该地址的域名会加入嵌入式 AI 助手的来源白名单。其他域名可在 Agent 的「嵌入」面板补充。</small>
          </el-form-item>
          <template v-if="sdk">
            <h3 class="credential-title">
              <el-icon><Key /></el-icon>SDK 对接凭据
              <span v-if="project.sdkRegistrationStatus === 'PENDING'">待注册</span>
              <span v-else-if="project.registryCredentialConfigured" class="is-configured">已配置</span>
              <span v-else-if="project.registryCredentialConfigured === false">未配置</span>
            </h3>
            <p v-if="project.sdkRegistrationStatus === 'PENDING'">首次注册完成后可管理对接凭据。</p>
            <template v-else>
              <p v-if="project.registryCredentialConfigured">留空保留当前凭据。更换时请同时填写 App Key 和 App Secret。</p>
              <el-form-item label="App Key" :required="!project.registryCredentialConfigured">
                <LiquidGlassInput v-model="credentials.appKey" autocomplete="off" placeholder="请输入 App Key" />
              </el-form-item>
              <el-form-item label="App Secret" :required="!project.registryCredentialConfigured">
                <LiquidGlassInput v-model="credentials.appSecret" autocomplete="new-password" show-password placeholder="请输入 App Secret" />
              </el-form-item>
            </template>
          </template>
          <template v-else>
            <el-form-item label="Context Path">
              <LiquidGlassInput v-model="form.contextPath" placeholder="/api" />
            </el-form-item>
            <el-form-item label="OpenAPI 文档" :required="!project.openapiDocumentUploaded">
              <input ref="fileInput" type="file" hidden :accept="OPENAPI_DOCUMENT_ACCEPT" aria-label="选择 OpenAPI 文档" @change="selectDocument" />
              <LiquidGlassButton :loading="reading" @click="fileInput?.click()">
                {{ project.openapiDocumentUploaded ? '更换文件' : '选择文件' }}
              </LiquidGlassButton>
              <small v-if="form.specContent">待保存：{{ form.specFile }}</small>
              <small v-else-if="project.openapiDocumentUploaded">已上传：{{ project.specFile || 'openapi.yaml' }}</small>
              <small v-else>未上传，支持 .json / .yaml / .yml，最大 5MB</small>
              <small>更换文档并保存后，打开「业务资源管理 → 业务能力 → 更多 → 重新扫描文档」更新接口。</small>
            </el-form-item>
          </template>
        </el-tab-pane>

        <el-tab-pane name="background" lazy>
          <template #label><el-icon><Notebook /></el-icon>项目背景</template>
          <h3>智能体共享业务背景</h3>
          <p>说明系统用途、常用术语和业务规则，让本项目的智能体理解用户的问题。</p>
          <ProjectBackgroundDraft
            v-if="visible && !backgroundUnavailable"
            :key="project.id"
            :project-id="project.id"
            :code="project.projectCode || ''"
            :name="project.name"
            :current="form.projectBackground"
            :pages="pages"
            :actions="actions"
            :disabled="saving"
            @apply="form.projectBackground = $event"
          />
          <ProjectBackgroundField
            v-model="form.projectBackground"
            :disabled="saving || backgroundUnavailable"
            :show-label="false"
            :min-rows="10"
            :max-rows="16"
            :unloaded-hint="backgroundUnavailable ? '项目详情加载失败。已保留原背景，请重新加载后编辑。' : ''"
          />
        </el-tab-pane>
      </LiquidGlassTabs>
    </el-form>

    <template #footer>
      <span class="edit-status" role="status">{{ dirty ? '有未保存的更改' : '' }}</span>
      <LiquidGlassButton :disabled="busy" @click="beforeClose(close)">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="saving" :disabled="!dirty || busy" @click="saveChanges">保存更改</LiquidGlassButton>
    </template>
  </AppDrawer>
  <AppDialog v-model="discard" title="放弃未保存的更改？" width="400px">
    关闭后，刚才对项目的修改将丢失。
    <template #footer>
      <LiquidGlassButton @click="discard = false">继续编辑</LiquidGlassButton>
      <LiquidGlassButton type="danger" @click="close">放弃更改</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.edit-heading {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
  overflow-wrap: anywhere;
  h2 { margin: 0; color: var(--text-primary); font-size: 20px; }
  p { margin: 4px 0 0; font-size: 12px; color: var(--text-secondary); }
  .edit-heading__icon {
    width: 48px;
    height: 48px;
    flex: none;
    color: var(--brand-on-surface);
    border-radius: var(--radius-lg);
  }
}
.edit-form {
  margin-top: calc(-1 * var(--app-overlay-padding));
  :deep(.el-tabs__item) { gap: 7px; }
  :deep(.el-tabs__content) { padding-block: var(--app-overlay-padding); }
  :deep(.liquid-glass-input) { width: 100%; }
  :deep(.el-segmented) {
    width: 100%;
    --el-segmented-item-selected-color: var(--brand-on-surface);
    --el-segmented-item-selected-bg-color: var(--surface-solid-control);
    --el-segmented-bg-color: var(--surface-glass-navigation);
  }
  h3 { margin: 0 0 8px; font-size: 16px; color: var(--text-primary); }
  p, small { display: block; font-size: 12px; color: var(--text-secondary); line-height: 1.7; }
  p { margin: 0 0 18px; }
  small { width: 100%; margin-top: 6px; overflow-wrap: anywhere; }
}
.edit-pair {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(190px, 100%), 1fr));
  gap: 0 16px;
}
.credential-title {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-top: 20px;
  border-top: 1px solid var(--border-divider);
  span { margin-left: auto; font-size: 12px; color: var(--text-secondary); }
  .is-configured { color: var(--status-success); }
}
.edit-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 28px;
  padding: 16px;
  border-radius: var(--radius-md);
  font-size: 13px;
  overflow-wrap: anywhere;
  strong { margin-left: 8px; color: var(--text-primary); }
}
.address-help {
  display: inline-flex;
  align-self: center;
  padding: 4px;
  border: 0;
  background: transparent;
  color: var(--text-secondary);
  cursor: help;
}
.edit-status { margin-right: auto; align-self: center; font-size: 12px; color: var(--text-secondary); }
@media (max-width: 420px) {
  .edit-form :deep(.el-tabs__nav) { gap: 12px; }
  .edit-form :deep(.el-tabs__item) { gap: 4px; }
  .edit-heading .edit-heading__icon { display: none; }
}
</style>
