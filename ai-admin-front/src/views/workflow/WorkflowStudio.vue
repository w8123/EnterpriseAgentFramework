<template>
  <div class="studio-page">
    <StudioHeader
      ref="studioHeaderRef"
      :display-name="studioDisplayName"
      :visibility-label="workflowVisibilityLabel"
      :independent="!!studio && independent(studio)"
      :workflow-id="workflowId"
      :key-slug="studioKeySlug"
      :project-code="studio?.projectCode || ''"
      :save-state-class="saveStateClass"
      :save-badge-text="saveBadgeText"
      :read-only="studioReadOnly"
      :can-publish="canPublishWorkflow"
      :code-defined="codeDefined"
      :can-hot-tune="canHotTuneSdkWorkflow"
      :hot-tune-count="sdkHotTuneOverrideCount"
      :view-only="!canWriteWorkflow"
      :trusted-page-draft="trustedPageDraftActive"
      :hide-run="!canDebugWorkflow"
      :debug-loading="debugLoading"
      :read-only-trial="hasReadOnlyTrialTarget"
      :validating="validating"
      :saving="saving"
      :release-checking="releaseChecking"
      :show-page-assistant-sync="isPageAssistantWorkflow && !!studio?.activeVersion"
      :page-assistant-syncing="pageAssistantSyncing"
      :has-unsaved-changes="hasUnsavedLocalChanges"
      :handoff-selected-nodes="handoffSelectedNodes"
      :handoff-validation-issues="handoffValidationIssues"
      :handoff-requirement="handoffRequirement || '<请在这里补充真实需求>'"
      @back="router.push('/workflows')"
      @run="handleStudioRun"
      @run-mode="handleStudioRunMode"
      @validate="validateRuntime()"
      @command="handleHeaderCommand"
      @save="handleSaveStudio"
      @sync-page-assistant="syncPublishedPageAssistant()"
      @publish="publishWorkflow"
      @hot-tune="sdkHotTuneDrawerOpen = true"
      @external-api="externalApiDrawerOpen = true"
      @handoff-close="handleHandoffDialogClose"
    />

    <div v-if="hasExternalUpdate" class="external-sync-banner" role="status">
      <span class="external-sync-banner__copy">
        {{ hasUnsavedLocalChanges
          ? '检测到服务端草稿已被外部更新（如你的 AI 工具已提交修改），当前画布还有未保存的本地修改。'
          : '检测到服务端草稿已被外部更新（如你的 AI 工具已提交修改），可立即刷新查看最新画布。' }}
      </span>
      <div class="external-sync-banner__actions">
        <el-button size="small" type="primary" :loading="loading" @click="handleRefreshExternalUpdate">
          {{ hasUnsavedLocalChanges ? '加载最新（覆盖本地）' : '刷新画布' }}
        </el-button>
        <el-button size="small" text @click="dismissExternalUpdate">稍后</el-button>
      </div>
    </div>

    <el-alert v-if="trustedPageDraftActive" type="info" :closable="false" show-icon
      title="受限页面草稿：节点与字段只读；如需改用其他动作，请从更多操作退出受限草稿后重新构建。保存后仍需校验、发布并绑定 Agent；该标识本身不授予执行权限。" />

    <div
      class="studio-body"
      :class="{ 'property-collapsed': propertyPanelCollapsed }"
      :style="{ '--studio-property-width': `${propertyPanelWidth}px` }"
    >
      <section class="canvas-wrap">
        <VueFlow
          v-model:nodes="nodes"
          v-model:edges="edges"
          :fit-view-on-init="true"
          :default-viewport="{ zoom: 0.9 }"
          :min-zoom="0.2"
          :max-zoom="1.8"
          :default-edge-options="defaultEdgeOptions"
          :connection-line-options="connectionLineOptions"
          :elevate-edges-on-select="true"
          :delete-key-code="canvasReadOnly ? [] : ['Delete', 'Backspace']"
          :nodes-draggable="!studioReadOnly"
          :nodes-connectable="!canvasReadOnly"
          :selection-key-code="'Shift'"
          :multi-selection-key-code="'Shift'"
          class="studio-canvas"
          @connect="onConnect"
          @node-click="onNodeClick"
          @node-double-click="onNodeDoubleClick"
          @node-drag-stop="onNodeDragStop"
          @edge-click="onEdgeClick"
          @pane-click="clearSelection"
          @nodes-change="handleCanvasNodesChange"
          @edges-change="handleCanvasEdgesChange"
        >
          <Background variant="dots" :gap="22" :size="1.2" />
          <MiniMap pannable zoomable />
          <StudioLoopContainerLayer
            :frames="loopContainerFrames"
            :read-only="canvasReadOnly"
            @add-body-node="openAddLoopBodyNodePicker"
          />
          <StudioStickyNoteLayer
            :notes="canvasNotes"
            :read-only="canvasReadOnly"
            @update-note="updateCanvasNote"
            @delete-note="deleteCanvasNote"
          />

          <template #edge-smoothstep="edgeProps">
            <StudioEdge
              v-bind="edgeProps"
              :condition="edgeConditionById[edgeProps.id]"
              :read-only="canvasReadOnly"
              @insert-node="openInsertNodeOnEdge"
              @delete-edge="deleteEdgeById"
            />
          </template>
          <template #edge-default="edgeProps">
            <StudioEdge
              v-bind="edgeProps"
              :condition="edgeConditionById[edgeProps.id]"
              :read-only="canvasReadOnly"
              @insert-node="openInsertNodeOnEdge"
              @delete-edge="deleteEdgeById"
            />
          </template>

          <template v-for="kind in studioCanvasNodeKinds" :key="kind" #[`node-${kind}`]="nodeProps">
            <StudioNodeCard
              :model="studioNodeCardModel(kind, nodeProps.id, nodeProps.data, nodeCardContext)"
              :collapsed="nodeProps.data.collapsed"
              :output-alias="nodeProps.data.outputAlias"
              :run-class="nodeRunClass(nodeProps.id)"
              :run-label="nodeDebugState(nodeProps.id) ? nodeRunLabel(nodeProps.id) : ''"
              :token-cost="nodeDebugState(nodeProps.id)?.tokenCost ?? null"
              :can-debug="canDebugWorkflow"
              :read-only="canvasReadOnly"
              :selected="Boolean(nodeProps.selected || selectedNodeId === nodeProps.id)"
              :is-pinned="isNodePinned(nodeProps.id)"
              :diagnostic-level="nodeDiagnosticsById[nodeProps.id]?.level ?? null"
              :diagnostic-count="nodeDiagnosticsById[nodeProps.id]?.count ?? 0"
              :diagnostic-tooltip="nodeDiagnosticsById[nodeProps.id]?.tooltip ?? ''"
              :has-error-edge="nodesWithErrorEdge.has(nodeProps.id)"
              :rel-highlight-active="highlightedRelNodeId === nodeProps.id"
              @open-trace="openNodeTrace(nodeProps.id)"
              @quick-add="(handleId) => openAppendNodePicker(nodeProps.id, handleId)"
              @quick-test="handleQuickTestNode(nodeProps.id)"
              @quick-copy="duplicateNodeById(nodeProps.id)"
              @quick-pin="handleQuickPinNode(nodeProps.id)"
              @quick-delete="deleteNodeById(nodeProps.id)"
              @toggle-rel-highlight="toggleRelHighlight(nodeProps.id)"
            />
          </template>
        </VueFlow>

        <StudioPalette
          :read-only="canvasReadOnly"
          @open-search="nodeSearchOpen = true"
        />

        <StudioCanvasToolbar
          :read-only="canvasReadOnly"
          :can-undo="canUndo"
          :can-redo="canRedo"
          :can-copy="canCopySelectedNode"
          :can-paste="!!copiedNode"
          :has-selected-node="!!selectedNode"
          :layout-running="layoutRunning"
          :rel-highlight-active="Boolean(highlightedRelNodeId)"
          :zoom="viewport.zoom"
          @add-note="addCanvasNote"
          @toggle-rel-highlight="toggleToolbarRelHighlight"
          @undo="undoCanvas"
          @redo="redoCanvas"
          @copy="copySelectedNode"
          @paste="pasteCopiedNode"
          @toggle-collapse="toggleSelectedNodeCollapsed"
          @layout="handleAutoLayout"
          @fit="handleFitView"
          @zoom-out="handleZoomOut"
          @zoom-in="handleZoomIn"
        />

        <div
          v-if="multiSelectedNodes.length >= 2"
          class="canvas-multiselect-bar glass-surface-shell"
          role="toolbar"
          aria-label="多选对齐工具条"
          @mousedown.stop
          @click.stop
        >
          <span class="multiselect-count">已选 {{ multiSelectedNodes.length }} 个节点</span>
          <button type="button" class="multiselect-btn" :disabled="canvasReadOnly" @click="handleAlignSelectedNodes('left')">左对齐</button>
          <button type="button" class="multiselect-btn" :disabled="canvasReadOnly" @click="handleAlignSelectedNodes('top')">顶对齐</button>
          <button type="button" class="multiselect-btn" :disabled="canvasReadOnly" @click="handleAlignSelectedNodes('center-y')">垂直居中</button>
          <button
            type="button"
            class="multiselect-btn"
            :disabled="canvasReadOnly || multiSelectedNodes.length < 3"
            @click="handleAlignSelectedNodes('distribute-x')"
          >
            水平等距
          </button>
          <button
            v-if="!canvasReadOnly"
            type="button"
            class="multiselect-btn is-danger"
            :disabled="deletableMultiSelectedIds.length === 0"
            @click="deleteMultiSelectedNodes"
          >
            删除 ({{ deletableMultiSelectedIds.length }})
          </button>
        </div>

        <div v-if="canvasSearchOpen" class="canvas-search-panel glass-surface-shell">
          <el-input
            ref="canvasSearchInputRef"
            v-model="canvasSearchKeyword"
            :prefix-icon="Search"
            clearable
            placeholder="搜索节点名称、类型、描述或引用"
            @keyup.enter="focusNextCanvasSearch"
            @keyup.esc="closeCanvasSearch"
          />
          <span class="canvas-search-count">
            {{ canvasSearchMatches.length ? `${canvasSearchIndex + 1}/${canvasSearchMatches.length}` : canvasSearchKeyword ? '无结果' : '搜索画布' }}
          </span>
          <el-button text :icon="ArrowUp" :disabled="!canvasSearchMatches.length" @click="focusPrevCanvasSearch" />
          <el-button text :icon="ArrowDown" :disabled="!canvasSearchMatches.length" @click="focusNextCanvasSearch" />
          <el-button text :icon="Close" @click="closeCanvasSearch" />
        </div>

        <StudioInspector
          v-if="activeInspectorPanel"
          :panel="activeInspectorPanel"
          :validation-label="studioValidationLabel"
          :validation-tag-type="studioValidationTagType"
          :validation-valid="!!validation?.valid"
          :validation-request-error="validationRequestError"
          :graph-lint-items="graphLintItems"
          :runtime-validation-items="runtimeValidationItems"
          :graph-variables="graphVariables"
          :live-state-snapshot="latestDebugStateSnapshot"
          :pinned-outputs="pinnedNodeOutputs"
          :variable-overrides="debugVariableOverrides"
          :debug-loading="debugLoading"
          @close="activeInspectorPanel = null"
          @focus-lint="focusLintItem"
          @focus-runtime="focusRuntimeValidationItem"
          @select-node="selectedNodeId = $event"
          @pin-node-output="pinNodeOutput"
          @unpin-node-output="unpinNodeOutput"
          @update-variable-override="handleUpdateSingleVariableOverride"
          @remove-variable-override="handleRemoveSingleVariableOverride"
          @clear-all-mocks="handleClearAllDebugMocks"
          @run-with-overrides="handleRunWithInspectorOverrides"
        />
        <StudioStatusBar
          :inspector-panel="activeInspectorPanel"
          :validation-label="studioValidationLabel"
          :validation-tag-type="studioValidationTagType"
          :variable-count="graphVariables.length"
          :active-mock-count="activeDebugMockCount"
          @toggle-inspector="toggleInspectorPanel"
        />
      </section>

      <StudioPropertyPanel
        v-model:collapsed="propertyPanelCollapsed"
        v-model:width="propertyPanelWidth"
        v-model:tab="propertyPanelTab"
        v-model:debug-message="nodeDebugMessage"
        v-model:debug-state-text="nodeDebugStateText"
        :can-debug="canDebugWorkflow"
        :read-only="canvasReadOnly"
        :read-only-reason="trustedPageDraftActive ? '受限页面草稿的节点由已审核动作确定；如需修改，请重新构建。' : (codeDefined ? '代码定义的 Workflow 保持拓扑与权限绑定只读；可点击「热调安全参数」微调白名单提示词与阈值。' : (canWriteWorkflow ? '' : '你的角色只能查看这个 Workflow，不能编辑或发布。'))"
        :can-hot-tune="canHotTuneSdkWorkflow"
        :node="selectedNode"
        :edge="selectedEdge"
        :edge-label="edgeDisplayLabel(selectedEdge?.condition || selectedEdge?.label, selectedEdge) || ''"
        :edge-condition-options="selectedEdgeConditionOptions"
        :edge-allows-custom-route="selectedEdgeAllowsCustomRoute"
        :canvas-nodes="nodes"
        :meta="workflowMeta"
        :model-options="modelOptions"
        :model-options-loading="modelOptionsLoading"
        :model-options-load-error="modelOptionsLoadError"
        :kind-color="kindColor"
        :node-icon="nodeIcon"
        :debug-loading="nodeDebugLoading || debugLoading"
        :debug-result="nodeDebugResult"
        :trace="selectedNodeTrace"
        :can-read-published-runs="canReadPublishedRuns"
        :state-reducers="workflowStateReducers"
        @update:state-reducers="(val) => applyWorkflowStateReducers(val, true)"
        @mark-dirty="markCanvasDirty"
        @edge-condition-change="syncSelectedEdgeLabel"
        @delete-node="deleteSelectedNode"
        @load-model-options="loadModelOptions"
        @run-node-debug="handleRunNodeDebug"
        @rerun-from-node="selectedNode && handleRerunFromSelectedNode(selectedNode.id)"
        @use-last-run-state="applyLastRunStateToNodeTest()"
        @open-published-runs="openPublishedRuns"
        @hot-tune="sdkHotTuneDrawerOpen = true"
      >
        <template #node-config="{ node }">
          <NodeConfigPanel
            :key="node.id"
            :data="node.data"
            :node-id="node.id"
            :canvas-nodes="nodes"
            :canvas-edges="edges"
            :model-options="modelOptions"
            :model-options-loading="modelOptionsLoading"
            :model-options-load-error="modelOptionsLoadError"
            :knowledge-options="knowledgeOptions"
            :knowledge-options-loading="knowledgeOptionsLoading"
            :knowledge-options-load-error="knowledgeOptionsLoadError"
            @reload-knowledge-options="reloadKnowledgeOptions"
            :tool-options="availableTools"
            :tool-options-loading="toolOptionsLoading"
            :tool-options-load-error="toolOptionsLoadError"
            :variable-options="variableOptions"
            :credential-options="credentialOptions"
            :project-id="studio?.projectId || null"
            :workflow-id="studio?.workflowId"
            :project-code="studio?.projectCode || null"
            :request-scope-key="businessMethodRequestScope"
            :node-type-options="nodeTypes"
            @credential-created="handleCredentialCreated"
            @create-call-node="handleCreateInteractionCallNode"
            @retry-methods="loadToolOptions()"
            @validation-change="handlePanelValidationChange"
            @reload-model-options="loadModelOptions"
          />
        </template>
      </StudioPropertyPanel>
    </div>

    <AppDialog
      v-model="nodeSearchOpen"
      :title="nodePickerDialogTitle"
      width="840px"
      class="node-picker-dialog"
      destroy-on-close
    >
      <div class="node-picker-container">
        <!-- 顶部通栏搜索 -->
        <div class="node-picker-search-bar">
          <el-input
            v-model="nodeSearchKeyword"
            :prefix-icon="Search"
            clearable
            autofocus
            placeholder="搜索节点名称、功能或场景（例如：大模型、接口、条件、审批）..."
            class="node-picker-search-input"
          />
          <PluginPicker v-if="nodeSearchOpen && !canvasReadOnly" insert-node
            :scope="workflowId" :kinds="['tool']" @node="addNodeFromSearch('code', $event)" />
        </div>

        <!-- 主体：左侧分类导航 + 右侧内容面板 -->
        <div class="node-picker-body">
          <!-- 左侧分类侧边栏 -->
          <aside class="node-picker-sidebar">
            <div class="sidebar-category-list">
              <button
                class="sidebar-nav-item"
                :class="{ active: selectedCategoryFilter === 'ALL' }"
                type="button"
                @click="selectedCategoryFilter = 'ALL'"
              >
                <span class="nav-item-icon">
                  <el-icon><Grid /></el-icon>
                </span>
                <span class="nav-item-label">全部节点</span>
                <span class="nav-item-count">{{ totalNodeCount }}</span>
              </button>

              <div class="sidebar-divider"></div>

              <button
                v-for="group in paletteGroups"
                :key="group.title"
                class="sidebar-nav-item"
                :class="{ active: selectedCategoryFilter === group.title }"
                type="button"
                @click="selectedCategoryFilter = group.title"
              >
                <span class="nav-item-icon">
                  <el-icon><component :is="group.icon" /></el-icon>
                </span>
                <span class="nav-item-label">{{ group.title }}</span>
                <span class="nav-item-count">{{ group.items.length }}</span>
              </button>
            </div>
          </aside>

          <!-- 右侧卡片内容区 -->
          <main class="node-picker-content">
            <div v-if="displayedPaletteGroups.length === 0" class="node-picker-empty">
              <el-empty description="未找到匹配的节点，请更换搜索词" :image-size="72" />
            </div>

            <div
              v-for="group in displayedPaletteGroups"
              :key="group.title"
              class="node-group-section"
            >
              <!-- 极简现代分组标题行 -->
              <div
                class="node-group-header"
                @click="toggleGroupCollapse(group.title)"
              >
                <div class="group-title-left">
                  <el-icon
                    class="group-collapse-arrow"
                    :class="{ rotated: isGroupExpanded(group.title) }"
                  >
                    <ArrowRight />
                  </el-icon>
                  <span class="group-title-text">{{ group.title }}</span>
                  <span class="group-title-count">{{ group.items.length }}</span>
                </div>
                <div class="group-title-action">
                  {{ isGroupExpanded(group.title) ? '收起' : '展开' }}
                </div>
              </div>

              <!-- 组内卡片网格 -->
              <div
                v-show="isGroupExpanded(group.title)"
                class="node-card-grid"
              >
                <button
                  v-for="item in group.items"
                  :key="item.kind"
                  class="node-card"
                  type="button"
                  @click="addNodeFromSearch(item.kind)"
                >
                  <div
                    class="node-icon-box"
                    :style="{ background: kindColor(item.kind).bg, color: kindColor(item.kind).border }"
                  >
                    <el-icon><component :is="item.icon" /></el-icon>
                  </div>
                  <div class="node-details">
                    <div class="node-title-row">
                      <span class="node-name">{{ item.label }}</span>
                      <span class="node-tag">{{ item.meta }}</span>
                    </div>
                    <div class="node-desc" :title="item.hint">{{ item.hint }}</div>
                  </div>
                </button>
              </div>
            </div>
          </main>
        </div>
      </div>
    </AppDialog>

    <WorkflowStudioReadOnlyTrialDrawer
      v-model:open="readOnlyTrialOpen"
      :studio="studio"
      :dirty="saving || visualDirty || workflowMetaDirty() || (jsonDrawerVisible && sourceBufferChanged)"
      :saving="saving"
      :authorized="readOnlyTrialAuthorized"
      :session-scope="platformSessionId + ':' + workflowId"
      @open-runops="router.push('/runops/' + $event)"
      @focus-node="focusReadOnlyTrialNode"
      @save="handleSaveStudio"
      @switch-sandbox="handleSwitchToSandboxDebug"
    />

    <WorkflowStudioDebugDrawer
      v-model:open="debugOpen"
      v-model:replay-trace-input="replayTraceInput"
      v-model:selected-recent-trace-id="selectedRecentTraceId"
      v-model:debug-message="debugMessage"
      :variable-preview="variablePreview"
      :run-result="debugRunResult"
      :result="debugResult"
      :session="debugSession"
      :conversation-snapshot="debugConversationSnapshot"
      :initial-chat-field="workflowInitialChatField"
      :initial-ui-request="workflowInitialUiRequest"
      :debug-input-params="debugInputParams"
      :steps="debugSessionSteps"
      :selected-step-index="selectedDebugStepIndex"
      :current-trace-id="currentTraceId"
      :workflow-id="workflowId"
      :trace-nodes="traceNodes"
      :recent-runs="studioRecentRuns"
      :recent-runs-placeholder="studioRecentRunsPlaceholder"
      :replay-summary="workflowReplaySummary"
      :node-trace-list="nodeTraceList"
      :ops-items="debugOpsItems"
      :debug-loading="debugLoading"
      :trace-replay-loading="traceReplayLoading"
      :recent-runs-loading="recentRunsLoading"
      :conversation-busy="isDebugConversationBusy"
      :recent-run-label="recentRunLabel"
      :is-step-running="isDebugStepRunning"
      :waiting-output="debugWaitingOutput"
      :pinned-outputs="pinnedNodeOutputs"
      :variable-overrides="debugVariableOverrides"
      :pinnable-nodes="debugPinnableNodes"
      :can-read-only-trial="hasReadOnlyTrialTarget"
      :project-code="studio?.projectCode || null"
      :run-batch-row="runDebugBatchRow"
      @run-published="handleRunPublishedDebug"
      @load-trace-replay="handleLoadTraceReplay()"
      @clear-trace-replay="clearTraceReplay"
      @recent-trace-change="handleRecentTraceChange"
      @load-recent-runs="loadRecentStudioRuns"
      @open-runops="router.push('/runops/' + $event)"
      @open-node-trace="openNodeTrace"
      @cancel-session="handleCancelDebugSession"
      @restore-session="handleRestoreDebugSession"
      @interaction-submit="handleDebugInteractionSubmit"
      @interaction-cancel="handleDebugInteractionCancel"
      @run-working-copy="handleRunWorkingCopyDebug"
      @clear-session-view="clearDebugSessionView"
      @select-step="selectDebugStep"
      @rerun-from="handleRerunFromNode"
      @pin-node-output="pinNodeOutput"
      @unpin-node-output="unpinNodeOutput"
      @clear-pinned-outputs="clearPinnedOutputs"
      @update-variable-overrides="setDebugVariableOverrides"
      @clear-variable-overrides="clearDebugVariableOverrides"
      @switch-trial="handleSwitchToReadOnlyTrial"
    />

    <WorkflowStudioEvalTargetDialog
      v-model:open="evalTargetOpen"
      :targets="evalTargets"
      :hidden-count="hiddenEvalTargetCount"
      :load-error="evalTargetsLoadError"
      @select="openAgentEval"
      @open-overview="openEvalOverview"
    />

    <WorkflowStudioSourceDrawer
      v-model:open="jsonDrawerVisible"
      v-model:active-tab="activeTab"
      v-model:graph-spec-source="graphSpecSourceBuffer"
      v-model:canvas-source="canvasSourceBuffer"
      :workflow-code="studio?.keySlug"
      :workflow-name="studio?.name"
      :workflow-description="studio?.description"
      :default-model-instance-id="studio?.defaultModelInstanceId"
      :read-only="canvasReadOnly"
      :applying="jsonApplying"
      :changed="sourceBufferChanged"
      @reset="resetSourceBuffer"
      @apply="applySourceBuffer"
    />


    <WorkflowStudioPublishDialog
      v-model:open="publishDialogOpen"
      :improvement-review="studio?.improvementReview"
      :review-status="reviewStatus"
      :can-evaluate-review="canEvaluateReview"
      @refresh-review="refreshImprovementReview"
      :dirty-review="hasUnsavedLocalChanges || saving || (jsonDrawerVisible && sourceBufferChanged)"
      @evaluate-review="openImprovementEvaluation"
      :workflow-id="workflowId"
      :draft-graph-spec-json="studio?.graphSpecJson"
      :project-id="studio?.projectId"
      :project-code="studio?.projectCode"
      :method-graph="codeDefined ? studio?.graphSpecJson : undefined"
      :publishing="publishing"
      :release-checking="releaseChecking"
      :release-validation-ready="releaseValidationReady"
      :release-errors="releaseErrors"
      :release-warnings="releaseWarnings"
      :publish-warnings="publishWarnings"
      :form="publishForm"
      :before-close="handlePublishDialogBeforeClose"
      :release-validation-key="releaseValidationKey"
      :exposure="studio?.projectCode ? employeeAiExposure.form : undefined"
      :exposure-publications="employeeAiExposure.publications.value"
      :exposure-loading="employeeAiExposure.loading.value"
      :exposure-suggested-risk="employeeAiExposure.suggestedRisk.value"
      @publish="handlePublishWorkflow"
      @focus-node="handlePublishDialogFocusNode"
    />

    <WorkflowStudioVersionsDialog
      v-model="versionsDialogOpen"
      :workflow-id="workflowId"
      :workflow-name="studioDisplayName"
      :project-code="studio?.projectCode || ''"
      :independent-actions="studio && independent(studio) ? studio.resourceActions ?? [] : undefined"
      :base-revision="studio?.revision"
      :current-graph-spec-json="studio?.graphSpecJson"
      @rollback-success="handleRollbackSuccess"
    />

    <WorkflowStudioEnvDialog
      v-model="envDialogOpen"
      :env="workflowEnv"
      :conversation-variables="workflowConversationVariables"
      :state-reducers="workflowStateReducers"
      :read-only="studioReadOnly"
      @apply="applyWorkflowEnv"
      @apply-conversation-variables="applyWorkflowConversationVariables"
      @apply-state-reducers="(val) => applyWorkflowStateReducers(val, false)"
    />
    <WorkflowStudioExternalApiDrawer
      v-model:open="externalApiDrawerOpen"
      :workflow-id="workflowId"
      :workflow-name="studioDisplayName"
      :can-manage="canPublishWorkflow"
    />
    <WorkflowStudioSdkHotTuneDrawer
      v-model="sdkHotTuneDrawerOpen"
      :workflow-id="workflowId"
      :base-revision="studio?.revision || ''"
      :graph-spec-json="graphSpecJson"
      :extra-json="studio?.extraJson || ''"
      :selected-node-id="selectedNode?.id"
      :can-write="canHotTuneSdkWorkflow"
      @applied="handleSdkHotTuneApplied"
    />
    <WorkflowStudioShortcutsDialog v-model="shortcutsDialogOpen" />
  </div>
