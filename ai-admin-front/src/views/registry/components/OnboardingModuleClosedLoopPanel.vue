<template>
  <section v-if="staleBatch" ref="workScope" role="status" class="onboarding-loop" tabindex="-1">
    <LiquidGlassCard source="backdrop">
      当前接入批次已变化，这条提醒不能用于处理新批次。
      <LiquidGlassButton link @click="router.replace({ query: { ...router.currentRoute.value.query, workBatch: undefined } })">查看当前批次</LiquidGlassButton>
    </LiquidGlassCard>
  </section>
  <section
    v-else-if="showPanel && checkpoint"
    ref="workScope"
    tabindex="-1"
    class="onboarding-loop"
    aria-label="全业务模块接入进度与选择"
  >
    <section class="ai-task-overview ai-task-overview--no-actions phase-overview">
      <div class="ai-task-overview__content">
        <span class="ai-task-overview__eyebrow" :data-state="phaseTone" data-testid="tool-status-pill">
          <i class="ai-task-overview__dot" aria-hidden="true" />
          {{ phaseLabel }}
        </span>
        <h2>{{ phaseTitle }}</h2>
        <p role="status">{{ phaseDescription }}</p>
        <div v-if="showOpenReview || isOpenedSummaryMode" class="phase-actions">
          <template v-if="showOpenReview">
            <LiquidGlassButton
              v-if="canWrite" type="primary" source="backdrop" data-testid="open-publish-review"
              :disabled="!canReview || loading" :loading="pendingRead === 'review'" aria-haspopup="dialog" @click="loadCheckpoint('review')"
            >核对并发布 <el-icon class="el-icon--right"><Position /></el-icon></LiquidGlassButton>
            <LiquidGlassButton
              v-else source="backdrop" data-testid="view-publish-rules" :loading="pendingRead === 'review'"
              :disabled="loading" aria-haspopup="dialog" @click="loadCheckpoint('review')"
            >查看发布规则</LiquidGlassButton>
          </template>
          <template v-else>
            <LiquidGlassButton source="backdrop" type="primary" :icon="CircleCheck" :loading="pendingRead === 'checks'" @click="selectPublicationTab('checks')">员工验收</LiquidGlassButton>
            <LiquidGlassButton source="backdrop" :icon="Document" @click="publicationTab = 'record'">发布详情</LiquidGlassButton>
          </template>
          <LiquidGlassButton v-if="coverageAction" link aria-haspopup="dialog" data-testid="open-coverage-issues"
            @click="coverageDialogVisible = true">{{ coverageAction }}</LiquidGlassButton>
          <LiquidGlassButton v-else-if="showOpenReview && !checkpoint.reportSummary && coverage?.ready !== true" link :loading="loading" @click="loadCheckpoint('recheck')">重新检查</LiquidGlassButton>
          <LiquidGlassButton v-if="pendingPublication && canWrite" link data-testid="review-increment"
            @click="reviewIncrement = !reviewIncrement">{{ reviewIncrement ? '返回摘要' : '核对增量开放' }}</LiquidGlassButton>
        </div>
        <div v-else-if="canWrite && effectiveStage === 'NOT_STARTED' && checkpoint.startPrompt" class="phase-actions">
          <LiquidGlassButton source="backdrop" type="primary" @click="copyPrompt(checkpoint.startPrompt, '已复制接入提示词')">复制提示词</LiquidGlassButton>
        </div>
        <div v-else class="phase-progress">
          <div class="onboarding-meter">
            <div class="onboarding-meter__meta">
              <span>{{ progressCaption }}</span>
              <strong>{{ progressPercent }}%</strong>
            </div>
            <div
              class="onboarding-meter__track"
              role="progressbar" aria-label="接入进度"
              :aria-valuenow="progressPercent"
              aria-valuemin="0"
              aria-valuemax="100"
            >
              <i
                class="onboarding-meter__fill"
                :data-tone="toolStatusBadge.tone"
                :style="{ width: `${progressPercent}%` }"
              />
            </div>
          </div>
        </div>
      </div>
      <SdkBusinessConnectionIllustration
        class="ai-task-overview__illustration"
        :state="connectionState ?? (projectOnline ? 'connected' : 'disconnected')"
        :status-label="heartbeatLabel || (projectOnline ? '业务服务在线' : '业务服务离线')"
      />
    </section>

    <DisplayCoverage v-if="checkpoint.batchId && checkpoint.project.projectCode === projectCode && !refreshFailed"
      :project-id="checkpoint.project.projectId" :project-code="projectCode" :batch="checkpoint.batchId"
      :revision="checkpoint.revision" :modules="checkpoint.modules.filter(m => m.selected).map(m => ({ moduleKey: m.formalModuleKey || m.moduleKey, name: m.moduleName }))" />
    <div v-if="refreshFailed" class="onboarding-banner" data-tone="warning" role="alert">
      进度刷新失败，当前显示上次读取的结果。请刷新后再发布。
      <LiquidGlassButton link :loading="loading" @click="loadCheckpoint('refresh')">重试</LiquidGlassButton>
    </div>
    <div v-if="!showOpenReview && !isOpenedSummaryMode && (checkpoint.disconnected || (isIncrementalRetrofitting && checkpoint.resumePrompt))"
      class="onboarding-banner" data-tone="warning" role="status">
      <strong>{{ checkpoint.disconnected ? '改造进度已保存，复制提示词到新对话继续。' : '增量范围已确认，请在 AI 编程工具中继续本批改造。' }}</strong>
      <div class="onboarding-banner__actions">
        <template v-if="checkpoint?.disconnected">
          <LiquidGlassButton
            size="small"
            type="primary"
            data-testid="copy-resume-prompt-btn"
            @click="copyPrompt(checkpoint.resumePrompt, '已复制接续提示词，可直接粘贴到新对话继续')"
          >
            复制接续提示词
          </LiquidGlassButton>
          <LiquidGlassButton
            size="small"
            link
            aria-haspopup="dialog"
            data-testid="open-resume-dialog-btn"
            @click="resumeDialogVisible = true"
          >
            查看断点上下文
          </LiquidGlassButton>
        </template>
        <LiquidGlassButton
          v-else-if="isIncrementalRetrofitting && checkpoint?.resumePrompt"
          size="small"
          type="primary"
          data-testid="copy-incremental-prompt-btn"
          @click="copyPrompt(checkpoint.resumePrompt, '已复制增量接入提示词，可直接粘贴给 AI 编码工具执行本批模块')"
        >
          复制增量接入提示词
        </LiquidGlassButton>
      </div>
    </div>

    <LiquidGlassCard v-if="!isOpenedSummaryMode && ((!showOpenReview && !isSelectingStage) || pendingRisks.length)" class="onboarding-progress-card" source="backdrop">
      <div
        v-for="risk in pendingRisks"
        :key="risk.itemKey"
        class="module-risk-box"
        :data-testid="`risk-item-${risk.itemKey}`"
        @click.stop
      >
        <div class="module-risk-box__copy">
          <strong>请确认「{{ risk.title }}」的处理方式</strong>
          <p>{{ risk.reason }}{{ canWrite ? '' : ' 请联系项目管理员确认。' }}</p>
        </div>
        <div v-if="canWrite" class="module-risk-box__btns">
          <LiquidGlassButton
            size="small"
            :loading="resolvingRiskKey === risk.itemKey"
            :disabled="Boolean(resolvingRiskKey) && resolvingRiskKey !== risk.itemKey"
            :data-testid="`skip-risk-${risk.itemKey}`"
            @click="handleResolveRisk(risk.itemKey, 'SKIP')"
          >
            跳过该接口
          </LiquidGlassButton>
          <LiquidGlassButton
            size="small"
            type="primary"
            :loading="resolvingRiskKey === risk.itemKey"
            :disabled="Boolean(resolvingRiskKey) && resolvingRiskKey !== risk.itemKey"
            :data-testid="`keep-risk-${risk.itemKey}`"
            @click="handleResolveRisk(risk.itemKey, 'KEEP_WITH_APPROVAL')"
          >
            保留（需审批）
          </LiquidGlassButton>
        </div>
      </div>

      <div v-if="!isSelectingStage && !showOpenReview" class="phase-columns">
        <div class="phase-column">
          <header class="onboarding-section-head">
            <h3>模块进度</h3>
            <LiquidGlassButton v-if="coverageAction" link size="small" aria-haspopup="dialog"
              data-testid="open-coverage-issues" @click="coverageDialogVisible = true">
              {{ coverageAction }} <el-icon><ArrowRight /></el-icon>
            </LiquidGlassButton>
          </header>
          <div v-if="progressRows.length" class="progress-modules">
            <button
              v-for="row in progressRows" :key="row.mod.moduleKey" class="progress-module"
              type="button" :data-tone="row.badge.tone" @click="openModuleDetail(row.mod)"
            >
              <el-icon class="progress-icon"><component :is="row.icon" /></el-icon>
              <strong>{{ row.mod.moduleName }}</strong>
              <span class="progress-track"><i :style="{ width: row.width }" /></span>
              <span>{{ row.total ? row.done + ' / ' + row.total : '—' }}</span>
              <ModuleBadge :badge="row.badge" />
            </button>
          </div>
          <div v-else-if="effectiveStage === 'CONNECTING' && !checkpoint.disconnected" class="onboarding-analyzing" data-testid="modules-analyzing">
            <p class="onboarding-analyzing__hint"><i class="onboarding-pulse-dot" />正在分析系统代码，识别业务页面与后端接口…</p>
            <div v-for="n in 3" :key="n" aria-hidden="true" class="skeleton-bar skeleton-bar--title" />
          </div>
          <p v-else class="onboarding-muted-note">{{ toolDisplayName }} 暂未汇报业务模块。</p>
        </div>
        <div class="phase-column">
          <header class="onboarding-section-head">
            <h3>最近动态</h3>
            <LiquidGlassButton v-if="allWorkLogs.length" size="small" link data-testid="open-work-logs-btn" @click="logsDialogVisible = true">
              全部记录 <el-icon><ArrowRight /></el-icon>
            </LiquidGlassButton>
          </header>
          <ol v-if="recentLogs.length" class="phase-events">
            <li v-for="(log, index) in recentLogs.slice(0, 5)" :key="log.eventId || index">
              <el-icon class="progress-icon"><Clock /></el-icon>
              <span>{{ log.message }}</span>
              <time>{{ formatShortTime(log.time) }}</time>
            </li>
          </ol>
          <p v-else class="onboarding-muted-note">等待 {{ toolDisplayName }} 回传工作记录。</p>
        </div>
      </div>
    </LiquidGlassCard>

    <LiquidGlassCard
      v-if="isSelectingStage"
      class="onboarding-modules-card"
      source="backdrop"
      aria-label="业务模块"
    >
      <header class="onboarding-section-head onboarding-section-head--modules">
        <div>
          <h3>业务模块</h3>
          <p class="onboarding-section-sub">{{ moduleHeaderSubtitle }}</p>
        </div>
        <div class="onboarding-section-head__tools">
          <LiquidGlassButton
            v-if="excludedItems.length || coverage?.excluded"
            size="small"
            link
            aria-haspopup="dialog"
            data-testid="open-excluded-btn"
            @click="excludedDialogVisible = true"
          >
            {{ coverage?.excluded ? '查看排除记录' : `已跳过 ${excludedItems.length} 项底层/敏感接口` }}
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="isLargeProjectScale && recommendedModuleKeys.length > 0 && canWrite"
            size="small"
            link
            data-testid="apply-recommended-pilot-btn"
            @click="applyRecommendedPilotSelection"
          >
            恢复推荐首批 ({{ recommendedModuleKeys.length }})
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="modules.length > 0 && canWrite"
            size="small"
            link
            data-testid="toggle-select-all-btn"
            @click="toggleSelectAll"
          >
            {{ isAllSelected ? '取消全选' : '全选模块' }}
          </LiquidGlassButton>
        </div>
      </header>

      <p v-if="!modules.length" class="onboarding-muted-note">正在等待候选模块。</p>
      <template v-else>
        <div
          v-if="scopeGuidance"
          class="onboarding-scale-bar"
          data-testid="scope-guidance-bar"
        >
          <span class="onboarding-scale-bar__pill" :data-scale="scopeGuidance.projectScale">
            {{ isLargeProjectScale ? '大项目 · 分批试点' : '小项目 · 全量推荐' }}
          </span>
          <p>{{ scopeGuidance.summary }}</p>
        </div>
        <div class="onboarding-module-grid" role="list" aria-label="候选与已接入业务模块">
          <OnboardingModuleTile v-for="mod in modules" :key="mod.moduleKey" :mod="mod"
            :unconnected="isModuleUnonboarded(mod)" @detail="openModuleDetail(mod)"
            :selectable="Boolean(canWrite)" :selected="isModuleSelected(mod.moduleKey)"
            :risk="modulePendingRisks(mod.moduleKey).length > 0" :recommended="Boolean(isLargeProjectScale && mod.recommended)"
            :badge="moduleBadge(mod)" @toggle="onModuleCardClick(mod.moduleKey)"
          />
        </div>

        <footer class="onboarding-action-bar">
          <div class="onboarding-action-bar__summary">
            已选 <strong>{{ draftSelectedKeys.length }}</strong> 个业务模块（共 {{ draftScope.pages.size }} 张页面、{{ draftScope.methods.size }} 个接口）
          </div>
          <LiquidGlassButton
            type="primary"
            :disabled="!canWrite || draftSelectedKeys.length === 0"
            :loading="submittingSelection"
            data-testid="confirm-module-selection-btn"
            @click="handleConfirmModuleSelection"
          >
            确认接入所选模块
          </LiquidGlassButton>
        </footer>
      </template>
    </LiquidGlassCard>

    <template v-if="isOpenedSummaryMode">
      <HeaderModeSwitch
        :model-value="publicationTab" @update:model-value="selectPublicationTab"
        class="publication-tabs"
        :options="publicationOptions"
        aria-label="发布管理"
      />
      <OnboardingEmployeeChecks
        v-if="publicationTab === 'checks'" ref="checks"
        :checkpoint="checkpoint" :online="projectOnline" :can-write="canWrite"
        @mcp="goToMcpHub" @capabilities="goToCapabilities"
      />
      <LiquidGlassCard v-if="publicationTab === 'record'" class="onboarding-modules-card" source="backdrop">
        <header class="onboarding-section-head">
          <h3>本批发布记录</h3>
          <LiquidGlassButton link size="small" @click="goToRetrofitRecords">改造记录 <el-icon><ArrowRight /></el-icon></LiquidGlassButton>
        </header>
        <dl class="onboarding-context-dl">
          <dt>发布范围</dt><dd>{{ openedModules.map(m => m.moduleName).join('、') || '暂无模块记录' }}</dd>
          <dt>确认人</dt><dd>{{ checkpoint.openedBy || '未记录' }}</dd>
          <dt>确认时间</dt><dd>{{ checkpoint.openedAt || '未记录' }}</dd>
          <dt>员工 MCP</dt><dd>{{ checkpoint.employeeMcp?.publicationName || '未记录发布名称' }}</dd>
          <dt>员工访问</dt><dd>{{ accessLabel }}</dd>
          <dt>写入审批</dt><dd>{{ approvalLabel }}</dd>
        </dl>
        <p class="onboarding-muted-note">
          以上为本批确认时的记录。当前授权与发布版本请到
          <LiquidGlassButton link type="primary" @click="goToMcpHub">员工 MCP 开放</LiquidGlassButton>
          中核对。
        </p>
      </LiquidGlassCard>
    </template>
    <div v-if="showOpenReview || (isOpenedSummaryMode && publicationTab === 'report')" class="phase-report">
      <OnboardingCapabilityReport v-if="report" :modules="report.modules" @resources="goToBusinessResources()" />
          <p v-else role="alert">尚未取得本批报告，请重新加载。
            <LiquidGlassButton link :loading="loading" @click="loadCheckpoint('refresh')">重新加载报告</LiquidGlassButton>
          </p>
    </div>

    <OnboardingPublishReview
      v-if="showOpenReview && publishVisible" :checkpoint="checkpoint"
      :can-write="canPublish" :submitting="submittingOpen" @close="publishVisible = false" @publish="handleConfirmAndOpen"
    />

    <LiquidGlassCard v-if="!isOpenedSummaryMode" source="backdrop" class="phase-tools">
      <div class="onboarding-action-bar__links">
        <div v-if="canWrite && checkpoint?.hasCheckpoint && checkpoint.myBatch != null && effectiveStage !== 'OPENED'" class="onboarding-action-bar__links">
          <span class="onboarding-muted-note">{{ checkpoint.myBatch ? '本批进展会发到你的「消息与待办」' : '你可以接手本批接入的进度与待办提醒' }}</span>
          <LiquidGlassButton v-if="!checkpoint.myBatch" size="small" link :loading="adopting" @click="takeOver">接手提醒</LiquidGlassButton>
        </div>
        <LiquidGlassButton v-if="!showOpenReview" link size="small" :icon="Files" data-testid="go-business-resources" @click="goToBusinessResources()">前往查看业务资源</LiquidGlassButton>
        <LiquidGlassButton v-if="allWorkLogs.length && (isSelectingStage || showOpenReview)" link size="small" data-testid="open-work-logs-btn" @click="logsDialogVisible = true">工作记录 ({{ allWorkLogs.length }})</LiquidGlassButton>
        <LiquidGlassButton v-if="!isSelectingStage && !showOpenReview && (excludedItems.length || coverage?.excluded)" link
          size="small" aria-haspopup="dialog" data-testid="open-excluded-btn" @click="excludedDialogVisible = true">
          {{ coverage?.excluded ? '查看排除记录' : `已跳过 ${excludedItems.length} 项` }}
        </LiquidGlassButton>
        <OnboardingPageReads v-if="showOpenReview && canWrite" :project-code="projectCode" :modules="modules" />
        <LiquidGlassButton size="small" link :icon="Refresh" :loading="loading" aria-label="刷新接入进度" @click="loadCheckpoint('refresh')">刷新</LiquidGlassButton>
      </div>
      <details v-if="queueItems.length && !showOpenReview" class="queue-details">
        <summary>任务清单 · {{ queueItems.length }} 项 <span v-if="lastHeartbeatDisplay"> · 最近心跳 {{ lastHeartbeatDisplay }}</span></summary>
        <ul class="onboarding-queue" role="list" aria-label="接入任务清单">
          <li
            v-for="(q, idx) in queueItems"
            :key="`${q.title}-${idx}`"
            class="onboarding-queue__item"
            :data-status="q.status"
          >
            <span class="onboarding-queue__icon" aria-hidden="true">
              <template v-if="q.status === 'DONE'">✓</template>
              <template v-else-if="q.status === 'DOING'">●</template>
              <template v-else-if="q.status === 'WARN' || q.status === 'WAIT'">!</template>
              <template v-else>○</template>
            </span>
            <span class="onboarding-queue__title">{{ q.title }}</span>
            <small v-if="q.meta" class="onboarding-queue__meta">{{ q.meta }}</small>
          </li>
        </ul>
      </details>
    </LiquidGlassCard>

    <LiquidGlassCard
      v-if="isOpenedSummaryMode"
      class="onboarding-opened-card"
      source="backdrop"
      data-testid="opened-summary-bar"
    >
      <div class="onboarding-action-bar onboarding-action-bar--opened">
        <div class="onboarding-action-bar__summary">
          <span class="onboarding-opened-tag">✓ 已确认开放</span>
          <span>
            已开放 <strong>{{ openedModulesCount }}</strong>
            <template v-if="modules.length > openedModulesCount"> / {{ modules.length }}</template>
            个业务模块<template v-if="report"> · {{ report.total }} 项业务方法</template>
            <template v-if="checkpoint?.openedBy"> · 确认人 {{ checkpoint.openedBy }}</template>
            <template v-if="openedModulesCount"> · 已关联正式模块 {{ alignedModuleCount }}/{{ openedModulesCount }}</template>
          </span>
        </div>
        <div class="onboarding-action-bar__links">
          <LiquidGlassButton
            v-if="modules.length > 0"
            size="small"
            link
            data-testid="toggle-opened-modules-btn"
            :aria-expanded="openedModulesExpanded || incrementalExpanding"
            @click="toggleOpenedModules"
          >
            {{ openedModulesExpanded || incrementalExpanding ? '收起模块' : '查看模块' }}
            <span
              v-if="!(openedModulesExpanded || incrementalExpanding) && remainingModules.length > 0"
              class="onboarding-remaining-pill"
              data-testid="remaining-modules-pill"
            >
              {{ remainingModules.length }} 个未接入
            </span>
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="allWorkLogs.length > 0"
            size="small"
            link
            aria-haspopup="dialog"
            data-testid="open-work-logs-btn"
            @click="logsDialogVisible = true"
          >
            工作记录 ({{ allWorkLogs.length }})
          </LiquidGlassButton>
          <LiquidGlassButton v-if="publicationTab !== 'report'" link size="small" :icon="Files" data-testid="go-business-resources" @click="goToBusinessResources()">前往查看业务资源</LiquidGlassButton>
            <LiquidGlassButton size="small" link :icon="Refresh" :loading="loading" aria-label="刷新接入进度" @click="loadCheckpoint('refresh')">刷新</LiquidGlassButton>
        </div>
      </div>
      <section class="queue-details" aria-label="开放后授权">
        <strong>页面助手需单独授权</strong>
        <ol class="onboarding-muted-note">
          <li>在「查看业务能力 → 配置开放」开启「开启能力开放」并勾选「本系统 AI 助手」，确认变更并生效。</li>
          <li>按需审核页面操作，再到 Agent 能力管理按当前目录重新选择并发布。</li>
        </ol>
        <div class="onboarding-action-bar__links">
          <OnboardingPageReads v-if="canWrite" :project-code="projectCode" :modules="modules" />
          <LiquidGlassButton size="small" data-testid="go-capabilities-btn" @click="goToCapabilities">查看业务能力</LiquidGlassButton>
          <LiquidGlassButton
            size="small"
            data-testid="go-retrofit-records-btn"
            @click="goToRetrofitRecords"
          >AI 改造记录</LiquidGlassButton>
          <LiquidGlassButton size="small" @click="goToMcpHub">员工 MCP 开放</LiquidGlassButton>
        </div>
      </section>

      <div v-if="(openedModulesExpanded || incrementalExpanding) && modules.length > 0" class="onboarding-opened-card__body">
        <div
          v-if="remainingModules.length > 0 && canWrite"
          class="onboarding-opened-card__meta"
        >
          <div class="onboarding-opened-card__meta-left">
            <span v-if="remainingModules.length > 0 && !incrementalExpanding" class="onboarding-opened-card__hint">
              另有 {{ remainingModules.length }} 个业务模块仅完成扫描建档，可按需批量接入（同步前端页面与后端能力）
            </span>
          </div>
          <LiquidGlassButton
            v-if="remainingModules.length > 0 && canWrite"
            size="small"
            :type="incrementalExpanding ? 'default' : 'primary'"
            data-testid="start-incremental-expand-btn"
            @click="toggleIncrementalExpand"
          >
            {{ incrementalExpanding ? '取消增量选择' : `继续接入剩余 ${remainingModules.length} 个模块` }}
          </LiquidGlassButton>
        </div>
        <div v-if="incrementalExpanding" class="onboarding-scale-bar" data-testid="incremental-guide-bar">
          <span class="onboarding-scale-bar__pill" data-scale="LARGE">增量接入</span>
          <p>请勾选要继续接入的剩余业务模块（已开放的 {{ openedModulesCount }} 个模块保持运行不受影响）；未勾选的模块仍保持「仅扫描·未接入」，不生成注解与页面代码。</p>
        </div>
        <div class="onboarding-module-grid" role="list" aria-label="已开放与未接入业务模块">
          <OnboardingModuleTile v-for="mod in modules" :key="mod.moduleKey" :mod="mod"
            summary-only :unconnected="isModuleUnonboarded(mod)"
            :selectable="incrementalExpanding && canSelectIncremental(mod)"
            :selected="incrementalExpanding && incrementalSelectedKeys.includes(mod.moduleKey)"
            :muted="!mod.selected && !(incrementalExpanding && incrementalSelectedKeys.includes(mod.moduleKey))"
            :badge="openedCardBadge(mod)" @toggle="onIncrementalModuleCardClick(mod)"
          />
        </div>
        <footer
          v-if="incrementalExpanding"
          class="onboarding-action-bar onboarding-action-bar--incremental"
          data-testid="incremental-action-bar"
        >
          <div class="onboarding-action-bar__summary">
            已新增选择 <strong>{{ incrementalSelectedKeys.length }}</strong> 个模块，已开放模块不受影响
          </div>
          <div class="onboarding-action-bar__links">
            <LiquidGlassButton size="small" @click="cancelIncrementalExpand">取消</LiquidGlassButton>
            <LiquidGlassButton
              type="primary"
              size="small"
              :disabled="incrementalSelectedKeys.length === 0"
              :loading="submittingSelection"
              data-testid="confirm-incremental-selection-btn"
              @click="handleConfirmIncrementalSelection"
            >
              确认增量接入所选模块
            </LiquidGlassButton>
          </div>
        </footer>
      </div>
    </LiquidGlassCard>
    <AppDrawer v-if="coverage" v-model="coverageDialogVisible" title="待核对的业务操作"
      :description="checkpoint.project.projectName" size="min(560px, 100%)">
      <div v-if="coverageDialogVisible" class="onboarding-dialog-body" data-testid="coverage-issues">
        <p v-if="refreshFailed" role="alert">读取失败，当前显示上次核对结果，请重试。</p>
        <p role="status">{{ coverageSummary }}</p>
        <ul v-if="coverageIssues.length" class="onboarding-detail-list">
          <li v-for="(row, index) in coverageIssues" :key="index">
            <div>
              <strong>{{ row.moduleName }} · {{ row.title }}</strong>
              <p class="onboarding-detail-list__reason">{{ row.reason }}</p>
              <code v-if="row.source">{{ row.source }}</code>
            </div>
          </li>
        </ul>
      </div>
      <template #footer>
        <div v-if="coverageDialogVisible" class="onboarding-action-bar__links">
          <LiquidGlassButton :loading="loading" @click="loadCheckpoint('recheck')">重新核对</LiquidGlassButton>
          <LiquidGlassButton v-if="canWrite && coverageAction && checkpoint.resumePrompt" type="primary"
            @click="copyPrompt(checkpoint.resumePrompt, '已复制补齐业务能力的任务说明')">复制补齐任务</LiquidGlassButton>
        </div>
      </template>
    </AppDrawer>
    <!-- 弹窗 1：模块页面与接口明细 -->
    <AppDialog
      v-model="detailDialogVisible"
      :title="activeModule ? `${activeModule.moduleName} · 页面与接口` : '模块详情'"
      width="min(640px, 94vw)"
    >
      <div v-if="activeModule" class="onboarding-dialog-body">
        <div
          v-if="isModuleUnonboarded(activeModule)"
          class="onboarding-scale-bar"
          data-testid="module-unonboarded-notice"
        >
          <span class="onboarding-scale-bar__pill" data-scale="UNONBOARDED">未接入</span>
          <p>该模块当前仅完成扫描建档（模块 + 页面路由 + 接口清单），尚未生成前端 Page Bridge 代码与后端 @ReachCapability 注解。</p>
        </div>
        <section class="onboarding-dialog-section">
          <div class="onboarding-subblock__head">
            <h4>前端页面清单（{{ activeModule.pages?.length || 0 }}）</h4>
            <LiquidGlassButton
              size="small"
              link
              @click="goToBusinessResources('pages', activeModule.formalModuleKey)"
            >
              在页面管理中查看
            </LiquidGlassButton>
          </div>
          <ul v-if="activeModule.pages?.length" class="onboarding-detail-list" role="list">
            <li v-for="p in activeModule.pages" :key="p.pageKey">
              <div>
                <strong>{{ p.title }}</strong>
                <code>{{ p.routePattern || p.pageKey }}</code>
              </div>
              <span
                v-if="isPageChipUnonboarded(activeModule, p)"
                class="onboarding-mini-tag onboarding-mini-tag--unonboarded"
                data-testid="page-unonboarded-tag"
              >
                该页面未接入
              </span>
              <span v-else class="onboarding-mini-tag" :data-write="Boolean(p.writeOperation)">
                {{ p.writeOperation ? '表单草稿与提交' : '列表筛选与读取' }}
              </span>
            </li>
          </ul>
          <p v-else class="onboarding-muted-note">该模块暂无前端页面。</p>
        </section>

        <section class="onboarding-dialog-section">
          <h4>后端业务接口清单（{{ activeModule.capabilities?.length || 0 }}）</h4>
          <ul v-if="activeModule.capabilities?.length" class="onboarding-detail-list" role="list">
            <li v-for="c in activeModule.capabilities" :key="c.name">
              <div>
                <strong>{{ c.title }}</strong>
                <code>{{ c.name }}</code>
              </div>
              <span
                v-if="isModuleUnonboarded(activeModule)"
                class="onboarding-mini-tag onboarding-mini-tag--unonboarded"
              >
                未接入（仅扫描）
              </span>
                  <span v-else class="onboarding-mini-tag" :data-write="classify(c.sideEffect) === 'write'">
                    {{ effectLabel(c.sideEffect) }}
              </span>
            </li>
          </ul>
          <p v-else class="onboarding-muted-note">该模块暂无后端接口。</p>
        </section>
      </div>
    </AppDialog>

    <!-- 弹窗 2：全部工作历史记录 -->
    <AppDialog
      v-model="logsDialogVisible"
      :title="`${toolDisplayName} 工作记录`"
      width="min(560px, 94vw)"
    >
      <ul v-if="allWorkLogs.length" class="onboarding-logs onboarding-logs--full" role="list">
        <li v-for="(log, idx) in allWorkLogs" :key="log.eventId || idx" class="onboarding-logs__item">
          <time>{{ log.time }}</time>
          <span>{{ log.message }}</span>
        </li>
      </ul>
      <p v-else class="onboarding-muted-note">暂无工作记录。</p>
    </AppDialog>

    <!-- 弹窗 3：已自动跳过的底层与高危接口 -->
    <AppDialog
      v-model="excludedDialogVisible"
      title="未纳入接入范围的操作"
      description="下方分别展示扫描时跳过的接口与覆盖核对排除的操作，同一项可能同时出现。"
      width="min(620px, 94vw)"
    >
      <ul v-if="exclusions?.items.length" :key="exclusions.page" class="onboarding-detail-list">
        <li v-for="(item, index) in exclusions.items" :key="index">
          <div><strong>{{ item.moduleName }} · {{ item.title }}</strong><p>{{ item.reason }}</p></div>
        </li>
      </ul>
      <h4 v-if="exclusions?.skippedItems.length">扫描时跳过的接口</h4>
      <ul v-if="exclusions?.skippedItems.length" class="onboarding-detail-list" role="list">
        <li v-for="(item, idx) in exclusions.skippedItems" :key="`${item.target}-${idx}`">
          <div>
            <strong>{{ item.title || item.target }}</strong>
            <code v-if="item.title && item.target !== item.title">{{ item.target }}</code>
            <p class="onboarding-detail-list__reason">{{ item.reason }}</p>
          </div>
        </li>
      </ul>
      <template v-if="exclusions && exclusions.total > exclusions.pageSize" #footer>
        <LiquidGlassPagination aria-label="排除操作分页" :total="exclusions.total" :current-page="exclusions.page"
          :page-size="exclusions.pageSize" :page-sizes="[exclusions.pageSize]" @current-change="exclusionPage = $event" />
      </template>
    </AppDialog>

    <!-- 弹窗 4：断线恢复提示词与已保存上下文 -->
    <AppDialog
      v-model="resumeDialogVisible"
      title="从已保存进度继续接入"
      description="对话中断或切换窗口后，把下方接续提示词发给新的 AI 对话即可从断点继续，无需重头扫描。"
      width="min(640px, 94vw)"
    >
      <div v-if="checkpoint" class="onboarding-dialog-body">
        <dl v-if="hasRepoContext" class="onboarding-context-dl">
          <div v-if="checkpoint.repoContext.techStack">
            <dt>技术栈</dt>
            <dd>{{ checkpoint.repoContext.techStack }}</dd>
          </div>
          <div v-if="checkpoint.repoContext.backendDir">
            <dt>后端目录</dt>
            <dd>{{ checkpoint.repoContext.backendDir }}</dd>
          </div>
          <div v-if="checkpoint.repoContext.frontendDir">
            <dt>前端目录</dt>
            <dd>{{ checkpoint.repoContext.frontendDir }}</dd>
          </div>
          <div v-if="checkpoint.repoContext.breakpointNote">
            <dt>当前断点</dt>
            <dd>{{ checkpoint.repoContext.breakpointNote }}</dd>
          </div>
        </dl>
        <CodeSnippetBlock
          title="接续提示词"
          :code="checkpoint.resumePrompt"
          @copy="() => ElMessage.success('已复制接续提示词')"
        />
      </div>
    </AppDialog>
  </section>
  <LiquidGlassCard v-else-if="refreshFailed" source="backdrop" role="alert">
    暂时读不到接入进度。
    <LiquidGlassButton size="small" link :loading="loading" @click="loadCheckpoint('workbench')">重新加载</LiquidGlassButton>
  </LiquidGlassCard>
  <slot v-else-if="checkpoint" name="start" />
  <el-skeleton v-else :rows="5" animated />
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { usePersonalWork } from '@/store/personalWork'
import OnboardingPageReads from './OnboardingPageReads.vue'
import DisplayCoverage from '../resources/DisplayCoverage.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowRight, CircleCheck, Clock, Document, Files, Grid, Position, Refresh } from '@element-plus/icons-vue'
import HeaderModeSwitch from '@/components/common/HeaderModeSwitch.vue'
import SdkBusinessConnectionIllustration from './SdkBusinessConnectionIllustration.vue'
import type { SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'
import OnboardingCapabilityReport from './OnboardingCapabilityReport.vue'
import { classify, moduleReport } from './onboardingCapabilityReport'
import OnboardingEmployeeChecks from './OnboardingEmployeeChecks.vue'
import OnboardingPublishReview from './OnboardingPublishReview.vue'
import { isPageLit } from './onboardingPageStatus'
import ModuleBadge from './OnboardingModuleBadge.vue'
import OnboardingModuleTile from './OnboardingModuleTile.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassPagination } from '@/components/common/liquid-glass'
import { useOnboardingExclusions } from '../composables/useOnboardingExclusions'
import { useOnboardingCheckpoint } from '../composables/useOnboardingCheckpoint'
import {
  confirmAndOpenOnboardingModules,
  resolveOnboardingRiskDecision,
  takeOverOnboardingBatch,
  updateOnboardingModuleSelection,
  type OnboardingCheckpointStage,
  type OnboardingModuleCard,
  type OnboardingPageSummary,
  type OnboardingRiskItem,
  type ProjectOnboardingCheckpointView,
} from '@/api/projectOnboardingCheckpoint'
import { projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'

const props = withDefaults(
  defineProps<{
    projectCode: string
    projectName?: string
    connectionState?: SdkBusinessConnectionState
    heartbeatLabel?: string
    projectOnline?: boolean
    canWrite?: boolean
    active?: boolean
    initialExpandModule?: string
    workBatch?: string
  }>(),
  {
    projectOnline: false,
    canWrite: true,
    active: true,
    initialExpandModule: '',
  },
)

const emit = defineEmits<{
  opened: [view: ProjectOnboardingCheckpointView]
  'stage-change': [stage: OnboardingCheckpointStage | null]
}>()

const router = useRouter()
const personalWork = usePersonalWork()
const checkpoint = ref<ProjectOnboardingCheckpointView | null>(null)
const workScope = ref<HTMLElement>()
// Refresh the bell when an owned batch changes, without refetching the inbox on every heartbeat.
watch(checkpoint, (current, previous) => {
  if (!current || !previous || (!current.myBatch && !previous.myBatch)) return
  if (current.myBatch !== previous.myBatch || current.batchId !== previous.batchId ||
      current.stage !== previous.stage || current.disconnected !== previous.disconnected ||
      current.modules.filter(m => m.status === 'DONE').length !== previous.modules.filter(m => m.status === 'DONE').length) {
    void personalWork.invalidate()
  }
})
const staleBatch = computed(() => Boolean(props.workBatch && checkpoint.value && props.workBatch !== checkpoint.value.batchId))
const adopting = ref(false)
watch([workScope, () => props.workBatch], ([scope, batch]) => {
  if (!scope || !batch) return
  scope.focus({ preventScroll: true })
  scope.scrollIntoView?.({ block: 'start' })
}, { flush: 'post' })

async function takeOver() {
  const view = checkpoint.value
  const project = props.projectCode
  if (!view || adopting.value || staleBatch.value || !props.canWrite || view.myBatch !== false) return
  adopting.value = true
  try {
    await ElMessageBox.confirm('本批次后续进度和待办将改发给你，原负责人不再接收。接手不会更改项目权限或 AI 工具连接。', '接手本批接入提醒？',
      { confirmButtonText: '接手提醒', cancelButtonText: '取消' })
    if (project !== props.projectCode || view.revision !== checkpoint.value?.revision || staleBatch.value || !props.canWrite) return
    const data = await takeOverOnboardingBatch(project, view.batchId ?? null, view.revision)
    if (project === props.projectCode && data.revision >= (checkpoint.value?.revision ?? 0)) {
      checkpoint.value = data
      syncDraftsFromView(data)
      ElMessage.success('已接手本批接入提醒')
    }
  } catch (error) {
    if (error !== 'cancel' && error !== 'close' && project === props.projectCode) {
      ElMessage.error('接手结果未确认，请刷新核对')
      await loadCheckpoint('refresh')
    }
  } finally {
    adopting.value = false
  }
}
const submittingSelection = ref(false)
const submittingOpen = ref(false)
const resolvingRiskKey = ref('')

// Local draft state preserved across background polls
const draftSelectedKeys = ref<string[]>([])
const selectionDirty = ref(false)
const publishVisible = ref(false)
const publicationTab = ref('report')
const report = computed(() => checkpoint.value && moduleReport(checkpoint.value))

function effectLabel(effect?: string) {
  if (effect?.toUpperCase() === 'IRREVERSIBLE') return '不可撤销'
  const kind = classify(effect)
  return kind === 'write' ? '写操作' : kind === 'read' ? '只读查询' : '待核对'
}
const checks = ref<InstanceType<typeof OnboardingEmployeeChecks>>()
const coverageDialogVisible = ref(false)

// Dialog visibility
const detailDialogVisible = ref(false)
const activeModule = ref<OnboardingModuleCard | null>(null)
const logsDialogVisible = ref(false)
const { visible: excludedDialogVisible, result: exclusions, page: exclusionPage } = useOnboardingExclusions(checkpoint)
const resumeDialogVisible = ref(false)
const openedModulesExpanded = ref(false)
const incrementalExpanding = ref(false)
const incrementalSelectedKeys = ref<string[]>([])

const { loading, pendingRead, refreshFailed, loadCheckpoint } = useOnboardingCheckpoint(props, checkpoint, {
  paused: () => submittingOpen.value || submittingSelection.value || Boolean(resolvingRiskKey.value) || adopting.value,
  syncDrafts: syncDraftsFromView,
  onSnapshot(action, data) {
    if (action === 'checks' && isOpenedSummaryMode.value) void focusChecks()
    else if (action === 'review' && canReview.value && data.coverage?.ready === true) publishVisible.value = true
    else if (coverageAction.value) coverageDialogVisible.value = true
  },
})

const coverage = computed(() => checkpoint.value?.coverage)
const coverageIssues = computed(() => coverage.value?.items?.filter(
  row => row.status === 'MISSING_INVENTORY' || row.status === 'GAP',
) ?? [])
const coverageAction = computed(() => {
  const data = coverage.value
  if (!data?.selectedModules || data.ready !== false) return ''
  if (data.missing) return '查看覆盖缺口'
  return data.unassessedModules ? '查看待盘点模块' : '核对接入范围'
})
const coverageSummary = computed(() => {
  const data = coverage.value
  if (!data?.selectedModules) return '请先确认本批接入范围。'
  if (data.ready) return '本批业务操作已核对通过。'
  const issues = []
  if (data.unassessedModules) issues.push(`${data.unassessedModules} 个模块待盘点`)
  if (data.missing) issues.push(`${data.missing} 项操作待补齐`)
  return issues.length ? issues.join('，') + '。' : '本批没有可发布的操作，请核对排除范围并补充业务操作清单。'
})
const modules = computed(() => (checkpoint.value?.modules ?? []).map(module => {
  if (!module.capabilities?.some(method => method.status === 'REMOVED')) return module
  const capabilities = module.capabilities.filter(method => method.status !== 'REMOVED')
  return { ...module, capabilities, capabilityCount: capabilities.length }
}))
const scopeGuidance = computed(() => checkpoint.value?.scopeGuidance ?? null)
const isLargeProjectScale = computed(() => scopeGuidance.value?.projectScale === 'LARGE')
const recommendedModuleKeys = computed(() => scopeGuidance.value?.recommendedModuleKeys ?? [])
const openedModules = computed(() => modules.value.filter((m) => m.status === 'OPENED' || (effectiveStage.value === 'OPENED' && m.selected)))
const openedModulesCount = computed(() => openedModules.value.length)
const alignedModuleCount = computed(() => openedModules.value.filter((module) => module.formalModuleKey).length)
const remainingModules = computed(() => modules.value.filter((m) => !m.selected && m.status !== 'OPENED'))
// A page or SDK method can belong to several modules. Count its stable key once per scope.
function moduleScope(cards: OnboardingModuleCard[], selectedKeys?: string[]) {
  const keys = selectedKeys && new Set(selectedKeys)
  const pages = new Set<string>()
  const methods = new Set<string>()
  for (const card of cards) {
    if (keys && !keys.has(card.moduleKey)) continue
    for (const page of card.pages ?? []) pages.add(page.pageKey)
    for (const method of card.capabilities ?? []) methods.add(method.name)
  }
  return { pages, methods }
}
const isIncrementalRetrofitting = computed(() =>
  effectiveStage.value === 'RETROFITTING' && modules.value.some((m) => m.status === 'OPENED'),
)
const excludedItems = computed(() => checkpoint.value?.excludedItems ?? [])
const pendingRisks = computed(() =>
  (checkpoint.value?.pendingRiskItems ?? []).filter((r) => r.resolution === 'PENDING'),
)
const allWorkLogs = computed(() => checkpoint.value?.workLogs ?? [])
const recentLogs = computed(() => checkpoint.value?.recentLogs ?? [])
const writePolicyRows = computed(() => checkpoint.value?.writeOperations ?? [])

const hasActiveLoopData = computed(() => Boolean(
  checkpoint.value?.hasCheckpoint
  || modules.value.length > 0
  || allWorkLogs.value.length > 0
  || pendingRisks.value.length > 0
  || checkpoint.value?.disconnected,
))

const effectiveStage = computed<OnboardingCheckpointStage>(() => {
  if (!hasActiveLoopData.value) return 'NOT_STARTED'
  if (checkpoint.value?.stage && checkpoint.value.stage !== 'NOT_STARTED') return checkpoint.value.stage
  return 'NOT_STARTED'
})

const showPanel = computed(() => Boolean(
  props.projectCode && (effectiveStage.value !== 'NOT_STARTED' || hasActiveLoopData.value),
))

const reviewIncrement = ref(false)
const pendingPublication = computed(() => effectiveStage.value === 'OPENED' && coverage.value?.ready === true
  && coverage.value.published < coverage.value.required)
const showOpenReview = computed(() => effectiveStage.value === 'READY_TO_OPEN'
  || (pendingPublication.value && reviewIncrement.value && props.canWrite))
const isOpenedSummaryMode = computed(() => effectiveStage.value === 'OPENED' && !showOpenReview.value)

defineExpose({ currentCheckpoint: computed(() => staleBatch.value ? null : checkpoint.value) })

const toolDisplayName = computed(() => {
  return checkpoint.value?.toolLabel?.trim() || 'AI 工具'
})

const isSelectingStage = computed(() => effectiveStage.value === 'SELECTING_MODULES')

const queueItems = computed(() => checkpoint.value?.queueItems ?? [])
const progressPercent = computed(() => Math.min(100, Math.max(0, checkpoint.value?.progressPercent ?? 0)))
// The saved report can invite a review, but only a live coverage check can enable submission.
const scopeReady = computed(() => !pendingRisks.value.length &&
  (coverage.value?.ready === true || Boolean(checkpoint.value?.reportSummary && effectiveStage.value === 'READY_TO_OPEN')))
const canReview = computed(() => props.active && showOpenReview.value && !staleBatch.value &&
  !refreshFailed.value && scopeReady.value)
const canPublish = computed(() => props.canWrite && canReview.value && !checkpoint.value?.reportSummary &&
  coverage.value?.ready === true)
const publicationOptions = [
  { value: 'report', label: '改造报告' },
  { value: 'checks', label: '员工验收' },
  { value: 'record', label: '发布记录' },
]
const employeeMcp = computed(() => checkpoint.value?.employeeMcp)
const accessLabel = computed(() => employeeMcp.value?.employeeAccessEnabled == null ? '未记录'
  : employeeMcp.value.employeeAccessEnabled ? '已启用，调用仍需相应权限' : '未启用')
const approvalLabel = computed(() => employeeMcp.value?.writeApprovalRequired == null ? '未记录'
  : employeeMcp.value.writeApprovalRequired ? '需要确认或审批' : '未统一要求审批')


function selectPublicationTab(tab: string) {
  if (tab !== 'checks') publicationTab.value = tab
  else if (checkpoint.value?.reportSummary) void loadCheckpoint('checks')
  else void focusChecks()
}

async function focusChecks() {
  publicationTab.value = 'checks'
  await nextTick()
  checks.value?.focusChecks()
}

const progressRows = computed(() => {
  const scoped = modules.value.filter(m => m.selected || m.status === 'OPENED')
  return (scoped.length ? scoped : modules.value).map(mod => {
    const targets = [...(mod.pages ?? []), ...(mod.capabilities ?? [])]
    const total = targets.length
    const done = mod.status === 'DONE' || mod.status === 'OPENED' ? total :
      targets.filter(t => t.status === 'DONE' || t.status === 'OPENED').length
    return {
      mod, done, total, badge: moduleBadge(mod), width: `${total ? done * 100 / total : 0}%`,
      icon: modulePendingRisks(mod.moduleKey).length ? Document : mod.pages?.length ? Files : Grid,
    }
  })
})

const lastHeartbeatDisplay = computed(() => {
  const hb = checkpoint.value?.lastHeartbeatAt
  return hb ? formatShortTime(hb) : ''
})

const hasRepoContext = computed(() => {
  const ctx = checkpoint.value?.repoContext
  return Boolean(ctx && (ctx.techStack || ctx.backendDir || ctx.frontendDir || ctx.breakpointNote))
})

const selectedModulesCount = computed(() => modules.value.filter((m) => m.selected).length)

const isAllSelected = computed(
  () => modules.value.length > 0 && draftSelectedKeys.value.length === modules.value.length,
)

const draftScope = computed(() => moduleScope(modules.value, draftSelectedKeys.value))

const toolStatusBadge = computed(() => {
  if (checkpoint.value?.disconnected) {
    return { label: '连接已断开', tone: 'warning' }
  }
  switch (effectiveStage.value) {
    case 'NOT_STARTED':
      return { label: '未启动', tone: 'neutral' }
    case 'CONNECTING':
      return { label: '分析代码中', tone: 'brand' }
    case 'SELECTING_MODULES':
      return { label: '等待选择模块', tone: 'warning' }
    case 'AWAITING_RISK_CONFIRM':
      return { label: '待确认接口', tone: 'warning' }
    case 'RETROFITTING':
      return { label: '自动接入中', tone: 'brand' }
    case 'READY_TO_OPEN':
      return { label: '已完成改造', tone: 'success' }
    case 'OPENED':
      return { label: '已确认开放', tone: 'success' }
    default:
      return { label: '待机', tone: 'neutral' }
  }
})

const progressCaption = computed(() => {
  if (checkpoint.value?.disconnected) return '进度已保存，等待接续'
  switch (effectiveStage.value) {
    case 'NOT_STARTED':
      return '等待启动接入任务'
    case 'CONNECTING':
      return '正在连接服务与扫描工程'
    case 'SELECTING_MODULES':
      return `已识别 ${modules.value.length} 个候选模块`
    case 'RETROFITTING':
    case 'AWAITING_RISK_CONFIRM': {
      const done = modules.value.filter((m) => m.selected && (m.status === 'DONE' || m.status === 'OPENED')).length
      return `已完成 ${done} / ${selectedModulesCount.value} 个所选模块`
    }
    case 'READY_TO_OPEN':
      return '已完成改造'
    case 'OPENED':
      return '请核对员工 MCP 发布范围和页面助手授权'
    default:
      return ''
  }
})

const phaseLabel = computed(() => {
  if (isOpenedSummaryMode.value) return pendingPublication.value ? '员工 MCP 有待核对项' : '已确认开放'
  if (showOpenReview.value) {
    if (!scopeReady.value) return '接入范围待核对'
    if (pendingPublication.value) return '待核对增量开放'
    return `${selectedModulesCount.value} 个业务模块已就绪`
  }
  return toolStatusBadge.value.label
})
const phaseTone = computed(() => {
  if (isOpenedSummaryMode.value) return pendingPublication.value ? 'disconnected' : 'connected'
  if (showOpenReview.value) return scopeReady.value ? 'connected' : 'disconnected'
  return toolStatusBadge.value.tone === 'warning' ? 'disconnected' : 'unknown'
})
const phaseTitle = computed(() => {
  if (isOpenedSummaryMode.value) {
    return employeeMcp.value?.employeeAccessEnabled && coverage.value?.ready && coverage.value.published > 0 &&
      !pendingPublication.value ? '已发布到员工 AI 工具' : '业务模块已确认开放'
  }
  if (showOpenReview.value) return !scopeReady.value
    ? '发布前还需核对' : pendingPublication.value ? '核对增量发布范围' : '接入已完成，等待发布'
  if (checkpoint.value?.disconnected) return `${toolDisplayName.value} 已断开连接`
  if (isSelectingStage.value) return '选择本次要接入的业务模块'
  if (effectiveStage.value === 'NOT_STARTED') return '等待 AI 工具开始接入'
  const name = checkpoint.value?.project.projectName || props.projectName || props.projectCode
  return `${toolDisplayName.value} 正在${effectiveStage.value === 'CONNECTING' ? '分析' : '改造'}${name}`
})
const phaseDescription = computed(() => {
  const view = checkpoint.value
  if (!view) return ''
  if (isOpenedSummaryMode.value) {
    if (view.reportSummary) return '请在员工验收时核对发布版本、角色授权和业务结果。'
    if (pendingPublication.value && coverage.value) {
      return `员工 MCP 还有 ${coverage.value.required - coverage.value.published} 项待核对。请检查发布版本和角色权限。`
    }
    if (coverageAction.value) return coverageSummary.value
    if (!view.employeeMcp?.employeeAccessEnabled || !coverage.value?.ready || !coverage.value.published) {
      return '请先核对员工 MCP 开放状态和角色授权，再用员工身份验收。'
    }
    return `已开放 ${openedModulesCount.value} 个模块。${props.projectOnline ? '请用员工身份核对可见范围与执行结果。' : '请在业务服务恢复在线后验收。'}`
  }
  if (showOpenReview.value) {
    if (!view.reportSummary && coverage.value?.ready == null) return '尚未获取业务能力覆盖清单，请重新检查后再发布。'
    if (coverage.value?.ready === false) return coverageSummary.value
    if (pendingRisks.value.length) return '仍有待确认的敏感操作，请先处理。'
    if (!report.value) return '尚未取得本批报告，请重新加载。'
    const { total, query, write } = report.value
    const kinds = [`${query} 项查询`, `${write} 项写入`]
    if (total > query + write) kinds.push(`${total - query - write} 项待核对`)
    const scope = total ? `共 ${total} 项业务方法，包括 ${kinds.join('、')}。` : '请核对页面操作与发布范围。'
    if (!props.canWrite) return scope + '请联系项目管理员发布。'
    return scope + (props.projectOnline ? '员工调用仍需角色授权。' : '可先发布，服务在线后再验收。')
  }
  if (view.disconnected) return `超过 ${view.disconnectTimeoutMinutes || 5} 分钟未收到改造进度，已保留上次记录。`
  if (pendingRisks.value.length) return `有 ${pendingRisks.value.length} 项业务写入需要确认，处理后将继续核对。`
  if (isSelectingStage.value) return props.canWrite ? '选择要接入的模块，也可以在原对话中确认范围。' : '等待项目管理员确认接入范围。'
  if (effectiveStage.value === 'CONNECTING') return '正在识别业务页面与后端接口，扫描完成后即可选择接入范围。'
  if (effectiveStage.value === 'NOT_STARTED') return '将接入提示词粘贴到项目对话，等待工具回传进度。'
  return '正在按已选范围核对页面与后端接口。完成后请查看改造报告。'
})

const moduleHeaderSubtitle = computed(() =>
  `已识别 ${modules.value.length} 个业务模块${props.canWrite ? '，点击卡片即可勾选或取消' : ''}`)

const consumedExpandModule = ref('')

function maybeApplyInitialExpandModule(view: ProjectOnboardingCheckpointView) {
  const targetKey = props.initialExpandModule?.trim()
  if (!targetKey || consumedExpandModule.value === targetKey) return
  const targetMod = (view.modules ?? []).find((m) => m.moduleKey === targetKey)
  if (!targetMod) return
  consumedExpandModule.value = targetKey
  if (view.stage === 'OPENED' && props.canWrite && !targetMod.selected && targetMod.status !== 'OPENED') {
    openedModulesExpanded.value = true
    incrementalExpanding.value = true
    incrementalSelectedKeys.value = [targetMod.moduleKey]
  } else if (view.stage === 'SELECTING_MODULES' && props.canWrite) {
    if (!draftSelectedKeys.value.includes(targetMod.moduleKey)) {
      selectionDirty.value = true
      draftSelectedKeys.value = [...draftSelectedKeys.value, targetMod.moduleKey]
    }
  } else if (view.stage === 'OPENED') {
    openedModulesExpanded.value = true
  }
}

function syncDraftsFromView(view: ProjectOnboardingCheckpointView) {
  if (!selectionDirty.value || view.stage !== 'SELECTING_MODULES') {
    draftSelectedKeys.value = (view.modules ?? []).filter((m) => m.selected).map((m) => m.moduleKey)
    if (view.stage !== 'SELECTING_MODULES') {
      selectionDirty.value = false
    }
  }
  maybeApplyInitialExpandModule(view)
}

function isModuleSelected(moduleKey: string): boolean {
  if (isSelectingStage.value) {
    return draftSelectedKeys.value.includes(moduleKey)
  }
  return Boolean(modules.value.find((m) => m.moduleKey === moduleKey)?.selected)
}

function onModuleCardClick(moduleKey: string) {
  if (!isSelectingStage.value || !props.canWrite) return
  selectionDirty.value = true
  const idx = draftSelectedKeys.value.indexOf(moduleKey)
  if (idx >= 0) {
    draftSelectedKeys.value.splice(idx, 1)
  } else {
    draftSelectedKeys.value.push(moduleKey)
  }
}

function toggleSelectAll() {
  if (!isSelectingStage.value || !props.canWrite) return
  selectionDirty.value = true
  if (isAllSelected.value) {
    draftSelectedKeys.value = []
  } else {
    draftSelectedKeys.value = modules.value.map((m) => m.moduleKey)
  }
}

function applyRecommendedPilotSelection() {
  if (!isSelectingStage.value || !props.canWrite || !recommendedModuleKeys.value.length) return
  selectionDirty.value = true
  draftSelectedKeys.value = [...recommendedModuleKeys.value]
}

function canSelectIncremental(mod: OnboardingModuleCard): boolean {
  return Boolean(props.canWrite) && !mod.selected && mod.status !== 'OPENED'
}

function toggleOpenedModules() {
  if (openedModulesExpanded.value || incrementalExpanding.value) {
    openedModulesExpanded.value = false
    cancelIncrementalExpand()
  } else {
    openedModulesExpanded.value = true
  }
}

function toggleIncrementalExpand() {
  if (incrementalExpanding.value) {
    cancelIncrementalExpand()
    return
  }
  incrementalSelectedKeys.value = []
  incrementalExpanding.value = true
  openedModulesExpanded.value = true
}

function cancelIncrementalExpand() {
  incrementalExpanding.value = false
  incrementalSelectedKeys.value = []
}

function onIncrementalModuleCardClick(mod: OnboardingModuleCard) {
  if (!incrementalExpanding.value || !canSelectIncremental(mod)) return
  const idx = incrementalSelectedKeys.value.indexOf(mod.moduleKey)
  if (idx >= 0) {
    incrementalSelectedKeys.value.splice(idx, 1)
  } else {
    incrementalSelectedKeys.value.push(mod.moduleKey)
  }
}

function openedCardBadge(mod: OnboardingModuleCard): { label: string; tone: string } {
  if (incrementalExpanding.value && incrementalSelectedKeys.value.includes(mod.moduleKey)) {
    return { label: '✓ 将新增接入', tone: 'brand' }
  }
  return moduleBadge(mod)
}

function isModuleUnonboarded(mod: OnboardingModuleCard): boolean {
  if (isSelectingStage.value) {
    return !isModuleSelected(mod.moduleKey)
  }
  return !mod.selected || mod.status === 'SKIPPED' || mod.status === 'DISCOVERED'
}

function isPageChipUnonboarded(mod: OnboardingModuleCard, page: OnboardingPageSummary): boolean {
  return !isPageLit(mod, page) && isModuleUnonboarded(mod)
}

function modulePendingRisks(moduleKey: string): OnboardingRiskItem[] {
  return pendingRisks.value.filter((r) => r.moduleKey === moduleKey)
}

function moduleBadge(mod: OnboardingModuleCard): { label: string; tone: string } {
  if (isSelectingStage.value) {
    return isModuleSelected(mod.moduleKey)
      ? { label: '✓ 已选', tone: 'brand' }
      : { label: '仅扫描·暂不接入', tone: 'neutral' }
  }
  if (!mod.selected) {
    return { label: '未接入（仅扫描）', tone: 'neutral' }
  }
  if (modulePendingRisks(mod.moduleKey).length > 0) {
    return { label: '待确认接口', tone: 'warning' }
  }
  switch (mod.status) {
    case 'OPENED':
      return { label: '✓ 已开放', tone: 'success' }
    case 'DONE':
      return { label: '✓ 已就绪', tone: 'success' }
    case 'IN_PROGRESS':
      return { label: '接入中…', tone: 'brand' }
    default:
      return effectiveStage.value === 'READY_TO_OPEN'
        ? { label: '✓ 已就绪', tone: 'success' }
        : { label: '排队中', tone: 'neutral' }
  }
}

function openModuleDetail(mod: OnboardingModuleCard) {
  activeModule.value = mod
  detailDialogVisible.value = true
}

async function handleConfirmModuleSelection() {
  if (staleBatch.value || !props.canWrite || submittingSelection.value || !props.projectCode || draftSelectedKeys.value.length === 0) return
  if (checkpoint.value?.revision == null) return
  const origin = props.projectCode
  submittingSelection.value = true
  try {
    const updated = await updateOnboardingModuleSelection(props.projectCode, {
      selectedModuleKeys: [...draftSelectedKeys.value],
      confirmStart: true,
      expectedRevision: checkpoint.value.revision,
    })
    if (props.projectCode !== origin || updated.revision < (checkpoint.value?.revision ?? 0)) return
    selectionDirty.value = false
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(`已确认接入 ${draftSelectedKeys.value.length} 个业务模块`)
  } finally {
    submittingSelection.value = false
  }
}

async function handleConfirmIncrementalSelection() {
  if (staleBatch.value || !props.canWrite || !props.projectCode || submittingSelection.value || effectiveStage.value !== 'OPENED') return
  const projectCode = props.projectCode
  const selected = remainingModules.value.filter(m => incrementalSelectedKeys.value.includes(m.moduleKey))
  if (!selected.length || selected.length !== incrementalSelectedKeys.value.length || checkpoint.value?.revision == null) return
  submittingSelection.value = true
  try {
    const combinedKeys = [
      ...openedModules.value.map((m) => m.moduleKey),
      ...selected.map(m => m.moduleKey),
    ]
    const addedCount = incrementalSelectedKeys.value.length
    const updated = await updateOnboardingModuleSelection(projectCode, {
      selectedModuleKeys: combinedKeys,
      confirmStart: true,
      expectedRevision: checkpoint.value.revision,
    })
    if (projectCode !== props.projectCode) return
    if (props.workBatch && updated.batchId && updated.batchId !== props.workBatch) {
      await router.replace({ query: { ...router.currentRoute.value.query, workBatch: updated.batchId } })
      if (projectCode !== props.projectCode) return
    }
    incrementalExpanding.value = false
    incrementalSelectedKeys.value = []
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(`已发起增量接入 ${addedCount} 个模块，请复制增量提示词交给 AI 工具继续`)
    resumeDialogVisible.value = true
  } catch (err: unknown) {
    if (projectCode !== props.projectCode) return
    const status = (err as { response?: { status?: number } })?.response?.status
    if (status === 409) {
      ElMessage.warning('接入进度刚刚已更新，正在刷新最新状态，请重试')
      cancelIncrementalExpand()
      await loadCheckpoint('workbench')
    } else {
      const msg = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
        || (err as { message?: string })?.message
        || '发起增量接入失败，请重试'
      ElMessage.error(msg)
    }
  } finally {
    submittingSelection.value = false
  }
}

async function handleResolveRisk(itemKey: string, resolution: 'SKIP' | 'KEEP_WITH_APPROVAL') {
  if (staleBatch.value || !props.canWrite || !props.projectCode || resolvingRiskKey.value) return
  if (checkpoint.value?.revision == null) return
  const origin = props.projectCode
  resolvingRiskKey.value = itemKey
  try {
    const updated = await resolveOnboardingRiskDecision(props.projectCode, {
      itemKey,
      resolution,
      expectedRevision: checkpoint.value.revision,
    })
    if (props.projectCode !== origin || updated.revision < (checkpoint.value?.revision ?? 0)) return
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(resolution === 'SKIP' ? '已跳过该敏感接口' : '已保留该接口并设为需审批')
  } catch (err: unknown) {
    const status = (err as { response?: { status?: number } })?.response?.status
    if (status === 409) {
      ElMessage.warning('接入进度刚刚已更新，正在刷新最新状态，请稍后再试')
      await loadCheckpoint('workbench')
    } else {
      const msg = (err as { response?: { data?: { message?: string } }; message?: string })?.response?.data?.message
        || (err as { message?: string })?.message
        || '提交确认结果失败，请重试'
      ElMessage.error(msg)
    }
  } finally {
    resolvingRiskKey.value = ''
  }
}

async function handleConfirmAndOpen(revision: number, draftPolicies: Record<string, string>) {
  if (!publishVisible.value || !canPublish.value || submittingOpen.value || !props.projectCode ||
    checkpoint.value?.revision !== revision) return
  const origin = props.projectCode
  submittingOpen.value = true
  try {
    const choices = writePolicyRows.value.map((row) => ({
      targetKey: row.targetKey,
      targetKind: row.targetKind,
      pageKey: row.pageKey,
      actionKey: row.actionKey,
      policy: draftPolicies[row.targetKey] || row.policy,
    }))
    const writeApprovalRequired = choices.some(
      (c) => c.policy === 'WRITE_APPROVAL' || c.policy === 'DRAFT_APPROVAL',
    )
    const updated = await confirmAndOpenOnboardingModules(props.projectCode, {
      writePolicies: choices,
      writeApprovalRequired,
      expectedRevision: revision,
    })
    if (props.projectCode !== origin || updated.revision < (checkpoint.value?.revision ?? 0)) return
    publishVisible.value = false
    reviewIncrement.value = false
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success('所选模块已确认开放，页面助手需单独授权')
    emit('opened', updated)
  } catch (err) {
    const message = (err as { response?: { data?: { message?: string } } })?.response?.data?.message
    ElMessage.error(message || '未确认开放，请核对当前契约、员工发布与待审核改动')
    publishVisible.value = false
    submittingOpen.value = false
    await loadCheckpoint('refresh')
  } finally {
    submittingOpen.value = false
  }
}

async function copyPrompt(text: string, successText: string) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(successText)
  } catch {
    resumeDialogVisible.value = true
  }
}

