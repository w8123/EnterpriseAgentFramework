<template>
  <div class="retrofit-records-page project-workbench-page workbench-page--list">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="project"
      :title="`AI 改造记录 · ${projectMeta?.projectName || projectCode}`"
      description="查看 WorkBuddy、Codex、Claude Code 等 AI 工具汇报的改造方案与变更边界，实时核对平台能力契约并推进上线。"
    >
      <template #actions>
        <LiquidGlassButton :loading="loading" @click="reload">刷新</LiquidGlassButton>
        <el-tooltip
          v-if="projectMeta?.sdkBacked && canWrite"
          :content="projectMeta.instanceOnline ? '业务实例在线，立即拉取最新 SDK 能力声明并刷新对账' : '当前未检测到在线实例，请确认业务服务已用新代码启动'"
          placement="bottom"
        >
          <LiquidGlassButton :loading="syncingSdk" @click="handleSdkSync(selectedRecord?.recordCode)">
            触发 SDK 同步
          </LiquidGlassButton>
        </el-tooltip>
        <AiHandoffButton
          scenario="capability-retrofit"
          :context="{ projectCode }"
          missing-hint="当前项目还没有设置项目编码。"
        />
      </template>
    </PageHeader>

    <LiquidGlassNotice v-if="loadError" type="error" :title="loadError">
      <template #actions>
        <LiquidGlassButton size="small" :loading="loading" @click="reload">重试</LiquidGlassButton>
      </template>
    </LiquidGlassNotice>

    <LiquidGlassCard
      v-else-if="!loading && isCompletelyEmpty"
      source="wallpaper"
      class="empty-guide-card workbench-list-surface"
    >
      <div class="empty-guide-inner">
        <div class="empty-guide-head">
          <h2>还没有 AI 改造记录</h2>
          <p class="muted">
            无需在此填写工单或领取任务码。直接在你已连接平台的 AI 编程工具（WorkBuddy、Codex、Claude Code、Cursor、TRAE 等）中提出改造需求，AI 完成方案盘点或代码改造后会自动把方案档案与涉及能力汇报到这里。
          </p>
        </div>

        <ol class="empty-steps" aria-label="AI 改造协作流程">
          <li class="empty-step-card">
            <span class="step-badge">1</span>
            <div class="step-body">
              <strong>在你的 AI 工具中直接对话</strong>
              <span class="muted">打开本地业务代码仓库，直接告诉 AI 想开放哪些业务操作，或让它先做一次只读盘点方案。</span>
            </div>
          </li>
          <li class="empty-step-card">
            <span class="step-badge">2</span>
            <div class="step-body">
              <strong>对话内确认并完成本地改造</strong>
              <span class="muted">在聊天中确认范围后，AI 修改代码添加能力声明（或整理 OpenAPI）、运行测试，并调用平台工具汇报改造记录。</span>
            </div>
          </li>
          <li class="empty-step-card">
            <span class="step-badge">3</span>
            <div class="step-body">
              <strong>平台实时对账与一键上线</strong>
              <span class="muted">平台自动核对每项能力的同步状态与读写一致性，你在此审阅方案、核对接纳并一键发布给员工 AI 工具。</span>
            </div>
          </li>
        </ol>

        <div class="empty-guide-actions">
          <AiHandoffButton
            scenario="capability-retrofit"
            type="primary"
            label="连接 AI 工具 / 查看示例说辞"
            :context="{ projectCode }"
            missing-hint="当前项目还没有设置项目编码。"
          />
          <LiquidGlassButton :loading="loading" @click="reload">刷新记录</LiquidGlassButton>
        </div>
      </div>
    </LiquidGlassCard>

    <section v-else class="records-workspace workbench-list-surface" aria-label="AI 改造记录工作区">
      <div class="filter-header-stack">
        <div class="status-pills" role="tablist" aria-label="按落地状态筛选">
          <button
            v-for="pill in statusPills"
            :key="pill.key"
            type="button"
            role="tab"
            class="status-pill-btn"
            :class="{ 'is-active': deliveryFilter === pill.key }"
            :aria-selected="deliveryFilter === pill.key"
            @click="selectDeliveryFilter(pill.key)"
          >
            <span>{{ pill.label }}</span>
            <span class="pill-count">{{ pill.count }}</span>
          </button>

          <button
            v-if="summary.archived > 0 || includeArchived"
            type="button"
            class="status-pill-btn archive-pill-btn"
            :class="{ 'is-active': includeArchived }"
            :aria-pressed="includeArchived"
            @click="toggleIncludeArchived"
          >
            <span>含已归档</span>
            <span class="pill-count">{{ summary.archived }}</span>
          </button>
        </div>

        <LiquidGlassFilterBar :loading="loading" query-label="筛选" @query="applyFilters" @reset="resetFilters">
          <LiquidGlassInput
            v-model="keywordDraft"
            clearable
            placeholder="搜索改造标题、需求目标、能力名、代码文件或提交人"
            aria-label="搜索改造记录"
            @clear="applyFilters"
          />
          <LiquidGlassSelect
            v-model="toolFilter"
            clearable
            placeholder="全部 AI 工具"
            aria-label="按 AI 工具筛选"
            dropdown-title="AI 编程工具"
            @change="applyFilters"
          >
            <el-option
              v-for="tool in availableToolOptions"
              :key="tool.value"
              :label="tool.label"
              :value="tool.value"
            />
          </LiquidGlassSelect>
          <LiquidGlassSelect
            v-model="stageFilter"
            clearable
            placeholder="全部阶段"
            aria-label="按阶段筛选"
            dropdown-title="改造阶段"
            @change="applyFilters"
          >
            <el-option label="已实施改造" value="IMPLEMENTED" />
            <el-option label="方案评估" value="PLANNED" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </div>

      <div class="records-split">
        <LiquidGlassCard source="wallpaper" class="timeline-pane" aria-label="改造记录列表">
          <div class="pane-head">
            <h2>改造时间线</h2>
            <span class="muted small">共 {{ records.length }} 条</span>
          </div>

          <LiquidGlassEmptyState
            v-if="!loading && !records.length"
            title="没有匹配的改造记录"
            description="尝试调整筛选条件或清空搜索关键词。"
          >
            <template #actions>
              <LiquidGlassButton size="small" @click="resetFilters">重置筛选</LiquidGlassButton>
            </template>
          </LiquidGlassEmptyState>

          <ul v-else class="timeline-list">
            <li v-for="item in records" :key="item.recordCode">
              <button
                type="button"
                class="timeline-card"
                :class="{ 'is-selected': item.recordCode === selectedRecordCode, 'is-archived': item.archived }"
                :aria-current="item.recordCode === selectedRecordCode ? 'true' : undefined"
                @click="selectRecord(item.recordCode)"
              >
                <div class="timeline-card__top">
                  <div class="timeline-badges">
                    <el-tag size="small" :type="deliveryStatusTagType(item.deliveryStatus)">
                      {{ deliveryStatusLabel(item.deliveryStatus) }}
                    </el-tag>
                    <el-tag v-if="item.hasRiskDowngrade" size="small" type="danger" effect="plain">
                      读写不一致
                    </el-tag>
                    <el-tag v-if="item.archived" size="small" type="info" effect="plain">
                      已归档
                    </el-tag>
                  </div>
                  <span v-if="item.revision > 1" class="revision-pill">v{{ item.revision }}</span>
                </div>

                <strong class="timeline-card__title">{{ item.title }}</strong>
                <p class="timeline-card__objective muted">{{ item.objective }}</p>

                <div class="timeline-card__meta">
                  <span class="cap-summary">{{ capabilitySummaryText(item.stats, item.stage) }}</span>
                  <span class="provenance-meta">
                    <span class="tool-chip">{{ toolDisplayName(item.toolKind, item.toolLabel) }}</span>
                    <span>{{ item.createdBy }} · {{ formatRecordTime(item.updatedAt || item.createdAt) }}</span>
                  </span>
                </div>
              </button>
            </li>
          </ul>
        </LiquidGlassCard>

        <LiquidGlassCard v-if="selectedRecord" source="wallpaper" class="detail-pane" aria-label="改造记录详情">
          <header class="detail-header">
            <div class="detail-title-group">
              <div class="detail-badges">
                <el-tag size="small" :type="deliveryStatusTagType(selectedRecord.deliveryStatus)">
                  {{ deliveryStatusLabel(selectedRecord.deliveryStatus) }}
                </el-tag>
                <el-tag size="small" effect="plain" type="info">
                  {{ stageLabel(selectedRecord.stage) }}
                </el-tag>
                <el-tag size="small" effect="plain" type="info">
                  {{ modeLabel(selectedRecord.mode) }}
                </el-tag>
                <code class="record-code-chip">{{ selectedRecord.recordCode }}</code>
                <span v-if="selectedRecord.revision > 1" class="muted small">修订 v{{ selectedRecord.revision }}</span>
              </div>
              <h2>{{ selectedRecord.title }}</h2>
            </div>

            <div class="detail-header-actions">
              <AiHandoffButton
                scenario="retrofit-record-followup"
                size="small"
                label="让 AI 继续完善"
                :context="{
                  projectCode,
                  recordCode: selectedRecord.recordCode,
                  title: selectedRecord.title,
                }"
              />
              <LiquidGlassButton v-if="canWrite" size="small" @click="openNoteEditor">
                {{ editingNote ? '收起备注' : (selectedRecord.reviewerNote ? '编辑备注' : '评审备注') }}
              </LiquidGlassButton>
              <LiquidGlassButton
                v-if="canWrite"
                size="small"
                :loading="patchingGovernance"
                @click="toggleArchiveSelected"
              >
                {{ selectedRecord.archived ? '取消归档' : '归档' }}
              </LiquidGlassButton>
            </div>
          </header>

          <div class="provenance-strip">
            <span>
              AI 工具：<strong>{{ toolDisplayName(selectedRecord.toolKind, selectedRecord.toolLabel) }}</strong>
              <template v-if="selectedRecord.toolLabel && selectedRecord.toolLabel !== toolDisplayName(selectedRecord.toolKind, selectedRecord.toolLabel)">
                （{{ selectedRecord.toolLabel }}）
              </template>
            </span>
            <span>提交人：<strong>{{ selectedRecord.createdBy }}</strong></span>
            <span>最近更新：{{ formatRecordTime(selectedRecord.updatedAt || selectedRecord.createdAt) }}</span>
            <span v-if="selectedRecord.gitBranch || selectedRecord.gitCommit">
              代码版本：
              <code>
                {{ [selectedRecord.gitBranch, selectedRecord.gitCommit?.slice(0, 10)].filter(Boolean).join(' @ ') }}
              </code>
            </span>
            <span v-if="selectedRecord.lastSdkSync?.status">
              最近同步：
              <el-tag
                size="small"
                effect="plain"
                :type="selectedRecord.lastSdkSync.status === 'PASS' ? 'success' : 'warning'"
              >
                {{ selectedRecord.lastSdkSync.status === 'PASS' ? '同步成功' : '同步失败' }}
              </el-tag>
            </span>
          </div>

          <LiquidGlassNotice
            v-if="selectedRecord.nextAction && selectedRecord.nextAction.kind !== 'NONE'"
            :type="nextActionNoticeType(selectedRecord.nextAction.tone)"
            :title="nextActionTitle(selectedRecord.nextAction.kind)"
            :description="selectedRecord.nextAction.message"
          >
            <template #actions>
              <LiquidGlassButton
                v-if="selectedRecord.nextAction.kind === 'TRIGGER_SDK_SYNC' && canWrite"
                size="small"
                type="primary"
                :loading="syncingSdk"
                @click="handleSdkSync(selectedRecord.recordCode)"
              >
                立即触发 SDK 同步
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="selectedRecord.nextAction.kind === 'IMPORT_HTTP_API'"
                size="small"
                type="primary"
                @click="goHttpApiSources"
              >
                去导入 HTTP API
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="selectedRecord.nextAction.kind === 'REVIEW_CAPABILITIES' || selectedRecord.nextAction.kind === 'FIX_CONTRACT_MISMATCH'"
                size="small"
                type="primary"
                @click="goCapabilityChanges"
              >
                去核对业务能力
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="selectedRecord.nextAction.kind === 'REVIEW_PAGES' || selectedRecord.nextAction.kind === 'VERIFY_PAGES'"
                size="small"
                type="primary"
                @click="goPageManagement()"
              >
                去页面管理核对
              </LiquidGlassButton>
              <LiquidGlassButton
                v-else-if="selectedRecord.nextAction.kind === 'PUBLISH_TO_MCP'"
                size="small"
                @click="goWorkflowList"
              >
                去编排 Workflow
              </LiquidGlassButton>
            </template>
          </LiquidGlassNotice>

          <section v-if="acceptedCapabilities.length" class="inset-panel publish-panel" aria-label="发布给员工 AI 工具">
            <div class="publish-panel__head">
              <div>
                <h3>开放给员工 AI 工具</h3>
                <p class="muted small">
                  本次改造已有 {{ acceptedCapabilities.length }} 项能力通过核对接纳（其中 {{ selectedRecord.stats.publishedCount }} 项已开放至员工 MCP）。可将已接纳能力一键加入员工 MCP 服务并发布新版本。
                </p>
              </div>
              <LiquidGlassButton size="small" @click="goWorkflowList">去编排 Workflow</LiquidGlassButton>
            </div>
            <p v-if="!canPublish" class="muted small">当前账号没有管理 MCP 对外发布的权限，请联系管理员或管理人员发布。</p>
            <p v-else-if="!recordReady" class="muted small">请先核对改造记录状态和读写风险，归档或存在风险降级的记录不能发布。</p>
            <div v-else class="publish-controls">
              <LiquidGlassSelect
                v-model="publicationId"
                placeholder="选择目标员工 MCP 服务"
                aria-label="选择目标员工 MCP 服务"
                dropdown-title="员工 MCP 服务"
                :loading="publicationsLoading"
                :disabled="publishing"
                class="publish-select"
              >
                <el-option
                  v-for="publication in publications"
                  :key="publication.id"
                  :label="publication.name"
                  :value="publication.id"
                />
              </LiquidGlassSelect>
              <LiquidGlassButton
                type="primary"
                :loading="publishing"
                :disabled="!publicationId || loading || !!loadError"
                @click="publishAcceptedToMcp"
              >
                加入并发布新版本
              </LiquidGlassButton>
            </div>
            <p v-if="publishMessage" class="muted small" role="status">{{ publishMessage }}</p>
          </section>

          <section class="detail-block" aria-label="改造需求与技术方案">
            <div class="plan-grid">
              <div class="inset-panel">
                <h3>改造需求目标</h3>
                <p class="prose-text">{{ selectedRecord.objective }}</p>
              </div>
              <div class="inset-panel">
                <h3>改造方案与设计说明</h3>
                <p class="prose-text">{{ selectedRecord.planSummary }}</p>
              </div>
            </div>

            <div v-if="editingNote || selectedRecord.reviewerNote" class="inset-panel note-panel">
              <div class="block-heading">
                <h3>团队评审备注</h3>
                <span v-if="selectedRecord.reviewerUpdatedBy" class="muted small">
                  {{ selectedRecord.reviewerUpdatedBy }} · {{ formatRecordTime(selectedRecord.reviewerUpdatedAt) }}
                </span>
              </div>
              <template v-if="editingNote && canWrite">
                <el-input
                  v-model="noteDraft"
                  type="textarea"
                  :rows="2"
                  maxlength="2000"
                  show-word-limit
                  placeholder="补充架构评审结论、审批要求或上线注意事项"
                  aria-label="团队评审备注"
                />
                <div class="note-actions">
                  <LiquidGlassButton size="small" type="primary" :loading="patchingGovernance" @click="saveReviewerNote">
                    保存备注
                  </LiquidGlassButton>
                  <LiquidGlassButton
                    v-if="selectedRecord.reviewerNote"
                    size="small"
                    :loading="patchingGovernance"
                    @click="clearReviewerNote"
                  >
                    清空备注
                  </LiquidGlassButton>
                  <LiquidGlassButton size="small" @click="editingNote = false">取消</LiquidGlassButton>
                </div>
              </template>
              <p v-else class="prose-text">{{ selectedRecord.reviewerNote }}</p>
            </div>

            <div v-if="selectedRecord.excludedItems?.length" class="inset-panel excluded-panel">
              <div class="block-heading">
                <h3>明确排除的不开放边界（{{ selectedRecord.excludedItems.length }}）</h3>
                <span class="muted small">经扫描评估后刻意排除的高危或内部操作</span>
              </div>
              <ul class="excluded-list">
                <li v-for="excluded in selectedRecord.excludedItems" :key="excluded.target" class="excluded-row">
                  <div class="excluded-row__target">
                    <strong v-if="excluded.title">{{ excluded.title }}</strong>
                    <code>{{ excluded.target }}</code>
                  </div>
                  <div class="excluded-row__reason">
                    <span>{{ excluded.reason }}</span>
                    <span v-if="excluded.risk" class="risk-text">风险：{{ excluded.risk }}</span>
                  </div>
                </li>
              </ul>
            </div>
          </section>

          <section class="detail-block" aria-label="涉及业务能力与平台实时对账">
            <div class="block-heading">
              <div>
                <h3>涉及业务能力 · 平台实时对账（{{ selectedRecord.capabilities.length }}）</h3>
                <p class="muted small">
                  左侧为 AI 汇报的预期设计，右侧为平台当前实时核验的同步状态、实际读写级别与员工 MCP 开放归属。
                </p>
              </div>
              <LiquidGlassButton v-if="selectedRecord.capabilities.length" size="small" @click="goCapabilityChanges">
                去业务能力核对
              </LiquidGlassButton>
            </div>

            <LiquidGlassEmptyState
              v-if="!selectedRecord.capabilities.length"
              title="本条记录未声明后端业务能力"
              :description="pageRelatedAssets.length ? '本次为前端页面与动作改造，请在下方核对页面实时状态。' : '当前为纯方案评估或非能力类基建改造记录。'"
            />

            <el-table
              v-else
              :data="selectedRecord.capabilities"
              row-key="name"
              class="capabilities-table"
            >
              <el-table-column label="能力与代码位置" min-width="230">
                <template #default="{ row }">
                  <div class="cap-title-line">
                    <strong>{{ row.title }}</strong>
                    <el-tag v-if="row.kind === 'HTTP_API'" size="small" effect="plain" type="info">HTTP API</el-tag>
                  </div>
                  <div><code class="small">{{ row.name }}</code></div>
                  <div v-if="row.symbol || row.sourceFile" class="muted small mono-line">
                    {{ row.symbol || row.sourceFile }}
                  </div>
                  <div v-if="row.path" class="muted small mono-line">
                    {{ [row.httpMethod, row.path].filter(Boolean).join(' ') }}
                  </div>
                  <div v-if="row.description" class="muted small cap-desc">{{ row.description }}</div>
                </template>
              </el-table-column>

              <el-table-column label="读写与身份要求" min-width="170">
                <template #default="{ row }">
                  <div class="tag-cluster">
                    <el-tag size="small" effect="plain" :type="sideEffectTagType(row.sideEffect)">
                      {{ sideEffectLabel(row.sideEffect) }}
                    </el-tag>
                    <el-tag v-if="row.businessIdentityRequired" size="small" effect="plain" type="info">
                      需本人身份
                    </el-tag>
                  </div>
                  <div
                    v-if="row.contractMismatch && row.mismatchMessage"
                    class="mismatch-alert"
                    :class="{ 'is-danger': row.riskDowngrade }"
                  >
                    {{ row.mismatchMessage }}
                  </div>
                </template>
              </el-table-column>

              <el-table-column label="改造说明 / 风险" min-width="210">
                <template #default="{ row }">
                  <div v-if="row.designNote" class="small">{{ row.designNote }}</div>
                  <div v-if="row.risk" class="small risk-text">{{ row.risk }}</div>
                  <span v-if="!row.designNote && !row.risk" class="muted small">—</span>
                </template>
              </el-table-column>

              <el-table-column label="平台实时状态" min-width="180">
                <template #default="{ row }">
                  <div class="tag-cluster">
                    <el-tag size="small" :type="platformStateTagType(row.platformState)">
                      {{ platformStateLabel(row.platformState) }}
                    </el-tag>
                  </div>
                  <div v-if="row.publishedMcps?.length" class="published-mcp-list">
                    <span
                      v-for="mcp in row.publishedMcps"
                      :key="mcp.id"
                      class="published-mcp-chip"
                    >
                      已开放：{{ mcp.name }}
                    </span>
                  </div>
                </template>
              </el-table-column>

              <el-table-column label="操作" width="96">
                <template #default="{ row }">
                  <LiquidGlassButton size="small" @click="goInspectCapability(row)">
                    去查看
                  </LiquidGlassButton>
                </template>
              </el-table-column>
            </el-table>
          </section>

          <section
            v-if="pageRelatedAssets.length"
            class="detail-block"
            aria-label="涉及前端页面与动作实时对账"
          >
            <div class="block-heading">
              <div>
                <h3>涉及前端页面与动作 · 平台实时对账（{{ pageRelatedAssets.length }}）</h3>
                <p class="muted small">
                  实时核对页面上报登记、页面动作效果审核及真实浏览器调试验证状态。
                </p>
              </div>
              <LiquidGlassButton size="small" @click="goPageManagement()">
                去页面管理
              </LiquidGlassButton>
            </div>

            <el-table
              :data="pageRelatedAssets"
              row-key="key"
              class="capabilities-table"
            >
              <el-table-column label="页面 / 动作标识" min-width="240">
                <template #default="{ row }">
                  <div class="cap-title-line">
                    <strong>{{ row.title || row.actualTitle || row.key }}</strong>
                    <el-tag size="small" effect="plain" type="info">{{ relatedAssetKindLabel(row.kind) }}</el-tag>
                  </div>
                  <div><code class="small">{{ row.key }}</code></div>
                </template>
              </el-table-column>

              <el-table-column label="改造说明" min-width="220">
                <template #default="{ row }">
                  <div v-if="row.note" class="small">{{ row.note }}</div>
                  <span v-else class="muted small">—</span>
                </template>
              </el-table-column>

              <el-table-column label="平台实时状态" min-width="170">
                <template #default="{ row }">
                  <el-tag size="small" :type="pageAssetStateTagType(row.platformState, row.verificationState)">
                    {{ pageAssetStateLabel(row.platformState, row.reviewStatus, row.verificationState) }}
                  </el-tag>
                </template>
              </el-table-column>

              <el-table-column label="操作" width="108">
                <template #default="{ row }">
                  <LiquidGlassButton size="small" @click="goInspectPageAsset(row)">
                    去核对
                  </LiquidGlassButton>
                </template>
              </el-table-column>
            </el-table>
          </section>

          <section
            v-if="otherRelatedAssets.length || selectedRecord.tests?.length || selectedRecord.changedFiles?.length"
            class="detail-block"
            aria-label="代码变更与本地验证证据"
          >
            <h3>代码变更与验证证据</h3>

            <div v-if="otherRelatedAssets.length" class="inset-panel">
              <h4>协同改造的关联资产（{{ otherRelatedAssets.length }}）</h4>
              <ul class="evidence-list">
                <li v-for="asset in otherRelatedAssets" :key="`${asset.kind}:${asset.key}`">
                  <el-tag size="small" effect="plain" type="info">{{ relatedAssetKindLabel(asset.kind) }}</el-tag>
                  <strong v-if="asset.title">{{ asset.title }}</strong>
                  <code class="small">{{ asset.key }}</code>
                  <span v-if="asset.note" class="muted small">— {{ asset.note }}</span>
                </li>
              </ul>
            </div>

            <div v-if="selectedRecord.tests?.length" class="inset-panel">
              <h4>本地编译与测试记录（{{ selectedRecord.tests.length }}）</h4>
              <ul class="evidence-list">
                <li v-for="test in selectedRecord.tests" :key="test.name">
                  <el-tag
                    size="small"
                    effect="plain"
                    :type="test.status === 'PASS' ? 'success' : test.status === 'FAIL' ? 'danger' : 'info'"
                  >
                    {{ test.status }}
                  </el-tag>
                  <strong>{{ test.name }}</strong>
                  <code v-if="test.command" class="small">{{ test.command }}</code>
                  <span v-if="test.summary" class="muted small">· {{ test.summary }}</span>
                </li>
              </ul>
            </div>

            <div v-if="selectedRecord.changedFiles?.length" class="inset-panel">
              <div class="block-heading">
                <h4>涉及代码文件（{{ selectedRecord.changedFiles.length }}）</h4>
                <LiquidGlassButton
                  v-if="selectedRecord.changedFiles.length > 8"
                  size="small"
                  @click="showAllFiles = !showAllFiles"
                >
                  {{ showAllFiles ? '收起文件列表' : `展开全部 ${selectedRecord.changedFiles.length} 个文件` }}
                </LiquidGlassButton>
              </div>
              <ul class="file-list">
                <li v-for="file in visibleChangedFiles" :key="file">
                  <code class="small">{{ file }}</code>
                </li>
              </ul>
            </div>
          </section>
        </LiquidGlassCard>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeader from '@/components/common/PageHeader.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassEmptyState,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import {
  getProjectRetrofitRecord,
  listProjectRetrofitRecords,
  patchProjectRetrofitRecord,
  triggerProjectRetrofitSdkSync,
  type ProjectRetrofitRecord,
  type RetrofitCapabilityItem,
  type RetrofitProjectMeta,
  type RetrofitRecordSummaryCounts,
  type RetrofitRelatedAsset,
} from '@/api/projectRetrofitRecords'
import { listAllTools } from '@/api/tool'
import {
  addMcpPublicationItem,
  getMcpPublication,
  listMcpPublications,
  publishMcpPublication,
} from '@/api/mcp'
import { platformSessionUser } from '@/auth/platformSession'
import {
  PLATFORM_PERMISSION_MCP_PUBLICATION_MANAGE,
  PLATFORM_PERMISSION_WRITE,
  hasPlatformPermission,
  hasPlatformResourcePermission,
} from '@/auth/platformAccess'
import { methodReviewQuery, projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'
import type { McpPublication } from '@/types/mcp'
import {
  capabilitySummaryText,
  deliveryStatusLabel,
  deliveryStatusTagType,
  formatRecordTime,
  isPageRelatedAsset,
  matchCatalogToolForCapability,
  modeLabel,
  pageAssetStateLabel,
  pageAssetStateTagType,
  platformStateLabel,
  platformStateTagType,
  relatedAssetKindLabel,
  sideEffectLabel,
  sideEffectTagType,
  stageLabel,
  toolDisplayName,
} from './capabilityRetrofitViewModel'

const route = useRoute()
const router = useRouter()
const projectCode = computed(() => String(route.params.projectCode || ''))

const loading = ref(false)
const loadError = ref('')
const projectMeta = ref<RetrofitProjectMeta | null>(null)
const summary = ref<RetrofitRecordSummaryCounts>({
  total: 0,
  actionRequired: 0,
  live: 0,
  planOnly: 0,
  archived: 0,
  availableTools: [],
})
const records = ref<ProjectRetrofitRecord[]>([])
const selectedRecordCode = ref('')

const deliveryFilter = ref<string>('ALL')
const includeArchived = ref(false)
const keywordDraft = ref('')
const appliedKeyword = ref('')
const toolFilter = ref('')
const stageFilter = ref('')

const editingNote = ref(false)
const noteDraft = ref('')
const patchingGovernance = ref(false)
const syncingSdk = ref(false)
const showAllFiles = ref(false)

const publications = ref<McpPublication[]>([])
const publicationsLoading = ref(false)
const publicationId = ref<number | null>(null)
const publishing = ref(false)
const publishMessage = ref('')

let loadEpoch = 0

const permissions = computed(() => platformSessionUser.value?.permissions)
const canWrite = computed(() => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  PLATFORM_PERMISSION_WRITE,
  'PROJECT',
  null,
  projectCode.value,
))
const canPublish = computed(() => hasPlatformPermission(permissions.value, PLATFORM_PERMISSION_MCP_PUBLICATION_MANAGE))