</template>
<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import { independent, granted } from '@/auth/independentResources'
import { useWorkflowStudioTraceProjection } from '@/views/workflow/composables/useWorkflowStudioTraceProjection'
import { debugNodeOutput, debugWaitingOutput } from '@/views/workflow/composables/workflowStudioTrace'
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { previewPageActionEffect } from '@/api/pageActionEffectReview'
import { buildTrustedPageDraft } from './trustedPageDraft'
import {
  ArrowDown,
  ArrowRight,
  ArrowUp,
  Close,
  Grid,
  Search,
} from '@element-plus/icons-vue'
import { VueFlow, useVueFlow, ConnectionLineType } from '@vue-flow/core'
import type { EdgeMouseEvent, NodeDragEvent, NodeMouseEvent } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { MiniMap } from '@vue-flow/minimap'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import '@vue-flow/minimap/dist/style.css'
import {
  attachPageAssistantWorkflowTool,
  getPageAssistantAttachContext,
  getWorkflowWorkingCopy,
  getWorkflowDebugSession,
  getWorkflowDebugSessionByCreationKey,
} from '@/api/workflow'
import type { TraceNode } from '@/types/trace'
import type { RunDetail, RunSummary } from '@/types/runops'
import type { ChatResponse } from '@/types/chat'
import type {
  WorkflowDebugRunResult,
  WorkflowNodeDebugResult,
  WorkflowPublishRequest,
  WorkflowReleaseValidationItem,
  WorkflowRuntimeValidationResult,
  WorkflowWorkingCopyState,
  WorkflowDebugSessionView,
  WorkflowDebugStepResult,
} from '@/types/workflow'
import type {
  CanvasEdge,
  CanvasNode,
  CanvasNodeKind,
  CodeNodeConfig,
  CanvasNote,
  InteractionCallNodeRequest,
  StudioVariableOption,
} from '@/types/studio'
import type { WorkflowConversationVariable } from '@/types/agent'
import {
  createWorkflowCanvasNode,
  workflowCanvasToSaveRequest,
  workflowStudioToCanvas,
} from '@/utils/workflowStudio'
import { resolveStudioNodeCreation } from '@/utils/studioNodeRegistry'
import { runMatchesCurrentWorkflow } from '@/utils/workflowRunOps'
import StudioNodeCard from '@/views/workflow/studio-canvas/StudioNodeCard.vue'
import StudioEdge from '@/views/workflow/studio-canvas/StudioEdge.vue'
import StudioStickyNoteLayer from '@/views/workflow/studio-canvas/StudioStickyNoteLayer.vue'
import StudioLoopContainerLayer from '@/views/workflow/studio-canvas/StudioLoopContainerLayer.vue'
import { ERROR_BRANCH_HANDLE_ID, isErrorEdgeCondition } from '@/utils/studio'
import {
  canAddNodeToLoopBody,
  computeLoopContainerFrames,
  defaultLoopConfig,
  detachNodeFromLoopConfig,
  findLoopFrameContainingPoint,
  findOwnerLoopNode,
  shouldDetachNodeFromLoop,
  type LoopNodeBox,
} from '@/utils/studioLoop'
import StudioInspector from '@/views/workflow/studio-canvas/StudioInspector.vue'
import StudioHeader from '@/views/workflow/studio-canvas/StudioHeader.vue'
import StudioPalette from '@/views/workflow/studio-canvas/StudioPalette.vue'
import PluginPicker from '@/views/plugins/PluginPicker.vue'
import StudioCanvasToolbar from '@/views/workflow/studio-canvas/StudioCanvasToolbar.vue'
import StudioPropertyPanel from '@/views/workflow/studio-canvas/StudioPropertyPanel.vue'
import {
  loadPropertyWidth,
  savePropertyWidth,
  type StudioPropertyTab,
} from '@/views/workflow/studio-canvas/studioPropertyPanel'
import StudioStatusBar from '@/views/workflow/studio-canvas/StudioStatusBar.vue'
import {
  studioNodeCardModel,
  type StudioNodeCardContext,
} from '@/views/workflow/studio-canvas/studioNodeCardModel'
import type { StudioFieldSchema } from '@/types/studio'
import {
  WORKFLOW_LAYOUT_DEFAULT_HANDLE_KEY,
  availableWorkflowPosition,
  type WorkflowNodeMeasurement,
} from '@/utils/workflowAutoLayout'
import NodeConfigPanel from '@/views/workflow/studio-panels/NodeConfigPanel.vue'
import WorkflowStudioDebugDrawer from '@/views/workflow/studio-overlays/WorkflowStudioDebugDrawer.vue'
import WorkflowStudioReadOnlyTrialDrawer from '@/views/workflow/studio-overlays/WorkflowStudioReadOnlyTrialDrawer.vue'
import { hasReadOnlyTrialTarget as graphHasReadOnlyTrialTarget } from '@/views/workflow/composables/useWorkflowStudioReadOnlyTrial'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WORKFLOW_DEBUG, PLATFORM_PERMISSION_RUNOPS_READ, PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_CAPABILITY_INVOKE, PLATFORM_PERMISSION_WORKFLOW_WRITE, PLATFORM_PERMISSION_WORKFLOW_PUBLISH } from '@/auth/platformAccess'
import WorkflowStudioEvalTargetDialog from '@/views/workflow/studio-overlays/WorkflowStudioEvalTargetDialog.vue'
import WorkflowStudioPublishDialog from '@/views/workflow/studio-overlays/WorkflowStudioPublishDialog.vue'
import WorkflowStudioSourceDrawer from '@/views/workflow/studio-overlays/WorkflowStudioSourceDrawer.vue'
import WorkflowStudioVersionsDialog from '@/views/workflow/studio-overlays/WorkflowStudioVersionsDialog.vue'
import WorkflowStudioEnvDialog from '@/views/workflow/studio-overlays/WorkflowStudioEnvDialog.vue'
import WorkflowStudioExternalApiDrawer from '@/views/workflow/studio-overlays/WorkflowStudioExternalApiDrawer.vue'
import WorkflowStudioSdkHotTuneDrawer from '@/views/workflow/studio-overlays/WorkflowStudioSdkHotTuneDrawer.vue'
import WorkflowStudioShortcutsDialog from '@/views/workflow/studio-overlays/WorkflowStudioShortcutsDialog.vue'
import { upstreamNodeIds } from '@/utils/studioUpstream'
import { buildWorkflowFile, downloadWorkflowFile } from '@/utils/workflowExchange'
import { useWorkflowEmployeeAiExposure } from '@/views/workflow/composables/useWorkflowEmployeeAiExposure'
import { useWorkflowStudioPalette } from '@/views/workflow/composables/useWorkflowStudioPalette'
import { useWorkflowStudioDebugSession } from '@/views/workflow/composables/useWorkflowStudioDebugSession'
import { isPlatformAuthenticated, platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { useWorkflowStudioSessionLifecycle } from '@/views/workflow/composables/useWorkflowStudioSessionLifecycle'
import { useWorkflowStudioCanvasSearch } from '@/views/workflow/composables/useWorkflowStudioCanvasSearch'
import { useWorkflowStudioRuntimeValidation } from '@/views/workflow/composables/useWorkflowStudioRuntimeValidation'
import { useWorkflowStudioPersistence } from '@/views/workflow/composables/useWorkflowStudioPersistence'
import { useWorkflowStudioPanelValidation } from '@/views/workflow/composables/useWorkflowStudioPanelValidation'
import { useWorkflowStudioRelease } from '@/views/workflow/composables/useWorkflowStudioRelease'
import { notifyStaleAgentReferences } from '@/views/workflow/composables/workflowAgentReferenceNotice'
import {
  alignCanvasNodes,
  useWorkflowStudioCanvasActions,
  type NodeAlignmentKind,
} from '@/views/workflow/composables/useWorkflowStudioCanvasActions'
import {
  useWorkflowStudioDebugRun,
} from '@/views/workflow/composables/useWorkflowStudioDebugRun'
import { useWorkflowStudioEvalLink } from '@/views/workflow/composables/useWorkflowStudioEvalLink'
import { useWorkflowStudioHistory } from '@/views/workflow/composables/useWorkflowStudioHistory'
import { useWorkflowStudioResources } from '@/views/workflow/composables/useWorkflowStudioResources'
import { useSandboxOptions } from '@/composables/useSandboxOptions'
import {
  evaluateSandboxSelection,
  inferScriptRuntimeFromPath,
  parseSkillSandboxContract,
} from '@/utils/sandboxConsumer'
import {
  useWorkflowStudioGraphAnalysis,
  type GraphLintItem,
} from '@/views/workflow/composables/useWorkflowStudioGraphAnalysis'
import { formatJson, normalizeJson } from '@/views/workflow/composables/workflowStudioJson'
import { captureInstructionForEmptyDraft } from '@/views/workflow/composables/workflowCaptureInstruction'
import {
  formatHandoffSelectedNodes,
  formatHandoffValidationIssues,
} from '@/views/workflow/composables/workflowStudioHandoffContext'
import { useWorkflowStudioExternalSync } from '@/views/workflow/composables/useWorkflowStudioExternalSync'

const route = useRoute()
const router = useRouter()
const studioHeaderRef = ref<InstanceType<typeof StudioHeader> | null>(null)
const handoffRequirement = ref('')
const { fitView, setCenter, zoomIn, zoomOut, getViewport, viewport, findNode, getSelectedNodes, updateNodeInternals } = useVueFlow()
const canvasNotes = ref<CanvasNote[]>([])
const highlightedRelNodeId = ref<string | null>(null)
const workflowId = computed(() => String(route.params.workflowId || route.params.id || ''))
const studio = ref<WorkflowWorkingCopyState | null>(null)
const graphSpecJson = ref('')

const workflowConversationVariables = computed<WorkflowConversationVariable[]>(() => {
  try {
    const parsed = JSON.parse(graphSpecJson.value || '{}')
    return Array.isArray(parsed.conversationVariables) ? parsed.conversationVariables : []
  } catch {
    return []
  }
})

const canvasJson = ref('')
const emptyWorkspaceGraphSpec = formatJson('{"schemaVersion":2,"nodes":[],"edges":[],"entryNodeId":"","exitNodeIds":[]}')
const emptyWorkspaceCanvas = formatJson('{"schemaVersion":1,"layoutVersion":1,"nodes":[],"edges":[]}')
const activeTab = ref('visual')
const loading = ref(false)
const saving = ref(false)
const validating = ref(false)
const publishing = ref(false)
const pageAssistantSyncing = ref(false)
const releaseChecking = ref(false)
const releaseValidationReady = ref(false)
const layoutRunning = ref(false)
const canvasSearchOpen = ref(false)
const canvasSearchKeyword = ref('')
const canvasSearchIndex = ref(0)
const canvasSearchInputRef = ref()
const nodes = ref<CanvasNode[]>([])
const edges = ref<CanvasEdge[]>([])
const selectedNodeId = ref<string | null>(null)
const selectedEdgeId = ref<string | null>(null)
const visualDirty = ref(false)
const editGeneration = ref(0)
const copiedNode = ref<CanvasNode | null>(null)
const historyPast = ref<string[]>([])
const historyFuture = ref<string[]>([])
const historyApplying = ref(false)
const historyReady = ref(false)
const validation = ref<WorkflowRuntimeValidationResult | null>(null)
const validationRequestError = ref('')
const debugNodeId = ref('')
const debugMessage = ref('这是一条测试消息')
const nodeDebugMessage = ref('这是一条节点测试消息')
const nodeDebugStateJson = ref('{}')
const DEFAULT_NODE_DEBUG_STATE_TEXT = '{\n  "input": "这是一条节点测试消息"\n}'
const nodeDebugStateText = ref(DEFAULT_NODE_DEBUG_STATE_TEXT)
const nodeDebugLoading = ref(false)
const debugLoading = ref(false)
const nodeDebugResult = ref<WorkflowNodeDebugResult | null>(null)
const debugRunResult = ref<WorkflowDebugRunResult | null>(null)
const debugSession = ref<WorkflowDebugSessionView | null>(null)
const debugResult = ref<ChatResponse | null>(null)
const debugInputParams = reactive<Record<string, unknown>>({})
const currentTraceId = ref('')
const traceNodes = ref<TraceNode[]>([])
const runOpsDetail = ref<RunDetail | null>(null)
const replayTraceInput = ref('')
const selectedRecentTraceId = ref('')
const traceReplayLoading = ref(false)
const recentRunsLoading = ref(false)
const recentRuns = ref<RunSummary[]>([])
const selectedDebugStepIndex = ref<number | null>(null)
const currentDebugNodeId = ref('')
const debugPlaybackToken = ref(0)
const propertyPanelCollapsed = ref(true)
type InspectorPanel = 'validation' | 'variables'
const activeInspectorPanel = ref<InspectorPanel | null>(null)

function toggleInspectorPanel(panel: InspectorPanel) {
  activeInspectorPanel.value = activeInspectorPanel.value === panel ? null : panel
}

const nodeSearchOpen = ref(false)
const nodeSearchKeyword = ref('')
const propertyPanelTab = ref<StudioPropertyTab>('config')
const propertyPanelWidth = ref(loadPropertyWidth())
watch(propertyPanelWidth, savePropertyWidth)
const jsonDrawerVisible = ref(false)
const graphSpecSourceBuffer = ref('')
const canvasSourceBuffer = ref('')
const jsonApplying = ref(false)
const debugOpen = ref(false)
const readOnlyTrialOpen = ref(false)
// D28: a draft that calls business methods or HTTP APIs can only be really run as a whole-draft
// read-only trial (ordinary debug refuses them), so the single 调试 entry routes there automatically.
const hasReadOnlyTrialTarget = computed(() => graphHasReadOnlyTrialTarget(graphSpecJson.value)
  || graphHasReadOnlyTrialTarget(studio.value?.graphSpecJson || ''))
const readOnlyTrialAuthorized = computed(() => [PLATFORM_PERMISSION_WORKFLOW_DEBUG,
  PLATFORM_PERMISSION_CAPABILITY_INVOKE].every((permission) => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, permission, 'PROJECT', 'BUILD', studio.value?.projectCode,
)))
const publishDialogOpen = ref(false)
const versionsDialogOpen = ref(false)
const releaseErrors = ref<WorkflowReleaseValidationItem[]>([])
const releaseWarnings = ref<WorkflowReleaseValidationItem[]>([])
const viewportWidth = ref(typeof window === 'undefined' ? 1440 : window.innerWidth)
const lastSavedAt = ref('--:--')
const publishForm = reactive<WorkflowPublishRequest>({
  version: 'v1.0.0',
  note: '',
})
const workflowMeta = reactive({
  name: '',
  keySlug: '',
  workflowKind: '',
  description: '',
  defaultModelInstanceId: '',
})
const {
  nodeTypes,
  modelOptions,
  modelOptionsLoading,
  modelOptionsLoadError,
  knowledgeOptions,
  knowledgeOptionsLoading,
  knowledgeOptionsLoadError,
  reloadKnowledgeOptions,
  credentialOptions,
  toolOptionsLoading,
  toolOptionsLoadError,
  graphNodeTypeCapabilitiesLoaded,
  availableTools,
  loadNodeTypes,
  loadToolOptions,
  loadModelOptions,
  loadGraphResourceOptions,
  loadCredentialOptions,
  handleCredentialCreated,
} = useWorkflowStudioResources({
  studio,
})