function formatShortTime(raw?: string | null): string {
  if (!raw) return ''
  const match = raw.match(/(\d{2}:\d{2})(?::\d{2})?$/)
  return match ? match[1] : raw
}

function goToBusinessResources(tab?: 'pages', formalModuleKey?: string) {
  const projectId = checkpoint.value?.project.projectId
  detailDialogVisible.value = false
  router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: props.projectCode },
    query: {
      ...(tab ? { tab } : {}),
      ...(projectId ? { projectId: String(projectId) } : {}),
      ...(formalModuleKey ? { moduleKey: formalModuleKey } : {}),
    },
  })
}

function goToCapabilities() {
  router.push(projectCapabilityWorkspaceLocation({ id: checkpoint.value?.project?.projectId, projectCode: props.projectCode }))
}

function goToMcpHub() {
  const id = employeeMcp.value?.publicationId
  router.push(id
    ? { name: 'McpHubPublicationDetail', params: { id: String(id) }, query: { tab: 'employees' } }
    : { name: 'McpHubPublications' })
}

function goToRetrofitRecords() {
  router.push({
    name: 'ProjectRetrofitRecords',
    params: { projectCode: props.projectCode },
  })
}

watch(
  () => (showPanel.value ? (showOpenReview.value ? 'READY_TO_OPEN' : effectiveStage.value) : null),
  (stage) => {
    emit('stage-change', stage)
  },
  { immediate: true },
)