const hasActiveFilters = computed(() =>
  deliveryFilter.value !== 'ALL'
  || includeArchived.value
  || Boolean(appliedKeyword.value.trim())
  || Boolean(toolFilter.value)
  || Boolean(stageFilter.value))

const isCompletelyEmpty = computed(() =>
  summary.value.total === 0 && summary.value.archived === 0 && !hasActiveFilters.value && records.value.length === 0)

const statusPills = computed(() => [
  { key: 'ALL', label: '全部记录', count: summary.value.total },
  { key: 'ACTION_REQUIRED', label: '待推进', count: summary.value.actionRequired },
  { key: 'LIVE', label: '已上线', count: summary.value.live },
  { key: 'PLAN_ONLY', label: '方案评估', count: summary.value.planOnly },
])

const availableToolOptions = computed(() =>
  summary.value.availableTools.map(kind => ({
    value: kind,
    label: toolDisplayName(kind),
  })))

const selectedRecord = computed(() =>
  records.value.find(item => item.recordCode === selectedRecordCode.value) || null)

const acceptedCapabilities = computed(() =>
  (selectedRecord.value?.capabilities || []).filter(cap => cap.platformState === 'ACCEPTED'))

function readyForPublication(record: ProjectRetrofitRecord) {
  return record.archived === false && record.projectCode === projectCode.value
    && record.projectId === projectMeta.value?.projectId && projectMeta.value?.projectCode === projectCode.value
    && record.hasRiskDowngrade === false && record.stats.riskDowngradeCount === 0
    && record.capabilities.every(cap => cap.riskDowngrade === false)
}
const recordReady = computed(() => selectedRecord.value && readyForPublication(selectedRecord.value))