// 独立应用按资源动作授权，项目工作流保留原权限。
const canWriteWorkflow = computed(() => !studio.value || independent(studio.value)
  ? !!studio.value && granted(studio.value, 'WRITE') : hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WORKFLOW_WRITE, 'PROJECT', 'BUILD',
  studio.value.projectCode,
))

const canDebugWorkflow = computed(() => !studio.value || independent(studio.value)
  ? !!studio.value && granted(studio.value, 'DEBUG') : hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WORKFLOW_DEBUG, 'PROJECT', 'BUILD',
  studio.value.projectCode,
))

const studioReadOnly = computed(() => {
  const authority = studio.value?.definitionAuthority
  const creationChannel = studio.value?.creationChannel
  return !canWriteWorkflow.value
    || authority === 'SDK' || authority === 'SYSTEM' || creationChannel === 'AI_QUICK_ACCESS'
})
const trustedPageDraftActive = computed(() => {
  try { return JSON.parse(graphSpecJson.value || '{}')?.env?.reachaiTrustedPageDraft === true }
  catch { return false }
})
const canvasReadOnly = computed(() => studioReadOnly.value || trustedPageDraftActive.value)
const codeDefined = computed(() => studio.value?.definitionAuthority === 'SDK')
const canHotTuneSdkWorkflow = computed(() => codeDefined.value && canWriteWorkflow.value)
const sdkHotTuneDrawerOpen = ref(false)
const sdkHotTuneOverrideCount = computed(() => {
  if (!codeDefined.value || !studio.value?.extraJson) return 0
  try {
    const parsed = JSON.parse(studio.value.extraJson)
    const overrides = parsed?.sdkParamOverrides
    return overrides && typeof overrides === 'object' ? Object.keys(overrides).length : 0
  } catch {
    return 0
  }
})

async function handleSdkHotTuneApplied() {
  await loadStudio()
}
const canPublishWorkflow = computed(() => !!studio.value && (independent(studio.value)
  ? granted(studio.value, 'PUBLISH')
  : (!studioReadOnly.value || codeDefined.value) && hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_WORKFLOW_PUBLISH, 'PROJECT', null, studio.value.projectCode)))

const sourceBufferChanged = computed(() =>
  graphSpecSourceBuffer.value !== graphSpecJson.value
  || canvasSourceBuffer.value !== canvasJson.value,
)


const runtimeValidationItems = computed(() => [
  ...(validation.value?.errors || []).map((item) => ({ ...item, level: 'error' as const })),
  ...(validation.value?.warnings || []).map((item) => ({ ...item, level: 'warning' as const })),
])

const studioValidationLabel = computed(() => {
  const localBlockers = graphLintErrors.value.length
  const runtimeBlockers = validation.value?.errors.length || 0
  const warningCount = graphLintWarnings.value.length + (validation.value?.warnings?.length || 0)
  if (localBlockers || runtimeBlockers) return `${localBlockers + runtimeBlockers} 个阻断`
  if (validationRequestError.value) return '校验不可用'
  if (validation.value?.valid && warningCount) return `${warningCount} 个提醒`
  if (validation.value?.valid) return '可发布'
  if (warningCount) return `${warningCount} 个画布提醒`
  return '待校验'
})

const studioValidationTagType = computed(() => {
  if (graphLintErrors.value.length || validation.value?.errors.length || validationRequestError.value) return 'danger'
  if (graphLintWarnings.value.length || validation.value?.warnings?.length) return 'warning'
  return validation.value?.valid ? 'success' : 'info'
})

const hasUnsavedLocalChanges = computed(() => visualDirty.value || workflowMetaDirty())

const handoffSelectedNodes = computed(() =>
  formatHandoffSelectedNodes(nodes.value, selectedNodeId.value, multiSelectedNodes.value),
)

const handoffValidationIssues = computed(() =>
  formatHandoffValidationIssues(graphLintErrors.value, validation.value?.errors || []),
)

const {
  hasExternalUpdate,
  checkExternalRevision,
  dismissExternalUpdate,
  resetExternalSync,
  startExternalSyncListeners,
} = useWorkflowStudioExternalSync({
  workflowId,
  studio,
  loading,
  saving,
  enabled: computed(() => isPlatformAuthenticated.value),
})

let stopExternalSyncListeners: (() => void) | null = null

async function handleRefreshExternalUpdate() {
  if (hasUnsavedLocalChanges.value) {
    try {
      await ElMessageBox.confirm(
        '刷新将加载服务端最新草稿并覆盖当前未保存的本地修改，确定继续吗？',
        '加载最新草稿',
        {
          type: 'warning',
          autofocus: false,
          confirmButtonText: '加载最新（覆盖本地）',
          cancelButtonText: '取消',
        },
      )
    } catch {
      return
    }
  }
  resetExternalSync()
  const refreshed = await loadStudio()
  if (refreshed) {
    await validateRuntime({ silent: true, syncCanvas: false })
    ElMessage.success('已同步服务端最新草稿')
  }
}

function handleHandoffDialogClose() {
  void checkExternalRevision({ force: true })
}

/** 「沉淀成 Skill」创建空白 Workflow 后，把运行步骤带入「交给我的 AI」任务说明。 */
function prefillAiHandoffFromRoute() {
  const instruction = captureInstructionForEmptyDraft(route.query.aiInstruction, canWriteWorkflow.value,
    studio.value?.graphSpecJson, nodes.value.map((node) => node.data.kind))
  if (!instruction) return
  handoffRequirement.value = instruction
  void nextTick(() => studioHeaderRef.value?.openHandoff())
}

const saveBadgeText = computed(() => {
  if (saving.value) return '保存中'
  if (visualDirty.value || workflowMetaDirty()) return '待保存'
  if (studio.value?.hasUnpublishedChanges) {
    return studio.value.activeVersion ? '已保存，待发布' : '草稿已保存'
  }
  if (studio.value?.activeVersion?.version) return `已发布 ${studio.value.activeVersion.version}`
  if (studio.value?.status === 'ACTIVE') return '已发布'
  return lastSavedAt.value === '--:--' ? '已保存' : `已保存 ${lastSavedAt.value}`
})

const saveStateClass = computed(() => ({
  'is-saving': saving.value,
  'is-pending': !saving.value && (visualDirty.value || workflowMetaDirty()),
  'is-unpublished': !saving.value
    && !visualDirty.value
    && !workflowMetaDirty()
    && !!studio.value?.hasUnpublishedChanges,
  'is-saved': !saving.value
    && !visualDirty.value
    && !workflowMetaDirty()
    && !studio.value?.hasUnpublishedChanges,
}))


const defaultEdgeOptions = {
  type: 'smoothstep',
  markerEnd: 'arrowclosed',
  interactionWidth: 18,
}

const connectionLineOptions = {
  type: ConnectionLineType.SmoothStep,
}

function workflowHandleCenters(
  handles?: Array<{ id?: string | null; y: number; height: number }>,
) {
  return Object.fromEntries(
    (handles || []).map((handle) => [
      handle.id?.trim() || WORKFLOW_LAYOUT_DEFAULT_HANDLE_KEY,
      handle.y + handle.height / 2,
    ]),
  )
}

function getWorkflowNodeMeasurement(nodeId: string): WorkflowNodeMeasurement | undefined {
  const graphNode = findNode(nodeId)
  const width = graphNode?.dimensions.width || 0
  const height = graphNode?.dimensions.height || 0
  if (width <= 0 || height <= 0) return undefined
  return {
    width,
    height,
    sourceHandleCenters: workflowHandleCenters(graphNode?.handleBounds.source ?? undefined),
    targetHandleCenters: workflowHandleCenters(graphNode?.handleBounds.target ?? undefined),
  }
}

async function waitForWorkflowNodeMeasurements() {
  await nextTick()
  updateNodeInternals()
  await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()))
  await nextTick()
}

const workflowVisibilityLabel = computed(() => {
  if (studio.value?.status === 'ARCHIVED') return '已归档'
  const activeVersion = studio.value?.activeVersion?.version
  if (!activeVersion) return studio.value?.status === 'ACTIVE' ? '已发布' : '尚未发布'
  return studio.value?.hasUnpublishedChanges
    ? `当前发布 ${activeVersion}`
    : `已发布 ${activeVersion}`
})

const isPageAssistantWorkflow = computed(() => studio.value?.workflowKind === 'PAGE_ASSISTANT')

const studioDisplayName = computed(() => studio.value?.name || workflowMeta.name || '未命名')

const studioKeySlug = computed(() => studio.value?.keySlug || workflowMeta.keySlug || '')

const {
  paletteGroups,
  filteredPaletteGroups,
  kindColor,
  nodeIcon,
} = useWorkflowStudioPalette({
  nodeSearchKeyword,
  nodeTypes,
  graphNodeTypeCapabilitiesLoaded,
})


const studioSandboxOptions = useSandboxOptions({ immediate: false })

const hasSandboxConsumerNodes = computed(() =>
  nodes.value.some((node) =>
    node.data.kind === 'skill'
    || (node.data.kind === 'code' && node.data.codeConfig?.executionMode === 'SANDBOX'),
  ),
)

watch(
  hasSandboxConsumerNodes,
  (active) => {
    if (active && !studioSandboxOptions.options.value && !studioSandboxOptions.loading.value) {
      void studioSandboxOptions.reload()
    }
  },
  { immediate: true },
)

// Every node kind renders through StudioNodeCard; VueFlow still needs one slot per node type.
const studioCanvasNodeKinds: CanvasNodeKind[] = [
  'start', 'end', 'userInput', 'interaction', 'pageAction', 'llm', 'tool', 'knowledge', 'condition',
  'variable', 'template', 'parameter', 'http', 'answer', 'code', 'classifier', 'aggregate', 'approval',
  'loop', 'parallel', 'listOperator', 'subWorkflow', 'knowledgeWrite', 'fileInput', 'fileOutput', 'documentExtract', 'mcp', 'skill',
]
const loopBodyOwners = computed<Record<string, string>>(() => {
  const owners: Record<string, string> = {}
  for (const node of nodes.value) {
    if (node.data.kind !== 'loop') continue
    const label = node.data.label || node.id
    for (const memberId of node.data.loopConfig?.bodyNodeIds || []) {
      if (memberId && !owners[memberId]) owners[memberId] = label
    }
  }
  return owners
})
const nodeCardContext = computed<StudioNodeCardContext>(() => ({
  defaultModelInstanceId: workflowMeta.defaultModelInstanceId,
  modelOptions: modelOptions.value,
  projectCode: studio.value?.projectCode,
  loopOwners: loopBodyOwners.value,
}))

const {
  forgetDebugSession,
  debugCreationKey,
  setDebugCreationKey,
  debugSessionScope,
  applyDebugSession,
  clearDebugSessionView,
  loadStoredDebugSession,
} = useWorkflowStudioDebugSession({
  ownerScope: computed(() => isPlatformAuthenticated.value && platformSessionUser.value
    ? `platform:${platformSessionUser.value.userId}` : ''),
  workflowId,
  workflowKeySlug: computed(() => workflowMeta.keySlug),
  debugSession,
  debugRunResult,
  selectedDebugStepIndex,
  currentDebugNodeId,
  currentTraceId,
  replayTraceInput,
  selectedRecentTraceId,
  refreshWorkflowNodeClasses: () => refreshWorkflowNodeClasses(),
  getDebugSessionById: async (sessionId: string) => {
    const { data } = await getWorkflowDebugSession(sessionId)
    return data
  },
  getDebugSessionByCreationKey: async (key: string) => {
    const { data } = await getWorkflowDebugSessionByCreationKey(key)
    return data
  },
})

const {
  canvasSearchMatches,
  openCanvasSearch,
  closeCanvasSearch,
  focusCanvasSearchMatch,
  focusNextCanvasSearch,
  focusPrevCanvasSearch,
} = useWorkflowStudioCanvasSearch({
  canvasSearchOpen,
  canvasSearchKeyword,
  canvasSearchIndex,
  canvasSearchInputRef,
  nodes,
  selectedNodeId,
  selectedEdgeId,
  setCenter,
}, nextTick)

