<template>
  <AppDialog v-model="reviewOpen" :title="display.title" width="min(700px, 94vw)"
    :show-close="!deciding" :close-on-click-modal="!deciding" :close-on-press-escape="!deciding">
    <p v-if="reviewLoading" role="status">正在读取完整操作内容…</p>
    <p v-if="reviewError" class="error-message" role="alert">{{ reviewError }}</p>
    <template v-if="reviewed && reviewed.arguments">
      <strong>{{ approvalSubject(reviewed) }}</strong>
      <p class="review-note" :class="{ 'risk-note': highRisk }">
        <strong v-if="highRisk">高风险操作</strong>
        请核对以下内容。输入可能包含敏感信息，批准后 AI 可按此内容执行一次。{{ display.note }}
      </p>
      <dl class="review-facts">
        <dt>{{ display.kind }}</dt>
        <dd>{{ targetText }}</dd>
        <template v-if="isRegistryEnrollment">
          <dt>申请编号</dt><dd>#{{ reviewed.id }}</dd>
          <dt>接收令牌的 AI 连接</dt><dd>{{ connectionName(reviewed.connectionId) }}</dd>
          <template v-if="reviewed.arguments.name"><dt>项目名称</dt><dd>{{ reviewed.arguments.name }}</dd></template>
          <template v-if="reviewed.arguments.baseUrl"><dt>业务后端地址</dt><dd>{{ reviewed.arguments.baseUrl }}</dd></template>
          <template v-if="reviewed.arguments.sdkLanguage"><dt>SDK 技术栈</dt><dd>{{ reviewed.arguments.sdkLanguage }}</dd></template>
        </template>
        <template v-if="activityReview">
          <dt>申请连接</dt><dd>{{ connectionName(reviewed.connectionId) }}</dd>
          <dt>统计范围</dt><dd>最近 {{ activityReview.days }} 天</dd>
          <dt>归纳方式</dt><dd>{{ activityReview.model ? '调用模型 ' + activityReview.model : '仅使用规则，不调用模型' }}</dd>
          <dt>现有归纳结果</dt><dd>{{ activityReview.count }} 项</dd>
        </template>
        <template v-else-if="isKnowledgeSettings">
          <dt>管理范围</dt><dd>{{ knowledgeReview?.resource.scope === 'PROJECT' ? '项目' : knowledgeReview?.resource.scope === 'WORKSPACE' ? '工作空间' : knowledgeReview ? '共享' : '无法读取' }}</dd>
          <dt>工作空间</dt><dd>{{ knowledgeReview?.resource.workspaceId ?? '无法读取' }}</dd>
          <dt>项目</dt><dd>{{ knowledgeReview?.resource.projectCode ?? '不限定项目' }}</dd>
        </template>
        <template v-else-if="isBusinessWrite || isAgentPublication || isWorkflowPublication || isPageAssistantSync || isWorkflowRollback || isSkillGovernance"><dt>项目</dt><dd>{{ reviewed.arguments.projectCode ?? '平台级' }}<template v-if="reviewed.arguments.projectId">（{{ reviewed.arguments.projectId }}）</template></dd></template>
        <template v-if="isAgentPublication">
          <dt>可见范围</dt><dd>{{ publicationVisibility }}</dd>
          <dt>角色范围</dt><dd>{{ publicationRoles === null ? '无法读取' : publicationRoles.length ? publicationRoles.join('、') : '未配置' }}</dd>
          <dt>Agent 状态</dt><dd>{{ publicationIdentity?.enabled ? '已启用' : '已停用' }}</dd>
          <dt>待发布配置版本</dt><dd>{{ reviewed.arguments.configVersionId }}</dd>
          <dt>当前线上配置版本</dt><dd>{{ reviewed.arguments.activeConfigVersionId ?? '尚未发布' }}</dd>
          <template v-if="businessReview">
            <dt>真实写入</dt><dd>{{ businessReview.writes.join('、') || '无' }}</dd>
            <dt>只读与页面草稿</dt>
            <dd><details><summary>固定 {{ businessReview.selected.length }} 项</summary>
              <ul class="publication-pins"><li v-for="name in businessReview.selected" :key="name">{{ name }}</li></ul>
            </details></dd>
            <template v-if="businessReview.removed.length"><dt>未纳入本次发布</dt><dd>{{ businessReview.removed.join('、') }}</dd></template>
          </template>
          <dt>本次固定的 Workflow 版本</dt>
          <dd><ul v-if="publicationWorkflowPins.length" class="publication-pins">
            <li v-for="pin in publicationWorkflowPins" :key="pin.workflowId">{{ pin.name }} · 发布版本 <template v-if="pin.previousVersionId && pin.previousVersionId !== pin.versionId">#{{ pin.previousVersionId }} → </template>#{{ pin.versionId }}</li>
          </ul><template v-else>没有启用的 Workflow</template></dd>
        </template>
        <template v-if="isToolAcl">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <template v-if="reviewed.arguments.operation === 'BATCH_GRANT' && aclAfter">
            <dt>授权</dt><dd>{{ aclAfter.roleCode }} {{ aclAfter.permission === 'DENY' ? '禁止' : '允许' }}调用以下 {{ aclBatchTargets.length }} 项（{{ aclAfter.projectCode ?? (aclAfter.projectId ? `项目 ${aclAfter.projectId}` : '平台级') }}）</dd>
            <dt>工具</dt><dd class="chunk-text">{{ aclBatchTargets.map(target => target.kind === 'ALL' ? '全部工具' : target.name).join('、') }}</dd>
            <dt>会被覆盖</dt><dd>{{ aclOverwritten.length ? aclOverwritten.map(rule => aclRuleText(rule)).join('；') : '没有已有规则' }}</dd>
          </template>
          <template v-else>
            <dt v-if="aclBefore">当前规则</dt><dd v-if="aclBefore">{{ aclRuleText(aclBefore) }}</dd>
            <dt v-if="aclAfter">修改后</dt><dd v-if="aclAfter">{{ aclAfter.roleCode ? aclRuleText(aclAfter) : (aclAfter.enabled ? '启用' : '停用') }}</dd>
          </template>
        </template>
        <template v-if="isKnowledgeChunk">
          <dt>知识库范围</dt><dd>{{ chunkResource?.projectCode ?? (chunkResource?.scope === 'WORKSPACE' ? '工作空间' : '共享') }}</dd>
          <template v-if="reviewed.arguments.operation === 'TOGGLE'"><dt>修改后</dt><dd>{{ chunkAfter?.enabled ? '启用' : '停用' }}</dd></template>
          <template v-else>
            <dt v-if="chunkAfter?.title !== chunkBefore?.title">标题</dt><dd v-if="chunkAfter?.title !== chunkBefore?.title">{{ chunkBefore?.title ?? '空' }} → {{ chunkAfter?.title ?? '空' }}</dd>
            <dt>当前内容</dt><dd class="chunk-text">{{ chunkBefore?.content }}</dd>
            <dt>改写为</dt><dd class="chunk-text">{{ chunkAfter?.content }}</dd>
          </template>
        </template>
        <template v-if="isBusinessSystem">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <template v-if="systemAfter && reviewed.arguments.operation !== 'REGISTRY_CREDENTIAL'">
            <template v-for="field in systemChangedFields" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ field.before }} → {{ field.after }}</dd></template>
          </template>
          <template v-if="reviewed.arguments.operation === 'REGISTRY_CREDENTIAL' && systemAfter">
            <dt>AppKey</dt><dd>{{ systemAfter.appKey }}</dd>
            <dt>AppSecret</dt><dd>不在审核单中，指纹 {{ String(systemAfter.appSecretSha256).slice(0, 12) }}…</dd>
            <dt>原有凭据</dt><dd>{{ systemBefore?.registryCredentialConfigured ? '已配置，将被替换' : '未配置' }}</dd>
          </template>
        </template>
        <template v-if="isModelInstance">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <dt>项目</dt><dd>{{ (modelBefore ?? modelAfter)?.projectCode ?? '全局' }}</dd>
          <template v-if="modelAfter">
            <template v-for="field in modelChangedFields" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ field.before }} → {{ field.after }}</dd></template>
            <template v-for="entry in modelConnectionEntries" :key="entry.key"><dt>连接 {{ entry.key }}</dt><dd>{{ entry.text }}</dd></template>
          </template>
          <template v-else><dt>归档实例</dt><dd>{{ modelBefore?.name }}（{{ modelBefore?.modelName }}），绑定它的 Agent 将无法再调用</dd></template>
        </template>
        <template v-if="isAgentWorkflowPublish">
          <template v-if="reviewed.arguments.operation === 'KNOWLEDGE_QA'">
            <dt>知识库</dt><dd>{{ reviewed.arguments.knowledgeBaseName ?? reviewed.arguments.knowledgeBaseCode }}（{{ reviewed.arguments.knowledgeBaseCode }}）</dd>
          </template>
          <template v-else>
            <dt>Workflow</dt>
            <dd><div v-for="tool in agentWorkflowStale" :key="String(tool.workflowId)">{{ tool.workflowName ?? tool.workflowId }}：{{ tool.pinnedWorkflowVersion ?? `#${tool.pinnedWorkflowVersionId}` }} → {{ tool.latestWorkflowVersion ?? `#${tool.latestWorkflowVersionId}` }}</div></dd>
          </template>
        </template>
        <template v-if="isPageDelivery">
          <dt>Workflow</dt><dd>{{ pageDeliveryPlan?.workflowId }} · {{ pageDeliveryRequest?.version }} · 页面 {{ pageDeliveryRequest?.pageKey }}</dd>
          <dt>挂到 Agent</dt><dd>{{ pageDeliveryRequest?.agentId ?? '不挂' }}{{ pageDeliveryRequest?.replaceWorkflowId ? `，替换 ${pageDeliveryRequest.replaceWorkflowId}` : '' }}</dd>
        </template>
        <template v-if="isMemoryErasure">
          <dt>原因</dt><dd>{{ reviewed.arguments.reasonCode }} · {{ reviewed.arguments.referenceId }}</dd>
          <dt>请求键</dt><dd>{{ reviewed.arguments.clientRequestId }}</dd>
        </template>
        <template v-if="isCredentialChange">
          <dt>当前</dt><dd>{{ credentialBefore?.type }} · {{ credentialBefore?.scope }}{{ credentialBefore?.projectCode ? ` · ${credentialBefore.projectCode}` : '' }} · {{ credentialBefore?.status }}</dd>
          <template v-if="reviewed.arguments.operation === 'UPDATE'">
            <dt>修改后</dt><dd>{{ credentialAfter?.name }} · {{ credentialAfter?.type }} · {{ credentialAfter?.scope }}{{ credentialAfter?.projectCode ? ` · ${credentialAfter.projectCode}` : '' }}</dd>
            <dt>密钥</dt><dd>{{ reviewed.arguments.secretChanged ? '更换为新密钥（只保存指纹）' : '不变' }}</dd>
          </template>
        </template>
        <template v-if="isEmbedChange">
          <template v-if="reviewed.arguments.operation === 'DELETE_PAGE'">
            <dt>页面</dt><dd>{{ embedBefore?.pageKey }} · {{ embedBefore?.origin }}{{ embedBefore?.routePattern }}</dd>
            <dt>一并删除</dt><dd>{{ embedActions.length ? embedActions.map((action) => action.title || action.actionKey).join('、') : '没有页面动作' }}，以及这个页面的会话和对话记录</dd>
          </template>
          <template v-else>
            <dt>来源域名</dt><dd>{{ listText(embedBefore?.allowedOrigins) }} → {{ listText(embedAfter?.allowedOrigins) }}</dd>
            <dt>允许的 Agent</dt><dd>{{ listText(embedBefore?.allowedAgentIds) }} → {{ listText(embedAfter?.allowedAgentIds) }}</dd>
            <dt>令牌时长</dt><dd>{{ embedBefore?.tokenTtlSeconds }} 秒 → {{ embedAfter?.tokenTtlSeconds }} 秒</dd>
            <dt>状态</dt><dd>{{ embedBefore?.status }} → {{ embedAfter?.status }}</dd>
          </template>
        </template>
        <template v-if="isCapabilityReview">
          <dt>操作</dt><dd>{{ display.operation }}<template v-if="reviewed.arguments.note">（{{ reviewed.arguments.note }}）</template></dd>
          <dt>变更</dt><dd>{{ capabilityChangeLabel }}，当前{{ capabilityChange?.reviewStatus }}</dd>
          <dt>字段差异</dt><dd><pre class="setup-code review-input">{{ prettyJson(capabilityChange?.fieldDiffJson) }}</pre></dd>
          <dt>引用影响面</dt><dd><pre class="setup-code review-input">{{ prettyJson(capabilityChange?.impactJson) }}</pre></dd>
        </template>
        <template v-if="isKnowledgeDelete">
          <template v-if="reviewed.arguments.operation === 'DELETE_BASE'">
            <dt>一并删除</dt><dd>{{ deleteFiles.length ? `${deleteFiles.length} 个文件：${deleteFiles.map((file) => file.fileName).join('、')}` : '没有文件' }}</dd>
          </template>
          <template v-else>
            <dt>删除文件</dt><dd>{{ deleteFile?.fileName }}（{{ reviewed.arguments.fileId }}）</dd>
          </template>
        </template>
        <template v-if="isIdentityMapping">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <dt>当前</dt><dd>{{ identityCurrentText }}</dd>
          <dt>修改后</dt><dd>{{ identityText(identityAfter) }}</dd>
        </template>
        <template v-if="isHttpConnection">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <dt>当前</dt><dd>{{ connectionText(httpConnectionCurrent) }}</dd>
          <dt>{{ reviewed.arguments.operation === 'REMOVE_OVERRIDE' ? '改为项目默认' : '修改后' }}</dt>
          <dd>{{ connectionText(reviewed.arguments.operation === 'REMOVE_OVERRIDE' ? httpConnectionBefore?.projectDefault : httpConnectionAfter) }}</dd>
        </template>
        <template v-if="isAgentLifecycle">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <dt>项目</dt><dd>{{ lifecycleAgent?.projectCode ?? '平台级' }}</dd>
          <dt>线上配置版本</dt><dd>{{ lifecycleAgent?.activeConfigVersionId ?? '尚未发布' }}</dd>
        </template>
        <template v-if="isBusinessIndex">
          <dt>项目与租户</dt><dd>{{ indexBefore?.projectCode || '未绑定' }} · {{ indexBefore?.tenantId || '未配置' }}</dd>
          <template v-if="indexAfter">
            <template v-for="field in indexChangedFields" :key="field.key"><dt>{{ field.label }}</dt><dd class="chunk-text">{{ field.before }} → {{ field.after }}</dd></template>
          </template>
          <template v-else><dt>删除</dt><dd>业务数据索引 {{ indexBefore?.indexName }} 及其全部记录</dd></template>
        </template>
        <template v-if="isAccountChange">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <template v-for="field in platformAccountFields" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ field.before }} → {{ field.after }}</dd></template>
          <template v-if="reviewed.arguments.operation === 'REPLACE_GRANTS'">
            <dt>当前授权</dt><dd>{{ grantText(accountChangeBefore?.grants) }}</dd>
            <dt>替换为</dt><dd>{{ grantText(accountChangeAfter?.grants) }}</dd>
          </template>
          <template v-if="reviewed.arguments.operation === 'REVOKE_SESSIONS'"><dt>效果</dt><dd>该账号的登录会话和 AI 连接全部失效，需要重新登录</dd></template>
        </template>
        <template v-if="isRunReplay">
          <dt>项目</dt><dd>{{ replaySource?.projectCode ?? '平台级' }}</dd>
          <dt>重放输入</dt><dd class="chunk-text">{{ replayCommand?.messageOverride }}</dd>
        </template>
        <template v-if="isAutomation">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <dt>项目</dt><dd>{{ (automationAfter?.projectCode ?? automationBefore?.projectCode) ?? '平台级' }}</dd>
          <template v-if="automationBefore">
            <dt>当前授权人</dt><dd>{{ automationBefore.authorizedBy || '待核对' }}</dd>
            <dt>当前修订</dt><dd>{{ automationBefore.revision }}</dd>
            <template v-if="automationBefore.draftVersionId">
              <dt>已有草稿</dt><dd>{{ automationBefore.draftName }} · #{{ automationBefore.draftVersionId }}</dd>
            </template>
          </template>
          <template v-if="automationAfter">
            <dt>计划名称</dt><dd>{{ automationAfter.name }}</dd>
            <dt>运行目标</dt><dd>{{ modelShow(automationAfter.target) }}</dd>
            <dt>计划</dt><dd>{{ modelShow(automationAfter.schedule) }}</dd>
            <dt>生效方式</dt><dd>{{ automationAfter.activate ? '授权并启用' : '仅保存草稿，保留当前调度' }}</dd>
            <dt>账号要求</dt><dd>{{ automationRequiresEmployee === true ? '委托原员工，员工账号不可用时停止' : automationRequiresEmployee === false ? '仅使用服务账号' : '执行身份未指定' }}</dd>
          </template>
        </template>
        <template v-if="isMcpPublication">
          <dt>操作</dt><dd>{{ display.operation }}<template v-if="reviewed.arguments.operation === 'ROLLBACK'">到修订 #{{ reviewed.arguments.targetId }}</template></dd>
          <dt>条目</dt><dd>{{ mcpItems.length }} 个（启用 {{ mcpItems.filter(item => item.enabled).length }} 个）</dd>
          <template v-if="mcpPrecheck"><dt>发布检查</dt><dd>{{ mcpPrecheck.toolCount }} 个工具，其中不可逆 {{ mcpPrecheck.irreversibleToolCount ?? 0 }} 个<template v-if="mcpAfter?.irreversibleAcknowledged">（已确认不可逆工具）</template></dd></template>
          <template v-if="mcpClient"><dt>客户端</dt><dd>{{ mcpClient.name }}（{{ mcpClient.apiKeyPrefix ?? '' }}…，{{ mcpClient.state }}）</dd></template>
          <template v-if="mcpAfter && reviewed.arguments.operation !== 'PUBLISH'">
            <template v-for="(value, key) in mcpAfter" :key="key"><dt>{{ key }}</dt><dd>{{ modelShow(mcpCurrent?.[key]) }} → {{ modelShow(value) }}</dd></template>
          </template>
        </template>
        <template v-if="isProviderAccount">
          <dt>操作</dt><dd>{{ display.operation }}</dd>
          <template v-if="reviewed.arguments.operation === 'CREATE_INSTANCES'">
            <dt>接入模型</dt><dd><ul class="publication-pins"><li v-for="item in accountModels" :key="item.modelName + item.modelType">{{ item.name || item.modelName }}（{{ item.modelType }}）</li></ul></dd>
          </template>
          <template v-else-if="accountAfter">
            <template v-for="field in accountChangedFields" :key="field.key"><dt>{{ field.label }}</dt><dd>{{ field.before }} → {{ field.after }}</dd></template>
            <template v-for="entry in accountConnectionEntries" :key="entry.key"><dt>连接 {{ entry.key }}</dt><dd>{{ entry.text }}</dd></template>
          </template>
        </template>
        <template v-if="isSkillGovernance">
          <dt>操作</dt><dd>{{ display.operation }}<template v-if="reviewed.arguments.operation === 'REVIEW'">：{{ reviewed.arguments.decision === 'APPROVE' ? '通过' : '驳回' }}</template></dd>
          <dt>版本</dt><dd>{{ reviewed.arguments.version }}（当前状态 {{ reviewed.arguments.status }}）</dd>
          <dt>当前默认版本</dt><dd>{{ reviewed.arguments.defaultVersion ?? '无' }}<template v-if="reviewed.arguments.isDefault">（就是此版本）</template></dd>
          <dt>包含脚本</dt><dd>{{ reviewed.arguments.hasScripts ? '是' : '否' }}</dd>
          <dt v-if="reviewed.arguments.comment">评审意见</dt><dd v-if="reviewed.arguments.comment">{{ reviewed.arguments.comment }}</dd>
        </template>
        <template v-if="isKnowledgeImport">
          <dt>导入任务</dt><dd>{{ reviewed.arguments.jobId }}</dd>
          <dt v-if="reviewed.arguments.replaceFileId">替换的原文件</dt><dd v-if="reviewed.arguments.replaceFileId">{{ reviewed.arguments.replaceFileId }}</dd>
          <template v-if="isKnowledgeImportCommit">
            <dt>切片数量</dt><dd>{{ importPreview?.totalChunks }}</dd>
            <dt>切分方式</dt><dd>{{ importPreview?.chunkStrategy }}，长度 {{ importPreview?.chunkSize }}，重叠 {{ importPreview?.chunkOverlap }}</dd>
          </template>
        </template>
        <template v-if="isWorkflowRollback">
          <dt>恢复为线上的版本</dt><dd>{{ reviewed.arguments.targetVersion }}（编号 {{ reviewed.arguments.versionId }}）</dd>
          <dt>该版本发布者</dt><dd>{{ reviewed.arguments.targetPublishedBy || '未知' }}</dd>
          <dt>当前线上版本编号</dt><dd>{{ reviewed.arguments.activeVersionId ?? '无' }}</dd>
        </template>
        <template v-if="isPageAssistantSync">
          <dt>页面助手线上版本编号</dt><dd>{{ reviewed.arguments.workflowActiveVersionId }}</dd>
          <dt>页面副驾驶</dt><dd>{{ reviewed.arguments.targetExists ? `${reviewed.arguments.agentKeySlug ?? ''}（${reviewed.arguments.agentId}）` : '尚未创建，本次将新建' }}</dd>
          <dt>当前线上配置</dt><dd>{{ reviewed.arguments.activeConfigVersionNo ? `v${reviewed.arguments.activeConfigVersionNo}` : '尚未发布' }}</dd>
          <dt>是否已接入</dt><dd>{{ reviewed.arguments.attached ? `已接入（版本编号 ${reviewed.arguments.attachedWorkflowVersionId ?? '未知'}），本次更新到线上版本` : '尚未接入，本次新增' }}</dd>
          <dt v-if="reviewed.arguments.replaceWorkflowId">替换的旧页面助手</dt><dd v-if="reviewed.arguments.replaceWorkflowId">{{ reviewed.arguments.replaceWorkflowId }}</dd>
          <dt v-if="reviewed.arguments.modelInstanceId">指定模型</dt><dd v-if="reviewed.arguments.modelInstanceId">{{ reviewed.arguments.modelInstanceId }}</dd>
        </template>
        <template v-if="isWorkflowPublication">
          <dt>待发布版本</dt><dd>{{ reviewed.arguments.version }}</dd>
          <dt>当前线上版本编号</dt><dd>{{ reviewed.arguments.activeVersionId ?? '尚未发布' }}</dd>
          <dt>发布说明</dt><dd>{{ reviewed.arguments.note || '未填写' }}</dd>
        </template>
        <dt v-if="reviewed.arguments.environment">环境</dt><dd v-if="reviewed.arguments.environment">{{ reviewed.arguments.environment }}</dd>
        <template v-if="isBusinessWrite"><dt>声明的副作用</dt><dd>{{ reviewed.arguments.declaredSideEffect ?? reviewed.arguments.sideEffect }}</dd></template>
        <template v-if="reviewed.arguments.targetDescription">
          <dt>调用目标</dt><dd>{{ reviewed.arguments.targetDescription }}</dd>
        </template>
        <dt>调用编号</dt><dd>{{ reviewed.invocationId }}</dd>
        <dt>有效期至</dt><dd>{{ formatTime(reviewed.expiresAt) }}</dd>
      </dl>
      <template v-if="isKnowledgeSettings && knowledgeReview">
        <p v-if="knowledgeReview.expandsAccess" class="error-message" role="alert">可见范围将扩大，其他项目或工作区的调用方也可能检索到此知识库内容。</p>
        <h3 class="review-input-title">本次修改</h3>
        <dl class="review-facts" data-testid="knowledge-settings-changes">
          <template v-for="change in knowledgeReview.changes" :key="change.field"><dt>{{ change.label }}</dt><dd>{{ change.before }} → {{ change.after }}</dd></template>
        </dl>
      </template>
      <details :key="reviewed.requestDigest" class="review-details"
        :open="isBusinessWrite">
        <summary>{{ display.input }}</summary>
        <pre tabindex="0" class="setup-code review-input" data-testid="approval-input">{{ JSON.stringify(reviewInput, null, 2) }}</pre>
      </details>
      <label v-if="reviewReady && highRisk" class="risk-confirm">
        <input v-model="riskConfirmed" type="checkbox" :disabled="deciding">
        <span>已核对「{{ approvalSubject(reviewed) }}」的对象和影响，确认接受不可逆后果。</span>
      </label>
      <p v-if="!reviewReady" class="error-message" role="alert">审核内容不完整，请刷新后重新核对。</p>
    </template>
    <template #footer>
      <LiquidGlassButton :disabled="deciding" @click="reviewOpen = false">关闭</LiquidGlassButton>
      <template v-if="reviewed?.status === 'PENDING'">
        <LiquidGlassButton :disabled="deciding" @click="decideApproval(false)">拒绝</LiquidGlassButton>
        <el-button v-if="reviewReady && highRisk" type="danger" :loading="deciding"
          :disabled="!riskConfirmed || deciding" @click="decideApproval(true)">批准高风险操作</el-button>
        <LiquidGlassButton v-else-if="reviewReady" type="primary" :loading="deciding" @click="decideApproval(true)">批准一次执行</LiquidGlassButton>
      </template>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { listPlatformAiConnections, type PlatformAiConnection } from '@/api/platformAiConnections'