const pageRelatedAssets = computed(() =>
  (selectedRecord.value?.relatedAssets || []).filter(item => isPageRelatedAsset(item.kind)))

const otherRelatedAssets = computed(() =>
  (selectedRecord.value?.relatedAssets || []).filter(item => !isPageRelatedAsset(item.kind)))

const visibleChangedFiles = computed(() => {
  const files = selectedRecord.value?.changedFiles || []
  return showAllFiles.value ? files : files.slice(0, 8)
})

async function reload() {
  const currentProject = projectCode.value
  if (!currentProject) return
  const requestId = ++loadEpoch
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await listProjectRetrofitRecords(currentProject, {
      includeArchived: includeArchived.value,
      deliveryStatus: deliveryFilter.value === 'ALL' ? undefined : deliveryFilter.value,
      toolKind: toolFilter.value || undefined,
      stage: stageFilter.value || undefined,
      keyword: appliedKeyword.value.trim() || undefined,
      limit: 100,
    })
    if (requestId !== loadEpoch || currentProject !== projectCode.value) return
    projectMeta.value = data.project
    summary.value = data.summary
    records.value = data.items || []

    const requestedCode = typeof route.query.record === 'string' ? route.query.record : ''
    if (selectedRecordCode.value && records.value.some(item => item.recordCode === selectedRecordCode.value)) {
      syncSelectedUiState()
    } else if (requestedCode && records.value.some(item => item.recordCode === requestedCode)) {
      selectRecord(requestedCode)
    } else if (requestedCode && !selectedRecordCode.value) {
      // A direct link must not silently select the first unrelated record on a truncated page.
      const { data: detail } = await getProjectRetrofitRecord(currentProject, requestedCode)
      if (requestId !== loadEpoch || currentProject !== projectCode.value) return
      if (detail.recordCode !== requestedCode || detail.projectCode !== currentProject || detail.archived) {
        throw new Error('指定的改造记录已归档或不可用')
      }
      records.value = [detail, ...records.value]
      selectRecord(requestedCode)
    } else if (records.value.length > 0) {
      selectRecord(records.value[0].recordCode)
    } else {
      selectedRecordCode.value = ''
    }
  } catch (error) {
    if (requestId !== loadEpoch) return
    loadError.value = `加载改造记录失败：${(error as Error).message || '请稍后重试'}`
  } finally {
    if (requestId === loadEpoch) {
      loading.value = false
    }
  }
}

