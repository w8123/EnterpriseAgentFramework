<template>
  <section
    v-if="showPanel"
    class="onboarding-loop"
    aria-label="全业务模块接入进度与选择"
  >
    <LiquidGlassCard v-if="coverage?.selectedModules" class="onboarding-coverage" source="backdrop">
      <details data-testid="operation-coverage">
        <summary>
          <strong>业务能力覆盖率 {{ coverage.percent == null ? '待核对' : coverage.percent + '%' }}</strong>
          <span v-if="coverage.unassessedModules">{{ coverage.unassessedModules }} 个模块待盘点 · </span>
          已接纳 {{ coverage.covered }}/{{ coverage.required }} 项 · 员工版已发布 {{ coverage.published }} 项 ·
          缺口 {{ coverage.missing }} 项 · 已排除 {{ coverage.excluded }} 项
        </summary>
        <p class="onboarding-muted-note">
          按所选模块的原始操作清单核对。排除项不计入分母，员工调用仍需角色授权，页面操作另行审核。
        </p>
        <div class="onboarding-action-bar__links">
          <LiquidGlassButton size="small" link @click="loadCheckpoint(false)">重新核对</LiquidGlassButton>
          <LiquidGlassButton
            v-if="!coverage.ready && checkpoint?.resumePrompt"
            size="small" link
            @click="copyPrompt(checkpoint.resumePrompt, '已复制补齐业务能力的任务说明')"
          >复制补齐任务</LiquidGlassButton>
        </div>
        <ul>
          <li v-for="(row, index) in coverageRows" :key="index">
            <strong>{{ row.moduleName }} · {{ row.title }}</strong>
            <span>{{ coverageLabels[row.status] }} · {{ row.reason }}</span>
            <small v-if="row.source || row.capability">{{ [row.source, row.capability].filter(Boolean).join(' → ') }}</small>
          </li>
        </ul>
      </details>
      <div v-if="pendingPublication" class="onboarding-action-bar">
        <span>员工版还有 {{ coverage.required - coverage.published }} 项待核对。请检查发布版本和角色权限。</span>
        <LiquidGlassButton
          v-if="canWrite" size="small" data-testid="review-increment"
          @click="reviewIncrement = !reviewIncrement"
        >{{ reviewIncrement ? '返回摘要' : '核对增量开放' }}</LiquidGlassButton>
      </div>
    </LiquidGlassCard>
    <!-- 阶段 6（已开放）：收起向导，展示紧凑摘要卡（可按需展开回查模块） -->
    <LiquidGlassCard
      v-if="isOpenedSummaryMode"
      class="onboarding-opened-card"
      source="backdrop"
      data-testid="opened-summary-bar"
    >
      <div class="onboarding-action-bar onboarding-action-bar--opened">
        <div class="onboarding-action-bar__summary">
          <span class="onboarding-opened-tag">✓ 已开放</span>
          <span>
            已开放 <strong>{{ openedModulesCount }}</strong>
            <template v-if="modules.length > openedModulesCount"> / {{ modules.length }}</template>
            个业务模块（已接入 {{ openedPagesCount }} 张页面 · {{ openedCapabilitiesCount }} 个接口<template v-if="remainingPagesCount > 0">，另有 <strong>{{ remainingPagesCount }}</strong> 张页面未接入</template>）
            <template v-if="checkpoint?.openedBy"> · 确认人 {{ checkpoint.openedBy }}</template>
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
          <OnboardingPageReads v-if="canWrite" :project-code="projectCode" :modules="modules" />
          <LiquidGlassButton size="small" @click="goToCapabilities">查看业务能力</LiquidGlassButton>
          <LiquidGlassButton size="small" @click="goToMcpHub">员工 MCP 开放</LiquidGlassButton>
        </div>
      </div>

      <div v-if="(openedModulesExpanded || incrementalExpanding) && modules.length > 0" class="onboarding-opened-card__body">
        <div
          v-if="(remainingModules.length > 0 && canWrite) || excludedItems.length > 0"
          class="onboarding-opened-card__meta"
        >
          <div class="onboarding-opened-card__meta-left">
            <span v-if="remainingModules.length > 0 && !incrementalExpanding" class="onboarding-opened-card__hint">
              另有 {{ remainingModules.length }} 个业务模块仅完成扫描建档，可按需批量接入（同步前端页面与后端能力）
            </span>
            <LiquidGlassButton
              v-if="excludedItems.length > 0"
              size="small"
              link
              aria-haspopup="dialog"
              data-testid="open-excluded-btn"
              @click="excludedDialogVisible = true"
            >
              已跳过 {{ excludedItems.length }} 项底层/敏感接口
            </LiquidGlassButton>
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
          <article
            v-for="mod in modules"
            :key="mod.moduleKey"
            role="listitem"
            class="module-card"
            :class="{
              'is-selectable': incrementalExpanding && canSelectIncremental(mod),
              'is-selected': incrementalExpanding && incrementalSelectedKeys.includes(mod.moduleKey),
              'is-muted': !mod.selected && !(incrementalExpanding && incrementalSelectedKeys.includes(mod.moduleKey)),
            }"
            :tabindex="incrementalExpanding && canSelectIncremental(mod) ? 0 : undefined"
            :aria-pressed="incrementalExpanding && canSelectIncremental(mod) ? incrementalSelectedKeys.includes(mod.moduleKey) : undefined"
            :data-testid="`module-card-${mod.moduleKey}`"
            @click="onIncrementalModuleCardClick(mod)"
            @keydown.enter.prevent="onIncrementalModuleCardClick(mod)"
            @keydown.space.prevent="onIncrementalModuleCardClick(mod)"
          >
            <div class="module-card__top">
              <div class="module-card__title-row">
                <span
                  v-if="incrementalExpanding && canSelectIncremental(mod)"
                  class="module-card__check"
                  :class="{ 'is-checked': incrementalSelectedKeys.includes(mod.moduleKey) }"
                  aria-hidden="true"
                >
                  {{ incrementalSelectedKeys.includes(mod.moduleKey) ? '✓' : '' }}
                </span>
                <h4>{{ mod.moduleName }}</h4>
              </div>
              <div class="module-card__actions">
                <span class="module-card__badge" :data-tone="openedCardBadge(mod).tone">
                  {{ openedCardBadge(mod).label }}
                </span>
                <button
                  type="button"
                  class="module-card__detail-btn"
                  :aria-label="`查看${mod.moduleName}详情`"
                  @click.stop="openModuleDetail(mod)"
                >
                  详情
                </button>
              </div>
            </div>
            <div class="module-card__counts">
              <span>页面 <strong>{{ mod.pages?.length || 0 }}</strong></span>
              <span class="module-card__dot" aria-hidden="true">·</span>
              <span>接口 <strong>{{ mod.capabilities?.length || 0 }}</strong></span>
              <span v-if="mod.summary" class="module-card__summary">· {{ mod.summary }}</span>
            </div>
            <div v-if="mod.pages?.length" class="module-card__chips">
              <span
                v-for="page in mod.pages.slice(0, 4)"
                :key="page.pageKey"
                class="module-chip"
                :data-ready="isPageLit(mod, page)"
                :data-unonboarded="isPageChipUnonboarded(mod, page)"
                :title="isPageChipUnonboarded(mod, page) ? '该页面未接入（仅扫描建档）' : undefined"
              >
                <i v-if="isPageLit(mod, page)" aria-hidden="true">✓</i>
                <em v-else-if="isPageChipUnonboarded(mod, page)" class="module-chip__unonboarded">未接入</em>
                {{ page.title }}
              </span>
              <span v-if="mod.pages.length > 4" class="module-chip">
                +{{ mod.pages.length - 4 }}
              </span>
            </div>
          </article>
        </div>
        <footer
          v-if="incrementalExpanding"
          class="onboarding-action-bar onboarding-action-bar--incremental"
          data-testid="incremental-action-bar"
        >
          <div class="onboarding-action-bar__summary">
            已新增选择 <strong>{{ incrementalSelectedKeys.length }}</strong> 个模块（含 {{ incrementalPagesCount }} 张页面、{{ incrementalCapabilitiesCount }} 个接口），已开放模块不受影响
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

    <template v-else>
    <!-- 1. 四步闭环步骤条 -->
    <LiquidGlassCard class="onboarding-loop__steps-card" source="backdrop">
      <ol class="onboarding-steps" role="list" aria-label="系统接入四步流程">
        <li
          v-for="step in stepItems"
          :key="step.index"
          class="onboarding-steps__item"
          :data-state="step.state"
          :aria-current="step.state === 'active' ? 'step' : undefined"
        >
          <span class="onboarding-steps__badge" aria-hidden="true">
            <el-icon v-if="step.state === 'done'"><Check /></el-icon>
            <span v-else>{{ step.index }}</span>
          </span>
          <div class="onboarding-steps__copy">
            <strong>{{ step.title }}</strong>
            <small>{{ step.subtitle }}</small>
          </div>
        </li>
      </ol>
    </LiquidGlassCard>

    <!-- 2. 单行下一步提醒 / 断线续接横条 -->
    <div
      class="onboarding-banner"
      :data-tone="bannerModel.tone"
      role="status"
      aria-live="polite"
    >
      <div class="onboarding-banner__main">
        <span class="onboarding-banner__pill">{{ bannerModel.tag }}</span>
        <p class="onboarding-banner__text">
          <strong>{{ bannerModel.title }}</strong>
          <span>{{ bannerModel.detail }}</span>
        </p>
      </div>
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
        <LiquidGlassButton
          v-else-if="!showProgressColumn && allWorkLogs.length > 0"
          size="small"
          link
          aria-haspopup="dialog"
          data-testid="open-work-logs-btn"
          @click="logsDialogVisible = true"
        >
          工作记录 ({{ allWorkLogs.length }})
        </LiquidGlassButton>
        <LiquidGlassButton
          size="small"
          link
          :icon="Refresh"
          :loading="loading"
          aria-label="刷新接入进度"
          @click="loadCheckpoint(true)"
        >
          刷新
        </LiquidGlassButton>
      </div>
    </div>

    <!-- 3. 工作区：过程阶段双栏（左进度 + 右模块），待确认开放阶段单栏全宽 -->
    <div class="onboarding-grid" :class="{ 'onboarding-grid--single': !showProgressColumn }">
      <!-- 左栏：AI 工具工作进度、任务清单与最近记录（确认开放阶段收起到工作记录链接） -->
      <LiquidGlassCard
        v-if="showProgressColumn"
        class="onboarding-progress-card"
        source="backdrop"
        aria-label="AI 工具工作进度"
      >
        <header class="onboarding-section-head">
          <h3>{{ toolDisplayName }} 进度</h3>
          <span
            class="onboarding-status-pill"
            :data-tone="toolStatusBadge.tone"
            data-testid="tool-status-pill"
          >
            <i class="onboarding-status-pill__dot" aria-hidden="true" />
            {{ toolStatusBadge.label }}
          </span>
        </header>

        <div class="onboarding-meter">
          <div class="onboarding-meter__meta">
            <span>{{ progressCaption }}</span>
            <strong>{{ progressPercent }}%</strong>
          </div>
          <div
            class="onboarding-meter__track"
            role="progressbar"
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

        <div class="onboarding-subblock">
          <div class="onboarding-subblock__head">
            <span>任务清单</span>
            <small v-if="lastHeartbeatDisplay">心跳 {{ lastHeartbeatDisplay }}</small>
          </div>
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
        </div>

        <div class="onboarding-subblock">
          <div class="onboarding-subblock__head">
            <span>最近记录</span>
            <LiquidGlassButton
              v-if="allWorkLogs.length > 0"
              size="small"
              link
              aria-haspopup="dialog"
              data-testid="open-work-logs-btn"
              @click="logsDialogVisible = true"
            >
              全部 ({{ allWorkLogs.length }})
            </LiquidGlassButton>
          </div>
          <ul v-if="recentLogs.length > 0" class="onboarding-logs" role="list">
            <li v-for="(log, idx) in recentLogs" :key="log.eventId || idx" class="onboarding-logs__item">
              <time>{{ formatShortTime(log.time) }}</time>
              <span>{{ log.message }}</span>
            </li>
          </ul>
          <p v-else class="onboarding-muted-note">
            启动接入后，{{ toolDisplayName }} 的扫描与改造记录会实时显示在这里。
          </p>
        </div>
      </LiquidGlassCard>

      <!-- 右栏：分阶段业务模块卡片工作区 -->
      <LiquidGlassCard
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
              v-if="excludedItems.length > 0"
              size="small"
              link
              aria-haspopup="dialog"
              data-testid="open-excluded-btn"
              @click="excludedDialogVisible = true"
            >
              已跳过 {{ excludedItems.length }} 项底层/敏感接口
            </LiquidGlassButton>
            <LiquidGlassButton
              v-if="isSelectingStage && isLargeProjectScale && recommendedModuleKeys.length > 0 && canWrite"
              size="small"
              link
              data-testid="apply-recommended-pilot-btn"
              @click="applyRecommendedPilotSelection"
            >
              恢复推荐首批 ({{ recommendedModuleKeys.length }})
            </LiquidGlassButton>
            <LiquidGlassButton
              v-if="isSelectingStage && modules.length > 0 && canWrite"
              size="small"
              link
              data-testid="toggle-select-all-btn"
              @click="toggleSelectAll"
            >
              {{ isAllSelected ? '取消全选' : '全选模块' }}
            </LiquidGlassButton>
          </div>
        </header>

        <!-- 状态 A：尚未开始汇报 -->
        <div
          v-if="effectiveStage === 'NOT_STARTED' && modules.length === 0"
          class="onboarding-empty-box"
          data-testid="modules-not-started"
        >
          <strong>{{ toolDisplayName }} 暂未汇报业务模块</strong>
          <p>连接后端 SDK 与前端页面桥后，将自动扫描并在此展示业务模块卡片，供你勾选确认要接入的范围。</p>
        </div>

        <!-- 状态 B：正在连接与分析工程代码（骨架卡片） -->
        <div
          v-else-if="effectiveStage === 'CONNECTING' && modules.length === 0"
          class="onboarding-analyzing"
          data-testid="modules-analyzing"
        >
          <p class="onboarding-analyzing__hint">
            <i class="onboarding-pulse-dot" aria-hidden="true" />
            正在分析系统代码，识别业务页面与后端接口…
          </p>
          <div class="onboarding-module-grid" aria-hidden="true">
            <div v-for="n in 4" :key="n" class="module-card module-card--skeleton">
              <div class="skeleton-bar skeleton-bar--title" />
              <div class="skeleton-bar skeleton-bar--meta" />
              <div class="skeleton-chips">
                <span class="skeleton-chip" />
                <span class="skeleton-chip" />
              </div>
            </div>
          </div>
        </div>

        <!-- 状态 C / D / E / F：真实业务模块卡片网格 -->
        <template v-else-if="modules.length > 0">
          <div
            v-if="isSelectingStage && scopeGuidance"
            class="onboarding-scale-bar"
            data-testid="scope-guidance-bar"
          >
            <span class="onboarding-scale-bar__pill" :data-scale="scopeGuidance.projectScale">
              {{ isLargeProjectScale ? '大项目 · 分批试点' : '小项目 · 全量推荐' }}
            </span>
            <p>{{ scopeGuidance.summary }}</p>
          </div>
          <div class="onboarding-module-grid" role="list" aria-label="候选与已接入业务模块">
            <article
              v-for="mod in modules"
              :key="mod.moduleKey"
              role="listitem"
              class="module-card"
              :class="{
                'is-selectable': isSelectingStage && canWrite,
                'is-selected': isModuleSelected(mod.moduleKey),
                'is-muted': !isSelectingStage && !mod.selected,
                'has-risk': modulePendingRisks(mod.moduleKey).length > 0,
              }"
              :tabindex="isSelectingStage && canWrite ? 0 : undefined"
              :aria-pressed="isSelectingStage && canWrite ? isModuleSelected(mod.moduleKey) : undefined"
              :data-testid="`module-card-${mod.moduleKey}`"
              @click="onModuleCardClick(mod.moduleKey)"
              @keydown.enter.prevent="onModuleCardClick(mod.moduleKey)"
              @keydown.space.prevent="onModuleCardClick(mod.moduleKey)"
            >
              <div class="module-card__top">
                <div class="module-card__title-row">
                  <span
                    v-if="isSelectingStage"
                    class="module-card__check"
                    :class="{ 'is-checked': isModuleSelected(mod.moduleKey) }"
                    aria-hidden="true"
                  >
                    {{ isModuleSelected(mod.moduleKey) ? '✓' : '' }}
                  </span>
                  <h4>{{ mod.moduleName }}</h4>
                  <span
                    v-if="isSelectingStage && isLargeProjectScale && mod.recommended"
                    class="module-card__recommend-tag"
                  >
                    推荐首批
                  </span>
                </div>
                <div class="module-card__actions">
                  <span class="module-card__badge" :data-tone="moduleBadge(mod).tone">
                    {{ moduleBadge(mod).label }}
                  </span>
                  <button
                    type="button"
                    class="module-card__detail-btn"
                    :aria-label="`查看${mod.moduleName}详情`"
                    @click.stop="openModuleDetail(mod)"
                  >
                    详情
                  </button>
                </div>
              </div>

              <div class="module-card__counts">
                <span>页面 <strong>{{ mod.pages?.length || 0 }}</strong></span>
                <span class="module-card__dot" aria-hidden="true">·</span>
                <span>接口 <strong>{{ mod.capabilities?.length || 0 }}</strong></span>
                <span v-if="mod.summary" class="module-card__summary">· {{ mod.summary }}</span>
              </div>

              <div v-if="mod.pages?.length" class="module-card__chips">
                <span
                  v-for="page in mod.pages.slice(0, 4)"
                  :key="page.pageKey"
                  class="module-chip"
                  :data-ready="isPageLit(mod, page)"
                  :data-unonboarded="isPageChipUnonboarded(mod, page)"
                  :title="isPageChipUnonboarded(mod, page) ? '该页面未接入（仅扫描建档）' : undefined"
                >
                  <i v-if="isPageLit(mod, page)" aria-hidden="true">✓</i>
                  <em v-else-if="isPageChipUnonboarded(mod, page)" class="module-chip__unonboarded">未接入</em>
                  {{ page.title }}
                </span>
                <span v-if="mod.pages.length > 4" class="module-chip">
                  +{{ mod.pages.length - 4 }}
                </span>
              </div>

              <!-- 敏感写接口就地确认条（仅少量拿不准的高危接口触发） -->
              <div
                v-for="risk in modulePendingRisks(mod.moduleKey)"
                :key="risk.itemKey"
                class="module-risk-box"
                :data-testid="`risk-item-${risk.itemKey}`"
                @click.stop
              >
                <div class="module-risk-box__copy">
                  <strong>待确认接口：{{ risk.title }}</strong>
                  <p>{{ risk.reason }}</p>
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
            </article>
          </div>

          <!-- 阶段 2 操作栏：网页端直接确认所选模块 -->
          <footer v-if="isSelectingStage" class="onboarding-action-bar">
            <div class="onboarding-action-bar__summary">
              已选 <strong>{{ draftSelectedKeys.length }}</strong> 个业务模块（共 {{ draftPagesCount }} 张页面、{{ draftCapabilitiesCount }} 个接口）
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

          <!-- 阶段 4：核对提交类操作确认方式并正式开放 -->
          <section
            v-if="showOpenReview"
            class="onboarding-open-panel"
            aria-label="提交类操作确认方式"
            data-testid="ready-to-open-panel"
          >
            <div class="onboarding-open-panel__head">
              <h4>提交类操作确认方式</h4>
              <span>只读查询默认直接可用；涉及新增、修改、提交的操作按以下规则执行</span>
            </div>

            <ul v-if="writePolicyRows.length > 0" class="onboarding-policy-list" role="list">
              <li
                v-for="row in writePolicyRows"
                :key="row.targetKey"
                class="onboarding-policy-list__item"
              >
                <div class="onboarding-policy-list__label">
                  <strong>{{ row.title }}</strong>
                  <small>{{ row.moduleName }} · {{ row.targetKind === 'PAGE_ACTION' ? '页面提交操作' : '后端写接口' }}</small>
                </div>
                <LiquidGlassSelect
                  v-model="draftPolicies[row.targetKey]"
                  class="onboarding-policy-select"
                  :disabled="!canWrite"
                  :aria-label="`${row.title}确认方式`"
                >
                  <template v-if="row.targetKind === 'PAGE_ACTION'">
                    <el-option value="PAGE_CONFIRM" label="填好草稿，员工在网页点确认提交（默认）" />
                    <el-option value="AUTO" label="允许 AI 直接在页面提交" />
                    <el-option value="DRAFT_APPROVAL" label="仅填草稿并走主管审批" />
                  </template>
                  <template v-else>
                    <el-option value="WRITE_APPROVAL" label="执行前需确认或审批（默认）" />
                    <el-option value="AUTO" label="允许已授权员工直接调用" />
                  </template>
                </LiquidGlassSelect>
              </li>
            </ul>
            <p v-else class="onboarding-muted-note">
              所选模块均为只读查询与列表筛选操作，无写库或表单提交动作。
            </p>

            <div class="onboarding-action-bar">
              <div class="onboarding-action-bar__summary">
                确认后将同步页面目录并向已授权员工开放页面对话助手与个人 AI 工具协同（请在「调用权限」中确保对应业务角色已放行）
              </div>
              <LiquidGlassButton
                type="primary"
                :disabled="!canWrite || coverage?.ready === false"
                :loading="submittingOpen"
                data-testid="confirm-open-btn"
                @click="handleConfirmAndOpen"
              >
                确认并开放使用
              </LiquidGlassButton>
              <OnboardingPageReads v-if="canWrite" :project-code="projectCode" :modules="modules" />
            </div>
          </section>
        </template>
      </LiquidGlassCard>
    </div>
    </template>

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
              @click="goToPageAccessCenter(activeModule.moduleKey)"
            >
              在页面接入中心查看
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
              <span v-else class="onboarding-mini-tag" :data-write="c.sideEffect === 'WRITE' || c.sideEffect === 'IRREVERSIBLE'">
                {{ c.sideEffect === 'IRREVERSIBLE' ? '不可撤销' : c.sideEffect === 'WRITE' ? '写操作' : '只读查询' }}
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
      title="已跳过的底层与敏感接口"
      description="登录鉴权、菜单字典、物理删除等非员工日常业务接口已自动跳过，不向员工 AI 暴露。"
      width="min(620px, 94vw)"
    >
      <ul v-if="excludedItems.length" class="onboarding-detail-list" role="list">
        <li v-for="(item, idx) in excludedItems" :key="`${item.target}-${idx}`">
          <div>
            <strong>{{ item.title || item.target }}</strong>
            <code v-if="item.title && item.target !== item.title">{{ item.target }}</code>
            <p class="onboarding-detail-list__reason">{{ item.reason }}</p>
          </div>
        </li>
      </ul>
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
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import OnboardingPageReads from './OnboardingPageReads.vue'
import { ElMessage } from 'element-plus'
import { Check, Refresh } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import CodeSnippetBlock from '@/components/common/CodeSnippetBlock.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassSelect } from '@/components/common/liquid-glass'
import {
  confirmAndOpenOnboardingModules,
  getProjectOnboardingCheckpoint,
  resolveOnboardingRiskDecision,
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
    projectOnline?: boolean
    canWrite?: boolean
    active?: boolean
    initialExpandModule?: string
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
const checkpoint = ref<ProjectOnboardingCheckpointView | null>(null)
const loading = ref(false)
const submittingSelection = ref(false)
const submittingOpen = ref(false)
const resolvingRiskKey = ref('')

// Local draft state preserved across background polls
const draftSelectedKeys = ref<string[]>([])
const selectionDirty = ref(false)
const draftPolicies = reactive<Record<string, string>>({})
const policiesDirty = ref(false)

// Dialog visibility
const detailDialogVisible = ref(false)
const activeModule = ref<OnboardingModuleCard | null>(null)
const logsDialogVisible = ref(false)
const excludedDialogVisible = ref(false)
const resumeDialogVisible = ref(false)
const openedModulesExpanded = ref(false)
const incrementalExpanding = ref(false)
const incrementalSelectedKeys = ref<string[]>([])

let pollTimer: ReturnType<typeof setInterval> | null = null

const coverage = computed(() => checkpoint.value?.coverage)
const coverageLabels = {
  MISSING_INVENTORY: '待盘点', GAP: '缺口', ACCEPTED: '已接纳', EXCLUDED: '已排除', PUBLISHED: '已发布',
}
const coverageRows = computed(() => {
  const order = Object.keys(coverageLabels)
  return [...(coverage.value?.items ?? [])].sort((a, b) => order.indexOf(a.status) - order.indexOf(b.status))
})
const modules = computed(() => checkpoint.value?.modules ?? [])
const scopeGuidance = computed(() => checkpoint.value?.scopeGuidance ?? null)
const isLargeProjectScale = computed(() => scopeGuidance.value?.projectScale === 'LARGE')
const recommendedModuleKeys = computed(() => scopeGuidance.value?.recommendedModuleKeys ?? [])
const openedModules = computed(() => modules.value.filter((m) => m.status === 'OPENED' || (effectiveStage.value === 'OPENED' && m.selected)))
const openedModulesCount = computed(() => openedModules.value.length)
const remainingModules = computed(() => modules.value.filter((m) => !m.selected && m.status !== 'OPENED'))
const remainingPagesCount = computed(() => remainingModules.value.reduce((sum, m) => sum + (m.pages?.length || 0), 0))
const isIncrementalRetrofitting = computed(() =>
  effectiveStage.value === 'RETROFITTING' && modules.value.some((m) => m.status === 'OPENED'),
)
const incrementalPagesCount = computed(() => {
  const set = new Set(incrementalSelectedKeys.value)
  return modules.value.filter((m) => set.has(m.moduleKey)).reduce((sum, m) => sum + (m.pages?.length || 0), 0)
})
const incrementalCapabilitiesCount = computed(() => {
  const set = new Set(incrementalSelectedKeys.value)
  return modules.value.filter((m) => set.has(m.moduleKey)).reduce((sum, m) => sum + (m.capabilities?.length || 0), 0)
})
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
  if (checkpoint.value?.stage && checkpoint.value.stage !== 'NOT_STARTED') return checkpoint.value.stage
  return 'NOT_STARTED'
})