const {
  hasPanelValidationErrors,
  setPanelValidation,
  clearPanelValidation,
  prunePanelValidation,
  firstPanelValidationMessage,
} = useWorkflowStudioPanelValidation()

function firstSandboxBlockingMessage(): string | null {
  for (const node of nodes.value) {
    const label = node.data.label || node.id
    if (node.data.kind === 'code') {
      const cfg = node.data.codeConfig
      if (cfg?.executionMode === 'SANDBOX' && (cfg.language === 'javascript' || cfg.language === 'python')) {
        const evalRes = evaluateSandboxSelection({
          options: studioSandboxOptions.options.value,
          loading: studioSandboxOptions.loading.value,
          loadError: studioSandboxOptions.errorMessage.value,
          environmentId: cfg.environmentId,
          executionEnabled: true,
          requiredLanguages: [cfg.language === 'python' ? 'python' : 'node'],
          requiresDynamicCode: true,
        })
        if (evalRes.blocking) {
          return `节点 ${label}: ${evalRes.title}`
        }
      }
    } else if (node.data.kind === 'skill') {
      const cfg = node.data.skillConfig
      const parsed = node.data.skillMeta
        ? parseSkillSandboxContract({
            packageManifest: node.data.skillMeta.packageManifest ?? null,
            hasScripts: Boolean(node.data.skillMeta.hasScripts),
          })
        : null
      const envId = (cfg?.environmentId || '').trim()
      const needsSandbox = cfg?.mode === 'SCRIPT' || Boolean(parsed?.hasExecutableScripts) || Boolean(envId)
      if (needsSandbox) {
        const requiredLangs: string[] = []
        if (cfg?.mode === 'SCRIPT' && cfg.scriptPath) {
          const directRt = inferScriptRuntimeFromPath(cfg.scriptPath)
          if (directRt) requiredLangs.push(directRt)
        }
        if (!requiredLangs.length && parsed?.inferredRuntimes.length) {
          requiredLangs.push(...parsed.inferredRuntimes)
        }
        const identities = node.data.skillMeta?.publisher && node.data.skillMeta?.name
          ? [`${node.data.skillMeta.publisher}/${node.data.skillMeta.name}`]
          : []
        const evalRes = evaluateSandboxSelection({
          options: studioSandboxOptions.options.value,
          loading: studioSandboxOptions.loading.value,
          loadError: studioSandboxOptions.errorMessage.value,
          environmentId: envId,
          executionEnabled: true,
          requiredLanguages: requiredLangs,
          requiredComponents: parsed?.required || [],
          skillIdentities: identities,
          requiresDynamicCode: false,
        })
        if (evalRes.blocking) {
          return `节点 ${label}: ${evalRes.title}`
        }
      }
    }
  }
  return null
}

function ensurePanelValidationClear() {
  if (hasPanelValidationErrors.value) {
    ElMessage.error(firstPanelValidationMessage() || '节点配置存在未修正错误，请先修复后再保存/发布/应用')
    return false
  }
  const sandboxBlock = firstSandboxBlockingMessage()
  if (sandboxBlock) {
    ElMessage.error(sandboxBlock)
    return false
  }
  return true
}

const {
  resetWorkflowSessionState: resetWorkflowSessionStateBase,
  clearWorkflowDocumentState: clearWorkflowDocumentStateBase,
} = useWorkflowStudioSessionLifecycle({
  closeCanvasSearch,
  selectedNodeId,
  selectedEdgeId,
  debugNodeId,
  currentDebugNodeId,
  selectedDebugStepIndex,
  nodeDebugResult,
  debugRunResult,
  debugSession,
  debugResult,
  validation,
  visualDirty,
  historyPast,
  historyFuture,
  historyReady,
  studio,
  graphSpecJson,
  canvasJson,
  nodes,
  edges,
  emptyGraphSpecJson: emptyWorkspaceGraphSpec,
  emptyCanvasJson: emptyWorkspaceCanvas,
  resetHistorySnapshot: () => resetHistorySnapshot(),
  forgetDebugSession,
})

function resetWorkflowSessionState() {
  clearPanelValidation()
  resetWorkflowSessionStateBase()
}

function clearWorkflowDocumentState() {
  clearPanelValidation()
  clearWorkflowDocumentStateBase()
}

const selectedNodeTrace = computed(() =>
  selectedNodeId.value ? nodeTraceStates.value[selectedNodeId.value] || null : null,
)

const canReadPublishedRuns = computed(() => !!studio.value?.projectCode && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_RUNOPS_READ, 'PROJECT', 'OPERATE', studio.value?.projectCode,
))

function openPublishedRuns() {
  if (!workflowId.value || !canReadPublishedRuns.value) return
  router.push({ path: '/runops', query: {
    projectCode: studio.value?.projectCode || '', keyword: workflowId.value,
  } })
}

const selectedNode = computed(() =>
  nodes.value.find((node) => node.id === selectedNodeId.value) || null,
)

const selectedEdge = computed(() =>
  edges.value.find((edge) => edge.id === selectedEdgeId.value) || null,
)

const selectedEdgeSourceNode = computed(() =>
  selectedEdge.value ? nodes.value.find((node) => node.id === selectedEdge.value?.source) || null : null,
)

const selectedEdgeRouteOptions = computed(() => sourceRouteOptions(selectedEdgeSourceNode.value))

function sourceRouteOptions(source?: CanvasNode | null) {
  if (source?.data.kind === 'knowledge' && source.data.knowledgeConfig?.evidencePolicy !== 'OPTIONAL') {
    return [
      { value: 'route:evidence', label: '有证据' },
      { value: 'route:no_evidence', label: '无证据' },
    ]
  }
  if (source?.data.kind === 'condition') {
    const groups = source.data.conditionConfig?.groups || []
    return groups
      .filter((group) => group.id?.trim())
      .map((group) => ({
        value: `route:${group.id.trim()}`,
        label: group.label || `路由：${group.id}`,
      }))
  }
  if (source?.data.kind === 'classifier') {
    return (source.data.classifierConfig?.classes || [])
      .filter((item) => item.id?.trim())
      .map((item) => ({
        value: `route:${item.id.trim()}`,
        label: item.label || item.id,
      }))
  }
  if (source?.data.kind === 'approval') {
    return [
      { value: 'route:approved', label: '批准' },
      { value: 'route:rejected', label: '拒绝' },
    ]
  }
  // LOOP FOREACH v1: single always outgoing edge; no continue/done routes.
  return []
}

const selectedEdgeConditionOptions = computed(() => {
  if (selectedEdgeSourceNode.value?.data.kind === 'knowledge'
    && selectedEdgeSourceNode.value.data.knowledgeConfig?.evidencePolicy !== 'OPTIONAL') {
    return selectedEdgeRouteOptions.value
  }
  // Only conditions the Runtime evaluates; release validation rejects anything else on non-branch nodes.
  const routes = selectedEdgeRouteOptions.value
  return [
    { value: 'always', label: '默认' },
    { value: 'error', label: '失败时' },
    { value: 'empty', label: '结果为空' },
    { value: 'not_empty', label: '有结果' },
    ...(routes.length ? [{ value: 'else', label: '其他分支' }] : []),
    ...routes,
  ]
})

// Interaction, page-action and loop nodes emit routes Studio cannot list ahead of time.
const selectedEdgeAllowsCustomRoute = computed(() =>
  ['interaction', 'pageAction', 'loop'].includes(selectedEdgeSourceNode.value?.data.kind || ''),
)

const canCopySelectedNode = computed(() =>
  !!selectedNode.value && !['start', 'end'].includes(selectedNode.value.data.kind),
)
const canDeleteSelection = computed(() =>
  !!selectedEdge.value || (!!selectedNode.value && !['start', 'end'].includes(selectedNode.value.data.kind)),
)

const debugInputFields = computed<StudioFieldSchema[]>(() => {
  const userInputNode = nodes.value.find((node) => node.data.kind === 'userInput')
  return (userInputNode?.data.userInputConfig?.fields || [])
    .filter((field) => !!field.name?.trim())
})

const debugSessionSteps = computed<WorkflowDebugStepResult[]>(() =>
  debugSession.value?.steps || debugRunResult.value?.steps || [],
)

const {
  workflowExecutionPath,
  workflowExecutionNodeIds,
  workflowHitEdgeKeys,
  workflowReplaySummary,
  nodeTraceStates,
  nodeTraceList,
  debugOpsItems,
  lastRouteForNode,
} = useWorkflowStudioTraceProjection({
  nodes,
  debugRunResult,
  nodeDebugResult,
  debugResult,
  runOpsDetail,
  traceNodes,
})

const studioRecentRuns = computed(() => {
  const currentWorkflowId = workflowId.value
  const currentWorkflowName = (studio.value?.name || workflowMeta.name || '').trim()
  const currentWorkflowKeySlug = (studio.value?.keySlug || workflowMeta.keySlug || '').trim()
  const matched = recentRuns.value.filter((run) =>
    runMatchesCurrentWorkflow(run, currentWorkflowId, currentWorkflowName, currentWorkflowKeySlug),
  )
  return matched.length ? matched : recentRuns.value
})

const studioRecentRunsPlaceholder = computed(() => {
  const currentWorkflowId = workflowId.value
  const currentWorkflowName = (studio.value?.name || workflowMeta.name || '').trim()
  const currentWorkflowKeySlug = (studio.value?.keySlug || workflowMeta.keySlug || '').trim()
  const matchedCount = recentRuns.value.filter((run) =>
    runMatchesCurrentWorkflow(run, currentWorkflowId, currentWorkflowName, currentWorkflowKeySlug),
  ).length
  if (!recentRuns.value.length) {
    return '选择最近运行'
  }
  if (matchedCount > 0) {
    return '当前 Workflow 最近运行'
  }
  return '最近运行（含其他 Workflow）'
})

const variablePreview = computed(() => {
  const flowNodes = nodes.value
    .filter((n) => n.data.kind !== 'start' && n.data.kind !== 'end')
    .map((n) => ({
      id: n.id,
      kind: n.data.kind,
      ref: n.data.toolConfig?.ref || '',
      outputAlias: n.data.outputAlias || '',
      inputSchema: n.data.inputSchema || {},
      outputSchema: n.data.outputSchema || {},
      inputFields: n.data.userInputConfig?.fields || [],
      interactionFields: n.data.interactionConfig?.fields || [],
      inputMapping: n.data.pageActionConfig?.args || n.data.toolConfig?.inputMapping || n.data.mcpConfig?.inputMapping || n.data.skillConfig?.inputs || n.data.inputMapping || {},
      outputs: n.data.outputs || [],
      assignments: n.data.assignments || {},
      parameters: n.data.parameterConfig?.fields || [],
    }))
  return {
    context: {
      userId: '$context.userId',
      tenantId: '$context.tenantId',
      roles: '$context.roles',
    },
    nodes: flowNodes,
  }
})

function markCanvasDirty() {
  if (loading.value || historyApplying.value || !historyReady.value) return
  editGeneration.value += 1
  visualDirty.value = true
  validation.value = null
  validationRequestError.value = ''
}

function handleCanvasNodesChange(changes: Array<{ type?: string }>) {
  if (changes.some((change) => ['add', 'remove', 'position'].includes(change.type || ''))) {
    markCanvasDirty()
  }
}

function handleCanvasEdgesChange(changes: Array<{ type?: string }>) {
  if (changes.some((change) => ['add', 'remove'].includes(change.type || ''))) {
    markCanvasDirty()
  }
}

const {
  decorateWorkflowEdge,
  decorateWorkflowNode,
  refreshWorkflowNodeClasses,
  canvasSnapshot,
  serializeWorkflowEdge,
  onConnect,
  copySelectedNode,
  pasteCopiedNode,
  duplicateNodeById,
  deleteEdgeById,
  connectAppendedNode,
  insertNodeBetweenEdge,
  deleteSelection,
  deleteNodeById,
  deleteSelectedNode,
  syncSelectedEdgeLabel,
  edgeDisplayLabel,
  stripTransientNodeClasses,
} = useWorkflowStudioCanvasActions({
  studioReadOnly: canvasReadOnly,
  nodes,
  edges,
  canvasNotes,
  highlightedRelNodeId,
  selectedNodeId,
  selectedEdgeId,
  debugNodeId,
  copiedNode,
  currentDebugNodeId,
  nodeTraceStates,
  canCopySelectedNode,
  selectedNode,
  selectedEdge,
  workflowExecutionPath,
  workflowHitEdgeKeys,
  workflowExecutionSourceNodeIds: workflowExecutionNodeIds,
  getNodeDebugState: (nodeId) => nodeDebugStateForCanvas(nodeId),
  getLastRouteForNode: lastRouteForNode,
  markCanvasDirty,
  syncJsonFromCanvas: () => syncJsonFromCanvas(),
  activeTab,
  fitView,
  nextTick,
  nodeTypes,
  graphNodeTypeCapabilitiesLoaded,
})

const {
  graphVariables,
  graphLintItems,
  graphLintErrors,
  graphLintWarnings,
  autoLayoutWorkflowCanvas,
} = useWorkflowStudioGraphAnalysis({
  nodes,
  edges,
  conversationVariables: workflowConversationVariables,
  workflowInputSchemaJson: computed(() => studio.value?.inputSchemaJson ?? null),
  sandboxOptions: studioSandboxOptions.options,
  sandboxOptionsLoading: studioSandboxOptions.loading,
  sandboxOptionsError: studioSandboxOptions.errorMessage,
  decorateWorkflowNode,
  markCanvasDirty,
  syncJsonFromCanvas,
  waitForNodeMeasurements: waitForWorkflowNodeMeasurements,
  getNodeMeasurement: getWorkflowNodeMeasurement,
})

const {
  canUndo,
  canRedo,
  currentSnapshotText,
  pushHistorySnapshot,
  resetHistorySnapshot,
  undoCanvas,
  redoCanvas,
} = useWorkflowStudioHistory({
  historyPast,
  historyFuture,
  historyApplying,
  historyReady,
  nodes,
  edges,
  canvasNotes,
  selectedNodeId,
  selectedEdgeId,
  visualDirty,
  editGeneration,
  stripTransientNodeClasses,
  decorateWorkflowNode,
  decorateWorkflowEdge,
  serializeWorkflowEdge,
  syncJsonFromCanvas: () => syncJsonFromCanvas(),
  nextTick,
})

function applyCanvasFromStudio(state: WorkflowWorkingCopyState) {
  clearPanelValidation()
  const snapshot = workflowStudioToCanvas(state)
  nodes.value = (snapshot.nodes || []).map(decorateWorkflowNode)
  edges.value = (snapshot.edges || []).map(decorateWorkflowEdge)
  canvasNotes.value = (snapshot.notes || []).map((note) => ({
    ...note,
    position: { ...note.position },
  }))
  highlightedRelNodeId.value = null
  selectedNodeId.value = null
  selectedEdgeId.value = null
  visualDirty.value = false
  nextTick(() => fitView({ padding: 0.2, duration: 240 }))
}

function syncJsonFromCanvas() {
  // SDK GraphSpec carries the effective hot-tuned values and resource bindings
  // that a read-only canvas cannot reconstruct, including when opening source.
  if (!studio.value || codeDefined.value) return
  const saveRequest = workflowCanvasToSaveRequest({
    ...studio.value,
    graphSpecJson: graphSpecJson.value,
    canvasJson: canvasJson.value,
  }, canvasSnapshot())
  graphSpecJson.value = formatJson(saveRequest.graphSpecJson)
  canvasJson.value = formatJson(saveRequest.canvasJson || '{"schemaVersion":1,"layoutVersion":1,"nodes":[],"edges":[]}')
  validation.value = null
}

function handlePanelValidationChange(payload: { nodeId?: string; valid: boolean; message?: string }) {
  if (!payload?.nodeId) return
  setPanelValidation(payload.nodeId, {
    valid: !!payload.valid,
    message: payload.message,
  })
}

const {
  workflowMetaDirty,
  loadStudio,
  saveStudio,
} = useWorkflowStudioPersistence({
  workflowId,
  studioReadOnly,
  saving,
  loading,
  studio,
  graphSpecJson,
  canvasJson,
  nodes,
  workflowMeta,
  visualDirty,
  editGeneration,
  lastSavedAt,
  validation,
  applyCanvasFromStudio,
  syncJsonFromCanvas,
  resetHistorySnapshot: () => resetHistorySnapshot(),
  loadCredentialOptions,
  clearWorkflowDocumentState,
  ensurePanelValidationClear,
})

function handleStudioRun() {
  if (!canDebugWorkflow.value) return
  if (hasReadOnlyTrialTarget.value) {
    readOnlyTrialOpen.value = true
    return
  }
  void handleDebug()
}

function handleStudioRunMode(mode: 'trial' | 'sandbox') {
  if (mode === 'sandbox') {
    readOnlyTrialOpen.value = false
    void handleDebug()
    return
  }
  debugOpen.value = false
  readOnlyTrialOpen.value = true
}

function handleSwitchToSandboxDebug() {
  readOnlyTrialOpen.value = false
  void handleDebug()
}

function handleSwitchToReadOnlyTrial() {
  debugOpen.value = false
  readOnlyTrialOpen.value = true
}

function focusReadOnlyTrialNode(nodeId: string) {
  if (!nodeId || !nodes.value.some((node) => node.id === nodeId)) return
  selectedNodeId.value = nodeId
  selectedEdgeId.value = null
  propertyPanelCollapsed.value = false
  focusDebugNode(nodeId)
}

function handlePublishDialogFocusNode(nodeId: string) {
  if (publishing.value) return
  publishDialogOpen.value = false
  focusReadOnlyTrialNode(nodeId)
}

const debugPinnableNodes = computed(() =>
  nodes.value
    .filter((node) => node.data?.kind !== 'start' && node.data?.kind !== 'end')
    .map((node) => ({ id: node.id, label: node.data?.label || node.id })),
)

async function handleSaveStudio() {
  const saved = await saveStudio()
  if (saved) {
    await validateRuntime({ silent: true, syncCanvas: false })
  }
  return saved
}