watch(
  () => props.projectCode,
  () => {
    selectionDirty.value = false
    publishVisible.value = false
    coverageDialogVisible.value = false
    publicationTab.value = 'report'
    refreshFailed.value = false
    openedModulesExpanded.value = false
    incrementalExpanding.value = false
    incrementalSelectedKeys.value = []
    reviewIncrement.value = false
    consumedExpandModule.value = ''
    checkpoint.value = null
  },
  { flush: 'sync' },
)

watch(() => [checkpoint.value?.revision, checkpoint.value?.batchId, showOpenReview.value, props.active, staleBatch.value] as const,
  (current, previous) => {
    if (current.every((item, i) => item === previous[i])) return
    if (current[1] !== previous[1] || !props.active || staleBatch.value) coverageDialogVisible.value = false
    if (current[0] !== previous[0] || !props.active || staleBatch.value) excludedDialogVisible.value = false
    if (publishVisible.value) {
      publishVisible.value = false
      if (!submittingOpen.value && props.active) ElMessage.warning('接入进度已变化，请重新核对发布范围。')
    }
    if (current[1] !== previous[1]) {
      detailDialogVisible.value = false
      logsDialogVisible.value = false
      excludedDialogVisible.value = false
      resumeDialogVisible.value = false
      openedModulesExpanded.value = false
      selectionDirty.value = false
      incrementalExpanding.value = false
      incrementalSelectedKeys.value = []
      publicationTab.value = 'report'
      reviewIncrement.value = false
    }
  }, { flush: 'sync' })