function selectRecord(recordCode: string) {
  selectedRecordCode.value = recordCode
  editingNote.value = false
  showAllFiles.value = false
  publishMessage.value = ''
  syncSelectedUiState()
}

function syncSelectedUiState() {
  noteDraft.value = selectedRecord.value?.reviewerNote || ''
  if (acceptedCapabilities.value.length && canPublish.value && !publications.value.length && !publicationsLoading.value) {
    void loadPublications()
  }
}

function selectDeliveryFilter(key: string) {
  if (deliveryFilter.value === key) return
  deliveryFilter.value = key
  void reload()
}

function toggleIncludeArchived() {
  includeArchived.value = !includeArchived.value
  void reload()
}

function applyFilters() {
  appliedKeyword.value = keywordDraft.value
  void reload()
}

function resetFilters() {
  deliveryFilter.value = 'ALL'
  includeArchived.value = false
  keywordDraft.value = ''
  appliedKeyword.value = ''
  toolFilter.value = ''
  stageFilter.value = ''
  void reload()
}

function openNoteEditor() {
  if (!selectedRecord.value) return
  noteDraft.value = selectedRecord.value.reviewerNote || ''
  editingNote.value = !editingNote.value
}

async function saveReviewerNote() {
  const current = selectedRecord.value
  if (!current) return
  const originProject = projectCode.value
  patchingGovernance.value = true
  try {
    const { data } = await patchProjectRetrofitRecord(originProject, current.recordCode, {
      reviewerNote: noteDraft.value.trim(),
      clearReviewerNote: !noteDraft.value.trim(),
      expectedRevision: current.revision,
    })
    if (originProject !== projectCode.value) return
    replaceRecordInList(data)
    editingNote.value = false
    ElMessage.success('评审备注已保存')
  } catch (error) {
    ElMessage.error(`保存备注失败：${(error as Error).message || '请刷新后重试'}`)
  } finally {
    patchingGovernance.value = false
  }
}