function resolveAiModelInstanceId() {
  return workflowMeta.defaultModelInstanceId.trim()
    || studio.value?.defaultModelInstanceId
    || modelOptions.value[0]?.id
    || ''
}

const {
  nodeDebugState: resolveNodeDebugState,
  nodeRunClass: resolveNodeRunClass,
  nodeRunLabel: resolveNodeRunLabel,
  focusDebugNode,
  selectDebugStep,
  openNodeTrace,
  handleDebug,
  handleRunWorkingCopyDebug,
  handleDebugInteractionSubmit,
  handleDebugInteractionCancel,
  handleCancelDebugSession,
  handleRestoreDebugSession,
  loadRecentStudioRuns,
  handleLoadTraceReplay,
  handleRecentTraceChange,
  clearTraceReplay,
  recentRunLabel,
  handleRunPublishedDebug,
  handleRunNodeDebug,
  handleRerunFromNode,
  pinnedNodeOutputs,
  pinNodeOutput,
  unpinNodeOutput,
  clearPinnedOutputs,
  debugVariableOverrides,
  setDebugVariableOverrides,
  clearDebugVariableOverrides,
  runDebugBatchRow,
  applyLastRunStateToNodeTest,
  isDebugStepRunning,
  debugConversationSnapshot,
  workflowInitialUiRequest,
  workflowInitialChatField,
  isDebugConversationBusy,
  disposeDebugConversation,
} = useWorkflowStudioDebugRun({
  canDebug: canDebugWorkflow,
  debugCreationKey,
  setDebugCreationKey,
  debugSessionScope,
  workflowId,
  studio,
  workflowMeta,
  graphSpecJson,
  canvasJson,
  nodes,
  debugOpen,
  propertyPanelCollapsed,
  debugLoading,
  nodeDebugLoading,
  traceReplayLoading,
  recentRunsLoading,
  debugNodeId,
  debugMessage,
  nodeDebugMessage,
  nodeDebugStateJson,
  debugInputParams,
  currentTraceId,
  traceNodes,
  runOpsDetail,
  replayTraceInput,
  selectedRecentTraceId,
  recentRuns,
  selectedDebugStepIndex,
  currentDebugNodeId,
  debugPlaybackToken,
  nodeDebugResult,
  debugRunResult,
  debugSession,
  debugResult,
  selectedNodeId,
  selectedEdgeId,
  selectedNode,
  nodeDebugStateText,
  debugInputFields,
  resolveAiModelInstanceId,
  syncJsonFromCanvas,
  canvasSnapshot,
  refreshWorkflowNodeClasses,
  applyDebugSession,
  forgetDebugSession,
  loadStoredDebugSession,
  getViewport,
  setCenter,
  nextTick,
  findNodePosition: (nodeId) => {
    const node = nodes.value.find((item) => item.id === nodeId)
    return node ? node.position : null
  },
  parseOptionalObject,
  ensurePanelValidationClear,
})

// After a full debug run, the node test box starts from that run's data unless the author already edited it.
watch(() => debugRunResult.value?.stateSnapshot, (snapshot) => {
  if (snapshot && nodeDebugStateText.value === DEFAULT_NODE_DEBUG_STATE_TEXT) {
    applyLastRunStateToNodeTest({ silent: true })
  }
})

// Preserve per-node test message, state JSON, and last result when switching between canvas nodes.
const nodeTestDraftById = new Map<string, { message: string; stateText: string; result: WorkflowNodeDebugResult | null }>()
watch(debugSessionScope, () => nodeTestDraftById.clear(), { flush: 'sync' })
watch(selectedNodeId, (nextId, prevId) => {
  if (prevId) {
    nodeTestDraftById.set(prevId, {
      message: nodeDebugMessage.value,
      stateText: nodeDebugStateText.value,
      result: nodeDebugResult.value?.nodeId === prevId ? nodeDebugResult.value : (nodeTestDraftById.get(prevId)?.result ?? null),
    })
  }
  if (!nextId) return
  const saved = nodeTestDraftById.get(nextId)
  if (saved) {
    nodeDebugMessage.value = saved.message
    nodeDebugStateText.value = saved.stateText
    nodeDebugResult.value = saved.result
  } else {
    nodeDebugMessage.value = '这是一条节点测试消息'
    nodeDebugStateText.value = DEFAULT_NODE_DEBUG_STATE_TEXT
    nodeDebugResult.value = null
    if (debugRunResult.value?.stateSnapshot || debugRunResult.value?.steps?.length) {
      applyLastRunStateToNodeTest({ silent: true })
    }
  }
})

function handleRerunFromSelectedNode(nodeId: string) {
  if (!canDebugWorkflow.value) return
  debugOpen.value = true
  void handleRerunFromNode(nodeId)
}

const {
  evalTargetOpen,
  evalTargetsLoadError,
  evalTargets,
  hiddenEvalTargetCount,
  openWorkflowEval,
  openAgentEval,
} = useWorkflowStudioEvalLink({
  workflowId,
  openPath: (path) => { void router.push(path) },
})

let reviewCheck = 0
const reviewStatus = ref('')
const canEvaluateReview = computed(() => !!studio.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_AGENT_EVALUATE, 'PROJECT', null, studio.value.projectCode,
))
async function refreshImprovementReview() {
  const current = studio.value
  if (!publishDialogOpen.value || !current?.improvementReview || saving.value ||
      publishing.value || hasUnsavedLocalChanges.value) return
  const request = ++reviewCheck
  reviewStatus.value = '正在核对本次草稿的评测记录…'
  try {
    const { data } = await getWorkflowWorkingCopy(current.workflowId)
    if (request !== reviewCheck || current !== studio.value || !publishDialogOpen.value ||
        saving.value || publishing.value || hasUnsavedLocalChanges.value) return
    if (current.workflowId !== data.workflowId || data.projectCode !== current.projectCode ||
        data.revision !== current.revision || data.improvementReview?.revision !== current.revision ||
        data.improvementReview?.evidenceId !== current.improvementReview.evidenceId) {
      reviewStatus.value = '草稿或来源已变化，请重新加载 Studio 核对。'
      return
    }
    current.improvementReview = data.improvementReview
    reviewStatus.value = ''
  } catch {
    if (request === reviewCheck && publishDialogOpen.value) reviewStatus.value = '暂时无法刷新评测结果，请稍后重试。'
  }
}
watch(publishDialogOpen, open => {
  if (open) void refreshImprovementReview()
  else { reviewCheck += 1; reviewStatus.value = '' }
})

function openImprovementEvaluation() {
  const review = studio.value?.improvementReview
  if (!review || !studio.value?.revision || reviewStatus.value || publishing.value) return
  if (!canEvaluateReview.value) return ElMessage.warning('请由有项目评测权限的人员核对草稿。')
  if (review.revision !== studio.value.revision || saving.value || hasUnsavedLocalChanges.value ||
      (jsonDrawerVisible.value && sourceBufferChanged.value)) {
    return ElMessage.warning('请先保存当前草稿，再对已保存的修订评测。')
  }
  const href = router.resolve({
    path: '/runops/evals/workflows/' + encodeURIComponent(workflowId.value),
    query: {
      evolutionRevision: review.revision, evolutionSystem: studio.value.projectCode || undefined,
      evolutionItem: review.evidenceId,
      evolutionFromStudio: '1',
      compareDraftTo: review.baselineVersionId ? String(review.baselineVersionId) : undefined,
      experimentId: review.evaluation.experimentId ? String(review.evaluation.experimentId) : undefined,
    },
  }).href
  window.open(href, '_blank', 'noopener')
}

function openEvalOverview() {
  evalTargetOpen.value = false
  void router.push('/runops/evals')
}

async function syncPublishedPageAssistant(options: { silent?: boolean } = {}) {
  const current = studio.value
  if (!current || current.workflowKind !== 'PAGE_ASSISTANT') return false

  if (!current.projectId && !current.projectCode?.trim()) {
    if (!options.silent) {
      ElMessage.error('当前页面助手缺少项目归属，无法同步到页面副驾驶。')
    }
    return false
  }

  pageAssistantSyncing.value = true
  try {
    // Read the target and its revision first; a conflict is shown, never retried with a newer revision.
    const { data: context } = await getPageAssistantAttachContext(workflowId.value)
    const { data } = await attachPageAssistantWorkflowTool(workflowId.value, {
      ...(context.targetExists ? { baseRevision: context.revision } : { createTarget: true }),
      modelInstanceId: current.defaultModelInstanceId || workflowMeta.defaultModelInstanceId || null,
    })
    if (!options.silent) {
      ElMessage.success(`已同步到页面副驾驶（${data.agentKeySlug} 配置 v${data.configVersionNo}）`)
    }
    return true
  } catch (error) {
    if (!options.silent) {
      const response = (error as { response?: { status?: number; data?: { message?: string; error?: string; code?: string } } })?.response
      ElMessage.error(response?.data?.code === 'AGENT_DRAFT_CHANGED'
        ? '页面副驾驶刚被修改，请先查看它的当前配置，再重新同步。'
        : response?.data?.message || response?.data?.error || '页面副驾驶同步失败')
      return false
    }
    throw error
  } finally {
    pageAssistantSyncing.value = false
  }
}

const employeeAiExposure = useWorkflowEmployeeAiExposure({
  workflowId,
  sessionId: platformSessionId,
  workflowName: () => workflowMeta.name || studio.value?.name || '',
  workflowDescription: () => workflowMeta.description || studio.value?.description,
  nodes,
  publishDialogOpen: computed(() => !!studio.value?.projectCode && publishDialogOpen.value),
})

const {
  publishWarnings,
  publishWorkflow,
  releaseValidationKey,
  handlePublishWorkflow,
} = useWorkflowStudioRelease({
  reviewDirty: computed(() => !!reviewStatus.value || hasUnsavedLocalChanges.value || saving.value || (jsonDrawerVisible.value && sourceBufferChanged.value)),
  workflowId,
  studioReadOnly,
  canPublish: canPublishWorkflow,
  studio,
  nodes,
  graphLintErrors,
  graphLintWarnings,
  editGeneration,
  publishing,
  releaseChecking,
  releaseValidationReady,
  publishDialogOpen,
  releaseErrors,
  releaseWarnings,
  publishForm,
  validateWorkingCopy: () => validateRuntime({ silent: true, syncCanvas: !codeDefined.value }),
  saveStudio,
  loadStudio,
  ensurePanelValidationClear,
  syncPublishedPageAssistant: () => syncPublishedPageAssistant({ silent: true }),
  afterPublished: async (publishedWorkflowId) => {
    if (studio.value?.projectCode) await employeeAiExposure.exposeAfterPublish(publishedWorkflowId)
    await notifyStaleAgentReferences(
      publishedWorkflowId,
      () => { versionsDialogOpen.value = true },
    )
  },
})

function handlePublishDialogBeforeClose(done: () => void) {
  if (!publishing.value) done()
}

const primaryOverlayRefs = [
  debugOpen,
  evalTargetOpen,
  jsonDrawerVisible,
  publishDialogOpen,
  versionsDialogOpen,
]

watch(
  () => primaryOverlayRefs.map((item) => item.value),
  (visible, previous) => {
    const openedIndex = visible.findIndex((shown, index) => shown && !previous[index])
    if (openedIndex < 0) return
    const publishIndex = primaryOverlayRefs.indexOf(publishDialogOpen)
    if (publishing.value && publishDialogOpen.value && openedIndex !== publishIndex) {
      primaryOverlayRefs[openedIndex].value = false
      return
    }
    primaryOverlayRefs.forEach((item, index) => {
      if (index !== openedIndex && item.value) item.value = false
    })
  },
)

function nodeDebugStateForCanvas(nodeId: string) {
  return resolveNodeDebugState(nodeId, nodeTraceStates.value)
}

function nodeDebugState(nodeId: string) {
  return nodeDebugStateForCanvas(nodeId)
}

function nodeRunClass(nodeId: string) {
  return resolveNodeRunClass(nodeId, nodeTraceStates.value)
}

function nodeRunLabel(nodeId: string) {
  return resolveNodeRunLabel(nodeId, nodeTraceStates.value)
}

const envVariableOptions = computed<StudioVariableOption[]>(() => Object.keys(workflowEnv.value || {}).map((name) => ({
  value: `env.${name}`,
  label: `环境变量 · ${name}`,
  group: '环境变量',
  description: '工作流级常量',
})))

const conversationVariableOptions = computed<StudioVariableOption[]>(() => (workflowConversationVariables.value || []).map((item) => ({
  value: `conversation.${item.name}`,
  label: `对话变量 · ${item.name}`,
  group: '对话变量',
  description: item.description || `多轮持久变量 (${item.type || 'string'})`,
})))

const variableOptions = computed<StudioVariableOption[]>(() => {
  const options: StudioVariableOption[] = [
    { value: 'params', label: '用户输入 · 全部参数', group: '用户输入', description: '用户输入节点写入的 params 对象' },
    { value: 'sys.userId', label: '系统变量 · 当前用户 ID', group: '系统变量', description: '运行上下文用户标识' },
    { value: 'sys.tenantId', label: '系统变量 · 租户 ID', group: '系统变量', description: '运行上下文租户标识' },
    { value: 'sys.roles', label: '系统变量 · 用户角色', group: '系统变量', description: '当前用户角色列表' },
    { value: 'sys.projectId', label: '系统变量 · 所属项目 ID', group: '系统变量', description: '工作流所属项目数字 ID' },
    { value: 'sys.projectCode', label: '系统变量 · 所属项目', group: '系统变量', description: '工作流所属项目编码' },
    { value: 'sys.sessionId', label: '系统变量 · 会话 ID', group: '系统变量', description: '当前对话或调试会话标识' },
    { value: 'sys.conversationId', label: '系统变量 · 多轮对话 ID', group: '系统变量', description: '跨轮次工作流对话标识' },
    { value: 'sys.runId', label: '系统变量 · 运行编号', group: '系统变量', description: '本次运行的编号' },
    { value: 'sys.channel', label: '系统变量 · 调用渠道', group: '系统变量', description: 'MCP / AGENT / AUTOMATION / DEBUG 等' },
    { value: 'sys.now', label: '系统变量 · 当前时间', group: '系统变量', description: '运行开始时间，ISO 格式' },
    { value: 'sys.today', label: '系统变量 · 今天日期', group: '系统变量', description: '运行开始日期 yyyy-MM-dd' },
    ...envVariableOptions.value,
    ...conversationVariableOptions.value,
    { value: 'input', label: '运行态 · 原始输入消息', group: '运行态变量', description: '本次运行的原始消息' },
    { value: 'answer', label: '运行态 · 最终回答', group: '运行态变量', description: '当前已生成的 answer' },
    { value: 'lastOutput', label: '运行态 · 上一步输出', group: '运行态变量', description: '便捷变量，适合快速串联原型' },
    { value: 'lastRoute', label: '运行态 · 命中分支', group: '运行态变量', description: '条件或意图分类节点最近一次路由' },
  ]
  const upstream = selectedNodeId.value ? upstreamNodeIds(selectedNodeId.value, nodes.value, edges.value) : null
  for (const item of graphVariables.value) {
    if (!item.name || item.name === selectedNodeId.value) continue
    // Only outputs of nodes that run before the selected node can be read there (workflow-level inputs are always readable).
    if (upstream && item.nodeId && item.nodeId !== 'workflow-input' && !upstream.has(item.nodeId)) continue
    options.push({
      value: item.name,
      label: item.label || `${item.source} · ${item.name}`,
      group: item.group || '节点输出',
      description: item.description || item.name,
      nodeId: item.nodeId,
      source: item.source,
      valueType: item.valueType,
    })
    if (item.group !== '用户输入' && !item.name.startsWith('nodeOutput.') && !item.name.startsWith('var.')) {
      options.push({
        value: `var.${item.name}`,
        label: `${item.source} · 业务别名 ${item.name}`,
        group: '节点输出',
        description: `var.${item.name}`,
        nodeId: item.nodeId,
        source: item.source,
        valueType: item.valueType,
      })
    }
    options.push({
      value: `nodeOutput.${item.nodeId}`,
      label: `${item.source} · 节点原始输出`,
      group: '节点输出',
      description: `nodeOutput.${item.nodeId}`,
      nodeId: item.nodeId,
      source: item.source,
    })
  }
  const seen = new Set<string>()
  return options.filter((item) => {
    if (!item.value || seen.has(item.value)) return false
    seen.add(item.value)
    return true
  })
})

const businessMethodRequestScope = computed(() => [
  platformSessionId.value || '',
  workflowId.value || '',
  studio.value?.projectId || '',
  studio.value?.projectCode || '',
].join('\u0000'))

onMounted(async () => {
  updateViewportWidth()
  // The generic catalog is project-authorized.  Load the working copy first so
  // its project identity is available before the selector issues its request.
  await loadStudio()
  await Promise.all([
    loadNodeTypes(),
    loadToolOptions(studio.value),
    loadGraphResourceOptions(nodes.value.map((node) => node.data.kind)),
  ])
  focusReferenceNode()
  prefillAiHandoffFromRoute()
  resetHistorySnapshot()
  await validateRuntime({ silent: true, syncCanvas: false })
  window.addEventListener('focus', refreshImprovementReview)
  window.addEventListener('resize', updateViewportWidth)
  window.addEventListener('keydown', handleStudioShortcut)
  stopExternalSyncListeners = startExternalSyncListeners()
})

onUnmounted(() => {
  clearPanelValidation()
  stopExternalSyncListeners?.()
  stopExternalSyncListeners = null
  window.removeEventListener('focus', refreshImprovementReview)
  window.removeEventListener('resize', updateViewportWidth)
  window.removeEventListener('keydown', handleStudioShortcut)
  disposeDebugConversation()
})

watch(
  () => [studio.value?.workflowId, studio.value?.projectId, studio.value?.projectCode,
    ...nodes.value.map((node) => node.data.kind)].join('\u0000'),
  () => { void loadGraphResourceOptions(nodes.value.map((node) => node.data.kind)) },
)

watch(debugOpen, (open) => {
  if (!open) disposeDebugConversation()
})

