<template>
  <AppDialog
    :model-value="modelValue"
    title="HTTP API 详情"
    width="1120px"
    class="capability-inspector http-api-inspector"
    align-center
    append-to-body
    destroy-on-close
    :before-close="handleDetailBeforeClose"
    @update:model-value="requestDialogModelValue"
  >
    <template #header="{ titleId }">
      <div class="inspector-heading">
        <div class="inspector-eyebrow">
          HTTP API 目录 <span>/</span> {{ detail ? `${detail.summary.projectCode} · ${detail.summary.environment}` : '正在读取当前来源与连接状态' }}
        </div>
        <h2 :id="titleId">{{ detail ? `${detail.summary.httpMethod} ${detail.summary.routeTemplate}` : 'HTTP API 详情' }}</h2>
        <div v-if="detail" class="inspector-identifier">
          <code>{{ detail.summary.qualifiedName }}</code>
          <el-tooltip content="复制 HTTP API 标识" placement="top">
            <el-button text :icon="CopyDocument" aria-label="复制 HTTP API 标识" @click="copyText(detail.summary.qualifiedName, 'HTTP API 标识')" />
          </el-tooltip>
        </div>
      </div>
    </template>

    <div v-if="!projectId" class="inspector-state">
      <ProjectScopeState :allow-all="false" title="请先确认 API 所属项目"
        :message="scope?.feedbackMessage.value || '请选择 API 所属项目后继续。'"
        :status="scope?.status.value === 'blocked' ? 'blocked' : 'pending'"
        :can-retry="scope?.recoveryAction.value === 'retry-catalog' || scope?.recoveryAction.value === 'retry-normalization'"
        @retry="scope?.retryScope()" />
    </div>
    <div v-else-if="pageError" class="inspector-state" role="alert">
      <el-icon><Warning /></el-icon>
      <h3>API 详情未能加载</h3>
      <p>{{ pageError }}</p>
      <el-button :icon="Refresh" @click="load">重新加载</el-button>
    </div>
    <div v-else-if="loading && !detail" class="inspector-state" role="status">
      <el-icon class="is-loading"><Loading /></el-icon>
      <p>正在读取 API 契约与连接…</p>
    </div>
    <div v-else-if="detail" class="inspector-workspace">
      <main class="inspector-main">
        <LiquidGlassTabs v-model="tab" class="inspector-tabs">
          <el-tab-pane label="输入与返回" name="contract">
            <section class="inspector-section" aria-labelledby="api-contract-heading">
              <div class="api-section-head">
                <div><p class="api-eyebrow">请求契约</p><h2 id="api-contract-heading">用途与输入</h2></div>
                <span class="api-identity">{{ detail.summary.httpMethod }} <code>{{ detail.summary.routeTemplate }}</code></span>
              </div>
              <p v-if="!detail.contract && detail.acceptedContract" class="api-warning" role="status">以下展示已接纳契约；冲突来源不会覆盖它。</p>
              <p v-else-if="!displayContract" class="api-warning" role="status">当前没有可比较契约；请查看接入信息中的来源与冲突事实，不据此判断参数或响应未声明。</p>
              <el-button v-if="detail.summary.sourceStatus !== 'ACCEPTED'" link type="primary" @click="tab = 'technical'">检查来源与接纳状态</el-button>
              <div class="api-facts">
                <div><span>所属项目</span><strong>{{ detail.summary.projectCode }}</strong></div>
                <div><span>环境</span><strong>{{ detail.summary.environment }}</strong></div>
                <div><span>认证声明</span><strong>{{ authenticationLabel }}</strong></div>
                <div><span>操作性质</span><strong>{{ displayContract?.sideEffect || '未知' }}</strong></div>
              </div>
              <h3>请求参数</h3>
              <el-table v-if="displayContract?.parameters?.length" :data="displayContract.parameters" class="api-contract-table">
                <el-table-column prop="name" label="参数" min-width="160" />
                <el-table-column prop="location" label="位置" width="100" />
                <el-table-column label="类型" width="110">
                  <template #default="{ row }">{{ row.schema?.type || '未知' }}</template>
                </el-table-column>
                <el-table-column label="必填" width="80">
                  <template #default="{ row }">{{ row.required ? '是' : '否' }}</template>
                </el-table-column>
              </el-table>
              <p v-else class="api-muted">{{ displayContract ? '所展示契约未声明请求参数。' : '当前请求参数无法比较。' }}</p>
              <div v-if="displayContract?.requestBody" class="api-response-contract">
                <h3>请求体 · {{ displayContract.requestBody.contentTypes.join('、') }}</h3>
                <p class="api-muted">{{ displayContract.requestBody.required ? '必须提供' : '可选' }}请求体；类型、字段与约束来自来源声明。</p>
                <pre>{{ pretty(displayContract.requestBody.schema) }}</pre>
              </div>
              <h3>响应契约</h3>
              <div v-if="displayContract?.responses?.length" class="api-response-contract">
                <div v-for="(response, index) in displayContract.responses" :key="index">
                  <strong>{{ response.status }}</strong>
                  <span>{{ response.contentTypes.join('、') || '未声明媒体类型' }} · {{ response.schema?.type || '未知结构' }}</span>
                </div>
              </div>
              <p v-else class="api-muted">{{ displayContract ? '所展示契约未声明响应结构。' : '当前响应结构无法比较。' }}</p>
            </section>
          </el-tab-pane>

          <el-tab-pane label="试调用" name="invocation">
            <section class="inspector-section" aria-labelledby="api-call-heading">
              <div class="api-section-head"><div><p class="api-eyebrow">一次受控请求</p><h2 id="api-call-heading">试调用</h2></div></div>
              <p class="api-muted">仅提交已接纳契约声明的参数与请求体；有副作用的操作须逐次确认。平台不会自动重发，HTTP 2xx 不代表业务成功。Studio 两种调试入口仍不执行写 API。内部 POST + WRITE 平铺 JSON 可通过已发布 Workflow 执行；Agent 使用既有写操作确认。</p>
              <p v-if="callBlocker" class="api-warning" role="status">{{ callBlocker }}</p>
              <el-button v-if="callBlocker && (!sourceAccepted || connection?.status !== 'CONFIGURED')" link type="primary" @click="tab = 'technical'">检查接入信息</el-button>
              <el-form novalidate label-position="top" class="api-form" @submit.prevent="invoke">
                <div class="api-parameter-grid">
                  <el-form-item v-for="parameter in trialParameters" :key="`${parameter.location}:${parameter.name}`"
                    :label="`${parameter.name} · ${parameter.location.toLowerCase()}${parameter.required ? ' · 必填' : ''}`"
                    :error="parameterErrors[`${parameter.location}:${parameter.name}`]">
                    <el-select v-if="parameter.schema.type === 'boolean'" v-model="parameterDraft[`${parameter.location}:${parameter.name}`]"
                      clearable placeholder="选择 true / false" :disabled="invoking || !!invocationId" :aria-label="parameter.name">
                      <el-option label="true" value="true" /><el-option label="false" value="false" />
                    </el-select>
                    <el-input v-else v-model="parameterDraft[`${parameter.location}:${parameter.name}`]"
                      :placeholder="parameter.schema.type === 'array' ? '多个值用英文逗号分隔' : parameter.schema.type === 'integer' || parameter.schema.type === 'number' ? '输入数字' : '输入参数值'"
                      :disabled="invoking || !!invocationId" :aria-label="parameter.name" />
                  </el-form-item>
                </div>
                <BusinessMethodInvocationInputEditor v-if="hasBody" :model-value="bodyDraft" title="请求体"
                  @http-body-change="updateBodyDraft"
                  http-json-body :http-body-schema="detail.acceptedContract?.requestBody?.schema" :json-only="bodyJsonOnly"
                  :json-value-validator="validateBodyDraft"
                  :parameters="bodyParameters" :disabled="invoking || !!invocationId"
                  @draft-change="bodyDraftChanged" />
                <p v-if="bodyError" class="api-warning" role="alert">{{ bodyError }}</p>
                <div class="api-form-actions">
                  <el-button v-if="!invocationId" type="primary" native-type="submit" :loading="invoking"
                    :disabled="!!callBlocker || invoking">{{ isWrite ? '确认写入试调用' : '试调用' }}</el-button>
                  <el-button v-if="invocationId" native-type="button" :loading="querying" :disabled="invoking" @click="queryAttempt()">查询原调用</el-button>
                  <el-button v-if="invocationId && canStartNewHttpApiAttempt(outcome) && !invoking"
                    native-type="button" :disabled="querying" @click="newAttempt">发起新调用</el-button>
                </div>
              </el-form>
              <p v-if="callError" class="api-warning" role="alert">{{ callError }}</p>
              <p v-if="invocationId && (!outcome || outcome.status === 'UNKNOWN')" class="api-warning" role="status">本次可能已经执行，无法确认业务系统是否已生效。请查询同一调用 ID，勿重复提交。</p>
              <p v-if="outcome?.status === 'HTTP_FAILED'" class="api-warning" role="status">已收到 HTTP 错误或重定向响应；这不表示业务未执行。平台未自动重发，请核对业务状态。</p>
              <div v-if="invocationId" class="api-result" aria-live="polite">
                <div class="api-section-head"><h3>调用记录</h3>
                  <el-tag :type="outcome?.status === 'SUCCEEDED' ? 'success' : outcome?.status === 'HTTP_FAILED' ? 'danger' : 'warning'">
                    {{ outcome ? outcomeStatus(outcome.status) : '结果待查询' }}
                  </el-tag></div>
                <div class="api-facts">
                  <div><span>调用 ID</span><strong>{{ invocationId }}</strong></div>
                  <div><span>HTTP 状态</span><strong>{{ outcome?.httpStatus ?? '未确认' }}</strong></div>
                  <div><span>实际耗时</span><strong>{{ outcome?.latencyMs == null ? '未确认' : `${outcome.latencyMs} ms` }}</strong></div>
                  <div><span>当前有效性</span><strong>{{ currentEvidence ? '与当前契约及配置一致' : '历史结果，当前状态需重新核对' }}</strong></div>
                </div>
                <pre v-if="outcome?.result != null" class="api-result-body">{{ pretty(outcome.result) }}</pre>
                <p v-if="outcome?.resultTruncated" class="api-muted">响应超过安全展示上限，已截断。</p>
                <p v-if="outcome?.resultExpiresAt && Date.now() > outcome.resultExpiresAt" class="api-muted">安全结果已超过 24 小时读取期限。</p>
                <div v-if="outcome" class="api-result-links">
                  <router-link :to="`/runops/${outcome.traceId}`">查看运行记录</router-link>
                  <span>Run #{{ outcome.runId }} · Trace {{ outcome.traceId }}</span>
                </div>
              </div>
            </section>
          </el-tab-pane>

          <el-tab-pane name="references">
            <template #label>使用位置 <span v-if="references?.references.length" class="tab-count">{{ references.references.length }}</span></template>
            <section class="inspector-section" aria-labelledby="api-usage-heading">
              <div class="api-section-head"><div><p class="api-eyebrow">依赖检查</p><h2 id="api-usage-heading">使用位置</h2></div>
                <LiquidGlassButton size="small" :icon="Refresh" :loading="referencesLoading" @click="loadReferences()">刷新使用位置</LiquidGlassButton>
              </div>
              <p class="api-muted">查看引用这条 API 的 Workflow 草稿、发布版本及开放入口。</p>
              <div v-if="referencesLoading && !references" class="api-usage-state" role="status">正在查询使用位置…</div>
              <div v-else-if="referencesError" class="api-usage-state" role="alert">
                <span>{{ referencesError }}</span><el-button text @click="loadReferences()">重试查询</el-button>
              </div>
              <template v-else-if="references">
                <LiquidGlassNotice v-if="!referencesComplete" title="部分使用位置尚未确认"
                  description="下方仅展示已查到的引用，不能据此判断没有其他使用方。" type="warning" source="backdrop" />
                <ul v-if="references.references.length" class="api-usage-list">
                  <li v-for="(usage, index) in references.references" :key="`${usage.kind}:${usage.id}:${usage.versionId || index}`">
                    <div><strong>{{ usage.name || usage.id }}</strong>
                      <span>{{ referenceKindLabel(usage.kind) }} · {{ referenceStage(usage.stage) }}<template v-if="usage.version"> · {{ usage.version }}</template></span>
                      <small v-if="usage.nodeId">节点 {{ usage.nodeId }}</small>
                      <small v-if="usage.kind === 'MCP' && usage.versionId">固定 Workflow 版本 ID {{ usage.versionId }} · {{ usage.workflowId }}</small>
                    </div>
                    <router-link v-if="usageRoute(usage)" :to="usageRoute(usage)!" class="api-usage-link"
                      :aria-label="`查看 ${usage.name || usage.id}`" @click.prevent="navigate(usageRoute(usage)!)">查看</router-link>
                  </li>
                </ul>
                <p v-else class="api-usage-state" role="status">{{ referencesComplete ? '还没有被引用。可从 Workflow Studio 添加这条 API。' : '暂未查到已确认的引用；稍后刷新。' }}</p>
              </template>
            </section>
          </el-tab-pane>

          <el-tab-pane label="接入信息" name="technical">
            <section class="inspector-section" aria-labelledby="api-source-heading">
              <div class="api-section-head"><div><p class="api-eyebrow">来源与接纳</p><h2 id="api-source-heading">当前契约</h2></div>
                <LiquidGlassButton v-if="canAccept" type="primary" :loading="accepting" @click="acceptCurrent">接纳当前契约</LiquidGlassButton>
              </div>
              <p v-if="detail.summary.sourceReason" class="api-warning" role="status">{{ detail.summary.sourceReason }}</p>
              <p v-else class="api-muted">{{ detail.summary.sourceStatus === 'ACCEPTED' ? '当前活动来源与已接纳契约一致。' : '来源已确认；接纳后才能配置本批受控试调用。' }}</p>
              <p v-if="!canAccept && detail.summary.sourceStatus !== 'ACCEPTED'" class="api-muted">
                {{ detail.summary.sourceStatus === 'CONFLICT' ? '先在来源修正差异并重新扫描；新试调用和新发布暂不可用。' : !detail.summary.sourceConfirmed ? marketSource ? '固定市场来源未确认，不能接纳；请返回 API 市场核对版本/Operation 并显式重新接入。' : '来源未确认，不能接纳；请重新扫描或同步。' : !canWrite ? '当前账号缺少此项目的写入权限。' : '当前契约不可接纳。' }}
              </p>
              <p v-if="equivalentSources" class="api-muted" role="status">{{ sourceComparison.active.length }} 个活动来源等价：项目与环境、HTTP 方法、完整路由和 mapping conditions 相同，规范化请求、响应、认证及副作用契约 hash 一致。只需接纳和配置此 API 一次；不会自动新增调用授权。</p>
              <div class="api-contract-changes" aria-labelledby="api-change-heading">
                <h3 id="api-change-heading">已接纳与候选变化</h3>
                <p v-if="sameExecutionHash" role="status">执行契约没有变化；候选与已接纳 hash 一致，但不等于来源已确认。</p>
                <p v-else-if="detail.summary.acceptedContractHash && detail.summary.candidateContractHash" class="api-warning" role="status">候选执行契约已变化；以下仅比较来源事实，旧版本仍固定原契约。</p>
                <p v-else class="api-muted" role="status">{{ detail.summary.acceptedContractHash ? '当前没有唯一候选契约，不能判断执行契约是否变化。' : '尚无已接纳契约；本次是首次接纳，不是旧契约变更。' }}</p>
                <ul v-if="contractComparison.available && contractComparison.differences.length" class="api-conflict-list">
                  <li v-for="difference in contractComparison.differences" :key="difference.path">
                    <strong>{{ difference.label }}</strong><small>{{ difference.path }}</small>
                    <dl><dt>已接纳</dt><dd>{{ difference.before }}</dd><dt>候选</dt><dd>{{ difference.after }}</dd></dl>
                  </li>
                </ul>
                <p v-else-if="detail.summary.acceptedContractHash && !contractComparison.available" class="api-warning">字段比较不可用；展开下方契约和来源事实核对，不将缺失信息视为没有差异。</p>
                <p v-if="contractComparison.truncated" class="api-warning">字段比较已截断，仅展示前 64 处差异；展开完整契约核对。</p>
                <p class="api-muted">来源集合修订与执行契约 hash 分开记录。展示文案、重扫清单修订或来源成员变化也可能使旧发布的来源固定失效；须重新校验并显式发布，不自动刷新旧固定。</p>
              </div>
              <div v-if="detail.summary.sourceStatus === 'CONFLICT'" class="api-conflicts" aria-labelledby="api-conflict-heading">
                <h3 id="api-conflict-heading">来源契约差异</h3>
                <p class="api-muted">已接纳契约及已有发布引用保持原值；这里仅比较活动来源，不选择新的执行目标。</p>
                <ul v-if="sourceComparison.differences.length" class="api-conflict-list">
                  <li v-for="difference in sourceComparison.differences" :key="difference.path">
                    <strong>{{ difference.label }}</strong>
                    <dl><template v-for="value in difference.values" :key="value.sourceId">
                      <dt>{{ sourceName(value.sourceId) }}</dt><dd>{{ value.text }}</dd>
                    </template></dl>
                  </li>
                </ul>
                <p v-else class="api-warning" role="status">来源契约无法完整比较，请展开各来源契约核对后重新扫描；不会解除冲突保护。</p>
                <p v-if="sourceComparison.truncated" class="api-warning">仅展示前 64 处差异；展开各来源契约可查看完整事实。</p>
              </div>
              <p v-if="acceptError" class="api-warning" role="alert">{{ acceptError }}
                <el-button link type="primary" @click="load">刷新并比较</el-button></p>
              <div class="api-accept-impact" role="status">
                <p>{{ referencesLoading ? '正在查询使用位置；影响尚未确认。' : referencesError || !references ? '使用位置当前不可用，影响未知。' : `已查到 ${references.references.length} 处使用位置${referencesComplete ? '，本次证据完整。' : '，尚未完整确认，可能还有其他使用方。'}` }}
                  <el-button link type="primary" @click="tab = 'references'">查看具体影响</el-button></p>
                <p class="api-muted">接纳只更新目录事实，不会更新旧版本、调用授权或 MCP/A2A 开放发布。请从受影响草稿修正映射、校验并发布新版本，再显式更新开放发布；旧版本不会自动转向新契约。</p>
              </div>
              <div class="api-source-list">
                <article v-for="source in detail.sources" :key="source.id" class="api-source-item">
                  <div><strong>{{ sourceKind(source.sourceKind) }}</strong>
                    <el-tag :type="source.status === 'REMOVED' ? 'info' : source.confirmedInLatestInventory ? 'success' : 'warning'" size="small" effect="light">
                      {{ source.status === 'REMOVED' ? '来源已移除' : source.confirmedInLatestInventory ? '本次已确认' : '本次未确认' }}
                    </el-tag></div>
                  <p>{{ source.sourceLocation || source.sourceKey }}</p>
                  <template v-if="source.sourceKind === 'MANUAL' && source.status !== 'REMOVED'">
                    <small>手工来源不会被 SDK 同步或文档重新导入删除；在「添加 API」里用同样的方法和路径再次保存即可修改。
                      <el-button v-if="canWrite" link type="danger" :loading="removingManual" @click="removeManualSource">删除这个手工来源</el-button></small>
                  </template>
                  <template v-else-if="source.sourceKind === 'API_MARKET_OPERATION'">
                    <small>固定目录选择 · 最近观察：{{ displayTime(source.observedAt) }}；目录变化不会自动改选或验证。</small>
                  </template>
                  <template v-else>
                    <small>最近观察：{{ displayTime(source.observedAt) }} · 清单：{{ source.inventoryComplete ? '完整' : '部分或未知' }}</small>
                    <small>最近清单：{{ displayTime(source.latestInventoryAt) }} · 最近确认：{{ displayTime(source.confirmedAt) }}</small>
                  </template>
                  <p v-if="source.reason" class="api-warning">{{ source.reason }}</p>
                  <details class="api-evidence"><summary>查看此来源的规范化契约</summary>
                    <p>来源 key：{{ source.sourceKey }}</p><p>修订：{{ source.sourceRevision || '尚无记录' }}</p>
                    <p>契约 hash：{{ source.sourceContractHash }}</p><pre>{{ pretty(source.contract) }}</pre>
                  </details>
                </article>
              </div>
              <details class="api-evidence"><summary>比较契约与审计标识</summary>
                <div class="api-contract-compare">
                  <div><h3>当前来源</h3><pre>{{ pretty(detail.contract) }}</pre></div>
                  <div><h3>已接纳</h3><pre>{{ pretty(detail.acceptedContract) }}</pre></div>
                </div>
                <p>候选 hash：{{ detail.summary.candidateContractHash || '无' }}</p>
                <p>已接纳 hash：{{ detail.summary.acceptedContractHash || '无' }}</p>
                <p>来源集合修订：{{ detail.summary.sourceSetRevision }}</p>
                <p>最近接纳：{{ detail.summary.acceptedBy || '尚未接纳' }} · {{ displayTime(detail.summary.acceptedAt) }}</p>
              </details>
            </section>

            <section class="inspector-section api-connection-section" aria-labelledby="api-connection-heading">
              <div class="api-section-head"><div><p class="api-eyebrow">测试环境</p><h2 id="api-connection-heading">配置接入</h2></div></div>
              <p class="api-muted">只保存服务 origin（协议、主机、端口）；完整路径来自已接纳契约，不重复填写 contextPath。</p>
              <div v-if="marketSource" class="api-response-contract" aria-live="polite">
                <h3>当前市场绑定验证 · {{ currentMarketVerified ? '已确认' : '未确认' }}</h3>
                <p class="api-muted">{{ connection?.verification?.reason || '连接配置不是成功验证，请接纳并配置后完成一次真实 Console GET。' }}</p>
                <p class="api-muted">验证绑定 API、已接纳契约、固定目录选择、连接与凭据修订；失败、未知或旧修订不支持新发布。</p>
                <div v-if="connection?.verification?.runId" class="api-result-links">
                  <router-link v-if="connection.verification.traceId" :to="`/runops/${connection.verification.traceId}`">验证 Run/Trace</router-link>
                  <span>Run #{{ connection.verification.runId }} · Trace {{ connection.verification.traceId }}</span>
                </div>
                <el-button link type="primary" @click="backToMarketIntegrations">返回市场接入，创建稳定 API 引用草稿</el-button>
              </div>
              <p v-if="connectionBlockingReason" class="api-warning" role="status">{{ connectionBlockingReason }}</p>
              <p v-if="connectionError" class="api-warning" role="alert">{{ connectionError }}
                <el-button link type="primary" @click="load">刷新连接</el-button></p>
              <div v-if="connection?.revision" class="api-facts">
                <div><span>生效来源</span><strong>
                  <el-tag size="small" effect="light" :type="connectionInherited ? 'info' : 'primary'">{{ connectionInherited ? '继承项目默认连接' : '本 API 覆盖连接' }}</el-tag>
                </strong></div>
                <div><span>当前服务地址</span><strong>{{ connection.origin }}</strong></div>
                <div><span>当前凭据</span><strong>{{ connection.credentialName || '不使用凭据' }}</strong></div>
                <div><span>预览地址</span><strong>{{ connection.previewUrl }}</strong></div>
                <div><span>连接修订</span><strong>{{ connection.revision }}</strong></div>
              </div>

              <div v-if="connection?.projectDefault" class="api-connection-scope" aria-labelledby="api-project-connection-heading">
                <div class="api-connection-scope-head">
                  <h3 id="api-project-connection-heading">项目默认连接（本项目所有 API 共用）</h3>
                  <el-tag size="small" effect="light" :type="projectDefaultTone">{{ projectDefaultStatusLabel }}</el-tag>
                </div>
                <p class="api-muted">{{ detail.summary.projectCode }} · {{ detail.summary.environment }} 内未单独覆盖的 API 自动继承此连接；修改后，继承它的 API 需按新修订重新试调用或发布。</p>
                <p v-if="connection.projectDefault.blockingReason && connection.projectDefault.status === 'BLOCKED'" class="api-warning" role="status">{{ connection.projectDefault.blockingReason }}</p>
                <p v-if="projectDefaultError" class="api-warning" role="alert">{{ projectDefaultError }}
                  <el-button link type="primary" @click="load">刷新连接</el-button></p>
                <el-form novalidate label-position="top" class="api-form" @submit.prevent="saveProjectDefault">
                  <el-form-item label="项目默认服务地址" :error="projectDefaultFieldError">
                    <el-input v-model="defaultOriginDraft" placeholder="https://gateway.example.com" :disabled="!canWrite" aria-label="项目默认服务地址" />
                  </el-form-item>
                  <el-form-item label="项目默认认证方式">
                    <el-select v-model="defaultAuthModeDraft" placeholder="明确选择认证方式" :disabled="!canWrite" aria-label="项目默认认证方式">
                      <el-option v-for="mode in projectDefaultModes" :key="mode" :value="mode" :label="authModeLabel(mode)" />
                    </el-select>
                  </el-form-item>
                  <el-form-item v-if="defaultAuthModeDraft && defaultAuthModeDraft !== 'NONE'" label="项目默认凭据">
                    <div class="api-credential-row">
                      <el-select v-model="defaultCredentialDraft" filterable clearable placeholder="选择项目默认使用的活动凭据"
                        :loading="credentialsLoading" :disabled="!canWrite || credentialsLoading || !!credentialsError" aria-label="项目默认凭据">
                        <el-option v-for="item in eligibleDefaultCredentials" :key="item.credentialRef"
                          :label="`${item.name} / ${item.type}`" :value="item.credentialRef" />
                      </el-select>
                      <el-button v-if="canManageCredential" native-type="button" :disabled="credentialsLoading" @click="openCredentialDialog('default')">新建项目凭据</el-button>
                    </div>
                    <p v-if="credentialsError" class="api-warning" role="alert">{{ credentialsError }} <el-button link @click="loadCredentials()">重读项目凭据</el-button></p>
                  </el-form-item>
                  <div class="api-form-actions"><el-button type="primary" native-type="submit" :loading="savingDefault"
                    :disabled="!canWrite || !connection.projectDefault.configurationAllowed || savingDefault || (defaultAuthModeDraft !== 'NONE' && (credentialsLoading || !!credentialsError || !credentialsLoaded))">保存项目默认连接</el-button>
                    <span v-if="!canWrite">当前账号缺少项目写入权限。</span>
                    <span v-else-if="connection.projectDefault.revision">项目默认修订 {{ connection.projectDefault.revision }}</span>
                  </div>
                </el-form>
              </div>

              <div class="api-connection-scope" aria-labelledby="api-override-connection-heading">
                <div class="api-connection-scope-head">
                  <h3 id="api-override-connection-heading">本 API 覆盖连接（可选）</h3>
                  <el-tag v-if="connection?.projectDefault" size="small" effect="light" :type="overrideActive ? 'primary' : 'info'">{{ overrideActive ? '覆盖生效中' : '未覆盖' }}</el-tag>
                </div>
                <p v-if="connection?.projectDefault" class="api-muted">{{ overrideActive
                  ? '本 API 使用以下覆盖连接，优先于项目默认连接；移除后恢复继承。'
                  : '未覆盖时继承项目默认连接。仅当本 API 需要不同的服务地址或凭据时保存覆盖。' }}</p>
                <p v-if="overrideError" class="api-warning" role="alert">{{ overrideError }}</p>
                <el-form novalidate label-position="top" class="api-form" @submit.prevent="saveConnection">
                  <el-form-item label="服务地址" :error="connectionFieldError">
                    <el-input v-model="originDraft" placeholder="https://orders.example.com:8443" :disabled="!canWrite" />
                  </el-form-item>
                  <el-form-item label="认证方式">
                    <el-select v-model="authModeDraft" placeholder="明确选择认证方式" :disabled="!canWrite" aria-label="API 连接认证方式">
                      <el-option v-for="mode in allowedModes" :key="mode" :value="mode" :label="authModeLabel(mode)" />
                    </el-select>
                  </el-form-item>
                  <el-form-item v-if="authModeDraft && authModeDraft !== 'NONE'" label="项目凭据">
                    <div class="api-credential-row">
                      <el-select v-model="credentialDraft" filterable clearable placeholder="选择当前项目的活动凭据"
                        :loading="credentialsLoading" :disabled="!canWrite || credentialsLoading || !!credentialsError" aria-label="项目凭据">
                        <el-option v-for="item in eligibleCredentials" :key="item.credentialRef"
                          :label="`${item.name} / ${item.type}`" :value="item.credentialRef" />
                      </el-select>
                      <el-button v-if="canManageCredential" native-type="button" :disabled="credentialsLoading" @click="openCredentialDialog('override')">新建项目凭据</el-button>
                    </div>
                    <p v-if="credentialsLoading" class="api-muted" role="status">正在读取项目凭据…</p>
                    <p v-else-if="credentialsError" class="api-warning" role="alert">{{ credentialsError }} <el-button link @click="loadCredentials()">重读项目凭据</el-button></p>
                    <p v-else-if="credentialsLoaded && !eligibleCredentials.length" class="api-muted">没有匹配的活动项目凭据；{{ canManageCredential ? '可在这里新建。' : '请联系有凭据管理权限的同事。' }}</p>
                  </el-form-item>
                  <div class="api-form-actions"><el-button type="primary" native-type="submit" :loading="saving"
                    :disabled="!canWrite || !sourceAccepted || !connectionConfigurationAllowed || saving || (authModeDraft !== 'NONE' && (credentialsLoading || !!credentialsError || !credentialsLoaded))">{{ connection?.projectDefault ? '保存覆盖连接' : '保存连接' }}</el-button>
                    <el-button v-if="overrideActive && connection?.projectDefault" native-type="button" :loading="removingOverride"
                      :disabled="!canWrite || removingOverride || saving" @click="removeOverride">移除覆盖，改用项目默认</el-button>
                    <span v-if="!canWrite">当前账号缺少项目写入权限。</span>
                    <span v-else-if="!sourceAccepted">请先接纳当前来源契约。</span>
                  </div>
                </el-form>
              </div>

              <CredentialCreateDialog v-model="credentialDialog" project-only
                :project-id="detail.summary.projectId" :project-code="detail.summary.projectCode"
                :allowed-types="['API_KEY_HEADER', 'BEARER']" :initial-type="credentialDialogMode === 'BEARER' ? 'BEARER' : 'API_KEY_HEADER'"
                :suggested-header="declaredHeader" @created="credentialCreated" />
            </section>
          </el-tab-pane>
        </LiquidGlassTabs>
      </main>

      <aside class="inspector-aside" aria-label="调用条件与来源">
        <section class="readiness-panel" :class="`is-${readinessTone}`">
          <div class="aside-label">
            <span>调用状态</span>
            <el-button text :icon="Refresh" :loading="loading" aria-label="重新读取 HTTP API 状态" @click="load">刷新当前状态</el-button>
          </div>
          <div class="readiness-title">
            <el-icon><component :is="readinessTone === 'success' ? CircleCheck : Warning" /></el-icon>
            <strong>{{ sourceLabel(detail.summary.sourceStatus) }}</strong>
          </div>
          <div class="aside-tags">
            <el-tag v-if="connection" size="small" :type="connection.status === 'CONFIGURED' ? 'success' : 'warning'" effect="light">
              {{ connection.status === 'CONFIGURED' ? '连接已配置' : connection.status === 'BLOCKED' ? '连接受阻' : '连接未配置' }}
            </el-tag>
            <el-tag v-if="marketSource" size="small" :type="currentMarketVerified ? 'success' : 'warning'" effect="light">
              {{ currentMarketVerified ? '当前市场验证已确认' : '当前市场验证未确认' }}
            </el-tag>
          </div>
          <p>{{ callBlocker || '契约已接纳且连接可用，可发起受控试调用。' }}</p>
          <el-button v-if="!sourceAccepted || connection?.status !== 'CONFIGURED'" text type="primary" :icon="ArrowRight" @click="tab = 'technical'">
            前往接入信息处理
          </el-button>
        </section>

        <section class="aside-section">
          <h3>调用须知</h3>
          <dl class="execution-facts">
            <div><dt>操作性质</dt><dd>{{ displayContract?.sideEffect || '未知' }}</dd></div>
            <div><dt>认证声明</dt><dd>{{ authenticationLabel }}</dd></div>
            <div><dt>所属环境</dt><dd>{{ detail.summary.environment }}</dd></div>
          </dl>
        </section>

        <section class="aside-section source-section">
          <h3>来源项目</h3>
          <strong>{{ detail.summary.projectCode }}</strong>
          <p>{{ detail.summary.sourceKinds?.map(sourceKind).join('、') || '暂无活动来源' }} · {{ detail.summary.activeSourceCount ?? detail.sources.length }} 条来源</p>
          <el-button v-if="detail.summary.projectCode" :icon="FolderOpened" @click="openSourceProject">查看来源项目</el-button>
        </section>
      </aside>
    </div>
  </AppDialog>

  <AppDialog v-model="confirmationOpen" title="确认写入试调用" width="560px" append-to-body @open-auto-focus="focusCancel" @opened="focusCancel">
    <div class="api-confirmation">
      <p>这会实际写入所选环境，不是模拟或只读验证。</p>
      <p>{{ detail?.summary.projectCode }} · {{ detail?.summary.environment }} · {{ detail?.summary.httpMethod }} {{ detail?.summary.routeTemplate }}</p>
      <p>目标：{{ connection?.previewUrl }}（{{ connectionInherited ? '继承项目默认连接' : '本 API 覆盖连接' }}）；项目凭据：{{ connection?.credentialName || '不使用凭据' }}。平台账号仅用于授权与审计，不提供业务用户身份。</p>
      <p>确认绑定当前契约、来源、连接修订及完整输入；平台不会自动重试或跟随重定向。</p>
    </div>
    <template #footer>
      <LiquidGlassButton ref="cancelButton" @click="confirmationOpen = false">取消</LiquidGlassButton>
      <LiquidGlassButton type="warning" :loading="invoking" :disabled="invoking || !confirmationSnapshot" @click="confirmInvocation">确认并写入一次</LiquidGlassButton>
    </template>
  </AppDialog>

  <AppDialog v-model="newAttemptOpen" title="发起新的试调用" width="520px" append-to-body>
    <p>上次请求可能已在业务系统生效。新调用是另一次真实操作，不是恢复查询；请先核对业务状态。</p>
    <template #footer>
      <LiquidGlassButton @click="newAttemptOpen = false">继续查询原调用</LiquidGlassButton>
      <LiquidGlassButton type="warning" @click="beginNewAttempt">使用新 ID 准备新调用</LiquidGlassButton>
    </template>
  </AppDialog>

  <AppDialog v-model="discardOpen" title="放弃未提交的输入？" width="440px" append-to-body :close-on-click-modal="false">
    <p class="discard-copy">当前试调用有未提交的输入。放弃后将清除页面内存中的输入；调用记录只保留 ID 和时间。</p>
    <template #footer>
      <LiquidGlassButton ref="discardCancelButton" @click="cancelDiscard">继续编辑</LiquidGlassButton>
      <LiquidGlassButton type="danger" @click="confirmDiscard">放弃输入并离开</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter, type RouteLocationRaw } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowRight, CircleCheck, CopyDocument, FolderOpened, Loading, Refresh, Warning } from '@element-plus/icons-vue'