watch(() => checkpoint.value?.reportSummary, summary => {
  if (summary) {
    publicationTab.value = 'report'
    reviewIncrement.value = false
    publishVisible.value = false
    coverageDialogVisible.value = false
  }
}, { flush: 'sync' })

watch([() => props.canWrite, () => props.workBatch], () => {
  publishVisible.value = false
}, { flush: 'sync' })

</script>

<style scoped lang="scss">
@use '../styles/SdkTaskOverview';

.onboarding-loop {
  display: flex;
  flex-direction: column;
  gap: var(--layout-panel-padding);
  min-width: 0;
}


.onboarding-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 11px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-frost);
  border: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-glass-inset);

  &[data-tone='warning'] {
    border-color: var(--status-warning);
  }
}

.onboarding-banner__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.onboarding-opened-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.onboarding-opened-card__body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.onboarding-opened-card__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.onboarding-opened-card__meta-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
}

.onboarding-opened-card__hint {
  font-size: 12px;
  color: var(--text-secondary);
}

.onboarding-remaining-pill {
  display: inline-flex;
  align-items: center;
  margin-left: 6px;
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  background: var(--status-warning-soft);
  color: var(--status-warning);
}

.onboarding-progress-card,
.onboarding-modules-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.onboarding-section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;

  h3 {
    margin: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-primary);
  }
}

