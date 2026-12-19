<template>
  <div class="registry-detail-page project-workbench-page workbench-page--list" :class="{ 'is-dark-detail': theme === 'dark' }">
    <PageHeader
      variant="entity"
      domain="project"
      presentation="plain"
      action-presentation="inline"
      :title="project?.name || projectCode"
    >
      <template #leading>
        <div class="app-page-header__entity-mark" aria-hidden="true">
          <el-icon><Box /></el-icon>
        </div>
      </template>
      <template #tags>
        <el-tag effect="plain">{{ project?.projectCode || projectCode }}</el-tag>
        <el-tag v-if="project?.environment" type="info" effect="plain">
          {{ project.environment }}
        </el-tag>
      </template>
      <template #meta>
        <HeaderMetaList :items="headerMetaItems" />
      </template>
      <template #actions>
        <div class="project-header-actions">
          <LiquidGlassButton
            v-if="project && businessPageUrl"
            class="business-system-entry"
            source="wallpaper"
            tag="a"
            :href="businessPageUrl"
            target="_blank"
            rel="noopener noreferrer"
            type="primary"
            :icon="TopRight"
          >
            打开业务系统
          </LiquidGlassButton>
          <el-tooltip
            v-else-if="project"
            :content="canWriteProject ? '先填写业务系统的前端页面地址，保存后即可跳转。' : '请联系项目管理员填写业务系统页面地址。'"
            placement="top"
          >
            <span class="business-system-entry-wrap">
              <LiquidGlassButton
                class="business-system-entry"
                source="wallpaper"
                :icon="Link"
                :disabled="!canWriteProject"
                @click="openEditDialog"
              >
                {{ canWriteProject ? '配置系统地址' : '系统地址未配置' }}
              </LiquidGlassButton>
            </span>
          </el-tooltip>
          <AiHandoffButton v-if="project?.projectCode" scenario="doctor-project" :context="{ projectCode: project.projectCode }" />
          <div class="project-header-actions__tools">
            <el-tooltip v-if="canWriteProject" content="AI Coding 接入" placement="top">
              <LiquidGlassButton
                source="wallpaper"
                circle
                :icon="Key"
                :disabled="!project?.id"
                aria-label="AI Coding 接入"
                @click="openAiCodingDialog"
              />
            </el-tooltip>
            <el-tooltip content="刷新" placement="top">
              <LiquidGlassButton
                source="wallpaper"
                circle
                :icon="Refresh"
                :loading="loading"
                aria-label="刷新"
                @click="refresh"
              />
            </el-tooltip>
            <el-tooltip v-if="canWriteProject" content="编辑项目" placement="top">
              <LiquidGlassButton
                source="wallpaper"
                circle
                :icon="EditPen"
                :disabled="!project?.id"
                aria-label="编辑项目"
                @click="openEditDialog"
              />
            </el-tooltip>
            <el-tooltip v-if="canWriteProject" content="删除项目" placement="top">
              <LiquidGlassButton
                source="wallpaper"
                circle
                type="danger"
                :icon="Delete"
                :disabled="!project?.id"
                :loading="deleteLoading"
                aria-label="删除项目"
                @click="handleDeleteProject"
              />
            </el-tooltip>
          </div>
        </div>
      </template>
    </PageHeader>

    <ProjectRouteMissingState
      v-if="projectMissing"
      :project-code="projectCode"
    />

    <ProjectWorkbenchLoadErrorState
      v-else-if="loadError"
      title="项目详情加载失败"
      :message="loadError"
      :loading="loading"
      @retry="refresh"
    />

    <template v-else>
      <LiquidGlassNotice
        v-if="projectSection === 'overview' && projectDetailLoadError"
        type="warning"
        :title="projectDetailLoadError"
      />

      <LiquidGlassNotice
        v-if="projectSection === 'overview' && pageCatalogLoadError"
        type="error"
        :title="pageCatalogLoadError"
      >
        <template #actions>
          <LiquidGlassButton size="small" :loading="loadingPageCatalog" @click="loadPageCatalog">
            重新加载页面目录
          </LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <ProjectCodeAgentNotice
        v-if="projectSection === 'overview' && isSdkBackedProject && project && project.projectCode === projectCode && projectCode"
        :project-id="project.id"
        :project-code="projectCode"
        :refresh-trigger="sdkReadinessRefresh"
        @open-detail="codeAgentDrawerVisible = true"
        @open-resource-grants="openResourceGrants"
      />
      <ProjectBackgroundCard
        v-if="projectSection === 'overview' && isCurrentRouteProject && project"
        :project-background="project.projectBackground"
        :can-write="canWriteProject"
        :detail-unavailable="isProjectBackgroundDetailUnavailable"
        :reset-key="`${project.id}:${project.projectCode || projectCode}`"
        @edit="openEditDialog"
      />
      <section v-if="projectSection === 'overview'" class="workbench-grid" aria-label="项目工作入口">
        <LiquidGlassCard
          v-for="group in workbenchGroups"
          :key="group.title"
          as="section"
          source="wallpaper"
          class="workbench-card"
        >
          <h2 class="section-title">{{ group.title }}</h2>

          <div class="task-list">
            <button
              v-for="item in group.items"
              :key="item.title"
              class="task-entry"
              type="button"
              :disabled="item.disabled"
              @click="item.action"
            >
              <span class="task-icon" :class="item.tone">
                <el-icon><component :is="item.icon" /></el-icon>
              </span>
              <span class="task-content">
                <span class="task-topline">
                  <strong>{{ item.title }}</strong>
                </span>
                <small>{{ item.desc }}</small>
              </span>
              <el-icon class="task-arrow"><ArrowRight /></el-icon>
            </button>
          </div>
        </LiquidGlassCard>
      </section>

      <section v-if="projectSection === 'overview'" class="instance-section" aria-label="实例心跳">
        <div class="section-head">
          <h2 class="section-title">
            实例心跳
            <span class="section-count">{{ instances.length }}</span>
          </h2>
          <div class="header-actions">
            <el-tooltip v-if="canWriteProject" :content="`清理离线（${offlineInstanceCount}）`" placement="top">
              <LiquidGlassButton
                source="wallpaper"
                circle
                :icon="Delete"
                :disabled="offlineInstanceCount === 0"
                :loading="purgingOffline"
                aria-label="清理离线实例"
                @click="purgeOfflineInstances"
              />
            </el-tooltip>
            <el-tooltip content="刷新实例" placement="top">
              <LiquidGlassButton source="wallpaper" circle :icon="Refresh" aria-label="刷新实例" @click="loadInstances" />
            </el-tooltip>
          </div>
        </div>

        <LiquidGlassNotice v-if="instancesLoadError" type="error" :title="instancesLoadError">
          <template #actions>
            <LiquidGlassButton size="small" :loading="loadingInstances" @click="loadInstances">
              重新加载实例
            </LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

        <LiquidGlassTable
          v-model:current-page="instancePage"
          v-model:page-size="instancePageSize"
          :total="instances.length"
          :show-pagination="instances.length >= 6"
          :page-sizes="[5, 10, 20, 50]"
          :loading="loadingInstances"
          pagination-label="实例分页"
          class="instance-table-shell"
        >
          <el-table :data="pagedInstances" row-key="id" class="instance-table" empty-text="还没有实例上报心跳">
            <el-table-column prop="instanceId" label="实例 ID" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="instance-id">{{ row.instanceId }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="120">
              <template #default="{ row }">
                <span class="status-pill" :class="{ offline: row.status !== 'ONLINE', disabled: row.status === 'DISABLED' }">
                  <i />
                  {{ formatInstanceStatusLabel(row.status) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column prop="host" label="主机" min-width="160">
              <template #default="{ row }">{{ row.host || '-' }}</template>
            </el-table-column>
            <el-table-column prop="port" label="端口" width="90">
              <template #default="{ row }">{{ row.port || '-' }}</template>
            </el-table-column>
            <el-table-column prop="appVersion" label="应用版本" width="110">
              <template #default="{ row }">{{ row.appVersion || '-' }}</template>
            </el-table-column>
            <el-table-column prop="sdkVersion" label="SDK 版本" width="110">
              <template #default="{ row }">{{ row.sdkVersion || '-' }}</template>
            </el-table-column>
            <el-table-column prop="lastHeartbeatAt" label="最近心跳" min-width="140">
              <template #default="{ row }">{{ formatRelativeTime(row.lastHeartbeatAt) }}</template>
            </el-table-column>
            <el-table-column v-if="canWriteProject" label="治理" width="110">
              <template #default="{ row }">
                <LiquidGlassButton
                  v-if="row.status === 'DISABLED'"
                  size="small"
                  @click="setInstanceStatus(row, 'OFFLINE')"
                >
                  解除禁用
                </LiquidGlassButton>
                <LiquidGlassButton
                  v-else
                  size="small"
                  type="danger"
                  plain
                  @click="setInstanceStatus(row, 'DISABLED')"
                >
                  禁用
                </LiquidGlassButton>
              </template>
            </el-table-column>
          </el-table>
        </LiquidGlassTable>
      </section>

      <ProjectBizIndexCard v-if="projectSection === 'overview'" :project-code="project?.projectCode || projectCode" />
    </template>

    <GlassDialog
      v-model="aiCodingDialogVisible"
      title="AI Coding 接入信息"
      description="让 Codex、Cursor、Trae、Claude Code 安全接入当前项目。"
      :status="aiCodingAccessEnabled ? '已启用' : '已关闭'"
      :status-tone="aiCodingAccessEnabled ? 'success' : 'neutral'"
      width="920px"
      class="ai-coding-dialog"
      destroy-on-close
      @open="aiCodingDialogTab = 'overview'"
    >
      <template #icon>
        <el-icon><Connection /></el-icon>
      </template>

      <section class="ai-coding-security-note glass-surface-control">
        <el-icon><Lock /></el-icon>
        <div>
          <strong>秘钥只用于本机 AI 编程工具</strong>
          <span>请通过请求头发送，勿提交到 Git、前端构建产物或聊天上下文。</span>
        </div>
      </section>

      <LiquidGlassTabs v-model="aiCodingDialogTab" class="ai-coding-dialog__tabs">
        <el-tab-pane name="overview">
          <template #label>
            <span class="ai-coding-tab-label">接入概览</span>
          </template>

          <LiquidGlassNotice
            v-if="aiCodingAccessLoadError"
            :title="aiCodingAccessLoadError"
            type="error"
            source="backdrop"
            class="ai-coding-load-alert"
          >
            <template #actions>
              <LiquidGlassButton size="small" :loading="credentialPolicyLoading" @click="reloadAiCodingSettings">
                重新加载
              </LiquidGlassButton>
            </template>
          </LiquidGlassNotice>

          <section
            class="ai-coding-access-card glass-surface-control"
            :class="{ 'is-enabled': aiCodingAccessEnabled }"
          >
            <div class="ai-coding-key-head">
              <GlassSectionHeader
                title="项目级统一秘钥"
                description="控制外部 AI 工具是否可免平台登录访问项目接口。"
              >
                <template #icon><el-icon><Lock /></el-icon></template>
              </GlassSectionHeader>
              <el-switch
                v-model="aiCodingAccessEnabled"
                active-text="启用"
                inactive-text="关闭"
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
              />
            </div>
            <div class="ai-coding-key-form">
              <el-input
                v-model="aiCodingAccessKey"
                :disabled="
                  credentialPolicyLoading
                    || Boolean(aiCodingAccessLoadError)
                    || !aiCodingAccessEnabled
                "
                show-password
                placeholder="保存时为空会自动生成；清空并关闭后 AI 工具无法连接"
              >
                <template #prefix>
                  <el-icon><Key /></el-icon>
                </template>
              </el-input>
              <el-tooltip content="复制秘钥" placement="top">
                <el-button
                  circle
                  :icon="DocumentCopy"
                  :disabled="
                    Boolean(aiCodingAccessLoadError)
                      || !aiCodingAccessEnabled
                      || !aiCodingAccessKey.trim()
                  "
                  aria-label="复制秘钥"
                  @click="copyText(aiCodingAccessKey, 'AI Coding 接入秘钥')"
                />
              </el-tooltip>
              <el-button
                :loading="aiCodingAccessSaving"
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
                type="primary"
                @click="saveAiCodingAccess"
              >
                保存
              </el-button>
              <el-button
                type="danger"
                plain
                :disabled="credentialPolicyLoading || Boolean(aiCodingAccessLoadError)"
                @click="clearAiCodingAccess"
              >
                清空并关闭
              </el-button>
            </div>
          </section>

          <section class="ai-coding-identity-section">
            <GlassSectionHeader
              title="项目身份"
              description="AI 工具识别当前 ReachAI 项目所需的基础信息。"
              :meta="`${aiCodingProjectInfoRows.length} 项`"
            >
              <template #icon><el-icon><Postcard /></el-icon></template>
            </GlassSectionHeader>

            <div class="ai-coding-identity-grid">
              <GlassInfoItem
                v-for="(row, index) in aiCodingProjectInfoRows"
                :key="row.label"
                class="ai-coding-identity-card"
                :class="{ 'is-wide': index === 0 }"
                :label="row.label"
                :value="row.displayValue"
                :muted="!row.copyValue"
              >
                <template #leading>
                  <el-icon><component :is="aiCodingInfoIcon(row.label)" /></el-icon>
                </template>
                <template #trailing>
                  <el-tooltip :content="row.copyValue ? `复制${row.label}` : `${row.label}暂无可复制内容`" placement="top">
                    <el-button
                      circle
                      :icon="DocumentCopy"
                      :disabled="!row.copyValue"
                      :aria-label="`复制${row.label}`"
                      @click="copyText(row.copyValue, row.label)"
                    />
                  </el-tooltip>
                </template>
              </GlassInfoItem>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="endpoints">
          <template #label>
            <span class="ai-coding-tab-label">
              完整接口
              <i>{{ aiCodingEndpointRows.length }}</i>
            </span>
          </template>

          <section class="ai-coding-endpoint-section">
            <GlassSectionHeader
              title="接口与请求头"
              description="用于 manifest 获取、SDK 接入、Agent 与 Workflow 编排接口。"
              :meta="`${aiCodingEndpointRows.length} 项`"
            >
              <template #icon><el-icon><Link /></el-icon></template>
            </GlassSectionHeader>

            <div class="ai-coding-endpoint-list">
              <GlassInfoItem
                v-for="(row, index) in aiCodingEndpointRows"
                :key="row.label"
                class="ai-coding-endpoint-row"
                :label="row.label"
                :value="row.displayValue"
                compact
              >
                <template #leading>{{ String(index + 1).padStart(2, '0') }}</template>
                <template #trailing>
                  <el-button
                    class="ai-coding-endpoint-copy"
                    :icon="DocumentCopy"
                    :disabled="!row.copyValue"
                    @click="copyText(row.copyValue, row.label)"
                  >
                    复制
                  </el-button>
                </template>
              </GlassInfoItem>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane name="credentials">
          <template #label>
            <span class="ai-coding-tab-label">任务凭据</span>
          </template>

          <section
            class="ai-coding-credential-policy glass-surface-control"
            v-loading="credentialPolicyLoading"
          >
            <GlassSectionHeader
              title="交接与任务 Token"
              description="控制新建 AI Coding 任务的交接窗口和回传凭据有效期。"
              :meta="
                credentialPolicyLoadError
                  ? '加载失败'
                  : credentialPolicyCustomized
                    ? '项目自定义'
                    : '平台默认'
              "
            >
              <template #icon><el-icon><Timer /></el-icon></template>
            </GlassSectionHeader>

            <LiquidGlassNotice
              v-if="credentialPolicyLoadError"
              :title="credentialPolicyLoadError"
              type="error"
              source="backdrop"
              class="ai-coding-load-alert"
            >
              <template #actions>
                <LiquidGlassButton size="small" :loading="credentialPolicyLoading" @click="reloadAiCodingSettings">
                  重新加载
                </LiquidGlassButton>
              </template>
            </LiquidGlassNotice>

            <div class="ai-coding-credential-grid">
              <label>
                <span>
                  <strong>领取码有效期</strong>
                  <small>领取码只能成功使用一次，超时后需要重新生成。</small>
                </span>
                <span class="ai-coding-duration-control">
                  <el-input-number
                    v-model="handoffActivationTtlHours"
                    :min="1"
                    :max="168"
                    :disabled="Boolean(credentialPolicyLoadError)"
                    controls-position="right"
                  />
                  <em>小时</em>
                </span>
              </label>

              <label>
                <span>
                  <strong>任务连接有效期</strong>
                  <small>AI 工具领取任务后，可在有效期内回传进度、问题和结果。</small>
                </span>
                <span class="ai-coding-duration-control">
                  <el-input-number
                    v-model="taskTokenTtlHours"
                    :min="1"
                    :max="720"
                    :disabled="Boolean(credentialPolicyLoadError)"
                    controls-position="right"
                  />
                  <em>小时</em>
                </span>
              </label>
            </div>

            <div class="ai-coding-credential-actions">
              <p>
                保存后只影响新生成的领取码或新建立的任务连接。连接到期后需要重新领取。
              </p>
              <el-button
                type="primary"
                :loading="credentialPolicySaving"
                :disabled="credentialPolicyLoading || Boolean(credentialPolicyLoadError)"
                @click="saveCredentialPolicy"
              >
                保存任务凭据设置
              </el-button>
            </div>
          </section>
        </el-tab-pane>
      </LiquidGlassTabs>

      <template #hint>
        <el-icon><WarningFilled /></el-icon>
        <span>复制全部会包含当前启用的接入秘钥</span>
      </template>
      <template #footer>
        <LiquidGlassButton @click="aiCodingDialogVisible = false">关闭</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :icon="DocumentCopy"
          :disabled="Boolean(aiCodingAccessLoadError)"
          @click="copyAiCodingBundle"
        >
          复制全部接入信息
        </LiquidGlassButton>
      </template>
    </GlassDialog>

    <GlassDialog
      v-model="editDialogVisible"
      title="编辑项目"
      eyebrow="项目配置"
      description="维护项目基础属性、接入方式与访问凭据。"
      class="edit-project-dialog"
      width="820px"
      destroy-on-close
    >
      <template #icon>
        <el-icon><EditPen /></el-icon>
      </template>
      <template #aside>
        <span class="edit-project-dialog__badge">
          {{ formatProjectKindLabel(editForm.projectKind || 'REGISTERED') }}
        </span>
      </template>

      <el-form class="edit-project-form" label-position="top">
        <section class="edit-project-section glass-surface-control">
          <GlassSectionHeader title="基础信息" description="用于识别项目与负责人。">
            <template #icon><el-icon><Postcard /></el-icon></template>
          </GlassSectionHeader>
          <el-form-item label="项目名称" required>
            <el-input v-model="editForm.name" placeholder="项目名称" />
          </el-form-item>
          <el-row class="edit-project-row" :gutter="14">
            <el-col :span="12">
              <el-form-item label="项目编码" :required="isEditingSdkProject">
                <el-input v-model="editForm.projectCode" :placeholder="isEditingSdkProject ? '如：customer-service' : '如 order-service'" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="负责人">
                <el-input v-model="editForm.owner" placeholder="负责人" />
              </el-form-item>
            </el-col>
          </el-row>
        </section>

        <section class="edit-project-section glass-surface-control">
          <GlassSectionHeader title="项目背景" description="介绍系统用途、常用术语和核心业务规则。">
            <template #icon><el-icon><Document /></el-icon></template>
          </GlassSectionHeader>
          <ProjectBackgroundField
            v-model="editForm.projectBackground"
            :disabled="editSaving || isProjectBackgroundDetailUnavailable"
            :show-label="false"
            :min-rows="5"
            :max-rows="12"
            :unloaded-hint="isProjectBackgroundDetailUnavailable ? '项目详情加载失败。已保留原背景，请重新加载后编辑。' : ''"
          />
          <ProjectBackgroundDraft
            v-if="editDialogVisible && project && canWriteProject && !isProjectBackgroundDetailUnavailable"
            :key="project.id"
            :project-id="project.id"
            :code="project.projectCode || ''"
            :name="project.name"
            :current="editForm.projectBackground"
            :pages="pageRegistry"
            :actions="pageActions"
            :disabled="editSaving"
            @apply="editForm.projectBackground = $event"
          />
        </section>

        <section class="edit-project-section glass-surface-control">
          <GlassSectionHeader title="接入配置" description="维护 SDK / 扫描接入地址与访问凭据。">
            <template #icon><el-icon><Connection /></el-icon></template>
          </GlassSectionHeader>
          <el-row class="edit-project-row" :gutter="14">
            <el-col :span="12">
              <el-form-item required>
                <template #label>
                  <span>业务系统后端地址</span>
                  <el-tooltip content="填写 ReachAI 服务端能够访问的后端地址。如果业务系统采用微服务架构，通常填写可访问的网关地址；单体应用填写后端服务地址。" placement="top">
                    <button type="button" class="address-help" aria-label="业务系统后端地址填写说明"><el-icon><QuestionFilled /></el-icon></button>
                  </el-tooltip>
                </template>
                <el-input v-model="editForm.baseUrl" placeholder="http://localhost:8080" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="可见性">
                <el-select v-model="editForm.visibility" style="width: 100%">
                  <el-option v-for="opt in visibilityOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </el-form-item>
            </el-col>
          </el-row>
          <el-form-item>
            <template #label>
              <span>业务系统页面地址</span>
              <el-tooltip content="填写用户在浏览器中打开业务系统的前端页面地址，例如系统首页。保存后可从项目详情直接跳转；不填写也不影响接入。" placement="top">
                <button type="button" class="address-help" aria-label="业务系统页面地址填写说明"><el-icon><QuestionFilled /></el-icon></button>
              </el-tooltip>
            </template>
            <el-input v-model="editForm.businessPageUrl" placeholder="例如 https://erp.example.com" maxlength="2048" />
          </el-form-item>
          <template v-if="isEditingSdkProject">
            <p v-if="project?.sdkRegistrationStatus === 'PENDING'">首次注册完成后可管理对接凭据。</p>
            <el-row v-else class="edit-project-row" :gutter="14">
              <el-col :span="12">
                <el-form-item label="App Key" :required="!project?.registryCredentialConfigured">
                  <el-input
                    v-model="editCredentialForm.appKey"
                    :placeholder="project?.registryCredentialConfigured ? '留空保持当前凭据；更换时须同时填写 Secret' : '请输入 App Key'"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="App Secret" :required="!project?.registryCredentialConfigured">
                  <el-input
                    v-model="editCredentialForm.appSecret"
                    show-password
                    :placeholder="project?.registryCredentialConfigured ? '留空保持当前凭据；填写后更新凭据' : '请输入 App Secret'"
                  />
                </el-form-item>
              </el-col>
            </el-row>
          </template>
          <template v-else>
            <el-form-item label="Context Path">
              <el-input v-model="editForm.contextPath" placeholder="/api" />
            </el-form-item>
            <el-form-item label="OpenAPI 文档" :required="editForm.projectKind !== 'REGISTERED' && !project?.openapiDocumentUploaded">
              <div class="openapi-document-picker">
                <input
                  ref="editOpenapiFileInput"
                  type="file"
                  class="openapi-document-input"
                  :accept="OPENAPI_DOCUMENT_ACCEPT"
                  aria-label="选择 OpenAPI 文档"
                  @change="handleEditOpenApiFile"
                />
                <LiquidGlassButton @click="editOpenapiFileInput?.click()">
                  {{ project?.openapiDocumentUploaded ? '更换文件' : '选择文件' }}
                </LiquidGlassButton>
                <span class="form-hint">
                  {{ editForm.specContent ? `待保存：${editForm.specFile}` : (project?.openapiDocumentUploaded ? `已上传：${project?.specFile || 'openapi.yaml'}` : '未上传，支持 .json / .yaml / .yml，最大 5MB') }}
                </span>
              </div>
              <div class="form-hint">更换文档并保存后，到「业务能力目录」点击「重新扫描文档」即可更新接口。</div>
            </el-form-item>
          </template>
        </section>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="editDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="editSaving" @click="saveEditProject">保存</LiquidGlassButton>
      </template>
    </GlassDialog>

    <AppDrawer
      v-model="codeAgentDrawerVisible"
      title="代码 Agent 接入状态"
      description="核对代码声明的 Agent 修订、模型授权、Workflow 线上版本及业务方法契约接纳状态。"
      size="680px"
      destroy-on-close
    >
      <SdkAgentReadinessPanel
        v-if="codeAgentDrawerVisible && isSdkBackedProject && project && project.projectCode === projectCode && projectCode"
        presentation="plain"
        :project-id="project.id"
        :project-code="projectCode"
        :show-resource-grants-action="true"
        :refresh-trigger="sdkReadinessRefresh"
        @open-resource-grants="openResourceGrants"
      />
    </AppDrawer>

    <ProjectResourceGrantsDrawer
      v-model="resourceGrantsDrawerVisible"
      :project-id="project?.id || null"
      :project-code="project?.projectCode || projectCode"
      :can-write="canWriteProject"
      :initial-model-alias="resourceGrantsInitialModelAlias"
      :initial-executor-alias="resourceGrantsInitialExecutorAlias"
      @saved="sdkReadinessRefresh++"
    />

  </div>
</template>

<script setup lang="ts">
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import GlassDialog from '@/components/common/GlassDialog.vue'
import GlassInfoItem from '@/components/common/GlassInfoItem.vue'
import GlassSectionHeader from '@/components/common/GlassSectionHeader.vue'
import { computed, onMounted, ref, watch } from 'vue'
import {
  ArrowRight,
  Box,
  Connection,
  Delete,
  Document,
  DocumentCopy,
  EditPen,
  Grid,
  Key,
  Link,
  Lock,
  Monitor,
  Postcard,
  QuestionFilled,
  Refresh,
  Tickets,
  Timer,
  TopRight,
  WarningFilled,
} from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import HeaderMetaList, { type HeaderMetaItem } from '@/components/common/HeaderMetaList.vue'
import { formatInstanceStatusLabel } from '@/utils/registryLabels'
import { formatRelativeTime } from '@/utils/relativeTime'
import { OPENAPI_DOCUMENT_ACCEPT } from '@/utils/openapiDocument'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassNotice,
  LiquidGlassTable,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import {
  formatProjectKindLabel,
  formatVisibilityLabel,
  VISIBILITY_SELECT_OPTIONS,
} from '@/utils/projectLabels'
import { useTheme } from '@/composables/useTheme'
import { useRegistryProjectAiCodingAccess } from '@/views/registry/composables/useRegistryProjectAiCodingAccess'
import { useRegistryProjectDetailActions } from '@/views/registry/composables/useRegistryProjectDetailActions'
import { useRegistryProjectDetailData } from '@/views/registry/composables/useRegistryProjectDetailData'
import { useRegistryProjectDetailNavigation } from '@/views/registry/composables/useRegistryProjectDetailNavigation'
import { useRegistryProjectDetailUiState } from '@/views/registry/composables/useRegistryProjectDetailUiState'
import { useRegistryProjectWorkbench } from '@/views/registry/composables/useRegistryProjectWorkbench'
import ProjectRouteMissingState from '@/views/registry/components/ProjectRouteMissingState.vue'
import ProjectCodeAgentNotice from '@/views/registry/components/ProjectCodeAgentNotice.vue'
import SdkAgentReadinessPanel from '@/views/registry/components/SdkAgentReadinessPanel.vue'
import ProjectResourceGrantsDrawer from '@/views/registry/components/ProjectResourceGrantsDrawer.vue'
import ProjectWorkbenchLoadErrorState from '@/views/registry/components/ProjectWorkbenchLoadErrorState.vue'
import ProjectBizIndexCard from '@/views/registry/components/ProjectBizIndexCard.vue'
import ProjectBackgroundDraft from '@/views/registry/components/ProjectBackgroundDraft.vue'
import ProjectBackgroundCard from '@/views/registry/components/ProjectBackgroundCard.vue'
import ProjectBackgroundField from '@/views/registry/components/ProjectBackgroundField.vue'
import { platformSessionUser } from '@/auth/platformSession'
import { normalizeBusinessPageUrl } from '@/utils/businessPageUrl'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'

const { theme } = useTheme()
// 管理人员等只读角色能查看项目，但看不到编辑、删除和 AI Coding 秘钥。
const canWriteProject = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  PLATFORM_PERMISSION_WRITE,
  'PROJECT',
  null,
  project.value?.projectCode || projectCode.value,
))

const visibilityOptions = VISIBILITY_SELECT_OPTIONS
const aiCodingDialogTab = ref<'overview' | 'endpoints' | 'credentials'>('overview')
const editOpenapiFileInput = ref<HTMLInputElement | null>(null)
const instancePage = ref(1)
const instancePageSize = ref(10)
const codeAgentDrawerVisible = ref(false)
const resourceGrantsDrawerVisible = ref(false)
const resourceGrantsInitialModelAlias = ref('')
const resourceGrantsInitialExecutorAlias = ref('')
const sdkReadinessRefresh = ref(0)

function openResourceGrants(payload?: { modelAlias?: string; executorAlias?: string }) {
  resourceGrantsInitialModelAlias.value = payload?.modelAlias || ''
  resourceGrantsInitialExecutorAlias.value = payload?.executorAlias || ''
  resourceGrantsDrawerVisible.value = true
}

let loadAiCodingAccessFn: (projectId: number) => Promise<void> = async () => {}

const {
  projectCode,
  project,
  instances,
  pageRegistry,
  pageActions,
  loading,
  loadingInstances,
  loadingPageCatalog,
  projectMissing,
  loadError,
  projectDetailLoadError,
  instancesLoadError,
  pageCatalogLoadError,
  offlineInstanceCount,
  isSdkBackedProject,
  refresh,
  loadInstances,
  loadPageCatalog,
} = useRegistryProjectDetailData({
  loadAiCodingAccess: (projectId) => loadAiCodingAccessFn(projectId),
})
const businessPageUrl = computed(() => normalizeBusinessPageUrl(project.value?.businessPageUrl))
const isCurrentRouteProject = computed(() => {
  const current = project.value
  if (!current?.id || !projectCode.value) return false
  return current.projectCode === projectCode.value || String(current.id) === projectCode.value
})
const isProjectBackgroundDetailUnavailable = computed(() =>
  Boolean(projectDetailLoadError.value) && project.value?.projectBackground === undefined,
)

const {
  editDialogVisible,
  editSaving,
  deleteLoading,
  purgingOffline,
  editAccessLockedToSdk,
  editForm,
  editCredentialForm,
  isEditingSdkProject,
} = useRegistryProjectDetailUiState()

const {
  aiCodingAccessSaving,
  aiCodingAccessEnabled,
  aiCodingAccessKey,
  aiCodingDialogVisible,
  credentialPolicyLoading,
  credentialPolicySaving,
  aiCodingAccessLoadError,
  credentialPolicyLoadError,
  handoffActivationTtlHours,
  taskTokenTtlHours,
  credentialPolicyCustomized,
  aiCodingInfoRows,
  saveAiCodingAccess,
  clearAiCodingAccess,
  saveCredentialPolicy,
  openAiCodingDialog,
  copyText,
  copyAiCodingBundle,
  loadAiCodingAccess,
} = useRegistryProjectAiCodingAccess({
  project,
  projectCode,
})

loadAiCodingAccessFn = loadAiCodingAccess

function reloadAiCodingSettings() {
  if (project.value?.id) {
    void loadAiCodingAccess(project.value.id)
  }
}

const pagedInstances = computed(() => {
  const start = (instancePage.value - 1) * instancePageSize.value
  return instances.value.slice(start, start + instancePageSize.value)
})

// 清理离线实例后当前页可能已不存在，回到最后一页。
watch(() => instances.value.length, (total) => {
  const lastPage = Math.max(1, Math.ceil(total / instancePageSize.value))
  if (instancePage.value > lastPage) instancePage.value = lastPage
})

const aiCodingProjectInfoRows = computed(() => aiCodingInfoRows.value.slice(0, 5))
const aiCodingEndpointRows = computed(() => aiCodingInfoRows.value.slice(6))

function aiCodingInfoIcon(label: string) {
  if (label === 'ReachAI 平台地址') return Monitor
  if (label === '项目 ID') return Tickets
  if (label === '项目编码') return Grid
  if (label === '项目名称') return Postcard
  if (label === 'App Key') return Key
  return Link
}

const {
  projectSection,
  goCapabilitySync,
  goCapability,
  goCapabilitySources,
  goWorkflowList,
  goPageActionGovernance,
  goPageAssistantWizard,
  goSdkAccessWizard,
  goCapabilityRetrofit,
} = useRegistryProjectDetailNavigation({
  project,
  projectCode,
})

const {
  purgeOfflineInstances,
  setInstanceStatus,
  openEditDialog,
  saveEditProject,
  handleEditOpenApiFile,
  handleDeleteProject,
} = useRegistryProjectDetailActions({
  project,
  projectCode,
  canWriteProject,
  offlineInstanceCount,
  refresh,
  loadInstances,
  editDialogVisible,
  editSaving,
  deleteLoading,
  purgingOffline,
  editAccessLockedToSdk,
  editForm,
  editCredentialForm,
  isEditingSdkProject,
})

const { workbenchGroups } = useRegistryProjectWorkbench({
  project,
  projectCode,
  isSdkBackedProject,
  goCapabilitySync,
  goCapability,
  goCapabilitySources,
  goWorkflowList,
  goPageActionGovernance,
  goPageAssistantWizard,
  goSdkAccessWizard,
  goCapabilityRetrofit,
  openResourceGrants: () => openResourceGrants(),
})

const headerMetaItems = computed<HeaderMetaItem[]>(() => {
  if (projectMissing.value) {
    return [{
      key: 'status',
      label: '状态',
      value: '项目不存在',
      tone: 'danger',
    }]
  }
  if (loadError.value) {
    return [{
      key: 'status',
      label: '状态',
      value: '数据不可用',
      tone: 'danger',
    }]
  }
  if (!project.value) {
    return [{
      key: 'status',
      label: '状态',
      value: loading.value ? '正在加载' : '尚未加载',
      tone: 'info',
    }]
  }
  return [
    {
      key: 'status',
      label: '状态',
      value: project.value.projectKind
        ? formatProjectKindLabel(project.value.projectKind)
        : '未标注',
      tone: project.value.projectKind ? 'success' : 'info',
    },
    {
      key: 'sdk',
      label: 'SDK',
      value: project.value.sdkVersion
        || (['REGISTERED', 'HYBRID'].includes(project.value.projectKind || '')
          ? 'Starter'
          : '-'),
    },
    {
      key: 'visibility',
      label: '可见性',
      value: project.value.visibility
        ? formatVisibilityLabel(project.value.visibility)
        : '未标注',
    },
    { key: 'owner', label: '负责人', value: project.value.owner || '-' },
  ]
})

watch(projectCode, () => {
  codeAgentDrawerVisible.value = false
  resourceGrantsDrawerVisible.value = false
})

onMounted(refresh)
</script>

<style scoped lang="scss">
@use './styles/RegistryProjectDetail.scss';

.openapi-document-picker {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.openapi-document-input {
  display: none;
}

.address-help {
  display: inline-flex;
  align-items: center;
  margin-left: 5px;
  padding: 2px;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  cursor: help;
}
.address-help:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
</style>

<style lang="scss">
@use './styles/RegistryProjectDetail.global.scss';
</style>