const showPanel = computed(() => Boolean(
  props.projectCode && (effectiveStage.value !== 'NOT_STARTED' || hasActiveLoopData.value),
))

const reviewIncrement = ref(false)
const pendingPublication = computed(() => effectiveStage.value === 'OPENED' && coverage.value?.ready
  && coverage.value.published < coverage.value.required)
const showOpenReview = computed(() => effectiveStage.value === 'READY_TO_OPEN'
  || (pendingPublication.value && reviewIncrement.value && props.canWrite))
const isOpenedSummaryMode = computed(() => effectiveStage.value === 'OPENED' && !showOpenReview.value && !checkpoint.value?.disconnected)
const showProgressColumn = computed(() => !showOpenReview.value || Boolean(checkpoint.value?.disconnected))

const toolDisplayName = computed(() => {
  return checkpoint.value?.toolLabel?.trim() || 'AI 工具'
})

const isSelectingStage = computed(() => effectiveStage.value === 'SELECTING_MODULES')

const selectedModules = computed(() => modules.value.filter((m) => m.selected))
const openedPagesCount = computed(() => selectedModules.value.reduce((sum, m) => sum + (m.pages?.length || 0), 0))
const openedCapabilitiesCount = computed(() => selectedModules.value.reduce((sum, m) => sum + (m.capabilities?.length || 0), 0))