.onboarding-section-head--modules {
  flex-wrap: wrap;
}

.onboarding-section-head__tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.onboarding-section-sub {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--text-muted);
}

.onboarding-meter {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.onboarding-meter__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
    font-variant-numeric: tabular-nums;
  }
}

.onboarding-meter__track {
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
  overflow: hidden;
}

.onboarding-meter__fill {
  display: block;
  height: 100%;
  border-radius: var(--radius-pill);
  background: var(--brand-primary);
  transition: width var(--motion-duration-normal) var(--motion-easing-standard);

  &[data-tone='success'] {
    background: var(--status-success);
  }

  &[data-tone='warning'] {
    background: var(--status-warning);
  }
}

.onboarding-queue {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.onboarding-queue__item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  color: var(--text-secondary);

  &[data-status='DONE'] {
    color: var(--text-primary);
    .onboarding-queue__icon {
      color: var(--status-success);
    }
  }

  &[data-status='DOING'] {
    background: var(--surface-reading-hover);
    color: var(--text-primary);
    font-weight: 600;
    .onboarding-queue__icon {
      color: var(--brand-primary);
    }
  }

  &[data-status='WARN'],
  &[data-status='WAIT'] {
    background: var(--status-warning-soft);
    color: var(--text-primary);
    .onboarding-queue__icon {
      color: var(--status-warning);
    }
  }
}