import { decidePlatformAiApproval, reviewPlatformAiApproval, type PlatformAiApproval } from '@/api/platformAiApprovals'
import { platformSessionUser } from '@/auth/platformSession'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { approvalDisplay, approvalSubject, requiresRiskConfirmation } from './platformApprovalDisplay'
import { usePlatformApprovalReview, validIdentityChange } from './usePlatformApprovalReview'

const props = defineProps<{ id: string }>()
const emit = defineEmits<{ changed: []; close: [] }>()
const connections = ref<PlatformAiConnection[]>([])
const reviewOpen = ref(false)
const reviewLoading = ref(false)
const reviewError = ref('')
const reviewed = ref<PlatformAiApproval | null>(null)
const deciding = ref(false)
const ownerId = computed(() => platformSessionUser.value?.userId ?? null)

const {
  reviewReady, reviewInput, isAgentPublication, isKnowledgeSettings, isWorkflowPublication,
  businessReview, activityReview, knowledgeReview, workflowDefinition, publicationIdentity, publicationVisibility, publicationRoles,
} = usePlatformApprovalReview(reviewed)
const display = computed(() => approvalDisplay(reviewed.value))
const isBusinessWrite = computed(() => reviewed.value?.action === 'HTTP_API_WRITE' || reviewed.value?.action === 'BUSINESS_METHOD_WRITE')
const highRisk = computed(() => !!reviewed.value && requiresRiskConfirmation(reviewed.value))
const riskConfirmed = ref(false)
watch(reviewed, () => { riskConfirmed.value = false }, { flush: 'sync' })
const isPageAssistantSync = computed(() => reviewed.value?.action === 'PAGE_ASSISTANT_SYNC')
const isWorkflowRollback = computed(() => reviewed.value?.action === 'WORKFLOW_ROLLBACK')
const isKnowledgeImportCommit = computed(() => reviewed.value?.action === 'KNOWLEDGE_IMPORT_COMMIT')
const isKnowledgeImportCancel = computed(() => reviewed.value?.action === 'KNOWLEDGE_IMPORT_CANCEL')
const isToolAcl = computed(() => reviewed.value?.action === 'TOOL_ACL_CHANGE')
const aclBefore = computed(() => isToolAcl.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const aclAfter = computed(() => isToolAcl.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const aclBatchTargets = computed(() => (Array.isArray(aclAfter.value?.targets) ? aclAfter.value?.targets : []) as Array<Record<string, string>>)
const aclOverwritten = computed(() => (isToolAcl.value && Array.isArray(reviewed.value?.arguments?.overwritten) ? reviewed.value?.arguments?.overwritten : []) as Array<Record<string, unknown>>)
function aclRuleText(rule: Record<string, unknown>) {
  return `${rule.roleCode} ${rule.permission === 'DENY' ? '禁止' : '允许'}调用 ${rule.targetKind === 'ALL' ? '全部工具' : rule.targetName}`
    + `（${rule.projectCode ?? (rule.projectId ? `项目 ${rule.projectId}` : '平台级')}${rule.enabled === false ? '，已停用' : ''}）`
}
const isKnowledgeChunk = computed(() => reviewed.value?.action === 'KNOWLEDGE_CHUNK_CHANGE')
const chunkBefore = computed(() => isKnowledgeChunk.value ? reviewed.value?.arguments?.before as Record<string, unknown> | undefined : undefined)
const chunkAfter = computed(() => isKnowledgeChunk.value ? reviewed.value?.arguments?.after as Record<string, unknown> | undefined : undefined)
const chunkResource = computed(() => isKnowledgeChunk.value ? reviewed.value?.arguments?.resource as Record<string, unknown> | undefined : undefined)
const isRegistryEnrollment = computed(() => reviewed.value?.action === 'REGISTRY_ENROLLMENT')
const isBusinessSystem = computed(() => reviewed.value?.action === 'BUSINESS_SYSTEM_CHANGE')
const systemBefore = computed(() => isBusinessSystem.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const systemAfter = computed(() => isBusinessSystem.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const systemFieldLabels: Record<string, string> = { name: '名称', projectCode: '项目编码', projectKind: '类型', environment: '环境', owner: '负责人', visibility: '可见范围', baseUrl: '业务系统后端地址', contextPath: '上下文路径' }
const systemChangedFields = computed(() => Object.entries(systemFieldLabels)
  .filter(([key]) => (systemBefore.value?.[key] ?? null) !== (systemAfter.value?.[key] ?? null))
  .map(([key, label]) => ({ key, label, before: String(systemBefore.value?.[key] ?? '空'), after: String(systemAfter.value?.[key] ?? '空') })))
const isModelInstance = computed(() => reviewed.value?.action === 'MODEL_INSTANCE_CHANGE')
const modelBefore = computed(() => isModelInstance.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const modelAfter = computed(() => isModelInstance.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const modelFieldLabels: Record<string, string> = { name: '名称', provider: '提供商', modelType: '类型', modelName: '模型名', protocol: '协议', defaultOptions: '默认参数', paramsSchema: '参数定义', remark: '备注' }
const modelShow = (value: unknown) => value == null ? '空' : typeof value === 'object' ? JSON.stringify(value) : String(value)
const modelChangedFields = computed(() => Object.entries(modelFieldLabels)
  .filter(([key]) => modelShow(modelBefore.value?.[key]) !== modelShow(modelAfter.value?.[key]))
  .map(([key, label]) => ({ key, label, before: modelShow(modelBefore.value?.[key]), after: modelShow(modelAfter.value?.[key]) })))
const modelConnectionEntries = computed(() => connectionEntries(modelBefore.value?.connection, modelAfter.value?.connection))
const isRunReplay = computed(() => reviewed.value?.action === 'RUN_REPLAY')
const replaySource = computed(() => isRunReplay.value ? reviewed.value?.arguments?.source as Record<string, unknown> | undefined : undefined)
const replayCommand = computed(() => isRunReplay.value ? reviewed.value?.arguments?.command as Record<string, unknown> | undefined : undefined)
const isHttpConnection = computed(() => reviewed.value?.action === 'HTTP_API_CONNECTION_CHANGE')
const isIdentityMapping = computed(() => reviewed.value?.action === 'IDENTITY_MAPPING_CHANGE')
const isKnowledgeDelete = computed(() => reviewed.value?.action === 'KNOWLEDGE_DELETE')
const isCapabilityReview = computed(() => reviewed.value?.action === 'CAPABILITY_CHANGE_REVIEW')
const isEmbedChange = computed(() => reviewed.value?.action === 'EMBED_CHANGE')
const isCredentialChange = computed(() => reviewed.value?.action === 'WORKFLOW_CREDENTIAL_CHANGE')
const isMemoryErasure = computed(() => reviewed.value?.action === 'MEMORY_ERASURE_REQUEST')
const isAgentWorkflowPublish = computed(() => reviewed.value?.action === 'AGENT_WORKFLOW_PUBLISH')
const agentWorkflowStale = computed(() => isAgentWorkflowPublish.value && Array.isArray(reviewed.value?.arguments?.workflows)
  ? (reviewed.value!.arguments.workflows as Array<Record<string, unknown>>).filter((tool) => tool.stale === true) : [])
const isPageDelivery = computed(() => reviewed.value?.action === 'PAGE_WORKFLOW_DELIVERY')
const pageDeliveryPlan = computed(() => isPageDelivery.value ? reviewed.value?.arguments?.plan as Record<string, unknown> | undefined : undefined)
const pageDeliveryRequest = computed(() => pageDeliveryPlan.value?.request as Record<string, unknown> | undefined)
const credentialBefore = computed(() => isCredentialChange.value ? reviewed.value?.arguments?.before as Record<string, unknown> | undefined : undefined)
const credentialAfter = computed(() => isCredentialChange.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const embedBefore = computed(() => isEmbedChange.value ? reviewed.value?.arguments?.before as Record<string, unknown> | undefined : undefined)
const embedAfter = computed(() => isEmbedChange.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const embedActions = computed(() => (Array.isArray(embedBefore.value?.actions) ? embedBefore.value?.actions : []) as Record<string, unknown>[])
const listText = (value: unknown) => Array.isArray(value) && value.length ? value.join('、') : '（空）'
const capabilityChange = computed(() => isCapabilityReview.value ? reviewed.value?.arguments?.change as Record<string, unknown> | undefined : undefined)
const capabilityChangeLabel = computed(() => ({ ADDED: '新增', CHANGED: '修改', DELETED: '删除', UNCHANGED: '未变' } as Record<string, string>)[String(capabilityChange.value?.changeType)] ?? String(capabilityChange.value?.changeType ?? ''))
const prettyJson = (value: unknown) => {
  if (typeof value !== 'string' || !value) return '无'
  try { return JSON.stringify(JSON.parse(value), null, 2) } catch { return value }
}
const deleteBase = computed(() => isKnowledgeDelete.value ? reviewed.value?.arguments?.base as Record<string, unknown> | undefined : undefined)
const deleteFiles = computed(() => (isKnowledgeDelete.value && Array.isArray(reviewed.value?.arguments?.files) ? reviewed.value?.arguments?.files : []) as Record<string, unknown>[])
const deleteFile = computed(() => isKnowledgeDelete.value ? reviewed.value?.arguments?.file as Record<string, unknown> | undefined : undefined)
const identityBefore = computed(() => isIdentityMapping.value ? reviewed.value?.arguments?.before : undefined)
const identityAfter = computed(() => isIdentityMapping.value ? reviewed.value?.arguments?.after : null)
const identityText = (identity: unknown) => {
  const value = identity as Record<string, unknown> | null | undefined
  return value ? `${value.appId} 账号 ${value.externalUserId}${value.externalUserName ? `（${value.externalUserName}）` : ''}${value.status ? ` · ${value.status}` : ''}` : ''
}
const identityCurrentText = computed(() => {
  const rows = Array.isArray(identityBefore.value) ? identityBefore.value : []
  return rows.length ? rows.map(identityText).join('；') : '还没有业务系统账号'
})
const identityTargetText = computed(() => `业务用户 #${reviewed.value?.arguments?.targetId}`)
const httpConnectionBefore = computed(() => isHttpConnection.value ? reviewed.value?.arguments?.before as Record<string, unknown> | undefined : undefined)
const httpConnectionAfter = computed(() => isHttpConnection.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const httpConnectionCurrent = computed(() => reviewed.value?.arguments?.operation === 'SAVE_PROJECT_DEFAULT'
  ? httpConnectionBefore.value?.projectDefault as Record<string, unknown> | null | undefined : httpConnectionBefore.value)
const connectionText = (connection: unknown) => {
  const value = connection as Record<string, unknown> | null | undefined
  return value?.origin ? `${value.origin} · ${value.authMode ?? '无认证'}${value.credentialRef ? ` · 凭据 ${value.credentialName ?? value.credentialRef}` : ''}` : '未配置'
}
const isAgentLifecycle = computed(() => reviewed.value?.action === 'AGENT_LIFECYCLE_CHANGE')
const lifecycleAgent = computed(() => isAgentLifecycle.value ? reviewed.value?.arguments?.agent as Record<string, unknown> | undefined : undefined)
const isBusinessIndex = computed(() => reviewed.value?.action === 'BUSINESS_INDEX_CHANGE')
const indexBefore = computed(() => isBusinessIndex.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const indexAfter = computed(() => isBusinessIndex.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const indexFieldLabels: Record<string, string> = {
  indexName: '名称', projectCode: '所属项目', tenantId: '所属租户', sourceSystem: '来源系统',
  sdkWriteEnabled: 'SDK 数据同步', sdkSearchEnabled: 'SDK 搜索',
  rerankModelInstanceId: '重排模型', embeddingModelInstanceId: '向量模型',
  dimension: '向量维度', textTemplate: '文本模板', fieldSchema: '字段定义', remark: '备注',
}
const indexValue = (value: unknown) => typeof value === 'boolean' ? (value ? '已开通' : '未开通') : modelShow(value)
const indexChangedFields = computed(() => Object.entries(indexFieldLabels)
  .filter(([key]) => indexValue(indexBefore.value?.[key]) !== indexValue(indexAfter.value?.[key]))
  .map(([key, label]) => ({ key, label, before: indexValue(indexBefore.value?.[key]), after: indexValue(indexAfter.value?.[key]) })))
const isAccountChange = computed(() => reviewed.value?.action === 'ACCOUNT_CHANGE')
const accountChangeBefore = computed(() => isAccountChange.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const accountChangeAfter = computed(() => isAccountChange.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const accountTargetText = computed(() => {
  const before = accountChangeBefore.value
  const after = accountChangeAfter.value
  if (reviewed.value?.arguments?.operation === 'CREATE_ROLE') return `新角色 ${after?.roleName ?? ''}（${after?.roleCode ?? ''}）`
  if (reviewed.value?.arguments?.operation === 'UPDATE_ROLE') return `${before?.roleName ?? ''}（${before?.roleCode ?? ''}，#${reviewed.value?.arguments?.targetId}）`
  return `${before?.displayName ?? ''}（${before?.username ?? ''}，#${reviewed.value?.arguments?.targetId}，当前${before?.status ?? ''}）`
})
const accountFieldLabels: Record<string, string> = { displayName: '姓名', email: '邮箱', mobile: '手机号', wecomUserId: '企微 ID', feishuUserId: '飞书 ID', status: '状态', roleCode: '角色编码', roleName: '角色名称', description: '说明', permissionCodes: '权限' }
const platformAccountFields = computed(() => Object.entries(accountFieldLabels)
  .filter(([key]) => accountChangeAfter.value && key in accountChangeAfter.value && modelShow(accountChangeBefore.value?.[key]) !== modelShow(accountChangeAfter.value?.[key]))
  .map(([key, label]) => ({ key, label, before: modelShow(accountChangeBefore.value?.[key]), after: modelShow(accountChangeAfter.value?.[key]) })))
const grantText = (grants: unknown) => Array.isArray(grants) && grants.length
  ? grants.map(grant => `${grant?.roleName ?? grant?.roleCode ?? `#${grant?.roleId}`} · ${grant?.scopeType === 'PROJECT' ? `项目 ${grant?.scopeValue}` : '全局'}`).join('；')
  : '无'
const isAutomation = computed(() => reviewed.value?.action === 'AUTOMATION_CHANGE')
const automationBefore = computed(() => isAutomation.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const automationAfter = computed(() => isAutomation.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const automationRequiresEmployee = computed(() => {
  const policy = automationAfter.value?.executionPolicy as { requireEmployee?: boolean } | undefined
  return policy?.requireEmployee
})
const isMcpPublication = computed(() => reviewed.value?.action === 'MCP_PUBLICATION_CHANGE')
const mcpPublication = computed(() => isMcpPublication.value ? reviewed.value?.arguments?.publication as Record<string, unknown> | undefined : undefined)
const mcpItems = computed(() => (isMcpPublication.value && Array.isArray(reviewed.value?.arguments?.items) ? reviewed.value?.arguments?.items : []) as Array<Record<string, unknown>>)
const mcpPrecheck = computed(() => isMcpPublication.value ? reviewed.value?.arguments?.precheck as Record<string, unknown> | undefined : undefined)
const mcpClient = computed(() => isMcpPublication.value ? reviewed.value?.arguments?.client as Record<string, unknown> | undefined : undefined)
const mcpAfter = computed(() => isMcpPublication.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const mcpCurrent = computed(() => (mcpClient.value ?? reviewed.value?.arguments?.employeeAccess) as Record<string, unknown> | undefined)
const isProviderAccount = computed(() => reviewed.value?.action === 'MODEL_PROVIDER_ACCOUNT_CHANGE')
const accountBefore = computed(() => isProviderAccount.value ? reviewed.value?.arguments?.before as Record<string, unknown> | null : null)
const accountAfter = computed(() => isProviderAccount.value ? reviewed.value?.arguments?.after as Record<string, unknown> | null : null)
const accountModels = computed(() => (Array.isArray(accountAfter.value?.models) ? accountAfter.value?.models : []) as Array<Record<string, string>>)
const accountChangedFields = computed(() => Object.entries({ name: '名称', provider: '提供商', remark: '备注' } as Record<string, string>)
  .filter(([key]) => accountAfter.value && key in accountAfter.value && modelShow(accountBefore.value?.[key]) !== modelShow(accountAfter.value?.[key]))
  .map(([key, label]) => ({ key, label, before: modelShow(accountBefore.value?.[key]), after: modelShow(accountAfter.value?.[key]) })))
const accountConnectionEntries = computed(() => connectionEntries(accountBefore.value?.connection, accountAfter.value?.connection))
function connectionEntries(beforeConnection: unknown, afterConnection: unknown) {
  const before = (beforeConnection ?? {}) as Record<string, unknown>
  const after = (afterConnection ?? {}) as Record<string, unknown>
  return Object.entries(after).flatMap(([key, value]) => {
    if (value && typeof value === 'object' && 'secretSha256' in value) {
      return [{ key, text: `新密钥，不在审核单中，指纹 ${String((value as Record<string, unknown>).secretSha256).slice(0, 12)}…` }]
    }
    if (value === '******') return [{ key, text: '沿用原密钥' }]
    if (/key|secret|token|password/i.test(key) && typeof value === 'string') return [{ key, text: '审核单含明文密钥，不能批准' }]
    return modelShow(before[key]) === modelShow(value) ? [] : [{ key, text: `${modelShow(before[key])} → ${modelShow(value)}` }]
  })
}
const isSkillGovernance = computed(() => reviewed.value?.action === 'SKILL_VERSION_GOVERNANCE')
const isKnowledgeImport = computed(() => isKnowledgeImportCommit.value || isKnowledgeImportCancel.value)
const importPreview = computed(() => isKnowledgeImportCommit.value
  ? reviewed.value?.arguments?.preview as Record<string, unknown> | undefined : undefined)
const publicationWorkflowPins = computed(() => {
  const args = isAgentPublication.value ? reviewed.value?.arguments : null
  if (!args?.workflowVersions || typeof args.workflowVersions !== 'object' || Array.isArray(args.workflowVersions)) return []
  const tools = (args.snapshot as Record<string, unknown> | undefined)?.tools
  return Object.entries(args.workflowVersions).map(([workflowId, versionId]) => {
    const tool = Array.isArray(tools) ? tools.find(item => item?.workflowId === workflowId) : null
    return { workflowId, versionId, previousVersionId: tool?.workflowVersionId,
      name: tool?.workflowName ? `${tool.workflowName}（${workflowId}）` : workflowId }
  })
})
const targetText = computed(() => {
  const args = reviewed.value?.arguments
  if (!args) return ''
  switch (reviewed.value?.action) {
    case 'REGISTRY_ENROLLMENT':
    case 'ACTIVITY_INSIGHT_GENERATE':
      return args.projectCode
    case 'KNOWLEDGE_CHUNK_CHANGE':
      return `第 ${Number(chunkBefore.value?.chunkIndex ?? 0) + 1} 段（切片 #${args.chunkId}，文件 ${args.fileId}）`
    case 'BUSINESS_SYSTEM_CHANGE':
      return (systemBefore.value ? `${systemBefore.value.name ?? ''}（${systemBefore.value.projectCode ?? ''}，#${args.projectId}）` : '新业务系统')
    case 'IDENTITY_MAPPING_CHANGE':
      return identityTargetText.value
    case 'AGENT_WORKFLOW_PUBLISH':
      return `${args.agentName ?? args.agentId}（线上配置 #${args.activeConfigVersionId}${args.projectCode ? `，${args.projectCode}` : ''}）`
    case 'PAGE_WORKFLOW_DELIVERY':
      return `${args.taskId}（${args.projectCode}）`
    case 'MEMORY_ERASURE_REQUEST':
      return `${args.runtimeUserId}（租户 ${args.tenantId}）`
    case 'WORKFLOW_CREDENTIAL_CHANGE':
      return `${credentialBefore.value?.name ?? ''}（${credentialBefore.value?.credentialRef ?? ''}，#${args.credentialId}）`
    case 'EMBED_CHANGE':
      return `${embedBefore.value?.name ?? embedBefore.value?.appKey ?? ''}（#${args.targetId}，${embedBefore.value?.projectCode ?? ''}）`
    case 'CAPABILITY_CHANGE_REVIEW':
      return `${capabilityChange.value?.qualifiedName ?? ''}（变更 #${args.diffItemId}，${args.projectCode}）`
    case 'KNOWLEDGE_DELETE':
      return `${deleteBase.value?.name ?? ''}（${args.kbCode}，${deleteBase.value?.projectCode ?? deleteBase.value?.scope ?? ''}）`
    case 'HTTP_API_CONNECTION_CHANGE':
      return `${httpConnectionBefore.value?.qualifiedName ?? ''}（#${args.apiId}，${httpConnectionBefore.value?.projectCode ?? ''}）`
    case 'AGENT_LIFECYCLE_CHANGE':
      return `${lifecycleAgent.value?.name ?? ''}（${args.agentId}，当前${lifecycleAgent.value?.enabled === false ? '已停用' : '已启用'}）`
    case 'BUSINESS_INDEX_CHANGE':
      return `${indexBefore.value?.indexName ?? ''}（${args.indexCode}）`
    case 'ACCOUNT_CHANGE':
      return accountTargetText.value
    case 'RUN_REPLAY':
      return `${replaySource.value?.agentName ?? replaySource.value?.agentId ?? ''}（运行 ${args.traceId}，版本 ${replaySource.value?.agentConfigVersionId ?? ''}）`
    case 'AUTOMATION_CHANGE':
      return (automationBefore.value ? `${automationBefore.value.name ?? ''}（${args.automationKey}，修订 ${automationBefore.value.revision}，当前${automationBefore.value.status}）` : `新自动化 ${automationAfter.value?.name ?? ''}`)
    case 'MCP_PUBLICATION_CHANGE':
      return `${mcpPublication.value?.name ?? ''}（#${args.publicationId}，当前${mcpPublication.value?.state ?? ''}）`
    case 'MODEL_PROVIDER_ACCOUNT_CHANGE':
      return (accountBefore.value ? `${accountBefore.value.name ?? ''}（${accountBefore.value.provider ?? ''}，引用模型 ${accountBefore.value.instanceCount ?? 0} 个）` : `新账号 ${accountAfter.value?.name ?? ''}（${accountAfter.value?.provider ?? ''}）`)
    case 'MODEL_INSTANCE_CHANGE':
      return (modelBefore.value ? `${modelBefore.value.name ?? ''}（${args.modelId}）` : `新模型 ${modelAfter.value?.name ?? ''}`)
    case 'TOOL_ACL_CHANGE':
      return (args.aclId ? `规则 #${args.aclId}` : '新规则')
    case 'SKILL_VERSION_GOVERNANCE':
      return `${args.displayName ?? ''}（${args.publisher}/${args.name}）`
    case 'KNOWLEDGE_IMPORT_COMMIT':
    case 'KNOWLEDGE_IMPORT_CANCEL':
      return `${args.fileName ?? ''}（知识库 ${args.knowledgeBaseCode}）`
    case 'KNOWLEDGE_SETTINGS_WRITE':
      return `${knowledgeReview.value?.name ?? ''}（${args.kbCode}）`
    case 'WORKFLOW_PUBLISH':
      return `${workflowDefinition.value?.name ?? ''}（${args.workflowId}）`
    case 'AGENT_PUBLISH':
      return `${publicationIdentity.value?.name ?? ''}（${args.agentId}）`
    case 'PAGE_ASSISTANT_SYNC':
    case 'WORKFLOW_ROLLBACK':
      return `${args.workflowName ?? ''}（${args.workflowId}）`
    case 'HTTP_API_WRITE':
      return args.qualifiedName
    default:
      return reviewed.value?.subject
  }
})

let reviewGeneration = 0
onBeforeUnmount(() => { reviewGeneration += 1 })
watch(ownerId, () => { reviewOpen.value = false }, { flush: 'sync' })
watch(() => props.id, id => {
  const owner = ownerId.value
  if (owner == null) return
  void loadConnections(owner)
  void openReview(id)
}, { immediate: true })

watch(reviewOpen, (open) => {
  if (!open) {
    reviewGeneration += 1
    reviewed.value = null
    reviewLoading.value = false
    reviewError.value = ''
    emit('close')
  }
})

async function loadConnections(owner: number) {
  try {
    const { data } = await listPlatformAiConnections()
    if (owner === ownerId.value) connections.value = data
  } catch {
    // Names fall back to 「连接 #id」.
  }
}

async function openReview(id: string) {
  const owner = ownerId.value
  if (owner === null) return
  const generation = ++reviewGeneration
  reviewed.value = null
  reviewError.value = ''
  reviewLoading.value = true
  reviewOpen.value = true
  try {
    const { data } = await reviewPlatformAiApproval(id)
    if (generation !== reviewGeneration || owner !== ownerId.value || !reviewOpen.value) return
    if (data.id !== id || data.status !== 'PENDING' || !data.arguments || !data.requestDigest
        || data.action === 'IDENTITY_MAPPING_CHANGE' && !validIdentityChange(data)) {
      reviewError.value = '该请求已变化或不再待审核，请刷新列表。'
    } else {
      reviewed.value = data
    }
  } catch {
    if (generation === reviewGeneration && owner === ownerId.value) reviewError.value = '审核内容加载失败，请关闭后重试。'
  } finally {
    if (generation === reviewGeneration && owner === ownerId.value) reviewLoading.value = false
  }
}

async function decideApproval(approve: boolean) {
  const owner = ownerId.value
  const snapshot = reviewed.value
  const generation = reviewGeneration
  if (owner === null || !snapshot || snapshot.id !== props.id || !reviewOpen.value || snapshot.status !== 'PENDING' || deciding.value) return
  if (approve && (!reviewReady.value || highRisk.value && !riskConfirmed.value)) return
  riskConfirmed.value = false
  deciding.value = true
  reviewError.value = ''
  try {
    await decidePlatformAiApproval(snapshot.id, snapshot.requestDigest, approve)
    if (generation !== reviewGeneration || owner !== ownerId.value) return
    reviewOpen.value = false
    ElMessage.success(approve ? '已批准，等待 AI 执行。' : '已拒绝该操作。')
    emit('changed')
  } catch {
    if (generation === reviewGeneration && owner === ownerId.value) reviewError.value = '审核提交失败，请刷新后重新核对。'
  } finally {
    if (owner === ownerId.value) deciding.value = false
  }
}

function connectionName(id: number) {
  return connections.value.find(connection => connection.id === id)?.label ?? `连接 #${id}`
}

function formatTime(value?: string | null) {
  if (!value) return '未知'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}
</script>

<style scoped lang="scss">
.setup-code { padding: 12px; overflow-x: auto; white-space: pre-wrap; overflow-wrap: anywhere; color: var(--text-primary); background: var(--surface-solid-opaque-raised); border: 1px solid var(--border-divider); border-radius: 8px; }
.review-note { line-height: 1.6; color: var(--text-secondary); margin: 10px 0 16px; }
.risk-note { padding-inline-start: 12px; border-inline-start: 3px solid var(--status-danger); color: var(--text-primary); }
.risk-note strong { display: block; color: var(--status-danger); margin-bottom: 4px; }
.risk-confirm {
  display: flex; align-items: flex-start; gap: 8px; padding: 12px; margin-top: 16px;
  color: var(--text-primary); background: var(--status-danger-soft); border-radius: var(--radius-md); overflow-wrap: anywhere;
  input { accent-color: var(--status-danger); }
}
.review-details { margin: 16px 0 8px; }
.review-details summary { color: var(--brand-on-surface); cursor: pointer; }
.review-facts { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 10px 20px; overflow-wrap: anywhere; }
.review-facts dt { color: var(--text-secondary); }
.review-facts dd { margin: 0; }
.publication-pins { margin: 0; padding-left: 18px; }
.review-input-title { margin: 20px 0 8px; font-size: 1rem; }
.review-input { max-height: 320px; overflow: auto; }
.error-message { color: var(--el-color-danger); }

@media (max-width: 640px) {
  .review-facts { grid-template-columns: minmax(0, 1fr); gap: 4px; }
  .review-facts dd { margin-bottom: 8px; }
}
.chunk-text { white-space: pre-wrap; max-height: 240px; overflow: auto; }
</style>