const queueItems = computed(() => {
  if (checkpoint.value?.queueItems?.length) return checkpoint.value.queueItems
  return [
    { status: 'TODO', title: '配置后端 SDK 与登录态', meta: '待执行' },
    { status: 'TODO', title: '挂载前端页面操作桥', meta: '待执行' },
    { status: 'TODO', title: '扫描系统业务模块', meta: '待执行' },
    { status: 'TODO', title: '按模块接入页面与接口', meta: '待执行' },
  ]
})

const progressPercent = computed(() => checkpoint.value?.progressPercent ?? (props.projectOnline ? 25 : 0))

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

const draftPagesCount = computed(() => {
  const set = new Set(draftSelectedKeys.value)
  return modules.value.filter((m) => set.has(m.moduleKey)).reduce((sum, m) => sum + (m.pages?.length || 0), 0)
})

const draftCapabilitiesCount = computed(() => {
  const set = new Set(draftSelectedKeys.value)
  return modules.value
    .filter((m) => set.has(m.moduleKey))
    .reduce((sum, m) => sum + (m.capabilities?.length || 0), 0)
})

const stepItems = computed(() => {
  const stage = effectiveStage.value
  const activeStepNumber =
    stage === 'NOT_STARTED' || stage === 'CONNECTING'
      ? 1
      : stage === 'SELECTING_MODULES'
        ? 2
        : stage === 'RETROFITTING' || stage === 'AWAITING_RISK_CONFIRM'
          ? 3
          : stage === 'READY_TO_OPEN'
            ? 4
            : 5
  const defs = [
    { index: 1, title: '连接服务', subtitle: '后端 SDK 与登录态' },
    { index: 2, title: '选择模块', subtitle: '确认要接入的业务' },
    { index: 3, title: '自动接入', subtitle: '页面操作与后端接口' },
    { index: 4, title: '确认开放', subtitle: '核对规则并开放使用' },
  ]
  return defs.map((d) => ({
    ...d,
    state: d.index < activeStepNumber ? 'done' : d.index === activeStepNumber ? 'active' : 'todo',
  }))
})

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
      return { label: '全部已开放', tone: 'success' }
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
      return '编译自检与契约同步已通过'
    case 'OPENED':
      return '员工页面助手与 MCP 已生效'
    default:
      return ''
  }
})