async function clearReviewerNote() {
  const current = selectedRecord.value
  if (!current) return
  const originProject = projectCode.value
  patchingGovernance.value = true
  try {
    const { data } = await patchProjectRetrofitRecord(originProject, current.recordCode, {
      clearReviewerNote: true,
      expectedRevision: current.revision,
    })
    if (originProject !== projectCode.value) return
    replaceRecordInList(data)
    noteDraft.value = ''
    editingNote.value = false
    ElMessage.success('评审备注已清空')
  } catch (error) {
    ElMessage.error(`清空备注失败：${(error as Error).message || '请刷新后重试'}`)
  } finally {
    patchingGovernance.value = false
  }
}

async function toggleArchiveSelected() {
  const current = selectedRecord.value
  if (!current) return
  const nextArchived = !current.archived
  const originProject = projectCode.value
  patchingGovernance.value = true
  try {
    await patchProjectRetrofitRecord(originProject, current.recordCode, {
      archived: nextArchived,
      expectedRevision: current.revision,
    })
    if (originProject !== projectCode.value) return
    ElMessage.success(nextArchived ? '记录已归档' : '已取消归档')
    await reload()
  } catch (error) {
    ElMessage.error(`操作失败：${(error as Error).message || '请刷新后重试'}`)
  } finally {
    patchingGovernance.value = false
  }
}