watch(
  () => nodes.value.map((node) => node.id).sort().join('\u0000'),
  () => prunePanelValidation(nodes.value.map((node) => node.id)),
)

watch(
  () => currentSnapshotText(),
  () => {
    if (!historyReady.value || historyApplying.value) return
    pushHistorySnapshot()
    markCanvasDirty()
  },
  { flush: 'post' },
)

watch(
  () => [
    workflowMeta.name,
    workflowMeta.keySlug,
    workflowMeta.workflowKind,
    workflowMeta.description,
    workflowMeta.defaultModelInstanceId,
  ].join('\u0000'),
  () => {
    if (studio.value && workflowMetaDirty()) {
      editGeneration.value += 1
      validation.value = null
      validationRequestError.value = ''
    }
  },
)

watch(
  canvasSearchKeyword,
  () => {
    canvasSearchIndex.value = 0
    if (canvasSearchOpen.value && canvasSearchMatches.value.length) {
      focusCanvasSearchMatch(0)
    }
  },
)

watch(
  () => [
    currentDebugNodeId.value,
    debugSessionSteps.value.length,
    debugSessionSteps.value.map((step) => `${step.nodeId}:${step.status}:${step.nextNodeId || ''}`).join('|'),
  ].join('::'),
  () => refreshWorkflowNodeClasses(),
)

function updateViewportWidth() {
  viewportWidth.value = window.innerWidth
}

watch(
  workflowId,
  async (nextId, prevId) => {
    if (!nextId || nextId === prevId) return
    handoffRequirement.value = ''
    resetExternalSync()
    resetWorkflowSessionState()
    validationRequestError.value = ''
    await loadStudio()
    await validateRuntime({ silent: true, syncCanvas: false })
  },
)

const { validateRuntime } = useWorkflowStudioRuntimeValidation({
  workflowId, studio, graphSpecJson,
  defaultModelInstanceId: computed(() => workflowMeta.defaultModelInstanceId),
  editGeneration, nodes, validating, validation, validationRequestError, syncJsonFromCanvas,
})

type PendingInsertContext =
  | { mode: 'append'; sourceNodeId: string; sourceHandle?: string }
  | { mode: 'insert-on-edge'; edgeId: string }
  | { mode: 'loop-body'; loopNodeId: string }

const pendingInsertContext = ref<PendingInsertContext | null>(null)

const multiSelectedNodes = computed(() =>
  (getSelectedNodes.value || []).filter((node) => nodes.value.some((item) => item.id === node.id)),
)

const deletableMultiSelectedIds = computed(() =>
  multiSelectedNodes.value
    .filter((node) => !['start', 'end'].includes(node.data?.kind))
    .map((node) => node.id),
)

const loopContainerFrames = computed(() => {
  const measurements: Record<string, LoopNodeBox> = {}
  for (const node of nodes.value) {
    const graphNode = findNode(node.id)
    const width = graphNode?.dimensions?.width || 0
    const height = graphNode?.dimensions?.height || 0
    if (width > 0 && height > 0) measurements[node.id] = { width, height }
  }
  return computeLoopContainerFrames(nodes.value, measurements)
})

function addCanvasNote() {
  if (canvasReadOnly.value) return
  const vp = getViewport()
  const zoom = vp.zoom || 1
  const x = Math.round((-vp.x + 260) / zoom + canvasNotes.value.length * 24)
  const y = Math.round((-vp.y + 140) / zoom + canvasNotes.value.length * 24)
  canvasNotes.value.push({
    id: `note-${Date.now()}`,
    position: { x, y },
    text: '',
    color: 'yellow',
    width: 240,
    height: 152,
  })
  markCanvasDirty()
  syncJsonFromCanvas()
}

function updateCanvasNote(patch: Partial<CanvasNote> & { id: string }) {
  if (canvasReadOnly.value) return
  const index = canvasNotes.value.findIndex((item) => item.id === patch.id)
  if (index < 0) return
  canvasNotes.value[index] = {
    ...canvasNotes.value[index],
    ...patch,
    ...(patch.position ? { position: { ...patch.position } } : {}),
  }
  markCanvasDirty()
  syncJsonFromCanvas()
}

function deleteCanvasNote(noteId: string) {
  if (canvasReadOnly.value) return
  const before = canvasNotes.value.length
  canvasNotes.value = canvasNotes.value.filter((item) => item.id !== noteId)
  if (canvasNotes.value.length !== before) {
    markCanvasDirty()
    syncJsonFromCanvas()
  }
}

function handleAlignSelectedNodes(kind: NodeAlignmentKind) {
  if (canvasReadOnly.value) return
  const ids = new Set(multiSelectedNodes.value.map((node) => node.id))
  if (ids.size < 2) return
  nodes.value = alignCanvasNodes(nodes.value, ids, kind).map(decorateWorkflowNode)
  markCanvasDirty()
  syncJsonFromCanvas()
}

function deleteMultiSelectedNodes() {
  if (canvasReadOnly.value) return
  const ids = deletableMultiSelectedIds.value
  if (!ids.length) return
  for (const id of ids) {
    deleteNodeById(id)
  }
}

function toggleToolbarRelHighlight() {
  if (highlightedRelNodeId.value) {
    highlightedRelNodeId.value = null
    return
  }
  if (selectedNodeId.value) {
    highlightedRelNodeId.value = selectedNodeId.value
  }
}

function onNodeDragStop(event: NodeDragEvent) {
  if (canvasReadOnly.value || !event.node) return
  const dragged = nodes.value.find((node) => node.id === event.node.id)
  if (!dragged || dragged.data.kind === 'loop') return
  const dims = event.node.dimensions
  const center = {
    x: dragged.position.x + (dims?.width || 240) / 2,
    y: dragged.position.y + (dims?.height || 156) / 2,
  }
  const ownerLoop = findOwnerLoopNode(nodes.value, dragged.id)
  if (ownerLoop) {
    if (!shouldDetachNodeFromLoop(nodes.value, ownerLoop.id, dragged.id, center)) {
      return
    }
    ownerLoop.data.loopConfig = detachNodeFromLoopConfig(ownerLoop.data.loopConfig, dragged.id)
    const targetFrame = findLoopFrameContainingPoint(
      loopContainerFrames.value.filter((frame) => frame.loopNodeId !== ownerLoop.id),
      center,
    )
    if (targetFrame) {
      const targetLoop = nodes.value.find((node) => node.id === targetFrame.loopNodeId && node.data.kind === 'loop')
      if (targetLoop && canAddNodeToLoopBody(dragged, targetLoop.id, nodes.value)) {
        const nextBodyIds = [...(targetLoop.data.loopConfig?.bodyNodeIds || []), dragged.id]
        targetLoop.data.loopConfig = {
          ...(targetLoop.data.loopConfig || defaultLoopConfig()),
          bodyNodeIds: nextBodyIds,
          bodyEntry: targetLoop.data.loopConfig?.bodyEntry || dragged.id,
          bodyExit: targetLoop.data.loopConfig?.bodyExit || dragged.id,
        }
        refreshWorkflowNodeClasses()
        markCanvasDirty()
        syncJsonFromCanvas()
        ElMessage.success(`已将「${dragged.data.label || dragged.id}」移动到循环「${targetLoop.data.label || targetLoop.id}」`)
        return
      }
    }
    refreshWorkflowNodeClasses()
    markCanvasDirty()
    syncJsonFromCanvas()
    ElMessage.info(`已将「${dragged.data.label || dragged.id}」移出循环「${ownerLoop.data.label || ownerLoop.id}」`)
    return
  }
  const hitFrame = findLoopFrameContainingPoint(loopContainerFrames.value, center)
  if (!hitFrame) return
  const loopNode = nodes.value.find((node) => node.id === hitFrame.loopNodeId && node.data.kind === 'loop')
  if (!loopNode) return
  const currentBodyIds = loopNode.data.loopConfig?.bodyNodeIds || []
  if (currentBodyIds.includes(dragged.id)) return
  if (!canAddNodeToLoopBody(dragged, loopNode.id, nodes.value)) return
  const nextBodyIds = [...currentBodyIds, dragged.id]
  loopNode.data.loopConfig = {
    ...(loopNode.data.loopConfig || defaultLoopConfig()),
    bodyNodeIds: nextBodyIds,
    bodyEntry: loopNode.data.loopConfig?.bodyEntry || dragged.id,
    bodyExit: loopNode.data.loopConfig?.bodyExit || dragged.id,
  }
  refreshWorkflowNodeClasses()
  markCanvasDirty()
  syncJsonFromCanvas()
  ElMessage.success(`已将「${dragged.data.label || dragged.id}」加入循环「${loopNode.data.label || loopNode.id}」`)
}

watch(highlightedRelNodeId, () => {
  refreshWorkflowNodeClasses()
})

const edgeConditionById = computed<Record<string, string>>(() => {
  const map: Record<string, string> = {}
  for (const edge of edges.value) {
    map[edge.id] = edge.condition || ''
  }
  return map
})

const nodesWithErrorEdge = computed(() => {
  const set = new Set<string>()
  for (const edge of edges.value) {
    if (edge.sourceHandle === ERROR_BRANCH_HANDLE_ID || isErrorEdgeCondition(edge.condition)) {
      set.add(edge.source)
    }
  }
  return set
})

const nodeDiagnosticsById = computed<Record<string, { level: 'error' | 'warning'; count: number; tooltip: string }>>(() => {
  const bucket: Record<string, { level: 'error' | 'warning'; messages: string[] }> = {}
  const add = (nodeId: string | undefined, level: 'error' | 'warning', message: string) => {
    if (!nodeId) return
    const existing = bucket[nodeId]
    if (!existing) {
      bucket[nodeId] = { level, messages: [message] }
      return
    }
    if (level === 'error') existing.level = 'error'
    if (message && !existing.messages.includes(message)) existing.messages.push(message)
  }
  for (const item of graphLintItems.value) {
    add(item.nodeId, item.level, item.message)
  }
  for (const item of runtimeValidationItems.value) {
    const rawTarget = String((item as { target?: string; nodeId?: string }).nodeId || item.target || '').trim()
    if (!rawTarget) continue
    const direct = nodes.value.find((node) => node.id === rawTarget)
    const prefixed = rawTarget.replace(/^nodes?[.:/]/i, '').split(/[.:/]/)[0]
    const matched = direct || nodes.value.find((node) => node.id === prefixed)
    if (matched) add(matched.id, item.level, item.message)
  }
  const result: Record<string, { level: 'error' | 'warning'; count: number; tooltip: string }> = {}
  for (const [nodeId, info] of Object.entries(bucket)) {
    result[nodeId] = {
      level: info.level,
      count: info.messages.length,
      tooltip: info.messages.slice(0, 3).join('；'),
    }
  }
  return result
})

const nodePickerDialogTitle = computed(() => {
  const ctx = pendingInsertContext.value
  if (!ctx) return '添加节点'
  if (ctx.mode === 'insert-on-edge') return '在连线上插入节点'
  if (ctx.mode === 'loop-body') {
    const loop = nodes.value.find((n) => n.id === ctx.loopNodeId)
    return `向循环「${loop?.data.label || ctx.loopNodeId}」添加循环体节点`
  }
  const source = nodes.value.find((n) => n.id === ctx.sourceNodeId)
  const label = source?.data.label || ctx.sourceNodeId
  if (ctx.sourceHandle === ERROR_BRANCH_HANDLE_ID) return `在「${label}」失败分支添加节点`
  if (ctx.sourceHandle) return `在「${label}」分支后添加节点`
  return `在「${label}」后添加节点`
})

function isNodePinned(nodeId: string) {
  return Object.prototype.hasOwnProperty.call(pinnedNodeOutputs.value, nodeId)
}

const latestDebugStateSnapshot = computed<Record<string, unknown> | null>(() => {
  const snapshot = debugSession.value?.stateSnapshot || debugRunResult.value?.stateSnapshot
  return snapshot && typeof snapshot === 'object' && !Array.isArray(snapshot)
    ? snapshot as Record<string, unknown>
    : null
})

const activeDebugMockCount = computed(
  () => Object.keys(pinnedNodeOutputs.value || {}).length + Object.keys(debugVariableOverrides.value || {}).length,
)

function handleUpdateSingleVariableOverride(path: string, value: unknown) {
  setDebugVariableOverrides({
    ...debugVariableOverrides.value,
    [path]: value,
  })
}

function handleRemoveSingleVariableOverride(path: string) {
  const next = { ...debugVariableOverrides.value }
  delete next[path]
  setDebugVariableOverrides(next)
}

function handleClearAllDebugMocks() {
  clearPinnedOutputs()
  clearDebugVariableOverrides()
  ElMessage.info('已清空全部 Mock 输出与变量覆盖')
}

function handleRunWithInspectorOverrides() {
  readOnlyTrialOpen.value = false
  debugOpen.value = true
  void handleRunWorkingCopyDebug()
}

function openAppendNodePicker(sourceNodeId: string, sourceHandle?: string) {
  if (canvasReadOnly.value) return
  pendingInsertContext.value = { mode: 'append', sourceNodeId, sourceHandle }
  nodeSearchOpen.value = true
}

function openInsertNodeOnEdge(edgeId: string) {
  if (canvasReadOnly.value) return
  pendingInsertContext.value = { mode: 'insert-on-edge', edgeId }
  nodeSearchOpen.value = true
}

function openAddLoopBodyNodePicker(loopNodeId: string) {
  if (canvasReadOnly.value) return
  pendingInsertContext.value = { mode: 'loop-body', loopNodeId }
  nodeSearchOpen.value = true
}

function handleQuickTestNode(nodeId: string) {
  if (!canDebugWorkflow.value) return
  selectedNodeId.value = nodeId
  selectedEdgeId.value = null
  debugNodeId.value = nodeId
  propertyPanelCollapsed.value = false
  propertyPanelTab.value = 'test'
  if (!nodeDebugLoading.value && !debugLoading.value) {
    void handleRunNodeDebug()
  }
}

function handleQuickPinNode(nodeId: string) {
  const node = nodes.value.find((item) => item.id === nodeId)
  const label = node?.data.label || nodeId
  if (isNodePinned(nodeId)) {
    unpinNodeOutput(nodeId)
    ElMessage.info(`已取消「${label}」的 Mock 输出`)
    return
  }
  const matchingStep = [...debugSessionSteps.value].reverse().find(
    (step) => step.nodeId === nodeId,
  )
  const payload = debugNodeOutput(matchingStep)
  if (payload !== undefined) {
    pinNodeOutput(nodeId, payload)
    ElMessage.success(`已将「${label}」上次输出 Pin 为 Mock`)
    return
  }
  selectedNodeId.value = nodeId
  activeInspectorPanel.value = 'variables'
  ElMessage.info(`「${label}」尚无上次输出，可试跑一次或在变量检查器 / 调试面板设置 Mock`)
}

function toggleRelHighlight(nodeId: string) {
  highlightedRelNodeId.value = highlightedRelNodeId.value === nodeId ? null : nodeId
}

type PluginNodePreset = { title: string; codeConfig: CodeNodeConfig }
function placePluginNode(node: CanvasNode) {
  return availableWorkflowPosition(node, nodes.value, getWorkflowNodeMeasurement)
}

function createAllowedCanvasNode(kind: CanvasNodeKind, position: CanvasNode['position'] | null, preset?: PluginNodePreset): CanvasNode | null {
  if (!studio.value) {
    ElMessage.warning('请先加载 Workflow')
    return null
  }
  const decision = resolveStudioNodeCreation(kind, nodeTypes.value, graphNodeTypeCapabilitiesLoaded.value)
  if (!decision.allowed) {
    ElMessage.warning(decision.reason || '当前节点类型不可新增')
    return null
  }
  if (kind === 'userInput' && nodes.value.some((n) => n.data.kind === 'userInput')) {
    ElMessage.warning('一个 Workflow 只能包含一个用户输入节点')
    return null
  }
  const node = createWorkflowCanvasNode(kind, position ?? { x: 240, y: 200 }, studio.value, nodes.value)
  if (node && kind === 'code' && preset) {
    node.data.label = preset.title
    node.data.codeConfig = preset.codeConfig
    if (position) node.position = placePluginNode(node)
  }
  return node
}

function insertNodeTemplate(kind: CanvasNodeKind, preset?: PluginNodePreset) {
  const node = createAllowedCanvasNode(kind, {
    x: 180 + nodes.value.length * 32,
    y: 160 + nodes.value.length * 18,
  }, preset)
  if (!node) return
  nodes.value.push(decorateWorkflowNode(node))
  selectedNodeId.value = node.id
  selectedEdgeId.value = null
  debugNodeId.value = node.id
  propertyPanelCollapsed.value = false
  markCanvasDirty()
  syncJsonFromCanvas()
  activeTab.value = 'visual'
  nextTick(() => fitView({ padding: 0.2, duration: 240 }))
}