const bannerModel = computed(() => {
  if (checkpoint.value?.disconnected) {
    const mins = checkpoint.value.disconnectTimeoutMinutes || 5
    return {
      tone: 'warning',
      tag: '连接已断开',
      title: `超过 ${mins} 分钟未收到 ${toolDisplayName.value} 进度心跳。`,
      detail: '已选模块与改造进度已保存在平台，复制接续提示词发给新对话即可从断点继续。',
    }
  }
  switch (effectiveStage.value) {
    case 'NOT_STARTED':
      return {
        tone: 'neutral',
        tag: '下一步',
        title: `把接入说明发给 ${toolDisplayName.value} 开始自动接入。`,
        detail: '服务接通后会自动扫描系统业务模块，并在此同步进度。',
      }
    case 'CONNECTING':
      return {
        tone: 'brand',
        tag: '自动执行中',
        title: `${toolDisplayName.value} 正在配置 SDK 并分析工程代码。`,
        detail: '无需人工操作，扫描完成后将在右侧列出业务模块卡片供你勾选。',
      }
    case 'SELECTING_MODULES':
      return {
        tone: 'warning',
        tag: '待你选择',
        title: '请确认本次要接入的业务模块。',
        detail: `可直接在右侧点选模块卡片并确认，也可在 ${toolDisplayName.value} 对话中直接回复。`,
      }
    case 'AWAITING_RISK_CONFIRM':
      return {
        tone: 'warning',
        tag: '待你确认',
        title: `发现 ${pendingRisks.value.length} 项拿不准是否开放的敏感写接口。`,
        detail: '请在对应模块卡片上选择「跳过该接口」或「保留（需审批）」，其他常规模块无需干预。',
      }
    case 'RETROFITTING':
      return {
        tone: 'brand',
        tag: '自动接入中',
        title: `${toolDisplayName.value} 正在按所选模块补齐页面操作与后端接口。`,
        detail: '常规只读与单据模块将一鼓作气改完并自检，全部就绪后会通知你确认开放。',
      }
    case 'READY_TO_OPEN':
      return {
        tone: 'success',
        tag: '待确认开放',
        title: '所选业务模块已全部就绪。',
        detail: '请核对下方「提交类操作确认方式」，点击「确认并开放使用」后正式对员工生效。',
      }
    case 'OPENED':
      return {
        tone: 'success',
        tag: '已开放使用',
        title: '业务模块已正式开放。',
        detail: '员工现在可以在系统页面助手或自己的 AI 工具中跨页面查询与代办业务。',
      }
    default:
      return { tone: 'neutral', tag: '状态', title: '', detail: '' }
  }
})