.onboarding-queue__icon {
  width: 16px;
  text-align: center;
  font-weight: 700;
  color: var(--text-muted);
  flex-shrink: 0;
}

.onboarding-queue__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.onboarding-queue__meta {
  font-size: 11px;
  color: var(--text-muted);
  flex-shrink: 0;
}

.onboarding-logs {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.onboarding-logs--full {
  max-height: 380px;
  overflow-y: auto;
}

.onboarding-logs__item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-secondary);

  time {
    flex-shrink: 0;
    font-family: var(--font-family-mono);
    font-size: 11px;
    color: var(--text-muted);
  }
}

.onboarding-muted-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-muted);
}

.onboarding-analyzing {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.onboarding-analyzing__hint {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  color: var(--brand-on-surface);
}

.onboarding-pulse-dot {
  width: 8px;
  height: 8px;
  border-radius: var(--radius-pill);
  background: var(--brand-primary);
  animation: onboarding-pulse 1.4s ease-in-out infinite;
}

.onboarding-module-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.skeleton-bar {
  height: 12px;
  border-radius: var(--radius-sm);
  background: var(--surface-hover);
  animation: onboarding-pulse 1.5s ease-in-out infinite;

  &--title {
    width: 44%;
    height: 15px;
  }
}

.onboarding-scale-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
  font-size: 12px;
  color: var(--text-secondary);

  p {
    margin: 0;
    line-height: 1.5;
  }
}