async function handleSdkSync(recordCode?: string) {
  const originProject = projectCode.value
  if (!originProject) return
  syncingSdk.value = true
  try {
    const { data } = await triggerProjectRetrofitSdkSync(originProject, recordCode)
    if (originProject !== projectCode.value) return
    if (data.sdkSync?.status === 'PASS') {
      ElMessage.success(data.sdkSync.message || '已触发签名 SDK 同步')
    } else {
      ElMessage.warning(data.sdkSync?.message || 'SDK 同步未完成，请检查业务服务实例状态')
    }
    await reload()
  } catch (error) {
    ElMessage.error(`触发 SDK 同步失败：${(error as Error).message || '请稍后重试'}`)
  } finally {
    syncingSdk.value = false
  }
}

let publicationEpoch = 0
watch([selectedRecord, () => platformSessionUser.value], () => {
  publicationEpoch++
  publicationId.value = null
  publishMessage.value = ''
}, { flush: 'sync' })
onBeforeUnmount(() => { publicationEpoch++; loadEpoch++ })

async function loadPublications() {
  const project = projectCode.value
  const user = platformSessionUser.value
  publicationsLoading.value = true
  try {
    const { data } = await listMcpPublications({ limit: 100 })
    if (project === projectCode.value && user === platformSessionUser.value && canPublish.value) {
      publications.value = data.items.filter(item => item.state !== 'ARCHIVED')
    }
  } catch {
    if (project === projectCode.value) publishMessage.value = '服务列表读取失败，请刷新后重试。'
  } finally {
    publicationsLoading.value = false
  }
}

async function publishAcceptedToMcp() {
  const current = selectedRecord.value
  const target = publications.value.find(item => item.id === publicationId.value)
  if (publishing.value || loading.value || loadError.value || !canPublish.value || !current
    || !recordReady.value || !target || !acceptedCapabilities.value.length) return
  const epoch = publicationEpoch
  const { projectCode: code, projectId: pid, recordCode, revision } = current
  const active = () => epoch === publicationEpoch && selectedRecord.value === current && current.revision === revision
    && !loading.value && !loadError.value && canPublish.value && recordReady.value && publicationId.value === target.id
  const accepted = acceptedCapabilities.value
  const identities = (caps: RetrofitCapabilityItem[]) => JSON.stringify(caps.map(cap =>
    [cap.kind, cap.qualifiedName, cap.catalogToolName, cap.actualSideEffect]))
  const expected = identities(accepted)
  publishing.value = true
  publishMessage.value = ''
  try {
    const [tools, { data: detail }, { data: latest }] = await Promise.all([
      listAllTools({ projectId: pid, enabled: true }), getMcpPublication(target.id), getProjectRetrofitRecord(code, recordCode),
    ])
    if (!active()) return
    if (latest.recordCode !== recordCode || latest.revision !== revision || !readyForPublication(latest)
      || identities(latest.capabilities.filter(cap => cap.platformState === 'ACCEPTED')) !== expected
      || detail.publication.id !== target.id || detail.publication.state === 'ARCHIVED'
      || detail.publication.currentRevisionId !== target.currentRevisionId) throw new Error('记录或目标服务已变化，请刷新后核对')
    const additions = accepted.map(cap => {
      const source = matchCatalogToolForCapability(cap, tools, code, pid)
      if (!source) throw new Error('无法唯一核对当前来源：' + cap.name)
      const existing = detail.items.filter(item => item.sourceKind === source.sourceKind && item.sourceRef === source.sourceRef)
      if (existing.length > 1 || existing.some(item => item.publicationId !== target.id || !item.enabled)) {
        throw new Error('已有条目重复或停用，请核对服务草稿')
      }
      return existing.length ? undefined : source
    }).filter(item => item !== undefined)
    if (new Set(additions.map(item => JSON.stringify(item))).size !== additions.length) throw new Error('存在重复来源，请核对记录')
    for (const source of additions) {
      if (!active()) return
      const { data } = await addMcpPublicationItem(target.id, source)
      if (data.publicationId !== target.id || data.sourceKind !== source.sourceKind || data.sourceRef !== source.sourceRef
        || !data.enabled) throw new Error('草稿回执与所选来源不符')
    }
    if (!active()) return
    const { data } = await publishMcpPublication(target.id)
    if (!active()) return
    if (data.publication.id !== target.id || data.publication.state !== 'PUBLISHED' || !data.publication.currentRevisionId
      || data.publication.currentRevisionId === target.currentRevisionId) throw new Error('无法确认目标服务的新版本，请刷新后核对')
    publishMessage.value = `已将 ${additions.length} 项新能力加入服务并发布新版本。`
    ElMessage.success('已发布到员工 MCP 服务')
    publications.value = []
    publicationId.value = null
    await reload()
  } catch (error) {
    if (active()) publishMessage.value = `发布未完成：${(error as Error).message || '请前往 MCP 开放页检查'}（已添加的条目会保留在草稿中）。`
  } finally {
    publishing.value = false
  }
}