const moduleHeaderSubtitle = computed(() => {
  switch (effectiveStage.value) {
    case 'NOT_STARTED':
      return '连接启动后将在此展示识别到的业务模块卡片'
    case 'CONNECTING':
      return `${toolDisplayName.value} 正在扫描路由与接口，即将生成模块卡片`
    case 'SELECTING_MODULES':
      return `已识别 ${modules.value.length} 个业务模块，点击卡片即可勾选或取消`
    case 'READY_TO_OPEN':
    case 'OPENED':
      return `已接入 ${selectedModulesCount.value} 个业务模块（共 ${modules.value.length} 个候选模块）`
    default:
      return `正在按批接入所选的 ${selectedModulesCount.value} 个业务模块`
  }
})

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
  if (!policiesDirty.value) {
    for (const op of view.writeOperations ?? []) {
      draftPolicies[op.targetKey] = op.policy
    }
  }
  maybeApplyInitialExpandModule(view)
}

async function loadCheckpoint(manual = false) {
  const targetProject = props.projectCode?.trim()
  if (!targetProject) return
  if (manual) loading.value = true
  try {
    const data = await getProjectOnboardingCheckpoint(targetProject)
    if (props.projectCode?.trim() !== targetProject) return
    checkpoint.value = data
    syncDraftsFromView(data)
  } catch {
    // Keep existing snapshot on transient network hiccup
  } finally {
    if (manual) loading.value = false
  }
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

function isPageLit(mod: OnboardingModuleCard, page: OnboardingPageSummary): boolean {
  return page.status === 'DONE' || page.status === 'OPENED' || mod.status === 'DONE' || mod.status === 'OPENED'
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
  if (!props.projectCode || draftSelectedKeys.value.length === 0) return
  submittingSelection.value = true
  try {
    const updated = await updateOnboardingModuleSelection(props.projectCode, {
      selectedModuleKeys: [...draftSelectedKeys.value],
      confirmStart: true,
      expectedRevision: checkpoint.value?.revision,
    })
    selectionDirty.value = false
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(`已确认接入 ${draftSelectedKeys.value.length} 个业务模块`)
  } finally {
    submittingSelection.value = false
  }
}

async function handleConfirmIncrementalSelection() {
  if (!props.projectCode || incrementalSelectedKeys.value.length === 0) return
  submittingSelection.value = true
  try {
    const combinedKeys = [
      ...openedModules.value.map((m) => m.moduleKey),
      ...incrementalSelectedKeys.value,
    ]
    const addedCount = incrementalSelectedKeys.value.length
    const updated = await updateOnboardingModuleSelection(props.projectCode, {
      selectedModuleKeys: combinedKeys,
      confirmStart: true,
      expectedRevision: checkpoint.value?.revision,
    })
    incrementalExpanding.value = false
    incrementalSelectedKeys.value = []
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(`已发起增量接入 ${addedCount} 个模块，请复制增量提示词交给 AI 工具继续`)
    resumeDialogVisible.value = true
  } catch (err: unknown) {
    const status = (err as { response?: { status?: number } })?.response?.status
    if (status === 409) {
      ElMessage.warning('接入进度刚刚已更新，正在刷新最新状态，请重试')
      await loadCheckpoint(false)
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
  if (!props.projectCode || resolvingRiskKey.value) return
  resolvingRiskKey.value = itemKey
  try {
    const updated = await resolveOnboardingRiskDecision(props.projectCode, {
      itemKey,
      resolution,
      expectedRevision: checkpoint.value?.revision,
    })
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success(resolution === 'SKIP' ? '已跳过该敏感接口' : '已保留该接口并设为需审批')
  } catch (err: unknown) {
    const status = (err as { response?: { status?: number } })?.response?.status
    if (status === 409) {
      ElMessage.warning('接入进度刚刚已更新，正在刷新最新状态，请稍后再试')
      await loadCheckpoint(false)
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

async function handleConfirmAndOpen() {
  if (!props.projectCode || coverage.value?.ready === false) return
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
      expectedRevision: checkpoint.value?.revision,
    })
    policiesDirty.value = false
    reviewIncrement.value = false
    checkpoint.value = updated
    syncDraftsFromView(updated)
    ElMessage.success('所选业务模块已确认开放')
    emit('opened', updated)
  } catch (err) {
    const message = (err as { response?: { data?: { message?: string } } })?.response?.data?.message
    ElMessage.error(message || '未确认开放，请核对当前契约、员工发布与待审核改动')
    await loadCheckpoint(false)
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

function goToPageAccessCenter(moduleKey?: string) {
  detailDialogVisible.value = false
  router.push({
    name: 'PageAssistantWizard',
    params: { projectCode: props.projectCode },
    query: moduleKey ? { module: moduleKey } : undefined,
  })
}

function goToCapabilities() {
  const pid = checkpoint.value?.project?.projectId
  if (pid) {
    router.push(projectCapabilityWorkspaceLocation({ id: pid, projectCode: props.projectCode }))
  } else {
    router.push({ path: '/business-capabilities/java-methods', query: { projectCode: props.projectCode } })
  }
}

function goToMcpHub() {
  router.push({ path: '/mcp-hub', query: { projectCode: props.projectCode } })
}

function setupPolling() {
  clearPolling()
  if (!props.active || !props.projectCode) return
  pollTimer = setInterval(() => {
    if (!props.active || effectiveStage.value === 'OPENED') return
    loadCheckpoint(false)
  }, 5000)
}

function clearPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

watch(
  () => (showPanel.value ? effectiveStage.value : null),
  (stage) => {
    emit('stage-change', stage)
  },
  { immediate: true },
)

watch(
  () => props.projectCode,
  () => {
    selectionDirty.value = false
    policiesDirty.value = false
    openedModulesExpanded.value = false
    incrementalExpanding.value = false
    incrementalSelectedKeys.value = []
    reviewIncrement.value = false
    checkpoint.value = null
    loadCheckpoint(true)
    setupPolling()
  },
)

watch(
  () => props.active,
  (isActive) => {
    if (isActive) {
      loadCheckpoint(false)
      setupPolling()
    } else {
      clearPolling()
    }
  },
)

onMounted(() => {
  loadCheckpoint(true)
  setupPolling()
})

onBeforeUnmount(() => {
  clearPolling()
})
</script>

<style scoped lang="scss">
.onboarding-loop {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.onboarding-coverage {
  padding: 12px 16px;
  overflow-wrap: anywhere;
  summary { cursor: pointer; line-height: 1.8; }
  strong { margin-right: 12px; }
  ul { list-style: none; margin: 0; padding: 0; max-height: 320px; overflow: auto; }
  li { padding: 8px 0; border-top: 1px solid var(--border-subtle); }
  small { display: block; color: var(--text-secondary); }
}

.onboarding-loop__steps-card {
  padding: 12px 16px;
}

.onboarding-steps {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.onboarding-steps__item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px solid transparent;
  transition: background var(--motion-duration-fast) var(--motion-easing-standard),
    border-color var(--motion-duration-fast) var(--motion-easing-standard);

  &[data-state='active'] {
    background: var(--surface-glass-selected);
    border-color: var(--border-focus);
  }

  &[data-state='done'] {
    background: var(--surface-glass-inset);
    border-color: var(--border-subtle);
  }
}

.onboarding-steps__badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 24px;
  height: 24px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 700;
  background: var(--surface-hover);
  color: var(--text-muted);

  .onboarding-steps__item[data-state='active'] & {
    background: var(--brand-primary);
    color: var(--text-on-brand);
  }

  .onboarding-steps__item[data-state='done'] & {
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.onboarding-steps__copy {
  display: flex;
  flex-direction: column;
  min-width: 0;

  strong {
    font-size: 13px;
    font-weight: 600;
    color: var(--text-primary);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  small {
    font-size: 12px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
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

  &[data-tone='brand'] {
    border-color: var(--border-focus);
  }

  &[data-tone='success'] {
    border-color: var(--status-success);
  }
}

.onboarding-banner__main {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1 1 360px;
}

.onboarding-banner__pill {
  flex-shrink: 0;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  background: var(--status-neutral-soft);
  color: var(--text-secondary);

  .onboarding-banner[data-tone='warning'] & {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  .onboarding-banner[data-tone='brand'] & {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  .onboarding-banner[data-tone='success'] & {
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.onboarding-banner__text {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
    margin-right: 6px;
  }
}

.onboarding-banner__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.onboarding-grid {
  display: grid;
  grid-template-columns: 310px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.onboarding-grid--single {
  grid-template-columns: minmax(0, 1fr);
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

.onboarding-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  background: var(--status-neutral-soft);
  color: var(--text-secondary);

  &[data-tone='brand'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  &[data-tone='warning'] {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &[data-tone='success'] {
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.onboarding-status-pill__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
  background: currentColor;
}

.onboarding-meter {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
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

.onboarding-subblock {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.onboarding-subblock__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: var(--text-muted);

  small {
    font-weight: 400;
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

.onboarding-empty-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  gap: 6px;
  min-height: 190px;
  padding: 24px;
  border-radius: var(--radius-lg);
  border: 1px dashed var(--border-readable);
  background: var(--surface-glass-inset);

  strong {
    font-size: 14px;
    color: var(--text-primary);
  }

  p {
    margin: 0;
    max-width: 440px;
    font-size: 13px;
    line-height: 1.6;
    color: var(--text-muted);
  }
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

.module-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-glass-inset);
  transition: border-color var(--motion-duration-fast) var(--motion-easing-standard),
    background var(--motion-duration-fast) var(--motion-easing-standard),
    transform var(--motion-duration-fast) var(--motion-easing-standard);

  &.is-selectable {
    cursor: pointer;

    &:hover {
      border-color: var(--border-focus);
    }

    &:focus-visible {
      outline: none;
      box-shadow: var(--focus-ring);
    }
  }

  &.is-selected {
    background: var(--surface-glass-selected);
    border-color: var(--border-focus);
  }

  &.is-muted {
    opacity: 0.58;
  }

  &.has-risk {
    border-color: var(--status-warning);
  }
}

.module-card--skeleton {
  min-height: 112px;
  justify-content: center;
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

  &--meta {
    width: 66%;
  }
}

.skeleton-chips {
  display: flex;
  gap: 6px;
}

.skeleton-chip {
  width: 64px;
  height: 20px;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
}

.module-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.module-card__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;

  h4 {
    margin: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.module-card__check {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: var(--radius-sm);
  border: 1.5px solid var(--border-readable);
  background: var(--surface-glass-control);
  font-size: 12px;
  font-weight: 700;
  color: var(--text-on-brand);
  flex-shrink: 0;

  &.is-checked {
    border-color: var(--brand-primary);
    background: var(--brand-primary);
  }
}

.module-card__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.module-card__badge {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  background: var(--status-neutral-soft);
  color: var(--text-muted);

  &[data-tone='brand'] {
    background: var(--surface-reading-current);
    color: var(--brand-on-surface);
  }

  &[data-tone='success'] {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &[data-tone='warning'] {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }
}

.module-card__detail-btn {
  padding: 2px 6px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  font-size: 12px;
  color: var(--text-link);
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--focus-ring);
  }
}

.module-card__counts {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 12px;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
  }
}

.module-card__summary {
  color: var(--text-muted);
}

.module-card__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.module-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  background: var(--surface-hover);
  color: var(--text-secondary);

  i {
    font-style: normal;
    font-weight: 700;
  }

  &[data-ready='true'] {
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &[data-unonboarded='true'] {
    background: var(--surface-glass-inset);
    color: var(--text-muted);
    border: 1px dashed var(--border-subtle);
  }
}

.module-chip__unonboarded {
  font-style: normal;
  font-size: 11px;
  font-weight: 600;
  color: var(--text-muted);
}

.module-card__recommend-tag {
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 600;
  background: var(--surface-reading-current);
  color: var(--brand-on-surface);
  white-space: nowrap;
  flex-shrink: 0;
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
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  background: var(--status-warning-soft);
  border: 1px solid var(--status-warning);
}

.module-risk-box__copy {
  strong {
    display: block;
    font-size: 12px;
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

.onboarding-open-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
}

.onboarding-open-panel__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;

  h4 {
    margin: 0;
    font-size: 14px;
    font-weight: 600;
    color: var(--text-primary);
  }

  span {
    font-size: 12px;
    color: var(--text-muted);
  }
}

.onboarding-policy-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.onboarding-policy-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 10px;
  border-radius: var(--radius-md);
  background: var(--surface-hover);
}

.onboarding-policy-list__label {
  display: flex;
  flex-direction: column;
  gap: 2px;

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }

  small {
    font-size: 12px;
    color: var(--text-muted);
  }
}

.onboarding-policy-select {
  width: min(310px, 100%);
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
  .onboarding-steps {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .onboarding-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .onboarding-module-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