import { apiMarketLocation } from '@/views/api-market/apiMarketRoutes'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassTabs } from '@/components/common/liquid-glass'
import ProjectScopeState from '@/components/common/ProjectScopeState.vue'
import CredentialCreateDialog from '@/components/credential/CredentialCreateDialog.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import BusinessMethodInvocationInputEditor from '@/views/capability/components/BusinessMethodInvocationInputEditor.vue'
import { readInvocationReferences, rememberInvocationReference, removeInvocationReferences } from '@/composables/consoleInvocationReferences'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_WRITE,
  PLATFORM_PERMISSION_CAPABILITY_INVOKE,
  PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE,
} from '@/auth/platformAccess'
import { usePageProjectScope } from '@/composables/usePageProjectScope'
import { listWorkflowCredentials } from '@/api/workflowCredential'
import {
  acceptHttpApi,
  getHttpApi,
  getHttpApiConnection,
  getHttpApiInvocation,
  getHttpApiReferences,
  invokeHttpApi,
  removeHttpApiConnectionOverride,
  removeManualHttpApi,
  saveHttpApiConnection,
  saveHttpApiProjectDefaultConnection,
} from '@/api/httpApi'
import type { AssetReferences } from '@/types/assetReferences'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import { referenceKindLabel, referenceStage, usageRoute } from '@/views/capability/referenceUsage'
import {
  buildHttpApiTrialParameters,
  canStartNewHttpApiAttempt,
  httpApiBodyParameters,
  httpApiSideEffectState,
  httpApiTrialFailure,
  validateHttpApiBody,
  isCurrentHttpApiEvidence,
} from '../httpApiTrial'
import { compareHttpApiContracts, compareHttpApiSources } from '../httpApiSourceComparison'
import type { WorkflowCredential } from '@/types/workflowCredential'
import type {
  HttpApiConnection,
  HttpApiDetail,
  HttpApiInvocationOutcome,
  HttpApiJsonValue,
  HttpApiSourceStatus,
} from '@/types/httpApi'