function replaceRecordInList(updated: ProjectRetrofitRecord) {
  const idx = records.value.findIndex(item => item.recordCode === updated.recordCode)
  if (idx >= 0) {
    records.value.splice(idx, 1, updated)
  }
}

function nextActionNoticeType(tone?: string | null): 'info' | 'warning' | 'error' | 'success' {
  if (tone === 'error') return 'error'
  if (tone === 'warning') return 'warning'
  if (tone === 'success') return 'success'
  return 'info'
}

function nextActionTitle(kind?: string | null): string {
  switch (kind) {
    case 'IMPLEMENT_IN_AI': return '评估方案已留档'
    case 'TRIGGER_SDK_SYNC': return '等待业务服务同步能力声明'
    case 'IMPORT_HTTP_API': return '等待导入 HTTP API'
    case 'FIX_CONTRACT_MISMATCH': return '读写级别契约不一致提醒'
    case 'REVIEW_CAPABILITIES': return '新能力已同步，等待人工核对接纳'
    case 'REVIEW_PAGES': return '前端页面与动作待核对审核'
    case 'VERIFY_PAGES': return '页面动作已审核，可进行真实页面调试验证'
    case 'PUBLISH_TO_MCP': return '能力已接纳，可开放给员工或编排流程'
    default: return '当前状态提示'
  }
}

function goCapabilityChanges() {
  const pid = projectMeta.value?.projectId
  if (!pid) return
  const hasHttpOnly = selectedRecord.value?.mode === 'OPENAPI_IMPORT'
  const base = projectCapabilityWorkspaceLocation(
    { id: pid, projectCode: projectCode.value },
    hasHttpOnly ? 'HTTP_API' : 'BUSINESS_METHOD',
  )
  void router.push(hasHttpOnly ? base : { ...base, query: { ...base.query, tool: 'changes', changes: 'open' } })
}

function goHttpApiSources() {
  const pid = projectMeta.value?.projectId
  if (!pid) return
  const base = projectCapabilityWorkspaceLocation({ id: pid, projectCode: projectCode.value }, 'HTTP_API')
  void router.push({ ...base, query: { ...base.query, tool: 'batch' } })
}

function goInspectCapability(cap: RetrofitCapabilityItem) {
  const pid = projectMeta.value?.projectId
  if (!pid) return
  const method = cap.kind === 'BUSINESS_METHOD'
  const base = projectCapabilityWorkspaceLocation({ id: pid, projectCode: projectCode.value },
    method ? 'BUSINESS_METHOD' : 'HTTP_API')
  const query = { ...base.query, keyword: cap.name }
  if (method && cap.platformState === 'PENDING_REVIEW') {
    void router.push({ ...base, query: { ...query, ...methodReviewQuery(projectCode.value, cap.qualifiedName) } })
  } else if (method && cap.platformState === 'ACCEPTED' && cap.qualifiedName) {
    void router.push({ ...base, query: { ...query, methodDetail: cap.qualifiedName } })
  } else void router.push({ ...base, query })
}

function goWorkflowList() {
  if (!projectCode.value) return
  void router.push({ name: 'WorkflowList', query: { projectCode: projectCode.value } })
}

function goPageManagement(query: Record<string, string | undefined> = {}) {
  if (!projectCode.value) return
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: projectCode.value },
    query: { tab: 'pages', ...query },
  })
}

function goInspectPageAsset(asset: RetrofitRelatedAsset) {
  if (asset.matchedPageKey) {
    goPageManagement({
      pageKey: asset.matchedPageKey,
      pageId: asset.matchedPageId != null ? String(asset.matchedPageId) : undefined,
      actionKey: asset.matchedActionKey || undefined,
      panel: asset.matchedActionKey ? 'actions' : undefined,
    })
    return
  }
  goPageManagement({ keyword: asset.key })
}

watch([projectCode, () => route.query.record], () => {
  loadEpoch += 1
  projectMeta.value = null
  records.value = []
  selectedRecordCode.value = ''
  editingNote.value = false
  publishMessage.value = ''
  publications.value = []
  publicationId.value = null
  void reload()
})

onMounted(() => {
  void reload()
})
</script>

<style scoped lang="scss">
.empty-guide-card {
  padding: calc(var(--layout-panel-padding) * 1.5);
}

.empty-guide-inner {
  max-width: 920px;
  display: flex;
  flex-direction: column;
  gap: calc(var(--layout-section-gap) * 1.5);
}

.empty-guide-head {
  display: flex;
  flex-direction: column;
  gap: 6px;

  h2 {
    margin: 0;
    font-size: 18px;
    color: var(--text-primary);
  }

  p {
    margin: 0;
    line-height: 1.65;
  }
}

.empty-steps {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--layout-section-gap);
}

.empty-step-card {
  display: flex;
  gap: 12px;
  padding: var(--layout-panel-padding);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
}

.step-badge {
  flex: 0 0 26px;
  height: 26px;
  border-radius: var(--radius-pill);
  background: var(--status-info-soft);
  color: var(--brand-on-surface);
  font-weight: 700;
  font-size: 13px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.step-body {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
  line-height: 1.55;

  strong {
    color: var(--text-primary);
    font-size: 14px;
  }
}

.empty-guide-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  align-items: center;
}

.records-workspace {
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
}

.filter-header-stack {
  display: flex;
  flex-direction: column;
  gap: var(--layout-control-gap);
}

.status-pills {
  display: flex;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  align-items: center;
}