function addNodeFromSearch(kind: CanvasNodeKind, preset?: PluginNodePreset) {
  if (canvasReadOnly.value) {
    nodeSearchOpen.value = false
    return
  }
  const ctx = pendingInsertContext.value
  pendingInsertContext.value = null
  nodeSearchOpen.value = false
  if (!ctx) {
    insertNodeTemplate(kind, preset)
    return
  }
  if (ctx.mode === 'insert-on-edge') {
    const node = createAllowedCanvasNode(kind, null, preset)
    if (!node) return
    if (insertNodeBetweenEdge(ctx.edgeId, node, preset ? placePluginNode : undefined)) {
      propertyPanelCollapsed.value = false
      activeTab.value = 'visual'
    }
    return
  }
  if (ctx.mode === 'append') {
    const source = nodes.value.find((item) => item.id === ctx.sourceNodeId)
    const existingOutgoingCount = edges.value.filter((edge) => edge.source === ctx.sourceNodeId).length
    const basePos = source
      ? {
          x: Math.round(source.position.x + 320),
          y: Math.round(
            source.position.y
            + (ctx.sourceHandle === ERROR_BRANCH_HANDLE_ID ? 120 : existingOutgoingCount * 90),
          ),
        }
      : { x: 240, y: 200 }
    const node = createAllowedCanvasNode(kind, basePos, preset)
    if (!node) return
    nodes.value.push(decorateWorkflowNode(node))
    connectAppendedNode(ctx.sourceNodeId, node.id, ctx.sourceHandle)
    selectedNodeId.value = node.id
    selectedEdgeId.value = null
    debugNodeId.value = node.id
    propertyPanelCollapsed.value = false
    markCanvasDirty()
    syncJsonFromCanvas()
    activeTab.value = 'visual'
    return
  }
  if (ctx.mode === 'loop-body') {
    const loopNode = nodes.value.find((item) => item.id === ctx.loopNodeId && item.data.kind === 'loop')
    if (!loopNode) {
      insertNodeTemplate(kind, preset)
      return
    }
    if (['start', 'end', 'userInput', 'loop'].includes(kind)) {
      ElMessage.warning('开始、结束、用户输入和嵌套循环节点不可加入循环体')
      return
    }
    const existingBodyIds = loopNode.data.loopConfig?.bodyNodeIds || []
    const lastBodyNode = existingBodyIds.length
      ? nodes.value.find((item) => item.id === existingBodyIds[existingBodyIds.length - 1])
      : null
    const basePos = lastBodyNode
      ? { x: Math.round(lastBodyNode.position.x + 290), y: Math.round(lastBodyNode.position.y) }
      : { x: Math.round(loopNode.position.x + 290), y: Math.round(loopNode.position.y) }
    const node = createAllowedCanvasNode(kind, basePos, preset)
    if (!node) return
    nodes.value.push(decorateWorkflowNode(node))
    const prevExit = loopNode.data.loopConfig?.bodyExit || existingBodyIds[existingBodyIds.length - 1]
    const nextBodyIds = [...existingBodyIds, node.id]
    loopNode.data.loopConfig = {
      ...(loopNode.data.loopConfig || defaultLoopConfig()),
      bodyNodeIds: nextBodyIds,
      bodyEntry: loopNode.data.loopConfig?.bodyEntry || node.id,
      bodyExit: node.id,
    }
    if (prevExit && prevExit !== node.id) {
      connectAppendedNode(prevExit, node.id)
    }
    refreshWorkflowNodeClasses()
    selectedNodeId.value = node.id
    selectedEdgeId.value = null
    debugNodeId.value = node.id
    propertyPanelCollapsed.value = false
    markCanvasDirty()
    syncJsonFromCanvas()
    activeTab.value = 'visual'
  }
}

const selectedCategoryFilter = ref('ALL')
const collapsedGroupTitles = ref<string[]>([])

const totalNodeCount = computed(() => {
  return paletteGroups.value.reduce((acc, g) => acc + g.items.length, 0)
})

const displayedPaletteGroups = computed(() => {
  const groups = filteredPaletteGroups.value
  if (selectedCategoryFilter.value === 'ALL') {
    return groups
  }
  return groups.filter((g) => g.title === selectedCategoryFilter.value)
})

function isGroupExpanded(title: string) {
  if (nodeSearchKeyword.value.trim()) return true
  return !collapsedGroupTitles.value.includes(title)
}

function toggleGroupCollapse(title: string) {
  const index = collapsedGroupTitles.value.indexOf(title)
  if (index >= 0) {
    collapsedGroupTitles.value.splice(index, 1)
  } else {
    collapsedGroupTitles.value.push(title)
  }
}

watch(nodeSearchOpen, (open) => {
  if (open) {
    nodeSearchKeyword.value = ''
    selectedCategoryFilter.value = 'ALL'
  } else {
    pendingInsertContext.value = null
  }
})

function refreshCanvasFromJson() {
  if (!studio.value) return
  const state: WorkflowWorkingCopyState = {
    ...studio.value,
    graphSpecJson: graphSpecJson.value,
    canvasJson: canvasJson.value,
  }
  applyCanvasFromStudio(state)
}

function resetSourceBuffer() {
  graphSpecSourceBuffer.value = graphSpecJson.value
  canvasSourceBuffer.value = canvasJson.value
}

function openJsonDrawer() {
  if (nodes.value.length) {
    syncJsonFromCanvas()
  }
  resetSourceBuffer()
  activeTab.value = 'graph'
  jsonDrawerVisible.value = true
}

async function applySourceBuffer() {
  if (studioReadOnly.value) {
    ElMessage.info('代码托管 Workflow 当前为只读草稿，请修改后重启同步。')
    return
  }
  jsonApplying.value = true
  try {
    const graph = normalizeJson(graphSpecSourceBuffer.value, 'GraphSpec')
    const canvas = normalizeJson(canvasSourceBuffer.value || '{}', 'Canvas')
    graphSpecJson.value = formatJson(graph)
    canvasJson.value = formatJson(canvas)
    refreshCanvasFromJson()
    markCanvasDirty()
    resetHistorySnapshot()
    const data = await validateRuntime({ silent: true })
    resetSourceBuffer()
    if (!data) {
      ElMessage.warning('源码已应用到当前工作副本，但运行时校验尚未完成')
      return
    }
    jsonDrawerVisible.value = false
    if (data.valid) {
      ElMessage.success('源码已校验并应用到当前工作副本')
    } else {
      ElMessage.warning(`源码已应用，仍有 ${data.errors.length} 个发布阻断项`)
    }
  } catch (err) {
    ElMessage.error('Workflow 源码应用失败：' + (err as Error).message)
  } finally {
    jsonApplying.value = false
  }
}

function handleCreateInteractionCallNode(request: InteractionCallNodeRequest) {
  const method = availableTools.value.find(item => item.assetId === request.assetId
    && item.assetType === request.assetType && item.projectCode === request.projectCode
    && item.qualifiedName === request.qualifiedName)
  if (!method) {
    ElMessage.warning('业务方法来源已变化，请重新选择后生成调用节点。')
    return
  }
  if (studioReadOnly.value) return
  if (!studio.value || !selectedNode.value || selectedNode.value.data.kind !== 'interaction') return
  const kind: CanvasNodeKind = 'tool'
  const node = createWorkflowCanvasNode(kind, {
    x: selectedNode.value.position.x + 320,
    y: selectedNode.value.position.y,
  }, studio.value)
  const outputAlias = request.outputAlias || node.data.outputAlias || `${kind}_output`
  node.data.label = request.label || `调用业务方法 ${request.ref}`
  node.data.description = request.description || node.data.description || ''
  node.data.outputAlias = outputAlias
  node.data.inputs = Object.keys(request.inputMapping || {}).map((key) => ({
    id: key,
    name: key,
    type: 'any',
    required: false,
    source: request.inputMapping[key],
  }))
  node.data.outputs = [{ id: outputAlias, name: outputAlias, type: 'any' }]
  node.data.toolConfig = {
    ...(node.data.toolConfig || { inputMapping: {} }),
    ref: request.ref,
    assetReference: { kind: 'TOOL', assetType: method.assetType, assetId: method.assetId,
      name: method.name, qualifiedName: method.qualifiedName, projectCode: method.projectCode },
    qualifiedName: request.qualifiedName || null,
    projectCode: request.projectCode || null,
    inputMapping: request.inputMapping,
    mappingNote: `由交互节点 ${selectedNode.value.id} 自动生成，可继续手动调整。`,
  }
  nodes.value.push(node)
  edges.value.push(decorateWorkflowEdge({
    id: `e-${selectedNode.value.id}-${node.id}-${Date.now()}`,
    source: selectedNode.value.id,
    target: node.id,
    condition: 'always',
    label: 'always',
  }))
  const binding = selectedNode.value.data.interactionConfig?.binding
  if (binding) {
    binding.callNodeId = node.id
  }
  selectedNodeId.value = node.id
  selectedEdgeId.value = null
  markCanvasDirty()
  nextTick(() => fitView({ padding: 0.2, duration: 240 }))
}

function onNodeClick(event: NodeMouseEvent) {
  selectedNodeId.value = event.node?.id || null
  selectedEdgeId.value = null
  if (selectedNodeId.value) {
    debugNodeId.value = selectedNodeId.value
    propertyPanelCollapsed.value = false
  }
}

function onNodeDoubleClick(event: NodeMouseEvent) {
  selectedNodeId.value = event.node?.id || null
  selectedEdgeId.value = null
  propertyPanelCollapsed.value = false
  if (selectedNodeId.value) {
    debugNodeId.value = selectedNodeId.value
    propertyPanelTab.value = 'config'
  }
}

function clearSelection() {
  selectedNodeId.value = null
  selectedEdgeId.value = null
  if (highlightedRelNodeId.value) {
    highlightedRelNodeId.value = null
  }
}

async function handleFitView() {
  await nextTick()
  fitView({ padding: 0.18, duration: 260 })
}

function handleZoomIn() {
  zoomIn({ duration: 180 })
}

function handleZoomOut() {
  zoomOut({ duration: 180 })
}

async function handleAutoLayout() {
  if (layoutRunning.value) return
  layoutRunning.value = true
  try {
    await autoLayoutWorkflowCanvas()
    await handleFitView()
  } catch (err) {
    ElMessage.error('自动整理失败：' + (err as Error).message)
  } finally {
    layoutRunning.value = false
  }
}

function toggleSelectedNodeCollapsed() {
  if (!selectedNode.value) return
  selectedNode.value.data.collapsed = !selectedNode.value.data.collapsed
  nodes.value = nodes.value.map((node) =>
    node.id === selectedNode.value?.id ? decorateWorkflowNode({ ...node }) : node,
  )
  markCanvasDirty()
  syncJsonFromCanvas()
}

function isInputTarget(target: EventTarget | null) {
  const el = target as HTMLElement | null
  if (!el) return false
  const tag = el.tagName?.toLowerCase()
  return tag === 'input' || tag === 'textarea' || tag === 'select' || el.isContentEditable
}

function isInsideOverlaySurface(target: EventTarget | null) {
  const el = target as HTMLElement | null
  if (!el || typeof el.closest !== 'function') return false
  return Boolean(el.closest('.studio-debug-drawer, .el-dialog, .el-drawer, .workflow-inspector'))
}

function handleStudioShortcut(event: KeyboardEvent) {
  const key = event.key.toLowerCase()
  const mod = event.ctrlKey || event.metaKey
  if (mod && key === 's') {
    event.preventDefault()
    void handleSaveStudio()
    return
  }
  if (isInputTarget(event.target)) return
  if (mod && key === 'f') {
    event.preventDefault()
    openCanvasSearch()
    return
  }
  if (mod && key === 'z' && event.shiftKey) {
    event.preventDefault()
    redoCanvas()
    return
  }
  if (mod && key === 'z') {
    event.preventDefault()
    undoCanvas()
    return
  }
  if (mod && key === 'y') {
    event.preventDefault()
    redoCanvas()
    return
  }
  if (mod && key === 'c') {
    const selectedText = typeof window !== 'undefined' ? window.getSelection()?.toString() : ''
    if (selectedText || isInsideOverlaySurface(event.target)) return
    event.preventDefault()
    copySelectedNode()
    return
  }
  if (mod && key === 'v') {
    if (isInsideOverlaySurface(event.target)) return
    event.preventDefault()
    pasteCopiedNode()
    return
  }
  if (mod && key === 'o') {
    event.preventDefault()
    void handleAutoLayout()
    return
  }
  if (mod && key === '1') {
    event.preventDefault()
    void handleFitView()
    return
  }
  if ((key === 'delete' || key === 'backspace') && canDeleteSelection.value && !isInsideOverlaySurface(event.target)) {
    event.preventDefault()
    deleteSelection()
  }
}

function onEdgeClick(event: EdgeMouseEvent) {
  selectedEdgeId.value = event.edge?.id || null
  selectedNodeId.value = null
  propertyPanelCollapsed.value = false
}

function focusLintItem(item: GraphLintItem) {
  if (item.nodeId) {
    selectedNodeId.value = item.nodeId
    selectedEdgeId.value = null
    propertyPanelCollapsed.value = false
    void focusDebugNode(item.nodeId)
    return
  }
  if (item.edgeId) {
    selectedEdgeId.value = item.edgeId
    selectedNodeId.value = null
    propertyPanelCollapsed.value = false
  }
}

function focusRuntimeValidationItem(target?: string | null) {
  const normalized = String(target || '').trim()
  if (!normalized) return
  const directNode = nodes.value.find((node) => node.id === normalized)
  const prefixedNodeId = normalized.replace(/^nodes?[.:/]/i, '').split(/[.:/]/)[0]
  const node = directNode || nodes.value.find((item) => item.id === prefixedNodeId)
  if (!node) return
  selectedNodeId.value = node.id
  selectedEdgeId.value = null
  propertyPanelCollapsed.value = false
  void focusDebugNode(node.id)
}

function focusReferenceNode() {
  const nodeId = typeof route.query.nodeId === 'string' ? route.query.nodeId : ''
  if (nodeId && nodes.value.some(node => node.id === nodeId)) {
    selectedNodeId.value = nodeId
    selectedEdgeId.value = null
    propertyPanelCollapsed.value = false
    void focusDebugNode(nodeId)
  }
}
watch(() => route.query.nodeId, focusReferenceNode)

function handleHeaderCommand(command: string | number | object) {
  if (command === 'exit-reviewed-page-draft') {
    void exitReviewedPageDraft()
    return
  }
  if (command === 'reviewed-page-draft') {
    void buildReviewedPageDraft()
    return
  }
  if (command === 'eval') {
    if (studio.value?.improvementReview) openImprovementEvaluation()
    else void openWorkflowEval()
    return
  }
  if (command === 'json') {
    openJsonDrawer()
    return
  }
  if (command === 'fit') {
    void handleFitView()
    return
  }
  if (command === 'layout') {
    void handleAutoLayout()
    return
  }
  if (command === 'node-debug') {
    if (!canDebugWorkflow.value) return
    propertyPanelCollapsed.value = false
    propertyPanelTab.value = 'test'
    if (selectedNodeId.value) {
      debugNodeId.value = selectedNodeId.value
    }
    return
  }
  if (command === 'versions') {
    versionsDialogOpen.value = true
    return
  }
  if (command === 'env') {
    envDialogOpen.value = true
    return
  }
  if (command === 'shortcuts') {
    shortcutsDialogOpen.value = true
    return
  }
  if (command === 'export') {
    exportWorkflowFile()
  }
}

function exportWorkflowFile() {
  try {
    if (nodes.value.length) syncJsonFromCanvas()
    downloadWorkflowFile(buildWorkflowFile({
      name: workflowMeta.name || studio.value?.name || '',
      keySlug: workflowMeta.keySlug || studio.value?.keySlug || 'workflow',
      description: workflowMeta.description || studio.value?.description,
      workflowKind: workflowMeta.workflowKind || studio.value?.workflowKind,
      graphSpecJson: graphSpecJson.value,
      canvasJson: canvasJson.value,
    }))
    ElMessage.success('已导出当前画布（含未保存的改动）')
  } catch (error) {
    ElMessage.error('导出失败：' + (error as Error).message)
  }
}

const envDialogOpen = ref(false)
const externalApiDrawerOpen = ref(false)
const shortcutsDialogOpen = ref(false)

async function exitReviewedPageDraft() {
  if (studioReadOnly.value || !trustedPageDraftActive.value) return
  try {
    await ElMessageBox.confirm('退出后当前草稿不再使用受限页面动作保护。后续画布编辑可能改变字段约束；如需再次使用，请重新选择已审核动作构建。',
      '退出受限页面草稿', { confirmButtonText: '退出', cancelButtonText: '取消', type: 'warning' })
  } catch { return }
  try {
    const graph = JSON.parse(graphSpecJson.value || '{}')
    if (graph?.env?.reachaiTrustedPageDraft !== true) return
    delete graph.env.reachaiTrustedPageDraft
    if (!Object.keys(graph.env).length) delete graph.env
    graphSpecJson.value = formatJson(JSON.stringify(graph))
    markCanvasDirty()
    ElMessage.info('已退出受限页面草稿；保存后生效')
  } catch { ElMessage.error('Workflow 源码格式不正确，无法退出受限草稿') }
}

async function buildReviewedPageDraft() {
  if (studioReadOnly.value || !canWriteWorkflow.value) return
  if (!isPageAssistantWorkflow.value) {
    ElMessage.warning('请在页面副驾驶类型的 Workflow 中使用此功能')
    return
  }
  const selected = selectedNode.value
  const action = selected?.data.kind === 'pageAction' ? selected.data.pageActionConfig : undefined
  const project = studio.value?.projectCode || ''
  if (!selected || !action?.pageKey || !action.actionKey || !project || action.projectCode !== project) {
    ElMessage.warning('请先在画布选中本项目已登记的页面动作节点')
    return
  }
  const nodeId = selected.id
  const generation = editGeneration.value
  const pageKey = action.pageKey
  const actionKey = action.actionKey
  try {
    const response = await previewPageActionEffect(project, pageKey, actionKey)
    if (generation !== editGeneration.value || studio.value?.projectCode !== project || selectedNode.value?.id !== nodeId
        || selectedNode.value?.data.pageActionConfig?.pageKey !== pageKey
        || selectedNode.value?.data.pageActionConfig?.actionKey !== actionKey) {
      ElMessage.warning('画布或项目已变化，请重新选择页面动作')
      return
    }
    const graph = buildTrustedPageDraft(response.data, project, workflowEnv.value)
    try {
      await ElMessageBox.confirm(
        `将使用“${response.data.actionTitle || actionKey}”及其当前审核字段替换整个画布。此操作不会发布或绑定 Agent；已有未保存流程将被替换。继续吗？`,
        '构建受限页面草稿', { confirmButtonText: '替换画布', cancelButtonText: '取消', type: 'warning' },
      )
    } catch { return }
    if (generation !== editGeneration.value || studio.value?.projectCode !== project || selectedNode.value?.id !== nodeId
        || selectedNode.value?.data.pageActionConfig?.pageKey !== pageKey
        || selectedNode.value?.data.pageActionConfig?.actionKey !== actionKey) {
      ElMessage.warning('画布或项目已变化，请重新选择页面动作')
      return
    }
    graphSpecJson.value = formatJson(JSON.stringify(graph))
    canvasJson.value = emptyWorkspaceCanvas
    refreshCanvasFromJson()
    markCanvasDirty()
    resetHistorySnapshot()
    ElMessage.success('已构建草稿；请保存、校验并发布，再绑定 Agent')
  } catch (error) {
    ElMessage.error((error as Error).message || '无法读取页面动作审核，请检查权限或重新审核')
  }
}