const props = withDefaults(defineProps<{
  modelValue?: boolean
  apiId?: number | null
}>(), {
  modelValue: true,
  apiId: null,
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  updated: []
}>()

const route = useRoute()
const router = useRouter()
const scope = usePageProjectScope()
const resolvedApiId = computed(() => {
  if (typeof props.apiId === 'number' && Number.isInteger(props.apiId) && props.apiId > 0) return props.apiId
  const fromQuery = Number((route.query as Record<string, unknown> | undefined)?.apiDetail)
  if (Number.isInteger(fromQuery) && fromQuery > 0) return fromQuery
  const fromParam = Number((route.params as Record<string, unknown> | undefined)?.id)
  return Number.isInteger(fromParam) && fromParam > 0 ? fromParam : 0
})
const projectId = computed(() => scope?.canLoadData.value ? scope.requestParams.value?.projectId ?? null : null)
const detail = ref<HttpApiDetail | null>(null)
const tab = ref('contract')
const discardOpen = ref(false)
const discardCancelButton = ref<{ $el?: HTMLElement } | null>(null)
const pendingNavigation = ref<RouteLocationRaw | null>(null)
const pendingClose = ref(false)
let leaveResolver: ((allowed: boolean) => void) | null = null
let allowNextLeave = false
const connection = ref<HttpApiConnection | null>(null)
const marketSource = computed(() => detail.value?.summary.sourceKinds?.includes('API_MARKET_OPERATION') === true)
const currentMarketVerified = computed(() => {
  const owner = detail.value?.summary, proof = connection.value?.verification
  return proof?.status === 'VERIFIED' && owner?.sourceConfirmed && owner.sourceStatus === 'ACCEPTED'
    && proof.apiId === owner.id && proof.acceptedContractHash === owner.acceptedContractHash
    && proof.sourceSetRevision === owner.sourceSetRevision && proof.connectionRevision === connection.value?.revision
    && proof.credentialRevision === connection.value?.credentialRevision
})
const references = ref<AssetReferences | null>(null)
const referencesLoading = ref(false)
const referencesError = ref('')
const credentials = ref<WorkflowCredential[]>([])
const credentialsLoading = ref(false)
const credentialsLoaded = ref(false)
const credentialsError = ref('')
const outcome = ref<HttpApiInvocationOutcome | null>(null)
const invocationId = ref('')
const loading = ref(false)
const accepting = ref(false)
const saving = ref(false)
const invoking = ref(false)
const querying = ref(false)
const credentialDialog = ref(false)
const pageError = ref('')
const acceptError = ref('')
const connectionError = ref('')
const connectionFieldError = ref('')
const callError = ref('')
const originDraft = ref('')
const authModeDraft = ref('')
const credentialDraft = ref('')
const savingDefault = ref(false)
const removingOverride = ref(false)
const projectDefaultError = ref('')
const projectDefaultFieldError = ref('')
const overrideError = ref('')
const defaultOriginDraft = ref('')
const defaultAuthModeDraft = ref('')
const defaultCredentialDraft = ref('')
const credentialDialogTarget = ref<'override' | 'default'>('override')
const projectDefaultModes = ['NONE', 'API_KEY_HEADER', 'BEARER']
const parameterDraft = reactive<Record<string, string>>({})
const parameterErrors = reactive<Record<string, string>>({})
const bodyDraft = shallowRef<HttpApiJsonValue | undefined>(undefined)
const bodyDraftValid = ref(false)
const bodyDraftIssue = ref('')
const bodyRevision = ref(0)
const bodyError = ref('')
const confirmationOpen = ref(false)
const newAttemptOpen = ref(false)
const cancelButton = ref<{ $el?: HTMLElement } | null>(null)
const confirmationSnapshot = shallowRef<{ signature: string; parameters: ReturnType<typeof buildHttpApiTrialParameters>; body: HttpApiJsonValue | undefined } | null>(null)
let epoch = 0
let referenceSequence = 0
let credentialSequence = 0

const referencesComplete = computed(() => references.value?.runtimeEvidence === 'COMPLETE'
  && references.value.publicationEvidence === 'COMPLETE')

const ownerCode = computed(() => detail.value?.summary.projectCode || '')
const grants = computed(() => platformSessionUser.value?.permissionGrants || [])
const canWrite = computed(() => !!ownerCode.value && hasPlatformResourcePermission(
  grants.value, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, ownerCode.value))
const canManageCredential = computed(() => !!ownerCode.value && hasPlatformResourcePermission(
  grants.value, PLATFORM_PERMISSION_WORKFLOW_CREDENTIAL_MANAGE, 'PROJECT', null, ownerCode.value))
const hasInvokeGrant = computed(() => !!ownerCode.value && hasPlatformResourcePermission(
  grants.value, PLATFORM_PERMISSION_CAPABILITY_INVOKE, 'PROJECT', null, ownerCode.value))
const sourceAccepted = computed(() => detail.value?.summary.sourceConfirmed === true
  && detail.value.summary.sourceStatus === 'ACCEPTED'
  && !!detail.value.summary.acceptedContractHash
  && detail.value.summary.acceptedContractHash === detail.value.summary.candidateContractHash)
const canAccept = computed(() => !!detail.value && detail.value.summary.sourceConfirmed
  && detail.value.summary.sourceStatus !== 'ACCEPTED' && canWrite.value)
const displayContract = computed(() => detail.value?.contract || detail.value?.acceptedContract || null)
const sourceComparison = computed(() => compareHttpApiSources(detail.value?.sources || []))
const contractComparison = computed(() => compareHttpApiContracts(detail.value?.acceptedContract || null, detail.value?.contract || null))
const sameExecutionHash = computed(() => !!detail.value?.summary.acceptedContractHash
  && detail.value.summary.acceptedContractHash === detail.value.summary.candidateContractHash)
const equivalentSources = computed(() => sourceComparison.value.active.length > 1
  && sourceComparison.value.active.every(source => source.status === 'EQUIVALENT')
  && new Set(sourceComparison.value.active.map(source => source.sourceContractHash)).size === 1)
function sourceName(id: number) {
  const source = detail.value?.sources.find(item => item.id === id)
  return source ? `${sourceKind(source.sourceKind)} · ${source.sourceLocation || source.sourceKey}` : `来源 ${id}`
}
const authenticationLabel = computed(() => {
  const auth = displayContract.value?.authentication
  if (!auth) return '未声明'
  if (auth.state === 'NONE') return '无需认证'
  if (auth.state === 'UNKNOWN') return '来源未声明，需显式选择'
  const schemes = auth.schemes.map((scheme) => {
    if (scheme.toLowerCase().startsWith('api_key:')) return '请求头 API Key'
    if (scheme.toLowerCase().startsWith('http:bearer:')) return 'Bearer 令牌'
    return scheme
  })
  const headers = auth.requiredHeaderNames.join('、')
  return `${schemes.join('、') || '未声明方式'}${headers ? ` · ${headers}` : ''}`
})
const declaredHeader = computed(() => detail.value?.acceptedContract?.authentication?.requiredHeaderNames?.[0] || 'X-API-Key')
const allowedModes = computed(() => {
  const auth = detail.value?.acceptedContract?.authentication
  if (!auth) return []
  if (auth.state === 'NONE') return ['NONE']
  if (auth.state === 'UNKNOWN') return ['NONE', 'API_KEY_HEADER', 'BEARER']
  const scheme = auth.schemes[0]?.toLowerCase() || ''
  if (scheme.startsWith('api_key:')) return ['API_KEY_HEADER']
  if (scheme.startsWith('http:bearer:')) return ['BEARER']
  return []
})
const eligibleCredentials = computed(() => credentials.value.filter((item) => item.scope === 'PROJECT'
  && item.status === 'ACTIVE' && item.projectId === detail.value?.summary.projectId
  && item.projectCode === detail.value?.summary.projectCode && item.type === authModeDraft.value))
const eligibleDefaultCredentials = computed(() => credentials.value.filter((item) => item.scope === 'PROJECT'
  && item.status === 'ACTIVE' && item.projectId === detail.value?.summary.projectId
  && item.projectCode === detail.value?.summary.projectCode && item.type === defaultAuthModeDraft.value))
const connectionInherited = computed(() => connection.value?.connectionSource === 'PROJECT_DEFAULT'
  || connection.value?.inherited === true)
const overrideActive = computed(() => connection.value?.overrideActive
  ?? (connection.value?.revision != null && !connectionInherited.value))
const overrideExpectedRevision = computed(() => connection.value && 'overrideRevision' in connection.value
  ? connection.value.overrideRevision ?? null : connection.value?.revision ?? null)
const credentialDialogMode = computed(() => credentialDialogTarget.value === 'default'
  ? defaultAuthModeDraft.value : authModeDraft.value)
const projectDefaultStatusLabel = computed(() => ({
  CONFIGURED: '已配置',
  BLOCKED: '受阻',
  UNCONFIGURED: '未配置',
} as Record<string, string>)[connection.value?.projectDefault?.status || 'UNCONFIGURED'] || '未配置')
const projectDefaultTone = computed(() => connection.value?.projectDefault?.status === 'CONFIGURED' ? 'success' : 'warning')
const trialParameters = computed(() => detail.value?.acceptedContract?.parameters?.filter(
  (parameter) => parameter.location === 'PATH' || parameter.location === 'QUERY') || [])
const effectState = computed(() => httpApiSideEffectState(detail.value))
const isWrite = computed(() => effectState.value === 'write')
const hasBody = computed(() => !!detail.value?.acceptedContract?.requestBody)
const bodyJsonOnly = computed(() => {
  const schema = detail.value?.acceptedContract?.requestBody?.schema
  return !!schema && ((!!schema.type && schema.type !== 'object') || schema.format === 'password' || schema.writeOnly === true)
})
const bodyParameters = computed(() => httpApiBodyParameters(detail.value))
const connectionConfigurationAllowed = computed(() => !!connection.value
  && (connection.value.configurationAllowed === true || (connection.value.configurationAllowed == null
    && ['CONFIGURED', 'UNCONFIGURED'].includes(connection.value.status))))
const connectionBlockingReason = computed(() => {
  const reason = connection.value?.blockingReason || ''
  if (reason !== '首批仅支持 JSON 对象响应') return reason
  const responses = detail.value?.acceptedContract?.responses || []
  const successObjects = responses.filter((response) => (/^2\d\d$/.test(response.status) || response.status === 'DEFAULT')
    && response.schema?.type === 'object')
  if (successObjects.length && !successObjects.some((response) => response.contentTypes.some((type) => type.toLowerCase().includes('json')))) {
    return '响应对象尚未声明 JSON 媒体类型。请在业务接口声明 produces=application/json 后重新同步并接纳契约。'
  }
  return reason
})
const callBlocker = computed(() => {
  if (detail.value?.summary.sourceStatus === 'CONFLICT') return '来源契约冲突；请先修正来源并重新扫描，当前不能发起新试调用。'
  if (!sourceAccepted.value) return '请先确认来源并接纳当前契约。'
  if (effectState.value === 'blocked') return '当前操作性质尚未确认，不能发起新试调用。'
  if (!connection.value) return '正在读取连接状态。'
  if (connection.value.status !== 'CONFIGURED') return connectionBlockingReason.value || '请先保存可用连接。'
  if (!hasInvokeGrant.value) return '当前账号缺少此项目的试调用权限。'
  return ''
})
const readinessTone = computed(() => {
  if (detail.value?.summary.sourceStatus === 'CONFLICT' || detail.value?.summary.sourceStatus === 'SOURCE_MISSING') return 'danger'
  if (!sourceAccepted.value || connection.value?.status !== 'CONFIGURED' || callBlocker.value) return 'warning'
  return 'success'
})
const currentEvidence = computed(() => isCurrentHttpApiEvidence(detail.value, connection.value,
  outcome.value, sourceAccepted.value))

async function copyText(value: string, label: string) {
  const previousFocus = document.activeElement as HTMLElement | null
  const result = await copyAiCodingText(value)
  if (previousFocus?.isConnected) previousFocus.focus()
  if (result.copied) ElMessage.success(`${label}已复制`)
  else ElMessage.warning('复制未成功，请选择内容后手动复制。')
}
function storageKey() {
  return `reachai.httpApiInvocation.refs.v1.${encodeURIComponent(JSON.stringify([
    platformSessionUser.value?.userId, ownerCode.value, detail.value?.summary.environment, resolvedApiId.value,
  ]))}`
}
function storedId() { return platformSessionUser.value?.userId ? readInvocationReferences(storageKey())[0]?.invocationId || '' : '' }
function saveId(value: string) { if (platformSessionUser.value?.userId) rememberInvocationReference(storageKey(), value) }
function clearId() { removeInvocationReferences(storageKey()) }
function matchesAttempt(data: HttpApiInvocationOutcome, id: string) {
  const owner = detail.value?.summary
  return !!owner && data.targetType === 'HTTP_API' && data.invocationId === id
    && data.qualifiedName === owner.qualifiedName && data.projectId === owner.projectId
    && data.projectCode === owner.projectCode && data.environment === owner.environment
}
function confirmationSignature() {
  return JSON.stringify([epoch, platformSessionId.value, resolvedApiId.value,
    detail.value?.summary, connection.value, parameterDraft, bodyDraft.value, bodyRevision.value, hasInvokeGrant.value])
}
function bodyDraftChanged(state: { valid: boolean; revision: number; error?: string }) {
  bodyDraftValid.value = state.valid; bodyRevision.value = state.revision; bodyDraftIssue.value = state.error || ''
}
function updateBodyDraft(value: unknown) { bodyDraft.value = value as HttpApiJsonValue | undefined }
function validateBodyDraft(value: unknown) { return validateHttpApiBody(detail.value, value) }
async function focusCancel(event?: Event) { event?.preventDefault(); await nextTick(); cancelButton.value?.$el?.focus() }
const invocationDirty = computed(() => !invocationId.value && (Object.values(parameterDraft).some(value => value !== '')
  || bodyDraft.value !== undefined || bodyRevision.value > 0))

function openDiscardDialog() {
  discardOpen.value = true
  nextTick(() => discardCancelButton.value?.$el?.focus())
}
function requestDialogModelValue(value: boolean) {
  if (!value && invocationDirty.value) {
    pendingClose.value = true
    openDiscardDialog()
    return
  }
  emit('update:modelValue', value)
}
function handleDetailBeforeClose(done: () => void) {
  if (invocationDirty.value) {
    pendingClose.value = true
    openDiscardDialog()
    return
  }
  done()
}
function cancelDiscard() {
  discardOpen.value = false
  pendingNavigation.value = null
  pendingClose.value = false
  leaveResolver?.(false)
  leaveResolver = null
}
function navigate(target: RouteLocationRaw) {
  if (invocationDirty.value) {
    pendingNavigation.value = target
    pendingClose.value = false
    openDiscardDialog()
    return
  }
  emit('update:modelValue', false)
  void router.push(target)
}
function confirmDiscard() {
  const target = pendingNavigation.value
  const shouldClose = pendingClose.value
  const resolve = leaveResolver
  leaveResolver = null
  discardOpen.value = false
  pendingNavigation.value = null
  pendingClose.value = false
  Object.keys(parameterDraft).forEach(key => delete parameterDraft[key])
  bodyDraft.value = undefined
  bodyRevision.value = 0
  if (resolve) {
    emit('update:modelValue', false)
    resolve(true)
  } else if (target) {
    emit('update:modelValue', false)
    allowNextLeave = true
    void Promise.resolve(router.push(target)).finally(() => { allowNextLeave = false })
  } else if (shouldClose) {
    emit('update:modelValue', false)
  }
}
onBeforeRouteLeave(() => {
  if (!props.modelValue) return true
  if (allowNextLeave) { allowNextLeave = false; return true }
  if (!invocationDirty.value) return true
  pendingNavigation.value = null
  pendingClose.value = false
  openDiscardDialog()
  return new Promise<boolean>(resolve => { leaveResolver?.(false); leaveResolver = resolve })
})
watch(discardOpen, open => {
  if (!open) {
    leaveResolver?.(false)
    leaveResolver = null
    pendingNavigation.value = null
    pendingClose.value = false
  }
})
function openSourceProject() {
  const code = detail.value?.summary.projectCode
  if (!code) return
  navigate({ name: 'RegistryProjectDetail', params: { projectCode: code } })
}
function backToMarketIntegrations() {
  const resolved = scope?.resolution.value
  if (scope?.canLoadData.value && resolved?.kind === 'project') {
    navigate(apiMarketLocation('integrations', route.query, resolved, route.hash))
  }
}
function pretty(value: unknown) { return value == null ? '尚无可比较契约' : JSON.stringify(value, null, 2) }
function displayTime(value: string | null) {
  if (!value) return '尚无记录'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '时间不可用' : date.toLocaleString('zh-CN')
}
function sourceLabel(value: HttpApiSourceStatus) {
  return ({
    DISCOVERED: '契约待接纳',
    ACCEPTED: '契约已接纳',
    CONTRACT_DRIFT: '契约已变化',
    CONFLICT: '来源冲突',
    SOURCE_MISSING: '来源缺失',
    SOURCE_UNCONFIRMED: '来源待确认',
  } as Record<string, string>)[value] || value
}
function sourceKind(value: string) {
  return ({
    OPENAPI_SCAN: 'OpenAPI 导入',
    MANUAL: '手工添加',
    STARTER_MVC: 'Starter MVC 同步',
    API_MARKET_OPERATION: 'API 市场固定 Operation',
  } as Record<string, string>)[value] || value
}
function authModeLabel(value: string) {
  return ({
    NONE: '不使用凭据',
    API_KEY_HEADER: '请求头 API Key',
    BEARER: 'Bearer 令牌',
  } as Record<string, string>)[value] || value
}
function outcomeStatus(value: string) {
  return ({
    SUCCEEDED: 'HTTP 调用成功',
    HTTP_FAILED: 'HTTP 状态失败',
    UNKNOWN: '执行结果未知',
    NOT_DISPATCHED: '未派发',
    ACCEPTED: '调用已建立',
    DISPATCHING: '正在调用',
  } as Record<string, string>)[value] || value
}

function resetView() {
  discardOpen.value = false; pendingNavigation.value = null; pendingClose.value = false
  bodyRevision.value = 0
  confirmationOpen.value = false; confirmationSnapshot.value = null; newAttemptOpen.value = false
  bodyDraft.value = undefined; bodyDraftValid.value = false; bodyDraftIssue.value = ''; bodyError.value = ''
  invoking.value = false; accepting.value = false; saving.value = false
  ++referenceSequence
  ++credentialSequence
  references.value = null; referencesLoading.value = false; referencesError.value = ''
  credentialsLoading.value = false; credentialsLoaded.value = false; credentialsError.value = ''
  detail.value = null; connection.value = null; credentials.value = []; outcome.value = null; invocationId.value = ''
  querying.value = false
  pageError.value = ''; acceptError.value = ''; connectionError.value = ''; callError.value = ''
  originDraft.value = ''; authModeDraft.value = ''; credentialDraft.value = ''; credentialDialog.value = false
  savingDefault.value = false; removingOverride.value = false
  projectDefaultError.value = ''; projectDefaultFieldError.value = ''; overrideError.value = ''
  defaultOriginDraft.value = ''; defaultAuthModeDraft.value = ''; defaultCredentialDraft.value = ''
  Object.keys(parameterDraft).forEach((key) => delete parameterDraft[key])
  Object.keys(parameterErrors).forEach((key) => delete parameterErrors[key])
}
async function load() {
  const current = ++epoch
  resetView()
  if (!props.modelValue || !projectId.value || !Number.isInteger(resolvedApiId.value) || resolvedApiId.value <= 0) return
  loading.value = true
  try {
    const { data } = await getHttpApi(resolvedApiId.value)
    if (current !== epoch) return
    if (data.summary.projectId !== projectId.value) {
      pageError.value = '此 API 不属于当前项目，请切换项目范围后重试'; return
    }
    detail.value = data
    loadActiveTabData(current)
    try {
      const { data: currentConnection } = await getHttpApiConnection(resolvedApiId.value)
      if (current !== epoch) return
      connection.value = currentConnection
      originDraft.value = connection.value.origin || ''
      authModeDraft.value = connection.value.authMode || (allowedModes.value.length === 1 ? allowedModes.value[0] : '')
      credentialDraft.value = connection.value.credentialRef || ''
      applyProjectDefaultDrafts(connection.value)
    } catch { if (current === epoch) connectionError.value = '连接状态读取失败；请刷新后再保存或调用' }
    if (current !== epoch) return
    const prior = storedId()
    if (prior) { invocationId.value = prior; void queryAttempt(current) }
  } catch {
    if (current === epoch) pageError.value = 'API 详情加载失败；请确认项目权限或稍后重试'
  } finally { if (current === epoch) loading.value = false }
}
async function loadReferences(expectedEpoch = epoch) {
  if (!detail.value || expectedEpoch !== epoch || referencesLoading.value) return
  const current = ++referenceSequence
  referencesLoading.value = true; referencesError.value = ''
  try {
    const { data } = await getHttpApiReferences(resolvedApiId.value)
    if (expectedEpoch !== epoch || current !== referenceSequence) return
    if (!data || !Array.isArray(data.references)) throw new Error('Invalid references')
    references.value = data
  } catch {
    if (expectedEpoch === epoch && current === referenceSequence) {
      referencesError.value = '使用位置查询失败，当前无法判断引用情况。请重试。'
    }
  } finally {
    if (expectedEpoch === epoch && current === referenceSequence) referencesLoading.value = false
  }
}
async function loadCredentials(expectedEpoch = epoch) {
  const owner = detail.value?.summary
  if (!owner || expectedEpoch !== epoch || credentialsLoading.value) return
  const current = ++credentialSequence
  credentialsLoading.value = true; credentialsLoaded.value = false; credentialsError.value = ''; credentials.value = []
  try {
    const { data } = await listWorkflowCredentials({ projectId: owner.projectId, projectCode: owner.projectCode })
    if (expectedEpoch !== epoch || current !== credentialSequence) return
    if (!Array.isArray(data)) throw new Error('Invalid project credentials')
    credentials.value = data; credentialsLoaded.value = true
  } catch {
    if (expectedEpoch === epoch && current === credentialSequence) credentialsError.value = '项目凭据读取失败；请重读后再选择或保存凭据连接。'
  } finally { if (expectedEpoch === epoch && current === credentialSequence) credentialsLoading.value = false }
}
function loadActiveTabData(expectedEpoch = epoch) {
  if (!detail.value || expectedEpoch !== epoch) return
  if ((tab.value === 'references' || tab.value === 'technical') && !references.value && !referencesError.value) void loadReferences(expectedEpoch)
  if (tab.value === 'technical' && !credentialsLoaded.value && !credentialsError.value) void loadCredentials(expectedEpoch)
}
watch(tab, () => loadActiveTabData())
const removingManual = ref(false)
async function removeManualSource() {
  const owner = detail.value?.summary
  if (!owner || !canWrite.value || removingManual.value) return
  try {
    await ElMessageBox.confirm('删除后，如果这个 API 没有其他来源，会变成「来源已缺失」，不能再被调用。确定删除吗？', '删除手工来源',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch { return }
  removingManual.value = true
  try {
    await removeManualHttpApi(owner.projectId, owner.id)
    ElMessage.success('手工来源已删除')
    emit('updated')
    void load()
  } catch { ElMessage.error('删除失败，请刷新后重试') }
  finally { removingManual.value = false }
}
async function acceptCurrent() {
  if (!detail.value || !canAccept.value || accepting.value) return
  const current = epoch
  accepting.value = true; acceptError.value = ''
  try {
    await acceptHttpApi(resolvedApiId.value, detail.value.summary.sourceSetRevision)
    if (current === epoch) { ElMessage.success('当前契约已接纳'); emit('updated'); void load() }
  } catch { if (current === epoch) acceptError.value = '接纳失败：来源可能已变化；刷新并比较后重试' }
  finally { if (current === epoch) accepting.value = false }
}
function applyProjectDefaultDrafts(view: HttpApiConnection) {
  const fallback = view.projectDefault
  defaultOriginDraft.value = fallback?.origin || ''
  defaultAuthModeDraft.value = fallback?.authMode || ''
  defaultCredentialDraft.value = fallback?.credentialRef || ''
}
function openCredentialDialog(target: 'override' | 'default') {
  credentialDialogTarget.value = target; credentialDialog.value = true
}
async function credentialCreated(item: WorkflowCredential) {
  credentials.value = [...credentials.value.filter((entry) => entry.credentialRef !== item.credentialRef), item]
  if (credentialDialogTarget.value === 'default') defaultCredentialDraft.value = item.credentialRef
  else credentialDraft.value = item.credentialRef
}
async function saveProjectDefault() {
  const fallback = connection.value?.projectDefault
  if (!detail.value || !canWrite.value || !connection.value || !fallback?.configurationAllowed || savingDefault.value) return
  projectDefaultError.value = ''; projectDefaultFieldError.value = ''
  if (!/^https?:\/\/[^/?#]+\/?$/i.test(defaultOriginDraft.value.trim())) {
    projectDefaultFieldError.value = '只填写 HTTP(S) 协议、主机和端口，不包含路径或查询'; return
  }
  if (!projectDefaultModes.includes(defaultAuthModeDraft.value)) { projectDefaultError.value = '请选择项目默认认证方式'; return }
  if (defaultAuthModeDraft.value !== 'NONE' && (credentialsLoading.value || credentialsError.value || !credentialsLoaded.value)) {
    projectDefaultError.value = '请先重读项目凭据，再选择并保存项目默认连接。'; return
  }
  if (defaultAuthModeDraft.value !== 'NONE'
    && !eligibleDefaultCredentials.value.some((item) => item.credentialRef === defaultCredentialDraft.value)) {
    projectDefaultError.value = '请选择当前项目且类型匹配的活动凭据'; return
  }
  const current = epoch
  savingDefault.value = true
  try {
    const { data } = await saveHttpApiProjectDefaultConnection(resolvedApiId.value, {
      origin: defaultOriginDraft.value.trim(),
      authMode: defaultAuthModeDraft.value,
      credentialRef: defaultAuthModeDraft.value === 'NONE' ? null : defaultCredentialDraft.value,
      expectedRevision: fallback.revision ?? null,
    })
    if (current !== epoch) return
    connection.value = data
    applyProjectDefaultDrafts(data)
    if (data.inherited || data.connectionSource === 'PROJECT_DEFAULT') {
      originDraft.value = data.origin || ''; authModeDraft.value = data.authMode || authModeDraft.value
      credentialDraft.value = data.credentialRef || ''
    }
    emit('updated')
    ElMessage.success('项目默认连接已保存')
  } catch { if (current === epoch) projectDefaultError.value = '项目默认连接保存失败或修订已变化；草稿已保留，请刷新比较后重试' }
  finally { if (current === epoch) savingDefault.value = false }
}
async function removeOverride() {
  const expected = overrideExpectedRevision.value
  if (!detail.value || !canWrite.value || !overrideActive.value || expected == null || removingOverride.value) return
  const current = epoch
  removingOverride.value = true; overrideError.value = ''
  try {
    const { data } = await removeHttpApiConnectionOverride(resolvedApiId.value, expected)
    if (current !== epoch) return
    connection.value = data
    originDraft.value = data.origin || ''
    authModeDraft.value = data.authMode || (allowedModes.value.length === 1 ? allowedModes.value[0] : '')
    credentialDraft.value = data.credentialRef || ''
    applyProjectDefaultDrafts(data)
    emit('updated')
    ElMessage.success('已移除覆盖，本 API 改用项目默认连接')
  } catch { if (current === epoch) overrideError.value = '移除覆盖失败或修订已变化；请刷新后重试' }
  finally { if (current === epoch) removingOverride.value = false }
}
async function saveConnection() {
  if (!detail.value || !canWrite.value || !sourceAccepted.value || !connection.value || !connectionConfigurationAllowed.value || saving.value) return
  connectionError.value = ''; connectionFieldError.value = ''
  if (!/^https?:\/\/[^/?#]+\/?$/i.test(originDraft.value.trim())) {
    connectionFieldError.value = '只填写 HTTP(S) 协议、主机和端口，不包含路径或查询'; return
  }
  if (!allowedModes.value.includes(authModeDraft.value)) { connectionError.value = '请选择来源支持的认证方式'; return }
  if (authModeDraft.value !== 'NONE' && (credentialsLoading.value || credentialsError.value || !credentialsLoaded.value)) {
    connectionError.value = '请先重读项目凭据，再选择并保存当前连接。'; return
  }
  if (authModeDraft.value !== 'NONE' && !eligibleCredentials.value.some((item) => item.credentialRef === credentialDraft.value)) {
    connectionError.value = '请选择当前项目且类型匹配的活动凭据'; return
  }
  const current = epoch
  saving.value = true
  try {
    const { data } = await saveHttpApiConnection(resolvedApiId.value, {
      origin: originDraft.value.trim(),
      authMode: authModeDraft.value,
      credentialRef: authModeDraft.value === 'NONE' ? null : credentialDraft.value,
      expectedRevision: overrideExpectedRevision.value,
    })
    if (current !== epoch) return
    connection.value = data
    emit('updated')
    ElMessage.success(data.projectDefault ? '本 API 覆盖连接已保存' : '连接已保存')
  } catch { if (current === epoch) connectionError.value = '连接保存失败或修订已变化；草稿已保留，请刷新比较后重试' }
  finally { if (current === epoch) saving.value = false }
}

function buildParameters(): { pathParams: Record<string, unknown>; queryParams: Record<string, unknown> } | null {
  Object.keys(parameterErrors).forEach((key) => delete parameterErrors[key])
  const { pathParams, queryParams, errors } = buildHttpApiTrialParameters(trialParameters.value, parameterDraft)
  Object.assign(parameterErrors, errors)
  if (Object.keys(parameterErrors).length) {
    document.querySelector<HTMLElement>('.api-parameter-grid .is-error input')?.focus()
    return null
  }
  return { pathParams, queryParams }
}
async function invoke() {
  if (!detail.value || !connection.value?.revision || callBlocker.value || invocationId.value || invoking.value) return
  const parameters = buildParameters()
  if (!parameters) return
  if (hasBody.value) {
    bodyError.value = bodyDraftValid.value ? validateHttpApiBody(detail.value, bodyDraft.value) : bodyDraftIssue.value || '请先完成有效的 JSON 请求体。'
    if (bodyError.value) {
      document.querySelector<HTMLElement>('.invocation-input-editor textarea, .invocation-input-editor .is-error input, .invocation-input-editor input')?.focus()
      return
    }
  }
  if (isWrite.value) {
    confirmationSnapshot.value = {
      signature: confirmationSignature(),
      parameters: { ...parameters, errors: {} },
      body: bodyDraft.value === undefined ? undefined : JSON.parse(JSON.stringify(bodyDraft.value)),
    }
    confirmationOpen.value = true
    return
  }
  await dispatch(parameters, bodyDraft.value, false)
}
async function confirmInvocation() {
  const snapshot = confirmationSnapshot.value
  if (!confirmationOpen.value || !snapshot || snapshot.signature !== confirmationSignature() || callBlocker.value || invocationId.value || invoking.value) {
    confirmationOpen.value = false; confirmationSnapshot.value = null; return
  }
  confirmationOpen.value = false; confirmationSnapshot.value = null
  await dispatch(snapshot.parameters, snapshot.body, true)
}
async function dispatch(
  parameters: { pathParams: Record<string, unknown>; queryParams: Record<string, unknown> },
  body: HttpApiJsonValue | undefined,
  confirmedSideEffect: boolean,
) {
  if (!detail.value || !connection.value?.revision || invoking.value || invocationId.value || callBlocker.value) return
  const id = crypto.randomUUID()
  const current = epoch
  invocationId.value = id; outcome.value = null; callError.value = ''
  saveId(id)
  invoking.value = true
  try {
    const { data } = await invokeHttpApi(resolvedApiId.value, {
      invocationId: id,
      expectedContractHash: detail.value.summary.acceptedContractHash || '',
      connectionRevision: connection.value.revision,
      pathParams: parameters.pathParams,
      queryParams: parameters.queryParams,
      body,
      confirmedSideEffect,
      expectedSourceSetRevision: detail.value.summary.sourceSetRevision,
      expectedCredentialRevision: connection.value.credentialRevision,
    })
    if (current !== epoch || invocationId.value !== id) return
    if ('queryable' in data) callError.value = data.message
    else if (matchesAttempt(data, id)) outcome.value = data
    else callError.value = '返回未确认；请只读查询此调用 ID'
  } catch (error) {
    if (current === epoch && invocationId.value === id) callError.value = httpApiTrialFailure(error, 'invoke')
  } finally {
    if (current === epoch) { invoking.value = false; await refreshMarketVerification(current) }
  }
}
async function queryAttempt(expectedEpoch = epoch) {
  if (!detail.value || !invocationId.value || querying.value || invoking.value || !hasInvokeGrant.value) return
  const id = invocationId.value
  querying.value = true; callError.value = ''
  try {
    const { data } = await getHttpApiInvocation(id, detail.value.summary.projectCode)
    if (expectedEpoch === epoch && invocationId.value === id) {
      if (matchesAttempt(data, id)) outcome.value = data
      else callError.value = '调用记录身份无法确认，请核对运行记录'
    }
  } catch (error) {
    if (expectedEpoch === epoch && invocationId.value === id) {
      callError.value = httpApiTrialFailure(error, 'query')
    }
  } finally {
    if (expectedEpoch === epoch) { querying.value = false; await refreshMarketVerification(expectedEpoch) }
  }
}
async function refreshMarketVerification(expectedEpoch: number) {
  if (!marketSource.value || !connection.value) return
  try {
    const { data } = await getHttpApiConnection(resolvedApiId.value)
    if (expectedEpoch !== epoch || !connection.value || data.qualifiedName !== connection.value.qualifiedName) return
    connection.value = { ...connection.value, verification: data.verification }
  } catch {
    if (expectedEpoch === epoch && connection.value) {
      connection.value = {
        ...connection.value,
        verification: {
          status: 'UNKNOWN',
          reason: '当前验证事实读取失败，请刷新；不把未知当作成功',
          apiId: null,
          acceptedContractHash: null,
          sourceSetRevision: null,
          connectionRevision: null,
          credentialRevision: null,
          invocationId: null,
          runId: null,
          traceId: null,
          verifiedAt: null,
        },
      }
    }
  }
}
function newAttempt() {
  if (invoking.value || querying.value || !canStartNewHttpApiAttempt(outcome.value)) return
  newAttemptOpen.value = true
}
function beginNewAttempt() {
  if (invoking.value || querying.value || !newAttemptOpen.value) return
  invocationId.value = ''; outcome.value = null; callError.value = ''; clearId()
  confirmationSnapshot.value = null; confirmationOpen.value = false; newAttemptOpen.value = false
}
watch(confirmationSignature, () => {
  if (confirmationSnapshot.value && confirmationSnapshot.value.signature !== confirmationSignature()) {
    confirmationSnapshot.value = null; confirmationOpen.value = false
  }
}, { flush: 'sync' })
watch(confirmationOpen, open => { if (!open) confirmationSnapshot.value = null }, { flush: 'sync' })
watch(grants, () => {
  if (detail.value && !hasInvokeGrant.value) {
    ++epoch; bodyDraft.value = undefined; bodyDraftValid.value = false; bodyDraftIssue.value = ''; outcome.value = null
    Object.keys(parameterDraft).forEach(key => delete parameterDraft[key])
    confirmationSnapshot.value = null; confirmationOpen.value = false; newAttemptOpen.value = false
    invoking.value = false; querying.value = false
  }
}, { flush: 'sync', deep: true })
watch([() => props.modelValue, resolvedApiId, () => scope?.requestKey.value, platformSessionId, () => platformSessionUser.value?.userId], () => {
  epoch += 1; tab.value = 'contract'; resetView()
  if (props.modelValue) void load()
}, { flush: 'sync' })
onMounted(() => { if (props.modelValue) void load() })
onBeforeUnmount(() => { ++epoch; resetView() })
</script>

<style scoped lang="scss">
:global(.app-dialog.capability-inspector.el-dialog) { height: min(820px, calc(100dvh - 56px)); }
:global(.app-dialog.capability-inspector .el-dialog__header) { padding: 18px 64px 14px 24px; }
:global(.app-dialog.capability-inspector .el-dialog__body) { display: flex; padding: 0; overflow: hidden; max-block-size: none; }
.inspector-heading { padding-right: 28px; }
.inspector-eyebrow { display: flex; gap: 8px; color: var(--text-secondary); font-size: 12px; }
.inspector-eyebrow span { color: var(--text-muted); }
.inspector-heading h2 { margin: 6px 0 4px; color: var(--text-primary); font-size: 20px; line-height: 1.4; overflow-wrap: anywhere; }
.inspector-identifier { display: flex; align-items: center; gap: 8px; }
.inspector-identifier code { min-width: 0; overflow-wrap: anywhere; padding: 0; color: var(--text-secondary); background: transparent; font: 12px/1.5 ui-monospace, Consolas, monospace; }
.inspector-identifier .el-button { height: 26px; flex-shrink: 0; padding: 4px; }
.inspector-workspace { display: grid; grid-template-columns: minmax(0, 1fr) 264px; width: 100%; min-height: 0; }
.inspector-main { min-width: 0; overflow: auto; overscroll-behavior: contain; padding: 16px 24px 24px; scrollbar-gutter: stable; color: var(--text-primary); }
.inspector-tabs :deep(.el-tabs__header) { margin-bottom: 16px; }
.tab-count { margin-left: 6px; font-size: 11px; }
.inspector-section { padding: 8px 0 12px; }
.api-connection-section { margin-top: 16px; padding-top: 20px; border-top: 1px solid var(--border-divider); }
.inspector-section > h3, .api-response-contract > h3 { margin: 18px 0 10px; font-size: 14px; }
.api-section-head { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.api-section-head h2, .api-section-head h3 { margin: 0; font-size: 16px; line-height: 1.5; }
.api-eyebrow { margin: 0 0 4px; color: var(--text-muted); font-size: 11px; letter-spacing: .08em; text-transform: uppercase; }
.api-identity { display: flex; gap: 8px; align-items: center; color: var(--brand-active); font-weight: 700; }
.api-identity code { color: var(--text-primary); overflow-wrap: anywhere; }
.api-muted { color: var(--text-muted); line-height: 1.6; font-size: 13px; }
.api-warning { color: var(--status-warning); line-height: 1.6; font-size: 13px; }
.api-usage-state { min-height: 48px; display: flex; align-items: center; gap: 12px; color: var(--text-muted); font-size: 13px; }
.api-contract-changes, .api-accept-impact { margin: 12px 0; overflow-wrap: anywhere; }
.api-contract-changes small { color: var(--text-muted); }
.api-usage-list { list-style: none; padding: 0; margin: 12px 0 0; display: grid; gap: 8px; }
.api-usage-list li { display: flex; justify-content: space-between; align-items: center; gap: 16px; padding: 10px 12px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); }
.api-usage-list li div { min-width: 0; display: grid; gap: 2px; }
.api-usage-list li strong { overflow-wrap: anywhere; font-size: 13px; }
.api-usage-list li span, .api-usage-list li small { color: var(--text-muted); font-size: 12px; }
.api-usage-link { flex: none; color: var(--brand-active); text-decoration: none; font-size: 13px; }
.api-usage-link:hover, .api-usage-link:focus-visible { text-decoration: underline; }
.api-facts { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin: 16px 0; padding: 14px 16px; border-radius: var(--radius-md); background: var(--surface-glass-inset); box-shadow: var(--shadow-glass-inset); }
.api-facts div { min-width: 0; }
.api-facts span { display: block; color: var(--text-muted); font-size: 12px; }
.api-facts strong { display: block; margin-top: 5px; overflow-wrap: anywhere; font-size: 13px; }
.api-contract-table { width: 100%; --el-table-bg-color: transparent; --el-table-tr-bg-color: transparent; --el-table-header-bg-color: var(--surface-glass-inset); --el-table-row-hover-bg-color: var(--surface-hover); --el-table-border-color: var(--border-divider); background: transparent; border-radius: var(--radius-md); }
.api-response-contract { display: grid; gap: 8px; }
.api-response-contract div { display: flex; gap: 12px; flex-wrap: wrap; padding: 9px 12px; border: 1px solid var(--border-divider); border-radius: var(--radius-sm); font-size: 13px; }
.api-source-list { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 12px; margin-top: 16px; }
.api-source-item { min-width: 0; padding: 12px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); }
.api-source-item div { display: flex; gap: 8px; align-items: center; }
.api-source-item p, .api-source-item small { overflow-wrap: anywhere; }
.api-source-item small { color: var(--text-muted); }
.api-source-item > small { display: block; margin-top: 4px; }
.api-source-item pre, .api-response-contract pre { max-height: 260px; overflow: auto; padding: 12px; border-radius: var(--radius-md); color: var(--code-text); background: var(--code-surface); white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12px; }
.api-conflict-list { list-style: none; padding: 0; display: grid; gap: 12px; }
.api-conflict-list li { padding: 12px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); }
.api-conflict-list strong, .api-conflict-list dt, .api-conflict-list dd { overflow-wrap: anywhere; }
.api-conflict-list dl { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 8px 12px; margin-bottom: 0; }
.api-conflict-list dt { color: var(--text-muted); font-size: 12px; }
.api-conflict-list dd { margin: 0; font-family: var(--font-family-mono, ui-monospace, SFMono-Regular, Consolas, monospace); font-size: 12px; }
.api-evidence { margin-top: 16px; color: var(--text-muted); overflow-wrap: anywhere; font-size: 12px; }
.api-evidence summary { cursor: pointer; color: var(--brand-active); font-weight: 600; }
.api-contract-compare { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.api-contract-compare pre, .api-result-body { max-height: 300px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; padding: 12px; border-radius: var(--radius-md); color: var(--code-text); background: var(--code-surface); font-size: 12px; }
.api-connection-scope { margin-top: 16px; padding: 14px 16px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); }
.api-connection-scope-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.api-connection-scope-head h3 { margin: 0; font-size: 14px; line-height: 1.5; }
.api-connection-scope .api-muted { margin: 6px 0 0; }
.api-form { margin-top: 14px; }
.api-form :deep(.el-select) { width: 100%; }
.api-credential-row { display: flex; gap: 8px; width: 100%; }
.api-credential-row .el-select { flex: 1; min-width: 0; }
.api-form-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; color: var(--text-muted); font-size: 12px; }
.api-parameter-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.api-result { margin-top: 18px; padding-top: 15px; border-top: 1px solid var(--border-divider); }
.api-result-links { display: flex; flex-wrap: wrap; gap: 12px; color: var(--text-muted); font-size: 12px; }
.api-result-links a { color: var(--brand-active); }
.api-confirmation { min-width: 0; overflow-wrap: anywhere; line-height: 1.6; }

.inspector-aside { padding: 20px; border-left: 1px solid var(--border-divider); background: var(--surface-glass-inset); min-height: 0; overflow: auto; overscroll-behavior: contain; }
.aside-label { display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--text-secondary); font-size: 12px; margin-bottom: 10px; }
.aside-label .el-button { height: 24px; padding: 4px; font-size: 12px; }
.readiness-title { display: flex; gap: 8px; align-items: flex-start; font-size: 14px; line-height: 1.6; color: var(--text-primary); }
.readiness-title .el-icon { flex-shrink: 0; margin-top: 3px; color: var(--status-warning); }
.is-success .readiness-title .el-icon { color: var(--status-success); }
.is-danger .readiness-title .el-icon { color: var(--status-danger); }
.aside-tags { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.readiness-panel p, .aside-section p { color: var(--text-secondary); font-size: 12px; line-height: 1.8; margin: 8px 0 0; }
.readiness-panel > .el-button { font-size: 12px; padding: 4px 0; margin-top: 10px; }
.aside-section { margin-top: 18px; padding-top: 18px; border-top: 1px solid var(--border-divider); }
.aside-section h3 { margin: 0 0 12px; font-size: 13px; font-weight: 650; color: var(--text-primary); }
.execution-facts { margin: 12px 0 0; display: grid; gap: 10px; }
.execution-facts > div { display: flex; gap: 12px; justify-content: space-between; font-size: 12px; }
.execution-facts dt { color: var(--text-secondary); flex-shrink: 0; }
.execution-facts dd { margin: 0; color: var(--text-primary); overflow-wrap: anywhere; text-align: right; }
.source-section > strong { display: block; font-size: 13px; color: var(--text-primary); overflow-wrap: anywhere; }
.source-section > .el-button { margin-top: 14px; font-size: 12px; }
.inspector-state { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; width: 100%; min-height: 220px; padding: 24px; color: var(--text-secondary); }
.inspector-state > .el-icon { font-size: 24px; color: var(--text-muted); }
.inspector-state p, .inspector-state h3 { margin: 6px 0; font-size: 14px; }
.discard-copy { margin: 0; color: var(--text-secondary); font-size: 13px; line-height: 1.8; }

@media (max-width: 850px) {
  :global(.app-dialog.capability-inspector .el-dialog__body) { overflow: auto; }
  .inspector-workspace { display: block; flex: none; }
  .inspector-main, .inspector-aside { overflow: visible; }
  .inspector-aside { border-left: 0; border-top: 1px solid var(--border-divider); }
  .api-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .api-contract-compare, .api-parameter-grid { grid-template-columns: 1fr; }
}
@media (max-width: 560px) {
  .api-facts, .api-source-list, .api-conflict-list dl { grid-template-columns: 1fr; }
  .api-credential-row, .api-usage-list li { flex-direction: column; align-items: stretch; }
}
</style>