.onboarding-scale-bar__pill {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);

  &[data-scale='LARGE'] {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &[data-scale='UNONBOARDED'] {
    background: var(--status-neutral-soft);
    color: var(--text-muted);
  }
}

.onboarding-mini-tag--unonboarded {
  background: var(--status-neutral-soft);
  color: var(--text-muted);
  border: 1px dashed var(--border-subtle);
}

.onboarding-action-bar--incremental {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.module-risk-box {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 15px 20px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-selected);
  border: 1px solid rgb(var(--brand-primary-rgb) / 0.24);
}

.module-risk-box__copy {
  strong {
    display: block;
    font-size: 14px;
    color: var(--text-primary);
  }

  p {
    margin: 3px 0 0;
    font-size: 12px;
    line-height: 1.45;
    color: var(--text-secondary);
  }
}

.module-risk-box__btns {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.onboarding-action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border-divider);
}

.onboarding-action-bar__summary {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
  }
}

.onboarding-action-bar__links {
  display: flex;
  flex-wrap: wrap;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.onboarding-opened-tag {
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  background: var(--status-success-soft);
  color: var(--status-success);
}

.onboarding-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.onboarding-dialog-section {
  display: flex;
  flex-direction: column;
  gap: 8px;

  h4 {
    margin: 0;
    font-size: 13px;
    font-weight: 600;
    color: var(--text-primary);
  }
}

.onboarding-detail-list {
  overflow-wrap: anywhere;
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;

  li {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 8px 12px;
    border-radius: var(--radius-md);
    background: var(--surface-hover);

    strong {
      display: block;
      font-size: 13px;
      color: var(--text-primary);
    }

    code {
      font-family: var(--font-family-mono);
      font-size: 12px;
      color: var(--text-muted);
    }
  }
}

.onboarding-detail-list__reason {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--text-secondary);
}

