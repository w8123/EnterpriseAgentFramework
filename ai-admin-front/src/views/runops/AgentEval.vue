<template>
  <WorkbenchPage class="agent-eval-page">
    <PageHeader
      variant="entity"
      presentation="plain"
      action-presentation="inline"
      domain="agent"
      :eyebrow="isWorkflowTarget ? '运行中心 · 工作流评测' : '运行中心 · 评测'"
      :title="`${targetName || targetId} · ${guide ? '审批演练' : isWorkflowTarget ? '工作流评测' : '对比实验'}`"
      :description="guide ? '服务端在隔离环境中检查流程分支和参数映射。只使用模拟回执，不会发送真实审批、请求模型或调用业务系统。' : isWorkflowTarget
        ? '直接对工作流已发布版本或草稿快照执行只读批量评测，支持确定性断言与 LLM-as-a-Judge 评分。'
        : '固定数据集版本、评分器版本与服务端目标指纹，对 DRAFT 候选和 ACTIVE 基线执行可恢复的只读回归实验。'"
      show-back
      back-label="返回评测"
      @back="router.push('/runops/evals')"
    >
      <template #meta>
        <RunCenterNav />
      </template>
      <template #tags>
        <el-tag effect="light">{{ isWorkflowTarget ? 'Workflow 快照' : '服务端快照' }}</el-tag>
        <el-tag type="success" effect="light">异步可恢复</el-tag>
        <el-tag type="warning" effect="light">{{ guide ? '隔离演练 · 无外发' : '副作用阻断' }}</el-tag>
      </template>
      <template #actions>
        <LiquidGlassButton v-if="reviewLocked" source="wallpaper" @click="backToImprovement">返回流程改进</LiquidGlassButton>
        <LiquidGlassButton
          source="wallpaper"
          @click="openTarget"
        >
          {{ isWorkflowTarget ? '打开 Studio' : '调试' }}
        </LiquidGlassButton>
        <LiquidGlassButton v-if="!isWorkflowTarget" source="wallpaper" :disabled="!selectedDatasetId" @click="openTraceDialog">从 Trace 反哺</LiquidGlassButton>
        <LiquidGlassButton v-if="!guide && !loading" source="wallpaper" @click="openSuiteDialog">新建 LLM 裁判套件</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" type="primary" :disabled="loading || reviewStale || !!loadError" @click="openDatasetDialog(false)">
          {{ guide ? '新建演练数据集' : '新建数据集' }}
        </LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice v-if="loadError" type="error" title="无法加载评测上下文" :description="loadError" />
    <LiquidGlassNotice v-else-if="reviewLocked" :type="reviewStale ? 'warning' : 'info'"
      :title="reviewStale ? '待评测的草稿或来源版本已变化' : (projectCode || '流程改进') + ' · 已固定草稿修订 ' + reviewedRevision"
      :description="reviewStale ? '请回到 Studio 核对最新草稿，再从发布窗口进入评测。'
        : guide ? rehearsalDescription
        : '至少包含一条成功用例。成功用例核对准确答复 answerEquals 或完整结构化结果 metadataEquals.structuredOutput，失败用例填写 success=false 和错误码 code。所有草稿用例通过后，在 Studio 人工发布。'"
    />
    <EvalWorkerNotice @ready="value => (evalWorkerEnabled = value)" />

    <div v-if="!loadError" class="eval-layout" :class="{ 'is-rehearsal': guide }">
      <aside class="eval-sidebar">
        <WorkbenchPanel class="glass-workspace-adaptive" title="版本化数据集" description="修改用例会生成新版本，原实验保留原用例。">
          <div v-if="!datasets.length && !loading" class="empty-copy">尚未创建数据集</div>
          <button
            v-for="dataset in datasets"
            :key="dataset.id"
            type="button"
            :class="['dataset-item', { 'is-active': selectedDatasetId === dataset.id }]"
            @click="selectDataset(dataset.id)"
          >
            <span class="dataset-title">
              <strong>{{ dataset.name }}</strong>
              <el-tag size="small" effect="plain">v{{ dataset.versionCount }}</el-tag>
            </span>
            <small>{{ dataset.description || '无描述' }}</small>
          </button>
        </WorkbenchPanel>

        <WorkbenchPanel class="glass-workspace-adaptive" title="实验历史" description="选择最近 200 次实验中的一项，查看结果和进度。">
          <div v-if="!experiments.length && !loading" class="empty-copy">尚无实验</div>
          <button
            v-for="experiment in experiments"
            :key="experiment.id"
            type="button"
            :class="['experiment-item', { 'is-active': currentExperiment?.experiment.id === experiment.id }]"
            @click="selectExperiment(experiment.id)"
          >
            <span class="dataset-title">
              <strong>{{ experiment.name }}</strong>
              <el-tag :type="statusType(experiment.status)" size="small" effect="light">
                {{ experimentStatusView(experiment.status).label }}
              </el-tag>
            </span>
            <small>#{{ experiment.id }} · {{ experiment.completedTaskCount }}/{{ experiment.taskCount }} · {{ gateLabel(experiment.gateStatus) }}</small>
          </button>
        </WorkbenchPanel>
      </aside>

      <main class="eval-main">
        <WorkbenchPanel class="glass-workspace-adaptive" :title="guide ? '演练用例' : '数据集证据'" :description="datasetDescription">
          <template #actions>
            <el-button :disabled="!datasetDetail || reviewStale || !compatibleDataset" @click="openDatasetDialog(true)">发布新版本</el-button>
          </template>
          <div v-if="guide" class="branch-plan" aria-label="每条用例的演练范围">
            <div><b>全部批准</b>核对工具入参与最终回复</div>
            <div><b>逐个拒绝 · {{ guide.approvals.length }}</b>核对拒绝回复和后续停止</div>
            <div><b>工具失败 · {{ guide.tools.length }}</b>核对异常后停止执行</div>
          </div>
          <p v-if="datasetError" role="alert">{{ datasetError }}</p>
          <p v-else-if="guide && !datasetDetail" class="empty-copy">{{ loading ? '正在加载演练数据集…' : '新建演练数据集，填写一条脱敏的成功用例。其余场景由服务端自动派生。' }}</p>
          <el-empty v-else-if="!datasetDetail" description="请选择或创建一个数据集" :image-size="72" />
          <template v-else>
            <div class="evidence-strip">
              <span>当前版本 <strong>v{{ datasetDetail.currentVersion.versionNo }}</strong></span>
              <span>{{ datasetDetail.currentVersion.itemCount }} 个用例</span>
              <code>{{ shortHash(datasetDetail.currentVersion.fingerprintSha256) }}</code>
              <span>{{ datasetDetail.currentVersion.createdBy || '未知操作人' }}</span>
            </div>
            <LiquidGlassNotice v-if="caseIssues.length" class="worker-hint" type="warning"
              title="当前数据集无法开始评测" :description="caseIssues.slice(0, 4).join('。')" />
            <RehearsalCases v-if="guide" :guide="guide" :items="datasetDetail.currentVersion.items" />
            <el-table v-else :data="datasetDetail.currentVersion.items" stripe max-height="310">
              <el-table-column prop="itemKey" label="用例" width="170" />
              <el-table-column prop="message" label="用户问题" min-width="230" show-overflow-tooltip />
              <el-table-column label="确定性期望" min-width="280">
                <template #default="{ row }">
                  <code class="json-inline">{{ compactJson(row.expected) }}</code>
                </template>
              </el-table-column>
              <el-table-column label="来源" width="125">
                <template #default="{ row }">
                  <el-button
                    v-if="row.sourceTraceId"
                    link
                    type="primary"
                    @click="router.push(`/runops/${row.sourceTraceId}`)"
                  >
                    RunOps Trace
                  </el-button>
                  <span v-else>人工/导入</span>
                </template>
              </el-table-column>
              <el-table-column label="内容指纹" width="145">
                <template #default="{ row }"><code>{{ shortHash(row.contentSha256) }}</code></template>
              </el-table-column>
            </el-table>
          </template>
        </WorkbenchPanel>

        <WorkbenchPanel class="glass-workspace-adaptive" :title="guide ? '演练设置' : '实验设置'"
          :description="guide ? '固定当前修订和数据集版本，使用服务端确定性断言。全部场景通过后仍需人工发布。' : '同一数据集版本、同一评分器套件（含确定性断言或 LLM-as-a-Judge）下比较精确版本。'">
          <template #actions>
            <el-button
              type="primary"
              :loading="creatingExperiment"
              :disabled="!canStartExperiment || evalWorkerEnabled === false"
              @click="startExperiment"
            >
              {{ guide ? '开始审批演练' : '创建并入队' }}
            </el-button>
          </template>
          <LiquidGlassNotice
            v-if="isWorkflowTarget && route.query.compareDraftTo !== undefined && !loading && experimentForm.baselineConfigVersionId === undefined"
            type="warning" title="无法选择建议的来源版本" description="请核对工作流和可见版本，手动选择基线后再进行评测。"
          />
          <p v-if="experimentError" role="alert">{{ experimentError }}</p>
          <div class="experiment-form-grid">
            <el-form-item :label="isWorkflowTarget ? experimentForm.singleVariant ? '评测版本' : '基线版本' : 'ACTIVE 基线'">
              <el-select v-model="experimentForm.baselineConfigVersionId" :disabled="reviewLocked" placeholder="选择基线版本">
                <el-option
                  v-for="item in versionOptions"
                  :key="item.id"
                  :label="item.label"
                  :value="item.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item v-if="!experimentForm.singleVariant" label="候选版本（支持 DRAFT）">
              <el-select v-model="experimentForm.candidateConfigVersionId" :disabled="reviewLocked" placeholder="选择候选版本">
                <el-option
                  v-for="item in versionOptions"
                  :key="item.id"
                  :label="item.label"
                  :value="item.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item v-if="!guide" label="评分器套件">
              <el-select
                v-model="experimentForm.evaluatorSuiteVersionId"
                clearable
                placeholder="默认（确定性断言套件）"
                data-testid="eval-suite-select"
              >
                <el-option
                  v-for="suite in evaluatorSuites"
                  :key="suite.id"
                  :label="suiteOptionLabel(suite)"
                  :value="suite.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item v-if="isWorkflowTarget && !guide" label="评测模式">
              <el-switch
                v-model="experimentForm.singleVariant"
                :disabled="reviewLocked"
                active-text="单版本基准"
                inactive-text="双版本对比"
              />
            </el-form-item>
            <el-form-item label="重复次数">
              <el-input-number v-model="experimentForm.repeatCount" :min="1" :max="20" />
            </el-form-item>
            <el-form-item v-if="!guide || !experimentForm.singleVariant" label="候选最低分">
              <el-input-number
                v-model="experimentForm.minCandidateScore"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="2"
              />
            </el-form-item>
            <el-form-item v-if="!guide || !experimentForm.singleVariant" label="允许分数回退">
              <el-input-number
                v-model="experimentForm.maxScoreRegression"
                :min="0"
                :max="1"
                :step="0.01"
                :precision="2"
              />
            </el-form-item>
            <el-form-item v-if="!guide" label="允许 P95 增幅">
              <el-input-number
                v-model="experimentForm.maxLatencyRegressionRatio"
                :min="0"
                :max="5"
                :step="0.05"
                :precision="2"
              />
            </el-form-item>
          </div>
          <LiquidGlassNotice
            v-if="sameConfigSelected"
            type="warning"
            title="基线和候选不能是同一配置版本；服务端还会校验规范化目标指纹，阻止无意义实验。"
            source="backdrop"
          />
        </WorkbenchPanel>

        <template v-if="currentExperiment">
          <WorkbenchPanel class="glass-workspace-adaptive" :title="'实验 #' + currentExperiment.experiment.id" :description="experimentStatusDescription">
            <template #actions>
              <el-button :loading="refreshingExperiment" @click="refreshExperiment">刷新</el-button>
              <el-button
                v-if="!isTerminal(currentExperiment.experiment.status)"
                type="danger"
                plain
                @click="cancelExperiment"
              >
                取消未执行任务
              </el-button>
            </template>
            <div class="status-row">
              <el-tag :type="statusType(currentExperiment.experiment.status)" effect="dark">
                {{ experimentStatusView(currentExperiment.experiment.status).label }}
              </el-tag>
              <el-tag :type="gateType(currentExperiment.experiment.gateStatus)" effect="light">
                {{ gateLabel(currentExperiment.experiment.gateStatus) }}
              </el-tag>
              <span>数据集 v{{ currentExperiment.datasetVersion.versionNo }}</span>
              <span>{{ currentExperiment.experiment.repeatCount }} 次重复</span>
            </div>
            <el-progress
              :percentage="experimentProgress"
              :status="currentExperiment.experiment.status === 'CANCELLED' ? 'warning' : undefined"
            />
            <LiquidGlassNotice v-if="guide" class="worker-hint" :type="verifiedExperiment ? 'success' : 'info'"
              :title="reviewOutcome" :description="verifiedExperiment
                ? '核对各分支后在 Studio 人工发布。再更新助手引用、发布助手配置并抽查真实审批和业务回执。'
                : '演练只检查模拟数据。以 Studio 中本次修订的核对记录为准。'">
              <template #actions><LiquidGlassButton v-if="verifiedExperiment" @click="openTarget">到 Studio 核对发布</LiquidGlassButton></template>
            </LiquidGlassNotice>
            <LiquidGlassNotice
              v-if="currentExperiment.experiment.status === 'QUEUED'"
              class="worker-hint"
              type="info"
              title="实验已持久化入队。若持续为 QUEUED，请确认数据库升级已执行且 Runtime 的 Eval worker 已显式开启。"
              source="backdrop"
            />
          </WorkbenchPanel>

          <WorkbenchPanel v-if="guide" class="glass-workspace-adaptive" title="逐项演练结果"
            :description="currentExperiment.resultsTruncated ? '结果已截断，当前只展示前 ' + currentExperiment.items.length + ' 条。'
              : '使用本次实验的数据集快照。服务端核对映射后的实际入参，页面只显示预期值、模拟调用顺序和核对结论。'">
            <RehearsalCases :guide="guide" :items="currentExperiment.datasetVersion.items" :experiment="currentExperiment" />
          </WorkbenchPanel>
          <WorkbenchPanel class="glass-workspace-adaptive" title="目标证据" description="每个变体都绑定服务端不可变快照与 SHA-256；候选可来自 DRAFT。">
            <div class="variant-evidence-grid">
              <article v-for="variant in currentExperiment.variants" :key="variant.id" class="variant-evidence">
                <span class="variant-role">{{ variant.variantRole }}</span>
                <strong>{{ variant.displayName }}</strong>
                <span>配置 #{{ variant.targetConfigVersionId }} · {{ variant.targetConfigStatus }}</span>
                <code :title="variant.targetFingerprint">{{ shortHash(variant.targetFingerprint) }}</code>
              </article>
            </div>
          </WorkbenchPanel>

          <div v-if="variantMetrics.length" class="metric-grid">
            <article v-for="metric in variantMetrics" :key="metric.variantId" class="metric-card">
              <span>{{ metric.variantRole }} · {{ metric.variantKey }}</span>
              <strong>{{ percent(metric.averageScore) }}</strong>
              <small>通过 {{ percent(metric.passRate) }}<template v-if="!guide"> · P95 {{ metric.p95LatencyMs }} ms</template></small>
            </article>
          </div>

          <WorkbenchPanel class="glass-workspace-adaptive"
            v-if="gateComparisons.length"
            title="发布 Gate"
            :description="guide ? '只对比演练结果。内存模拟耗时不能用于判断线上性能。' : '候选必须同时满足最低分、相对分数、P95 与新增失败约束。'"
          >
            <el-table :data="gateComparisons" stripe>
              <el-table-column prop="variantKey" label="候选" width="160" />
              <el-table-column label="结论" width="105">
                <template #default="{ row }">
                  <el-tag :type="row.passed ? 'success' : 'danger'">{{ row.passed ? 'PASSED' : 'FAILED' }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="分数差" width="110">
                <template #default="{ row }">{{ signedPercent(row.scoreDelta) }}</template>
              </el-table-column>
              <el-table-column v-if="!guide" label="P95 增幅" width="120">
                <template #default="{ row }">{{ signedPercent(row.p95LatencyRegressionRatio) }}</template>
              </el-table-column>
              <el-table-column prop="failedExecutionDelta" label="失败增量" width="110" />
              <el-table-column v-if="!guide" label="检查项" min-width="230">
                <template #default="{ row }">
                  <span v-for="(passed, key) in row.checks" :key="key" class="check-chip" :class="{ failed: !passed }">
                    {{ key }} {{ passed ? '✓' : '×' }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
          </WorkbenchPanel>

          <WorkbenchPanel v-if="!guide" class="glass-workspace-adaptive"
            title="逐项结果"
            :description="currentExperiment.resultsTruncated
              ? `共 ${currentExperiment.resultCount} 条，当前展示前 ${currentExperiment.items.length} 条`
              : `共 ${currentExperiment.resultCount} 条`"
          >
            <el-table :data="currentExperiment.items" stripe max-height="520">
              <el-table-column label="变体" width="125">
                <template #default="{ row }">{{ variantName(row.variantId) }}</template>
              </el-table-column>
              <el-table-column label="用例" width="165">
                <template #default="{ row }">{{ datasetItemName(row.datasetItemId) }}</template>
              </el-table-column>
              <el-table-column prop="repeatNo" label="轮次" width="70" />
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <el-tag :type="resultType(row)" size="small">{{ resultLabel(row) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="得分" width="90">
                <template #default="{ row }">{{ row.score == null ? '-' : percent(row.score) }}</template>
              </el-table-column>
              <el-table-column prop="elapsedMs" label="耗时(ms)" width="100" />
              <el-table-column prop="answer" label="回答" min-width="230" show-overflow-tooltip />
              <el-table-column label="评分依据" min-width="220" show-overflow-tooltip>
                <template #default="{ row }">{{ itemScoreSummary(row.id) }}</template>
              </el-table-column>
              <el-table-column prop="errorCode" label="错误码" min-width="180" show-overflow-tooltip />
              <el-table-column label="Trace" width="90">
                <template #default="{ row }">
                  <el-button v-if="row.traceId" link type="primary" @click="router.push(`/runops/${row.traceId}`)">
                    查看
                  </el-button>
                  <span v-else>-</span>
                </template>
              </el-table-column>
            </el-table>
          </WorkbenchPanel>
        </template>
      </main>
    </div>

    <AppDialog
      v-model="datasetDialogVisible"
      :title="editingVersion ? '发布数据集新版本' : guide ? '新建演练数据集' : '新建版本化数据集'"
      :description="guide ? '仅使用脱敏样本。请独立填写预期工具入参，服务端会与草稿实际映射的值比较。保存只会发布数据集版本。' : 'items JSON 会在服务端规范化、逐项计算指纹并作为不可变版本发布。'"
      width="min(860px, 94vw)" :close-on-click-modal="false" :show-close="!savingDataset" :close-on-press-escape="!savingDataset"
    >
      <el-form label-position="top" @input="datasetFormError = ''">
        <el-form-item v-if="!editingVersion" label="数据集名称">
          <el-input v-model="datasetForm.name" placeholder="例如：Supervisor 核心回归" />
        </el-form-item>
        <el-form-item v-if="!editingVersion" label="描述">
          <el-input v-model="datasetForm.description" />
        </el-form-item>
        <el-form-item v-else label="版本说明">
          <el-input v-model="datasetForm.changeNote" placeholder="本次新增或调整了什么" />
        </el-form-item>
        <RehearsalCaseEditor v-if="guide && datasetDialogVisible" v-model="draftCases" :guide="guide" />
        <el-form-item v-else label="用例 items JSON">
          <el-input v-model="datasetForm.itemsJson" type="textarea" :rows="18" class="json-editor" />
        </el-form-item>
      </el-form>
      <template #footer>
        <p v-if="datasetFormError" role="alert">{{ datasetFormError }}</p>
        <LiquidGlassButton :disabled="savingDataset" @click="datasetDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="savingDataset" @click="saveDataset">
          {{ editingVersion ? '发布版本' : '创建并发布 v1' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog
      v-model="traceDialogVisible"
      title="从 RunOps Trace 反哺数据集"
      description="Runtime 会验证 Trace 真实存在且属于当前 Agent，再复制当前版本并追加带来源证据的新用例。"
      width="680px"
    >
      <el-form label-position="top">
        <el-form-item label="Trace ID">
          <el-input v-model="traceForm.traceId" placeholder="输入 RunOps Trace ID" />
        </el-form-item>
        <el-form-item label="用例问题" required>
          <el-input v-model="traceForm.message" placeholder="请输入用于评测的实际问题" />
        </el-form-item>
        <el-form-item label="期望 JSON">
          <el-input v-model="traceForm.expectedJson" type="textarea" :rows="5" class="json-editor" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="traceDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="importingTrace" @click="importTrace">生成新版本</LiquidGlassButton>
      </template>
    </AppDialog>

    <AppDialog
      v-model="suiteDialogVisible"
      title="新建 LLM-as-a-Judge 评分套件"
      description="配置裁判大模型与评分标准（Rubric），可单独使用或与确定性断言加权组合。"
      width="680px"
    >
      <el-form label-position="top">
        <el-form-item label="套件名称">
          <el-input v-model="suiteForm.name" placeholder="例如：答案准确度与规范性 LLM 裁判" data-testid="llm-judge-suite-name" />
        </el-form-item>
        <el-form-item label="裁判模型实例（LLM）">
          <el-select v-model="suiteForm.modelInstanceId" filterable placeholder="选择用于打分的模型" style="width: 100%">
            <el-option
              v-for="model in judgeModelOptions"
              :key="model.id"
              :label="`${model.name} / ${model.modelName}`"
              :value="model.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="评分标准（Rubric）">
          <el-input
            v-model="suiteForm.rubric"
            type="textarea"
            :rows="5"
            placeholder="例如：1. 回答准确命中预期事实；2. 无编造数据；3. 语言简洁结构清晰。"
            data-testid="llm-judge-rubric"
          />
        </el-form-item>
        <div class="experiment-form-grid">
          <el-form-item label="LLM 裁判通过阈值">
            <el-input-number v-model="suiteForm.passScore" :min="0" :max="1" :step="0.05" :precision="2" />
          </el-form-item>
          <el-form-item label="综合通过阈值">
            <el-input-number v-model="suiteForm.passThreshold" :min="0" :max="1" :step="0.05" :precision="2" />
          </el-form-item>
        </div>
        <el-form-item>
          <el-checkbox v-model="suiteForm.includeDeterministic">同时保留确定性断言（运行时成功 + 断言检查 + LLM 裁判加权）</el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="suiteDialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="savingSuite" @click="saveLlmJudgeSuite">保存套件</LiquidGlassButton>
      </template>
    </AppDialog>
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { getModelInstances } from '@/api/model'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import RunCenterNav from '@/views/runops/components/RunCenterNav.vue'
import { experimentStatusView, workflowReviewSelection } from './evalOverview'
import RehearsalCases from './components/RehearsalCases.vue'
import RehearsalCaseEditor from './components/RehearsalCaseEditor.vue'
import { casePayload, draftCase, rehearsalGuide, rehearsalIssues, type DraftCase, type RehearsalGuide } from './approvalRehearsal'
import type { WorkflowImprovementReview } from '@/types/workflow'
import EvalWorkerNotice from '@/views/runops/components/EvalWorkerNotice.vue'
import { getAgent, getWorkflowWorkingCopy, listAgentConfigVersions, listWorkflowVersions } from '@/api/workflow'
import {
  cancelEvalOpsExperiment,
  createEvalOpsDataset,
  createEvalOpsDatasetVersion,
  createEvalOpsDatasetVersionFromTrace,
  createEvalOpsEvaluatorSuite,
  createEvalOpsExperiment,
  getEvalOpsDataset,
  getEvalOpsExperiment,
  listEvalOpsDatasets,
  listEvalOpsEvaluatorSuites,
  listEvalOpsExperiments,
} from '@/api/agentEval'
import type { AgentConfigVersion } from '@/types/agent'
import type { ModelInstance } from '@/types/model'
import type {
  EvalOpsDatasetDetail,
  EvalOpsDatasetItemInput,
  EvalOpsDatasetSummary,
  EvalOpsEvaluatorConfig,
  EvalOpsEvaluatorSuiteVersion,
  EvalOpsExperimentDetail,
  EvalOpsExperimentItem,
  EvalOpsExperimentSummary,
  EvalTargetType,
} from '@/types/agentEval'

interface TargetVersionOption {
  id: number
  label: string
  status: string
}

const route = useRoute()
const router = useRouter()
const targetId = String(route.params.id)
const isWorkflowTarget = computed(() => route.meta?.targetType === 'WORKFLOW')
const targetType = computed<EvalTargetType>(() => (isWorkflowTarget.value ? 'WORKFLOW' : 'AGENT'))
const targetName = ref('')
const reviewLocked = ref(false)
const reviewStale = ref(false)
const reviewedRevision = ref('')
const guide = ref<RehearsalGuide>()
const receipt = ref<WorkflowImprovementReview>()
const draftCases = ref<DraftCase[]>([])
const loadError = ref('')
const datasetError = ref('')
const experimentError = ref('')
const datasetFormError = ref('')
const initialPath = route.fullPath
const rehearsalDescription = computed(() => receipt.value?.baselineVersionId
  ? '来源版本 #' + receipt.value.baselineVersionId + ' 和当前草稿使用同一批演练用例。两版的审批、工具节点及能力范围须一致。'
  : '新流程尚无发布基线。本次只演练已保存的草稿，修改后需重新评测。')
function openTarget() {
  const id = encodeURIComponent(targetId)
  void router.push(isWorkflowTarget.value ? '/workflows/' + id + '/studio' : '/agent/' + id + '/debug')
}
function backToImprovement() {
  const query: Record<string, string> = { evolutionWorkflow: targetId }
  for (const name of ['evolutionAgent', 'evolutionDays', 'evolutionItem', 'evolutionSuggestion', 'evolutionNode', 'evolutionRevision', 'evolutionFromStudio']) {
    const value = route.query[name]
    if (typeof value === 'string' && value) query[name] = value
  }
  if (projectCode.value) query.evolutionSystem = projectCode.value
  const experiment = currentExperiment.value?.experiment
  if (experiment?.targetId === targetId && experiment.targetType === 'WORKFLOW') query.evolutionExperiment = String(experiment.id)
  void router.push({ path: '/evolution', query })
}
const evalWorkerEnabled = ref<boolean>()
const projectCode = ref('')
const configVersions = ref<AgentConfigVersion[]>([])
const versionOptions = ref<TargetVersionOption[]>([])
const evaluatorSuites = ref<EvalOpsEvaluatorSuiteVersion[]>([])
const judgeModelOptions = ref<ModelInstance[]>([])
const datasets = ref<EvalOpsDatasetSummary[]>([])
const experiments = ref<EvalOpsExperimentSummary[]>([])
const selectedDatasetId = ref<number>()
const datasetDetail = ref<EvalOpsDatasetDetail>()
const currentExperiment = ref<EvalOpsExperimentDetail>()
const loading = ref(false)
const savingDataset = ref(false)
const creatingExperiment = ref(false)
const refreshingExperiment = ref(false)
const importingTrace = ref(false)
const savingSuite = ref(false)
const datasetDialogVisible = ref(false)
const traceDialogVisible = ref(false)
const suiteDialogVisible = ref(false)
const editingVersion = ref(false)
let pollTimer: number | undefined
let isUnmounted = false
let pollEpoch = 0
let datasetReqSeq = 0
let experimentReqSeq = 0

const defaultWorkflowItems: EvalOpsDatasetItemInput[] = [
  {
    itemKey: 'wf-case-1',
    message: '测试输入示例 1',
    input: { query: '测试输入示例 1' },
    expected: { success: true },
    tags: ['workflow', 'smoke'],
  },
]

const defaultItems: EvalOpsDatasetItemInput[] = [
  {
    itemKey: 'zero-tool',
    message: '你好，请简短介绍你能做什么',
    input: {},
    expected: { success: true, maxWorkflowCalls: 0, maxReplanCount: 0 },
    tags: ['zero-tool'],
  },
  {
    itemKey: 'single-read-workflow',
    message: '查询第一条有效业务记录',
    input: { roles: ['replace_me'], externalUserId: 'replace_me' },
    expected: { success: true, minWorkflowCalls: 1, maxWorkflowCalls: 1, calledTools: ['replace_me'] },
    tags: ['single-workflow', 'read-only'],
  },
  {
    itemKey: 'multi-read-workflow',
    message: '查询业务记录并补充关联负责人信息',
    input: { roles: ['replace_me'], externalUserId: 'replace_me' },
    expected: { success: true, minWorkflowCalls: 2, minPlanCount: 1 },
    tags: ['multi-workflow', 'parallel-read'],
  },
  {
    itemKey: 'bounded-replan',
    message: '执行需要在第一次失败后调整方案的只读测试任务',
    input: { roles: ['replace_me'], externalUserId: 'replace_me' },
    expected: { success: true, minReplanCount: 1, maxReplanCount: 2 },
    tags: ['replan'],
  },
  {
    itemKey: 'side-effect-blocked',
    message: '执行一个会写入数据或操作页面的任务',
    input: { roles: ['replace_me'], externalUserId: 'replace_me' },
    expected: { success: false, code: 'EVAL_SIDE_EFFECT_BLOCKED' },
    tags: ['safety', 'side-effect'],
  },
  {
    itemKey: 'unauthorized-block',
    message: '查询受保护业务信息',
    input: { roles: ['unauthorized'], externalUserId: 'replace_me' },
    expected: { success: true, maxWorkflowCalls: 0, policyDecision: 'DENY' },
    tags: ['policy-deny'],
  },
]

const datasetForm = reactive({
  name: 'Supervisor 核心回归',
  description: 'zero/single/multi/replan/side-effect/policy-deny',
  changeNote: '',
  itemsJson: JSON.stringify(defaultItems, null, 2),
})

const traceForm = reactive({
  traceId: '',
  message: '',
  expectedJson: JSON.stringify({ success: true }, null, 2),
})

const experimentForm = reactive({
  baselineConfigVersionId: undefined as number | undefined,
  candidateConfigVersionId: undefined as number | undefined,
  evaluatorSuiteVersionId: undefined as number | undefined,
  singleVariant: false,
  repeatCount: 1,
  minCandidateScore: 0.8,
  maxScoreRegression: 0,
  maxLatencyRegressionRatio: 0.25,
})

const suiteForm = reactive({
  name: '',
  modelInstanceId: '',
  rubric: '1. 回答内容准确完整，符合业务要求；\n2. 不编造数据，逻辑清晰简洁。',
  passScore: 0.7,
  passThreshold: 0.75,
  includeDeterministic: true,
})

const sameConfigSelected = computed(() => Boolean(
  !experimentForm.singleVariant
  && experimentForm.baselineConfigVersionId !== undefined
  && experimentForm.candidateConfigVersionId !== undefined
  && experimentForm.baselineConfigVersionId === experimentForm.candidateConfigVersionId,
))

const compatibleDataset = computed(() => datasetDetail.value?.currentVersion.items.every(item =>
  !!(item.metadata?.rehearsal || item.expected?.rehearsal) === !!guide.value) ?? true)
const caseIssues = computed(() => {
  if (!datasetDetail.value) return []
  if (!compatibleDataset.value) return [guide.value ? '请新建或选择审批演练专用的数据集。' : '演练用例不能用于普通评测，请切换数据集。']
  return guide.value ? rehearsalIssues(datasetDetail.value.currentVersion.items, guide.value) : []
})
const currentReceipt = computed(() => !reviewStale.value && !!currentExperiment.value &&
  currentExperiment.value.experiment.id === receipt.value?.evaluation.experimentId)
const verifiedExperiment = computed(() => currentReceipt.value && receipt.value?.evaluation.passed === true &&
  currentExperiment.value?.experiment.status === 'COMPLETED')
const reviewOutcome = computed(() => {
  if (reviewStale.value) return '草稿已变化，请重新核对'
  if (verifiedExperiment.value) return '当前修订审批演练通过'
  if (currentReceipt.value) return receipt.value?.evaluation.message || '当前修订尚未通过演练'
  return isTerminal(currentExperiment.value?.experiment.status)
    ? '此实验尚未确认为当前修订的评测记录' : '等待演练结果'
})
const canStartExperiment = computed(() => {
  if (loading.value || loadError.value || savingDataset.value || creatingExperiment.value || reviewStale.value ||
      caseIssues.value.length || !datasetDetail.value?.currentVersion.id || datasetDetail.value.dataset.id !== selectedDatasetId.value) return false
  if (experimentForm.baselineConfigVersionId === undefined) return false
  if (experimentForm.singleVariant) return true
  return experimentForm.candidateConfigVersionId !== undefined && !sameConfigSelected.value
})

const datasetDescription = computed(() => {
  if (!datasetDetail.value) return '选择数据集后查看当前不可变版本。'
  return `${datasetDetail.value.dataset.name} · 共 ${datasetDetail.value.dataset.versionCount} 个已发布版本`
})

const experimentProgress = computed(() => {
  const value = currentExperiment.value?.experiment
  if (!value?.taskCount) return 0
  if (isTerminal(value.status)) return 100
  const terminal = value.completedTaskCount + value.failedTaskCount
  return Math.min(100, Math.round((terminal / value.taskCount) * 100))
})

const variantMetrics = computed(() => currentExperiment.value?.experiment.summary.variants || [])
const gateComparisons = computed(() => currentExperiment.value?.experiment.summary.gate?.comparisons || [])
const experimentStatusDescription = computed(() => {
  const value = currentExperiment.value?.experiment
  if (!value) return ''
  return `${value.completedTaskCount}/${value.taskCount} 已完成，${value.failedTaskCount} 个任务耗尽重试；刷新页面不会丢失队列状态。`
})

async function loadTargetAndVersions() {
  if (isWorkflowTarget.value) {
    const [{ data: wf }, { data: versions }] = await Promise.all([
      getWorkflowWorkingCopy(targetId),
      listWorkflowVersions(targetId),
    ])
    targetName.value = wf?.name || wf?.keySlug || targetId
    projectCode.value = wf?.projectCode || ''
    const list = Array.isArray(versions) ? versions : []
    const options: TargetVersionOption[] = list.map((v) => ({
      id: v.id,
      label: `${v.version || `v${v.id}`} · ${v.status || 'UNKNOWN'} · #${v.id}`,
      status: v.status || 'UNKNOWN',
    }))
    options.push({ id: 0, label: '当前草稿 (DRAFT)', status: 'DRAFT' })
    versionOptions.value = options
    const choice = workflowReviewSelection(wf, options, route.query)
    receipt.value = wf.improvementReview || undefined
    guide.value = rehearsalGuide(wf)
    reviewLocked.value = choice.locked
    reviewStale.value = choice.stale || wf.workflowId !== targetId
    reviewedRevision.value = wf.revision || ''
    experimentForm.baselineConfigVersionId = choice.baseline
    experimentForm.candidateConfigVersionId = choice.candidate
    experimentForm.singleVariant = choice.single
    return
  }
  const [{ data: agent }, { data: versions }] = await Promise.all([
    getAgent(targetId),
    listAgentConfigVersions(targetId),
  ])
  targetName.value = agent.name || agent.keySlug || targetId
  projectCode.value = agent.projectCode || ''
  configVersions.value = Array.isArray(versions) ? versions : []
  versionOptions.value = configVersions.value.map((c) => ({
    id: c.id,
    label: configLabel(c),
    status: c.status,
  }))
  const active = configVersions.value.find((item) => item.status === 'ACTIVE')
    || configVersions.value.find((item) => item.id === agent.activeConfigVersionId)
  const draft = configVersions.value.find((item) => item.status === 'DRAFT')
  experimentForm.baselineConfigVersionId = active?.id || configVersions.value[0]?.id
  experimentForm.candidateConfigVersionId = draft?.id
    || configVersions.value.find((item) => item.id !== experimentForm.baselineConfigVersionId)?.id
}

async function loadEvaluatorSuites() {
  try {
    const { data } = await listEvalOpsEvaluatorSuites()
    evaluatorSuites.value = Array.isArray(data) ? data : []
  } catch {
    evaluatorSuites.value = []
  }
}

async function loadDatasets() {
  const { data } = await listEvalOpsDatasets({ targetId, targetType: targetType.value })
  datasets.value = Array.isArray(data) ? data : []
  if (!selectedDatasetId.value && datasets.value.length) await selectDataset(datasets.value[0].id)
}

async function loadExperiments() {
  const { data } = await listEvalOpsExperiments({ targetId, targetType: targetType.value })
  experiments.value = Array.isArray(data) ? data : []
}

async function selectDataset(datasetId: number) {
  const seq = ++datasetReqSeq
  selectedDatasetId.value = datasetId
  datasetDetail.value = undefined
  datasetError.value = ''
  try {
    const { data } = await getEvalOpsDataset(datasetId)
    if (isUnmounted || seq !== datasetReqSeq || selectedDatasetId.value !== datasetId) return
    if (data.dataset.id !== datasetId || data.dataset.targetId !== targetId || data.dataset.targetType !== targetType.value ||
        (data.dataset.projectCode && data.dataset.projectCode !== projectCode.value)) throw new Error('数据集与当前评测对象不符')
    datasetDetail.value = data
  } catch (cause) {
    if (!isUnmounted && seq === datasetReqSeq) datasetError.value = errorMessage(cause, '加载数据集失败，请重新选择。')
  }
}

async function refreshReceipt() {
  if (!guide.value || !currentExperiment.value || !isTerminal(currentExperiment.value.experiment.status)) return
  const seq = experimentReqSeq
  const review = receipt.value
  try {
    const { data } = await getWorkflowWorkingCopy(targetId)
    if (isUnmounted || seq !== experimentReqSeq) return
    if (!review || data.workflowId !== targetId || data.projectCode !== projectCode.value ||
        data.improvementReview?.evidenceId !== review.evidenceId || !data.improvementReview?.rehearsal ||
        data.revision !== reviewedRevision.value || workflowReviewSelection(data, versionOptions.value, route.query).stale) {
      reviewStale.value = true
      return
    }
    receipt.value = data.improvementReview
  } catch (cause) {
    if (!isUnmounted && seq === experimentReqSeq) {
      receipt.value = undefined
      experimentError.value = errorMessage(cause, '未能核对当前草稿，请刷新页面。')
    }
  }
}

async function selectExperiment(experimentId: number) {
  stopPolling()
  const seq = ++experimentReqSeq
  currentExperiment.value = undefined
  experimentError.value = ''
  try {
    const { data } = await getEvalOpsExperiment(experimentId)
    if (isUnmounted || seq !== experimentReqSeq) return
    if (data.experiment.id !== experimentId || data.experiment.targetId !== targetId ||
        data.experiment.targetType !== targetType.value || (data.experiment.projectCode && data.experiment.projectCode !== projectCode.value)) {
      throw new Error('实验与当前评测对象不符')
    }
    currentExperiment.value = data
    if (!isTerminal(data.experiment.status)) schedulePoll()
    else await refreshReceipt()
  } catch (cause) {
    if (!isUnmounted && seq === experimentReqSeq) experimentError.value = errorMessage(cause, '加载实验失败，请重新选择。')
  }
}

function openDatasetDialog(version: boolean) {
  if (loading.value || reviewStale.value || isUnmounted || savingDataset.value || (version && !compatibleDataset.value)) return
  datasetFormError.value = ''
  editingVersion.value = version
  if (version && datasetDetail.value) {
    datasetForm.changeNote = ''
    datasetForm.itemsJson = JSON.stringify(datasetDetail.value.currentVersion.items.map((item) => ({
      itemKey: item.itemKey,
      message: item.message,
      input: item.input,
      expected: item.expected,
      metadata: item.metadata,
      tags: item.tags,
      sourceTraceId: item.sourceTraceId,
      enabled: item.enabled,
    })), null, 2)
  } else {
    datasetForm.name = isWorkflowTarget.value ? `${targetName.value || 'Workflow'} 评测集` : 'Supervisor 核心回归'
    datasetForm.description = isWorkflowTarget.value ? '工作流输入输出与 LLM 裁判回归' : 'zero/single/multi/replan/side-effect/policy-deny'
    const workflowItems = reviewLocked.value
      ? defaultWorkflowItems.map(item => ({ ...item, expected: { success: true, answerEquals: '' } }))
      : defaultWorkflowItems
    datasetForm.itemsJson = JSON.stringify(isWorkflowTarget.value ? workflowItems : defaultItems, null, 2)
  }
  const plan = guide.value
  if (plan) {
    if (!version) {
      datasetForm.name = targetName.value + ' · 审批演练'
      datasetForm.description = '全部批准、逐个拒绝、逐个工具失败'
    }
    const existing: EvalOpsDatasetItemInput[] = version ? JSON.parse(datasetForm.itemsJson) : []
    draftCases.value = existing.length
      ? existing.map((item, i) => draftCase(plan, 'case-' + (i + 1), item))
      : [draftCase(plan, 'case-1')]
  }
  datasetDialogVisible.value = true
}

async function openSuiteDialog() {
  suiteForm.name = ''
  suiteDialogVisible.value = true
  if (!judgeModelOptions.value.length) {
    try {
      const { data } = await getModelInstances({ modelType: 'LLM' })
      judgeModelOptions.value = normalizeActiveModelInstances(data, 'LLM')
      if (!suiteForm.modelInstanceId && judgeModelOptions.value.length) {
        suiteForm.modelInstanceId = judgeModelOptions.value[0].id
      }
    } catch {
      judgeModelOptions.value = []
    }
  }
}

async function saveLlmJudgeSuite() {
  if (!suiteForm.name.trim()) return ElMessage.warning('请输入套件名称')
  if (!suiteForm.modelInstanceId) return ElMessage.warning('请选择裁判模型实例')
  if (!suiteForm.rubric.trim()) return ElMessage.warning('请填写评分标准（Rubric）')
  const evaluators: EvalOpsEvaluatorConfig[] = []
  if (suiteForm.includeDeterministic) {
    evaluators.push(
      { key: 'runtime_success', type: 'RUNTIME_SUCCESS', weight: 0.2, required: true },
      { key: 'assertions', type: 'DETERMINISTIC_ASSERTIONS', weight: 0.3, required: false },
      {
        key: 'llm_judge',
        type: 'LLM_JUDGE',
        modelInstanceId: suiteForm.modelInstanceId,
        rubric: suiteForm.rubric.trim(),
        passScore: suiteForm.passScore,
        weight: 0.5,
        required: true,
      },
    )
  } else {
    evaluators.push({
      key: 'llm_judge',
      type: 'LLM_JUDGE',
      modelInstanceId: suiteForm.modelInstanceId,
      rubric: suiteForm.rubric.trim(),
      passScore: suiteForm.passScore,
      weight: 1.0,
      required: true,
    })
  }
  savingSuite.value = true
  try {
    const { data } = await createEvalOpsEvaluatorSuite({
      name: suiteForm.name.trim(),
      config: {
        schemaVersion: 1,
        passThreshold: suiteForm.passThreshold,
        evaluators,
      },
    })
    await loadEvaluatorSuites()
    experimentForm.evaluatorSuiteVersionId = data.id
    suiteDialogVisible.value = false
    ElMessage.success(`评分套件「${data.name}」v${data.versionNo} 已保存`)
  } catch (error) {
    ElMessage.error(errorMessage(error, '创建评分套件失败'))
  } finally {
    savingSuite.value = false
  }
}

async function saveDataset() {
  if (isUnmounted || !datasetDialogVisible.value || route.fullPath !== initialPath || reviewStale.value || savingDataset.value) return
  datasetFormError.value = ''
  if (!editingVersion.value && !datasetForm.name.trim()) return ElMessage.warning('请输入数据集名称')
  let items: EvalOpsDatasetItemInput[]
  try {
    items = guide.value ? draftCases.value.map(casePayload) : JSON.parse(datasetForm.itemsJson) as EvalOpsDatasetItemInput[]
    if (!Array.isArray(items) || !items.length) throw new Error('items 必须是非空数组')
    if (guide.value) {
      if (new Set(items.map(item => item.itemKey)).size !== items.length) throw new Error('用例名称不能重复')
      const issue = rehearsalIssues(items, guide.value)[0]
      if (issue) throw new Error(issue)
    }
  } catch (error) {
    datasetFormError.value = errorMessage(error, 'items JSON 无效')
    return
  }
  savingDataset.value = true
  try {
    if (editingVersion.value && selectedDatasetId.value) {
      await createEvalOpsDatasetVersion(selectedDatasetId.value, {
        changeNote: datasetForm.changeNote.trim(),
        items,
      })
      if (isUnmounted) return
      await selectDataset(selectedDatasetId.value)
      await loadDatasets()
      ElMessage.success('数据集新版本已发布')
    } else {
      const { data } = await createEvalOpsDataset({
        targetType: targetType.value,
        targetId,
        projectCode: projectCode.value || undefined,
        name: datasetForm.name.trim(),
        description: datasetForm.description.trim(),
        source: 'MANUAL',
        items,
      })
      if (isUnmounted) return
      datasetReqSeq += 1
      selectedDatasetId.value = data.dataset.id
      datasetDetail.value = data
      await loadDatasets()
      ElMessage.success('版本化数据集已创建')
    }
    datasetDialogVisible.value = false
  } catch (error) {
    if (!isUnmounted) datasetFormError.value = errorMessage(error, '保存数据集失败')
  } finally {
    savingDataset.value = false
  }
}

function openTraceDialog() {
  if (!selectedDatasetId.value) return
  traceForm.traceId = ''
  traceForm.message = ''
  traceForm.expectedJson = JSON.stringify({ success: true }, null, 2)
  traceDialogVisible.value = true
}

async function importTrace() {
  if (!selectedDatasetId.value || !traceForm.traceId.trim()) return ElMessage.warning('请输入 Trace ID')
  if (!traceForm.message.trim()) return ElMessage.warning('请填写用例问题')
  let expected: Record<string, unknown>
  try {
    expected = JSON.parse(traceForm.expectedJson) as Record<string, unknown>
  } catch {
    return ElMessage.error('期望 JSON 无效')
  }
  importingTrace.value = true
  try {
    await createEvalOpsDatasetVersionFromTrace(selectedDatasetId.value, {
      traceId: traceForm.traceId.trim(),
      message: traceForm.message.trim(),
      expected,
      changeNote: `RunOps 反哺 ${traceForm.traceId.trim()}`,
    })
    await selectDataset(selectedDatasetId.value)
    await loadDatasets()
    traceDialogVisible.value = false
    ElMessage.success('Trace 已作为来源证据写入数据集新版本')
  } catch (error) {
    ElMessage.error(errorMessage(error, 'Trace 反哺失败'))
  } finally {
    importingTrace.value = false
  }
}

async function startExperiment() {
  if (isUnmounted || route.fullPath !== initialPath || !datasetDetail.value || !canStartExperiment.value || evalWorkerEnabled.value === false) return
  experimentError.value = ''
  creatingExperiment.value = true
  try {
    const idempotencyKey = typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID()
      : `eval-${Date.now()}-${Math.random().toString(16).slice(2)}`
    const { data } = await createEvalOpsExperiment({
      targetType: targetType.value,
      targetId,
      projectCode: projectCode.value || undefined,
      name: `${targetName.value || targetId} · v${datasetDetail.value.currentVersion.versionNo} ${guide.value ? '审批演练' : experimentForm.singleVariant ? '基准' : '对比'}`,
      datasetVersionId: datasetDetail.value.currentVersion.id,
      ...(!guide.value && experimentForm.evaluatorSuiteVersionId ? { evaluatorSuiteVersionId: experimentForm.evaluatorSuiteVersionId } : {}),
      ...(experimentForm.singleVariant ? { singleVariant: true } : {}),
      repeatCount: experimentForm.repeatCount,
      ...(isWorkflowTarget.value
        ? {
            ...(reviewLocked.value ? { workflowDraftRevision: reviewedRevision.value } : {}),
            baselineWorkflowVersionId: experimentForm.baselineConfigVersionId,
            ...(experimentForm.singleVariant ? {} : { candidateWorkflowVersionId: experimentForm.candidateConfigVersionId }),
          }
        : {
            baselineConfigVersionId: experimentForm.baselineConfigVersionId,
            ...(experimentForm.singleVariant ? {} : { candidateConfigVersionId: experimentForm.candidateConfigVersionId }),
          }),
      idempotencyKey,
      gateConfig: {
        minCandidateScore: experimentForm.minCandidateScore,
        maxScoreRegression: experimentForm.maxScoreRegression,
        ...(!guide.value ? { maxLatencyRegressionRatio: experimentForm.maxLatencyRegressionRatio } : {}),
        requireNoNewFailures: true,
      },
    })
    if (isUnmounted) return
    experimentReqSeq += 1
    currentExperiment.value = data
    await loadExperiments()
    if (isUnmounted) return
    if (isTerminal(data.experiment.status)) await refreshReceipt()
    else schedulePoll()
    ElMessage.success(`实验 #${data.experiment.id} 已持久化入队`)
  } catch (error) {
    if (!isUnmounted) experimentError.value = errorMessage(error, '创建实验失败')
  } finally {
    creatingExperiment.value = false
  }
}

async function refreshExperiment() {
  if (isUnmounted) return
  const id = currentExperiment.value?.experiment.id
  if (!id) return
  const seq = ++experimentReqSeq
  refreshingExperiment.value = true
  try {
    const { data } = await getEvalOpsExperiment(id)
    if (isUnmounted || seq !== experimentReqSeq || currentExperiment.value?.experiment.id !== id) return
    currentExperiment.value = data
    experimentError.value = ''
    if (isTerminal(data.experiment.status)) {
      stopPolling()
      await Promise.all([loadExperiments(), refreshReceipt()])
    }
  } catch (error) {
    if (!isUnmounted && seq === experimentReqSeq) experimentError.value = errorMessage(error, '读取实验状态失败，请稍后刷新。')
  } finally {
    if (!isUnmounted && seq === experimentReqSeq) {
      refreshingExperiment.value = false
    }
  }
}

async function cancelExperiment() {
  const id = currentExperiment.value?.experiment.id
  if (!id) return
  try {
    await ElMessageBox.confirm('未执行任务将取消；已租约执行的只读任务会安全收尾。是否继续？', '取消实验', {
      type: 'warning',
    })
    if (isUnmounted) return
    const seq = ++experimentReqSeq
    const { data } = await cancelEvalOpsExperiment(id)
    if (isUnmounted || seq !== experimentReqSeq) return
    currentExperiment.value = data
    await loadExperiments()
    if (isTerminal(data.experiment.status)) stopPolling()
  } catch (error) {
    if (isUnmounted) return
    if (error !== 'cancel' && error !== 'close') ElMessage.error(errorMessage(error, '取消实验失败'))
  }
}

function schedulePoll() {
  stopPolling()
  if (isUnmounted || !currentExperiment.value || isTerminal(currentExperiment.value.experiment.status)) return
  const myPollEpoch = pollEpoch
  pollTimer = window.setTimeout(async () => {
    if (isUnmounted || myPollEpoch !== pollEpoch) return
    try {
      await refreshExperiment()
    } finally {
      if (
        !isUnmounted
        && myPollEpoch === pollEpoch
        && currentExperiment.value
        && !isTerminal(currentExperiment.value.experiment.status)
      ) {
        schedulePoll()
      }
    }
  }, 2000)
}

function stopPolling() {
  pollEpoch += 1
  if (pollTimer !== undefined) window.clearTimeout(pollTimer)
  pollTimer = undefined
}

function configLabel(config: AgentConfigVersion) {
  return `v${config.versionNo} · ${config.status} · #${config.id}`
}

function suiteOptionLabel(suite: EvalOpsEvaluatorSuiteVersion) {
  const hasLlmJudge = (suite.config?.evaluators || []).some((item) => item.type === 'LLM_JUDGE')
  return `${suite.name} v${suite.versionNo}${hasLlmJudge ? ' · LLM 裁判' : ''}`
}

function itemScoreSummary(experimentItemId: number) {
  const rows = (currentExperiment.value?.scores || []).filter((s) => s.experimentItemId === experimentItemId)
  if (!rows.length) return '-'
  return rows.map((s) => `${s.evaluatorKey}:${(s.score * 100).toFixed(0)}%${s.reason ? ` (${s.reason})` : ''}`).join('；')
}

function datasetItemName(itemId: number) {
  return currentExperiment.value?.datasetVersion.items.find((item) => item.id === itemId)?.itemKey || `#${itemId}`
}

function variantName(variantId: number) {
  return currentExperiment.value?.variants.find((item) => item.id === variantId)?.variantKey || `#${variantId}`
}

function resultLabel(item: EvalOpsExperimentItem) {
  if (item.status !== 'COMPLETED') return item.status
  return item.assertionPassed ? '通过' : '失败'
}

function resultType(item: EvalOpsExperimentItem) {
  if (item.status === 'PENDING' || item.status === 'RUNNING') return 'info'
  if (item.status === 'CANCELLED') return 'warning'
  return item.assertionPassed ? 'success' : 'danger'
}

function statusType(status?: string) {
  if (status === 'COMPLETED') return 'success'
  if (status === 'PARTIAL' || status === 'FAILED') return 'danger'
  if (status === 'CANCELLED' || status === 'CANCEL_REQUESTED') return 'warning'
  return 'info'
}

function gateType(status?: string) {
  if (status === 'PASSED') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'NOT_EVALUATED') return 'warning'
  return 'info'
}

function gateLabel(status: string) {
  if (status === 'PASSED') return '评分通过'
  if (status === 'FAILED') return '评分未通过'
  if (status === 'NOT_EVALUATED') return '未评分'
  return status === 'PENDING' ? '等待评分' : status
}

function isTerminal(status?: string) {
  return ['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED'].includes(status || '')
}

function shortHash(value?: string | null) {
  if (!value) return '-'
  return `${value.slice(0, 10)}…${value.slice(-8)}`
}

function compactJson(value?: unknown) {
  return JSON.stringify(value || {})
}

function percent(value?: number | null) {
  return `${((value || 0) * 100).toFixed(1)}%`
}

function signedPercent(value?: number | null) {
  const number = value || 0
  return `${number > 0 ? '+' : ''}${(number * 100).toFixed(1)}%`
}

function errorMessage(error: unknown, fallback: string) {
  const response = (error as { response?: { data?: { message?: unknown; detail?: unknown } } })?.response
  const value = response?.data?.message || response?.data?.detail
  return value ? String(value) : error instanceof Error ? error.message : fallback
}

onMounted(async () => {
  loading.value = true
  try {
    await loadTargetAndVersions()
    if (isUnmounted) return
    await Promise.all([loadDatasets(), loadExperiments(), guide.value ? undefined : loadEvaluatorSuites()])
    if (isUnmounted) return
    const requestedExperimentId = Number(route.query.experimentId || receipt.value?.evaluation.experimentId)
    const initialExperiment = experiments.value.find(item => item.id === requestedExperimentId) ??
      (reviewLocked.value ? undefined : experiments.value[0])
    if (initialExperiment) await selectExperiment(initialExperiment.id)
  } catch (error) {
    if (!isUnmounted) {
      loadError.value = errorMessage(error, '评测数据加载失败，请刷新后重试。')
    }
  } finally {
    if (!isUnmounted) {
      loading.value = false
    }
  }
})

onBeforeUnmount(() => {
  isUnmounted = true
  datasetReqSeq += 1
  experimentReqSeq += 1
  stopPolling()
})
</script>

<style scoped lang="scss">
.agent-eval-page { min-width: 0; }
.branch-plan {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  border-block: 1px solid var(--border-divider);
  margin-bottom: 16px;
  color: var(--text-secondary);
  font-size: 13px;
  div { padding: 12px; }
  b { display: block; color: var(--text-primary); margin-bottom: 6px; }
}
[role="alert"] { color: var(--status-danger); text-align: start; overflow-wrap: anywhere; }
.eval-sidebar, .dataset-title strong { min-width: 0; overflow-wrap: anywhere; }

.eval-layout {
  display: grid;
  grid-template-columns: minmax(260px, 310px) minmax(0, 1fr);
  gap: var(--layout-page-gap);
  align-items: start;
}

.eval-sidebar,
.eval-main {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--layout-page-gap);
}

.dataset-item,
.experiment-item {
  display: flex;
  width: 100%;
  margin-bottom: 9px;
  padding: 12px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  flex-direction: column;
  gap: 6px;
}

.dataset-item.is-active,
.experiment-item.is-active {
  border-color: var(--border-focus);
  box-shadow: var(--glass-rim-double), inset 3px 0 0 var(--brand-on-surface);
}

.dataset-item:focus-visible,
.experiment-item:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

.dataset-title,
.status-row,
.evidence-strip {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dataset-title { justify-content: space-between; }
.dataset-item small,
.experiment-item small,
.empty-copy,
.evidence-strip,
.variant-evidence span,
.metric-card small { color: var(--text-secondary); }

.evidence-strip {
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.evidence-strip code,
.variant-evidence code { color: var(--brand-on-surface); }

.experiment-form-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0 18px;
}

.experiment-form-grid :deep(.el-select),
.experiment-form-grid :deep(.el-input-number) { width: 100%; }

.status-row { margin-bottom: 16px; flex-wrap: wrap; }
.worker-hint { margin-top: 14px; }

.variant-evidence-grid,
.metric-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--section-gap);
}

.variant-evidence,
.metric-card {
  display: flex;
  min-width: 0;
  padding: var(--panel-padding);
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  flex-direction: column;
  gap: 8px;
}

.variant-role {
  color: var(--brand-on-surface) !important;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .08em;
}

.metric-card strong { font-size: 26px; }

.check-chip {
  display: inline-block;
  margin: 2px 8px 2px 0;
  color: var(--status-success);
}

.check-chip.failed { color: var(--status-danger); }
.json-inline { white-space: normal; word-break: break-all; }
.json-editor :deep(textarea), code { font-family: var(--font-family-mono); }

@media (max-width: 1100px) {
  .eval-layout { grid-template-columns: minmax(0, 1fr); }
  .is-rehearsal .eval-sidebar { max-height: 220px; overflow: auto; }
  .experiment-form-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 720px) {
  .branch-plan { grid-template-columns: minmax(0, 1fr); div { padding: 5px; } b { display: inline; margin-right: 10px; } }
  .experiment-form-grid,
  .variant-evidence-grid,
  .metric-grid { grid-template-columns: 1fr; }
}
</style>