.status-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 13px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) var(--motion-easing-standard),
    background var(--motion-duration-fast) var(--motion-easing-standard),
    color var(--motion-duration-fast) var(--motion-easing-standard);

  &:hover {
    background: var(--surface-hover);
    color: var(--text-primary);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--focus-ring);
  }

  &.is-active {
    background: var(--surface-glass-selected);
    border-color: var(--border-focus);
    color: var(--text-primary);
    font-weight: 600;
  }
}

.archive-pill-btn {
  margin-left: auto;
}

.pill-count {
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  background: var(--status-neutral-soft);
  color: var(--text-secondary);
  font-size: 12px;
}

.records-split {
  display: grid;
  grid-template-columns: 356px minmax(0, 1fr);
  gap: var(--layout-section-gap);
  align-items: start;
}

.timeline-pane,
.detail-pane {
  padding: var(--layout-panel-padding);
  display: flex;
  flex-direction: column;
  gap: var(--layout-section-gap);
  min-width: 0;
}

.pane-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--layout-control-gap);

  h2 {
    margin: 0;
    font-size: 15px;
    color: var(--text-primary);
  }
}

.timeline-list {
  list-style: none;
  padding: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: var(--layout-control-gap);
}

.timeline-card {
  width: 100%;
  text-align: left;
  padding: 12px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition:
    border-color var(--motion-duration-fast) var(--motion-easing-standard),
    background var(--motion-duration-fast) var(--motion-easing-standard);

  &:hover {
    background: var(--surface-reading-hover);
    border-color: var(--border-readable);
  }

  &:focus-visible {
    outline: none;
    box-shadow: var(--focus-ring);
  }

  &.is-selected {
    background: var(--surface-reading-current);
    border-color: var(--border-focus);
  }

  &.is-archived {
    opacity: 0.76;
  }
}

.timeline-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.timeline-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  align-items: center;
}

.revision-pill {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  background: var(--status-neutral-soft);
  color: var(--text-muted);
}

.timeline-card__title {
  font-size: 14px;
  line-height: 1.45;
  color: var(--text-primary);
}

.timeline-card__objective {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.timeline-card__meta {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding-top: 4px;
  border-top: 1px solid var(--border-divider);
  font-size: 12px;
}

.cap-summary {
  color: var(--text-secondary);
  font-weight: 500;
}

.provenance-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  color: var(--text-muted);
}

.tool-chip {
  padding: 1px 7px;
  border-radius: var(--radius-sm);
  background: var(--status-info-soft);
  color: var(--brand-on-surface);
  font-weight: 500;
}

.detail-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--layout-section-gap);
  flex-wrap: wrap;
}

.detail-title-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;

  h2 {
    margin: 0;
    font-size: 18px;
    line-height: 1.4;
    color: var(--text-primary);
  }
}

.detail-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}

.record-code-chip {
  font-family: var(--font-family-mono);
  font-size: 12px;
  padding: 2px 7px;
  border-radius: var(--radius-sm);
  background: var(--code-surface);
  color: var(--code-text);
}

.detail-header-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  align-items: center;
}

.provenance-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 18px;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
  font-size: 13px;
  color: var(--text-secondary);

  strong {
    color: var(--text-primary);
  }

  code {
    font-family: var(--font-family-mono);
    font-size: 12px;
    padding: 1px 6px;
    border-radius: var(--radius-sm);
    background: var(--code-surface);
    color: var(--code-text);
  }
}

.detail-block {
  display: flex;
  flex-direction: column;
  gap: var(--layout-control-gap);
  padding-top: var(--layout-control-gap);
  border-top: 1px solid var(--border-divider);

  h3 {
    margin: 0;
    font-size: 15px;
    color: var(--text-primary);
  }

  h4 {
    margin: 0;
    font-size: 13px;
    color: var(--text-primary);
  }
}

.plan-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
  gap: var(--layout-control-gap);
}

.inset-panel {
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;

  h3 {
    margin: 0;
    font-size: 14px;
    color: var(--text-primary);
  }
}

.publish-panel__head,
.block-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--layout-control-gap);
  flex-wrap: wrap;
}

.publish-controls {
  display: flex;
  flex-wrap: wrap;
  gap: var(--layout-control-gap);
  align-items: center;
}

.publish-select {
  min-width: 240px;
  max-width: 360px;
}

.prose-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--text-primary);
  white-space: pre-wrap;
  word-break: break-word;
}

.note-actions {
  display: flex;
  gap: var(--layout-control-gap);
  align-items: center;
}

.excluded-list,
.evidence-list,
.file-list {
  list-style: none;
  padding: 0;
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.excluded-row {
  display: grid;
  grid-template-columns: minmax(180px, 2fr) minmax(0, 3fr);
  gap: 10px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background: var(--status-warning-soft);
  font-size: 13px;
}

.excluded-row__target {
  display: flex;
  flex-direction: column;
  gap: 2px;

  code {
    font-family: var(--font-family-mono);
    font-size: 12px;
    word-break: break-all;
  }
}

.excluded-row__reason {
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: var(--text-primary);
}

.capabilities-table {
  width: 100%;
}

.cap-title-line {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mono-line {
  font-family: var(--font-family-mono);
  word-break: break-all;
}

.cap-desc {
  margin-top: 2px;
}

.tag-cluster {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  align-items: center;
}

.mismatch-alert {
  margin-top: 6px;
  padding: 4px 8px;
  border-radius: var(--radius-sm);
  background: var(--status-info-soft);
  color: var(--status-info);
  font-size: 12px;
  line-height: 1.45;

  &.is-danger {
    background: var(--status-danger-soft);
    color: var(--status-danger);
    font-weight: 500;
  }
}

.published-mcp-list {
  margin-top: 5px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.published-mcp-chip {
  font-size: 11px;
  padding: 2px 7px;
  border-radius: var(--radius-pill);
  background: var(--status-success-soft);
  color: var(--status-success);
}

.evidence-list li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.file-list {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 4px 12px;
}

.muted {
  color: var(--text-muted);
}

.small {
  font-size: 12px;
}

code.small {
  font-family: var(--font-family-mono);
  padding: 1px 5px;
  border-radius: var(--radius-sm);
  background: var(--code-surface);
  color: var(--code-text);
  word-break: break-all;
}

.risk-text {
  color: var(--status-warning);
}

@media (max-width: 1080px) {
  .records-split {
    grid-template-columns: minmax(0, 1fr);
  }

  .plan-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .empty-steps {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 720px) {
  .excluded-row {
    grid-template-columns: minmax(0, 1fr);
  }

  .archive-pill-btn {
    margin-left: 0;
  }
}
</style>