/** Workflow-level constants live in GraphSpec.env, so they are versioned and published with the graph. */
const workflowEnv = computed<Record<string, string>>(() => {
  try {
    const parsed = JSON.parse(graphSpecJson.value || '{}')
    const env = parsed && typeof parsed.env === 'object' && !Array.isArray(parsed.env) ? parsed.env : {}
    return Object.fromEntries(Object.entries(env).filter(([key]) => key !== 'reachaiTrustedPageDraft')) as Record<string, string>
  } catch {
    return {}
  }
})

function applyWorkflowEnv(env: Record<string, string>) {
  let parsed: Record<string, unknown>
  try {
    parsed = JSON.parse(graphSpecJson.value || '{}')
  } catch {
    ElMessage.error('Workflow 源码格式不正确，无法保存环境变量')
    return
  }
  const priorEnv = parsed.env && typeof parsed.env === 'object' && !Array.isArray(parsed.env)
    ? parsed.env as Record<string, unknown> : {}
  const nextEnv = { ...env, ...(priorEnv.reachaiTrustedPageDraft === true ? { reachaiTrustedPageDraft: true } : {}) }
  if (Object.keys(nextEnv).length) parsed.env = nextEnv
  else delete parsed.env
  graphSpecJson.value = formatJson(JSON.stringify(parsed))
  markCanvasDirty()
  visualDirty.value = true
  ElMessage.success('环境变量已更新，保存后生效')
}

function applyWorkflowConversationVariables(variables: WorkflowConversationVariable[]) {
  let parsed: Record<string, unknown>
  try {
    parsed = JSON.parse(graphSpecJson.value || '{}')
  } catch {
    ElMessage.error('Workflow 源码格式不正确，无法保存对话变量')
    return
  }
  if (variables.length) parsed.conversationVariables = variables
  else delete parsed.conversationVariables
  graphSpecJson.value = formatJson(JSON.stringify(parsed))
  markCanvasDirty()
  visualDirty.value = true
  ElMessage.success('对话变量已更新，保存后生效')
}

const workflowStateReducers = computed<Record<string, string>>(() => {
  try {
    const parsed = JSON.parse(graphSpecJson.value || '{}') as { stateSchema?: { reducers?: unknown } }
    const raw = parsed?.stateSchema?.reducers
    if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {}
    return Object.fromEntries(
      Object.entries(raw as Record<string, unknown>)
        .filter(([k, v]) => Boolean(k?.trim()) && typeof v === 'string' && Boolean(v.trim()))
        .map(([k, v]) => [k.trim(), String(v).trim().toLowerCase()]),
    )
  } catch {
    return {}
  }
})

function applyWorkflowStateReducers(reducers: Record<string, string>, silent = false) {
  let parsed: Record<string, unknown>
  try {
    parsed = JSON.parse(graphSpecJson.value || '{}')
  } catch {
    ElMessage.error('Workflow 源码格式不正确，无法保存状态归约策略')
    return
  }
  const priorSchema = parsed.stateSchema && typeof parsed.stateSchema === 'object' && !Array.isArray(parsed.stateSchema)
    ? { ...(parsed.stateSchema as Record<string, unknown>) }
    : {}
  if (Object.keys(reducers).length > 0) {
    priorSchema.reducers = reducers
  } else {
    delete priorSchema.reducers
  }
  if (Object.keys(priorSchema).length > 0) {
    parsed.stateSchema = priorSchema
  } else {
    delete parsed.stateSchema
  }
  graphSpecJson.value = formatJson(JSON.stringify(parsed))
  markCanvasDirty()
  visualDirty.value = true
  if (!silent) {
    ElMessage.success('状态归约策略已更新，保存后生效')
  }
}

async function handleRollbackSuccess() {
  await loadStudio()
}

function parseOptionalObject(value: string, label: string) {
  if (!value.trim()) return undefined
  const parsed = JSON.parse(value)
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error(`${label} must be a JSON object`)
  }
  return parsed as Record<string, unknown>
}
</script>

<style scoped lang="scss">
.node-panel,
.inspect-panel {
  padding: 16px;
  background: var(--surface-glass-panel);
}

.external-sync-banner {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  padding: 8px 16px;
  border-bottom: 1px solid color-mix(in srgb, var(--status-info) 24%, var(--border-divider));
  background: color-mix(in srgb, var(--status-info) 9%, var(--surface-solid-control));
  color: var(--text-primary);
  font-size: 12.5px;
}

.external-sync-banner__copy {
  line-height: 1.5;
}

.external-sync-banner__actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.node-panel {
  border-right: 1px solid var(--el-border-color-lighter);
}

.canvas-search-panel {
  display: grid;
  grid-template-columns: minmax(180px, 1fr) auto auto auto auto;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
  padding: 8px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-light);
}

.canvas-search-count {
  min-width: 76px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  text-align: right;
}

.canvas-wrap {
  height: 650px;
  min-height: 520px;
  overflow: hidden;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
}

.issue {
  padding: 10px;
  border: 1px solid var(--el-color-danger-light-5);
  border-radius: 6px;
  background: var(--el-color-danger-light-9);
}

.issue strong {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
}

.issue span,
.issue p {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.45;
}

@media (max-width: 1080px) {
  .node-panel,
  .inspect-panel {
    border: 0;
    border-bottom: 1px solid var(--el-border-color-lighter);
  }
}

.studio-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
  // Studio 也铺主题壁纸；画布、工具层和配置面板各自是磨砂玻璃，节点与连线仍落在高白纱的画布上。
  background: var(--surface-page-background);
  background-size: cover;
  background-position: var(--theme-wallpaper-position, center);
  background-repeat: no-repeat;
  color: var(--text-primary);
}

.studio-body {
  flex: 1;
  min-height: 0;
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr) var(--studio-property-width, 480px);
  overflow: hidden;
  transition: grid-template-columns 0.2s ease;
}

.studio-body:has(.property-panel.resizing) {
  transition: none;
  user-select: none;
}

.studio-body.property-collapsed {
  grid-template-columns: minmax(0, 1fr);
}

.studio-page .canvas-wrap {
  position: relative;
  height: 100%;
  min-height: 0;
  overflow: hidden;
  border: 0;
  border-radius: 0;
  background: var(--surface-glass-canvas);
}

.studio-canvas {
  width: 100%;
  height: 100%;
}

.studio-canvas :deep(.vue-flow__pane) {
  cursor: grab;
}

.studio-canvas :deep(.vue-flow__pane.dragging) {
  cursor: grabbing;
}

.studio-canvas :deep(.vue-flow__node) {
  border: 0;
  background: transparent;
  box-shadow: none;
}

.studio-canvas :deep(.vue-flow__node.selected .studio-node) {
  box-shadow: 0 0 0 3px rgb(var(--brand-primary-rgb) / 0.18), 0 12px 28px rgba(46, 54, 80, 0.12);
}

.studio-canvas :deep(.vue-flow__edge-path) {
  stroke: #7b879a;
  stroke-width: 2;
}

.studio-canvas :deep(.vue-flow__edge.selected .vue-flow__edge-path) {
  stroke: var(--brand-primary);
  stroke-width: 2.5;
}

.studio-canvas :deep(.vue-flow__controls) {
  left: 22px;
  bottom: 28px;
  border: 1px solid var(--border-divider);
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 12px 32px rgba(31, 41, 55, 0.12);
}

.studio-canvas :deep(.vue-flow__minimap) {
  right: 16px;
  bottom: 16px;
  z-index: 6;
  width: 168px;
  height: 108px;
  margin: 0;
  border: 1px solid var(--border-glass-edge);
  border-radius: 12px;
  background: var(--surface-glass-frost);
  box-shadow: var(--shadow-glass-frost);
  -webkit-backdrop-filter: blur(var(--glass-blur-frost)) saturate(var(--glass-saturation));
  backdrop-filter: blur(var(--glass-blur-frost)) saturate(var(--glass-saturation));
}

// MiniMap 的遮罩和节点默认是浅灰填充，随主题改用语义色。
.studio-canvas :deep(.vue-flow__minimap-mask) {
  fill: color-mix(in srgb, var(--surface-page-canvas) 62%, transparent);
}

.studio-canvas :deep(.vue-flow__minimap-node) {
  fill: var(--surface-pressed);
}

.studio-canvas :deep(.vue-flow__handle) {
  width: 10px;
  height: 10px;
  border: 2px solid var(--border-divider);
  background: var(--text-primary);
}

.canvas-search-panel {
  position: absolute;
  top: 16px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 9;
  display: grid;
  grid-template-columns: minmax(200px, 1fr) auto auto auto auto;
  width: min(520px, calc(100% - 32px));
  margin: 0;
  border-radius: 12px;
}

/* 现代双栏节点选择面板 (Linear / Dify 风格)
   AppDialog 使用 append-to-body，需要 :global 命中挂到 body 的弹层节点，避免外层 el-dialog__body 出现多余留白与滚动条。 */
:global(.app-dialog.node-picker-dialog.el-dialog .el-dialog__body) {
  display: flex;
  flex-direction: column;
  padding: 0;
  max-block-size: none;
  overflow: hidden;
}

.node-picker-container {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
  background: transparent;
}

.node-picker-search-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 0 0 auto;
  padding: 14px 20px;
  background: transparent;
  border-bottom: 1px solid var(--border-glass-edge);
}

.node-picker-search-input :deep(.el-input__wrapper) {
  background-color: var(--surface-glass-control);
  box-shadow: none;
  border: 1px solid var(--border-glass-edge);
  border-radius: 10px;
  padding: 4px 12px;
  transition: all 0.2s ease;
}

.node-picker-search-input :deep(.el-input__wrapper.is-focus) {
  background-color: var(--surface-glass-selected);
  border-color: rgb(var(--brand-primary-rgb) / 0.4);
  box-shadow: 0 0 0 3px rgb(var(--brand-primary-rgb) / 0.12);
}

.node-picker-body {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  height: 480px;
}

/* 左侧分类导航 */
.node-picker-sidebar {
  width: 196px;
  min-height: 0;
  flex-shrink: 0;
  background: var(--surface-glass-inset);
  border-right: 1px solid var(--border-glass-edge);
  padding: 12px 10px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.sidebar-category-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sidebar-divider {
  height: 1px;
  background: var(--border-glass-edge);
  margin: 6px 4px;
}

.sidebar-nav-item {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 8px 10px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 13px;
  cursor: pointer;
  text-align: left;
  transition: all 0.15s ease;
}

.sidebar-nav-item:hover {
  background: var(--surface-glass-selected);
  color: var(--text-primary);
}

.sidebar-nav-item.active {
  background: var(--brand-soft-bg);
  color: var(--brand-on-surface);
  font-weight: 600;
}

.nav-item-icon {
  display: flex;
  align-items: center;
  font-size: 15px;
  color: inherit;
}

.nav-item-label {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.nav-item-count {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 10px;
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 500;
}

.sidebar-nav-item.active .nav-item-count {
  background: var(--brand-soft-bg);
  color: var(--brand-on-surface);
}

/* 右侧内容面板 */
.node-picker-content {
  flex: 1;
  min-width: 0;
  min-height: 0;
  padding: 16px 20px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.node-picker-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
}

.node-group-section {
  margin-bottom: 22px;
}

.node-group-section:last-child {
  margin-bottom: 8px;
}

.node-group-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 2px 10px;
  cursor: pointer;
  user-select: none;
}

.group-title-left {
  display: flex;
  align-items: center;
  gap: 6px;
}

.group-collapse-arrow {
  font-size: 12px;
  color: var(--text-disabled);
  transition: transform 0.18s ease;
}

.group-collapse-arrow.rotated {
  transform: rotate(90deg);
}

.group-title-text {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text-secondary);
  letter-spacing: 0.2px;
}

.group-title-count {
  font-size: 11px;
  color: var(--text-disabled);
  font-weight: 500;
}

.group-title-action {
  font-size: 11.5px;
  color: var(--text-disabled);
  opacity: 0;
  transition: opacity 0.15s ease;
}

.node-group-header:hover .group-title-action {
  opacity: 1;
  color: var(--brand-on-surface);
}

.node-card-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

/* 单个节点微卡片 */
.node-card {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 12px;
  background: var(--surface-glass-inset);
  cursor: pointer;
  text-align: left;
  transition: all 0.18s cubic-bezier(0.4, 0, 0.2, 1);
  box-shadow: var(--glass-rim-double);
}

.node-card:hover {
  border-color: rgb(var(--brand-primary-rgb) / 0.34);
  background: var(--surface-glass-selected);
  box-shadow: 0 6px 16px -2px rgba(15, 23, 42, 0.08), 0 2px 6px -1px rgba(15, 23, 42, 0.03);
  transform: translateY(-1.5px);
}

.node-card:active {
  transform: translateY(0);
}

.node-icon-box {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  flex-shrink: 0;
  border-radius: 10px;
  font-size: 18px;
}

.node-details {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.node-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.node-name {
  color: var(--text-primary);
  font-size: 13.5px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-tag {
  flex-shrink: 0;
  color: var(--text-secondary);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-glass-edge);
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  font-weight: 500;
}

.node-desc {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.studio-canvas :deep(.vue-flow__handle.classifier-route-handle) {
  top: 50%;
  right: -9px;
  width: 13px;
  height: 13px;
  border: 3px solid rgb(var(--brand-primary-rgb) / 0.4);
  background: var(--brand-primary);
  transform: translateY(-50%);
}

.studio-canvas :deep(.vue-flow__node.loop-body-member .studio-node) {
  position: relative;
  box-shadow: inset 0 0 0 1px rgb(var(--brand-primary-rgb) / 0.45), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-canvas :deep(.vue-flow__node.loop-body-member .studio-node)::after {
  content: 'LOOP body';
  position: absolute;
  top: 6px;
  right: 8px;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  line-height: 1.4;
  color: var(--brand-on-surface);
  background: rgb(var(--brand-primary-rgb) / 0.12);
  pointer-events: none;
}

.studio-canvas :deep(.vue-flow__node.selected .studio-node) {
  border-color: var(--node-color);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--node-color) 24%, transparent), var(--shadow-glass-node), var(--glass-node-rim);
}

.studio-canvas :deep(.vue-flow__node.selected .studio-node::before) {
  height: 5px;
}

.studio-canvas :deep(.vue-flow__handle) {
  width: 10px;
  height: 10px;
  border: 2px solid var(--border-divider);
  background: var(--surface-pressed);
  box-shadow: 0 0 0 1px #64748b, 0 2px 6px rgba(15, 23, 42, 0.16);
}

.studio-canvas :deep(.vue-flow__node.selected .vue-flow__handle) {
  background: var(--surface-solid-panel);
  box-shadow: 0 0 0 2px rgb(var(--brand-primary-rgb) / 1.0), 0 0 0 6px rgb(var(--brand-primary-rgb) / 0.12);
}

:global(.vue-flow__edge.edge-route-hit .vue-flow__edge-path) {
  stroke: var(--status-success);
  stroke-width: 3;
}

:global(.vue-flow__edge.edge-route-miss .vue-flow__edge-path) {
  stroke: #cbd5e1;
  stroke-dasharray: 5 5;
}

:global(.vue-flow__edge.edge-route-hit .vue-flow__edge-text) {
  fill: var(--status-success);
  font-weight: 700;
}

:global(.vue-flow__edge.edge-error-branch .vue-flow__edge-path) {
  stroke: var(--status-danger);
  stroke-dasharray: 6 4;
}

:global(.vue-flow__edge.edge-rel-active .vue-flow__edge-path) {
  stroke: var(--brand-primary);
  stroke-width: 2.8;
}

:global(.vue-flow__edge.edge-rel-dimmed) {
  opacity: 0.2;
}

:global(.vue-flow__node.node-rel-dimmed) {
  opacity: 0.28;
  transition: opacity 0.16s ease;
}

:global(.vue-flow__node.node-rel-focus .studio-node) {
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--brand-primary) 34%, transparent), var(--shadow-glass-node);
}

:global(.vue-flow__node.node-rel-upstream .studio-node) {
  box-shadow: 0 0 0 2.5px color-mix(in srgb, var(--status-info) 42%, transparent), var(--shadow-glass-node);
}

:global(.vue-flow__node.node-rel-downstream .studio-node) {
  box-shadow: 0 0 0 2.5px color-mix(in srgb, var(--status-success) 42%, transparent), var(--shadow-glass-node);
}

.canvas-multiselect-bar {
  position: absolute;
  top: 18px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 9;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: var(--radius-xl);
}

.multiselect-count {
  padding-right: 6px;
  border-right: 1px solid var(--border-divider);
  color: var(--text-primary);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.multiselect-btn {
  padding: 4px 10px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.12s ease, color 0.12s ease;
}

.multiselect-btn:hover:not(:disabled) {
  background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
  color: var(--brand-on-surface);
}

.multiselect-btn.is-danger:hover:not(:disabled) {
  background: color-mix(in srgb, var(--status-danger) 14%, transparent);
  color: var(--status-danger);
}

.multiselect-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

@media (max-width: 1120px) {
  .studio-body,
  .studio-body.property-collapsed {
    grid-template-columns: minmax(0, 1fr);
    height: auto;
  }

  .property-panel {
    position: absolute;
    top: 0;
    right: 0;
    z-index: 10;
    width: min(var(--studio-property-width, 480px), 90vw);
    height: 100%;
    box-shadow: -16px 0 42px color-mix(in srgb, var(--text-primary) 14%, transparent);
  }
}

@media (max-width: 760px) {
  .studio-canvas :deep(.vue-flow__minimap) {
    display: none;
  }

  .workflow-inspector {
    display: none;
  }
}
</style>