.onboarding-mini-tag {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  background: var(--status-neutral-soft);
  color: var(--text-secondary);

  &[data-write='true'] {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
}

.onboarding-context-dl {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
  padding: 12px;
  border-radius: var(--radius-md);
  background: var(--surface-hover);

  dt {
    font-size: 11px;
    color: var(--text-muted);
  }

  dd {
    margin: 2px 0 0;
    font-size: 13px;
    font-weight: 500;
    color: var(--text-primary);
  }
}

@keyframes onboarding-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.42;
  }
}

@media (prefers-reduced-motion: reduce) {
  .onboarding-pulse-dot,
  .skeleton-bar {
    animation: none;
  }
}

@media (max-width: 980px) {
  .onboarding-module-grid { grid-template-columns: minmax(0, 1fr); }
}

.phase-overview {
  padding-block: 20px;

  h2 { font-size: clamp(24px, 2vw, 32px); }
  p { max-width: 56em; font-size: 13px; }
  .ai-task-overview__illustration { max-width: 400px; }
}

.phase-actions,
.phase-progress {
  margin-top: 16px;
}

.phase-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.phase-progress { width: min(100%, 540px); }
.phase-progress .onboarding-meter__fill {
  background: linear-gradient(90deg, var(--brand-primary), var(--brand-hover));
}
.phase-progress .onboarding-meter__meta strong { color: var(--brand-primary); }

.publication-tabs { align-self: flex-start; }
.onboarding-progress-card { padding: clamp(16px, 2vw, 26px); gap: 20px; }
.phase-columns {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr);
  gap: clamp(20px, 2.6vw, 42px);
}

.phase-column + .phase-column {
  border-inline-start: 1px solid var(--border-divider);
  padding-inline-start: clamp(20px, 2.6vw, 42px);
}

.phase-column .onboarding-section-head {
  align-items: center;
  flex-wrap: wrap;
  margin-block-end: 8px;
  h3 { font-size: 17px; font-weight: 700; }
}

.progress-module {
  display: grid;
  grid-template-columns: 28px minmax(100px, 1fr) minmax(64px, 0.9fr) 64px 86px;
  width: 100%;
  align-items: center;
  gap: 9px;
  min-height: 42px;
  text-align: right;
  cursor: pointer;
  font: inherit;
  font-size: 12px;
  color: var(--text-secondary);
  background: transparent;
  padding: 6px 0;
  border: 0;
  font-variant-numeric: tabular-nums;

  strong { text-align: start; color: var(--text-primary); font-size: 13px; }
  &:hover { background: var(--surface-hover); }
  & + & { border-block-start: 1px solid var(--border-divider); }
  .module-card__badge { justify-self: end; }

  &[data-tone='warning'] { --row-accent: var(--status-warning); }
  &[data-tone='success'] { --row-accent: var(--status-success); }
}

.progress-track {
  display: block;
  height: 5px;
  overflow: hidden;
  background: var(--surface-hover);
  border-radius: var(--radius-pill);
  i {
    display: block;
    height: 100%;
    background: var(--row-accent, var(--brand-primary));
    border-radius: inherit;
  }
}

.progress-icon {
  width: 28px;
  height: 28px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 9px;
  color: var(--row-accent, var(--brand-primary));
  background: var(--surface-glass-inset);
  font-size: 15px;
}

.phase-events {
  list-style: none;
  margin: 0;
  padding: 0;
  li {
    position: relative;
    display: grid;
    grid-template-columns: auto minmax(0, 1fr) auto;
    gap: 10px;
    padding-block: 9px;
    color: var(--text-primary);
    font-size: 13px;
    line-height: 1.65;
  }
  li:not(:last-child)::before {
    content: '';
    position: absolute;
    left: 14px;
    top: 38px;
    bottom: -7px;
    border-left: 1px dashed var(--border-divider);
  }
  time { font-size: 12px; color: var(--text-muted); }
}

.phase-tools { padding: 12px 16px; }
.phase-tools .onboarding-action-bar__links > .onboarding-action-bar__links { margin-inline-end: auto; }
.queue-details {
  font-size: 12px;
  margin-top: 10px;
  color: var(--text-secondary);
  summary { cursor: pointer; }
}

@container sdk-access (max-width: 820px) {
  .phase-columns { grid-template-columns: minmax(0, 1fr); }
  .phase-column + .phase-column {
    border: 0;
    padding: 0;
  }
}

@container sdk-access (max-width: 540px) {
  .phase-overview { padding: 20px; }
  .progress-module {
    grid-template-columns: 28px minmax(60px, 1fr) 44px auto;
    gap: 6px;
  }
  .progress-track { display: none; }
  .publication-tabs :deep(.header-mode-switch__item) {
    padding-inline: 8px;
    font-size: 12px;
  }
  .onboarding-section-head, .onboarding-opened-card__meta { flex-wrap: wrap; }
}
</style>
