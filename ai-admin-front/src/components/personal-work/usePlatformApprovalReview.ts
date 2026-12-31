import { computed, type Ref } from 'vue'
import type { PlatformAiApproval } from '@/api/platformAiApprovals'
import { activityInsightReview } from './activityInsightReview'
import { knowledgeSettingsReview } from '@/views/me/knowledgeSettingsReview'

function modelSecretsSafe(connection: unknown) {
  if (connection == null) return true
  if (typeof connection !== 'object' || Array.isArray(connection)) return false
  return Object.entries(connection as Record<string, unknown>).every(([key, value]) => !/key|secret|token|password/i.test(key)
    || typeof value !== 'string' || value.includes('******'))
}

export function validIdentityChange(approval: PlatformAiApproval) {
  const args = approval.arguments
  const after = args?.after as Record<string, unknown> | null
  return args?.contractVersion === 1 && args.operation === 'BUSINESS_IDENTITY_SAVE'
    && Number.isSafeInteger(args.targetId) && Number(args.targetId) > 0
    && approval.subject === `BUSINESS_USER:${args.targetId}`
    && Array.isArray(args.before) && !!after && typeof after.appId === 'string' && typeof after.externalUserId === 'string'
}

export function usePlatformApprovalReview(reviewed: Ref<PlatformAiApproval | null>) {
  const isAgentPublication = computed(() => reviewed.value?.action === 'AGENT_PUBLISH')
  const businessReview = computed(() => {
    const review = reviewed.value?.arguments?.businessReview as import('@/api/workflow').AgentBusinessReview | undefined
    return isAgentPublication.value && review && typeof review.digest === 'string' && /^[a-f0-9]{64}$/.test(review.digest)
      && [review.selected, review.writes, review.removed].every(list => Array.isArray(list)
        && list.every(name => typeof name === 'string' && !!name.trim())) ? review : null
  })
  const isActivityInsight = computed(() => reviewed.value?.action === 'ACTIVITY_INSIGHT_GENERATE')
  const activityReview = computed(() => reviewed.value ? activityInsightReview(reviewed.value) : null)
  const isKnowledgeSettings = computed(() => reviewed.value?.action === 'KNOWLEDGE_SETTINGS_WRITE')
  const knowledgeReview = computed(() => isKnowledgeSettings.value && reviewed.value?.arguments
    ? knowledgeSettingsReview(reviewed.value.arguments, reviewed.value.subject, reviewed.value.invocationId) : null)
  const isWorkflowPublication = computed(() => reviewed.value?.action === 'WORKFLOW_PUBLISH')
  const workflowDefinition = computed(() => isWorkflowPublication.value ? reviewed.value?.arguments?.definition as Record<string, unknown> | undefined : undefined)
  const workflowPublishedGraph = computed(() => {
    if (!isWorkflowPublication.value) return null
    try {
      const graph = JSON.parse(String(reviewed.value?.arguments?.publishedGraph ?? ''))
      return graph && typeof graph === 'object' && !Array.isArray(graph) ? graph : null
    } catch { return null }
  })
  const publicationIdentity = computed(() => isAgentPublication.value
    ? reviewed.value?.arguments?.identity as Record<string, unknown> | undefined : undefined)
  const publicationVisibility = computed(() => ({ PROJECT: '项目内', PRIVATE: '私有', PUBLIC: '公开' } as Record<string, string>)[String(publicationIdentity.value?.visibility)] ?? '未知')
  const publicationRoles = computed<string[] | null>(() => {
    try {
      const value = JSON.parse(String(publicationIdentity.value?.allowedRolesJson ?? '[]'))
      return Array.isArray(value) && value.every(item => typeof item === 'string') ? value : null
    } catch { return null }
  })

  const reviewReady = computed(() => {
    const approval = reviewed.value
    const args = approval?.arguments
    if (!approval || !args) return false
    if (approval.action === 'REGISTRY_ENROLLMENT') return args.contractVersion === 1 && args.ttlHours === 72
      && typeof args.projectCode === 'string' && !!args.projectCode.trim()
      && approval.subject === `REGISTRY_ENROLLMENT:${args.projectCode}` && args.invocationId === approval.invocationId
    if (isActivityInsight.value) return activityReview.value !== null
    if (approval.action === 'KNOWLEDGE_SETTINGS_WRITE') return knowledgeReview.value !== null
    if (approval.action === 'TOOL_ACL_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (operation === 'BATCH_GRANT') return args.contractVersion === 1 && approval.subject === 'TOOL_ACL:BATCH' && Array.isArray(args.overwritten)
        && typeof after?.roleCode === 'string' && Array.isArray(after.targets) && after.targets.length > 0
      return args.contractVersion === 1 && ['CREATE', 'UPDATE', 'TOGGLE', 'DELETE'].includes(operation)
        && approval.subject === `TOOL_ACL:${operation === 'CREATE' ? 'NEW' : args.aclId}`
        && (operation === 'CREATE' ? before == null && !!after && typeof after.roleCode === 'string'
          : !!before && Object.prototype.hasOwnProperty.call(before, 'updatedAt')
            && (operation === 'DELETE' ? after == null : operation === 'TOGGLE' ? typeof after?.enabled === 'boolean' : typeof after?.roleCode === 'string'))
    }
    if (approval.action === 'KNOWLEDGE_CHUNK_CHANGE') {
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      const resource = args.resource as Record<string, unknown> | null
      return args.contractVersion === 1 && Number.isSafeInteger(args.chunkId) && approval.subject === `KNOWLEDGE_CHUNK:${args.chunkId}`
        && typeof args.fileId === 'string' && !!resource && typeof resource.scope === 'string'
        && !!before && typeof before.content === 'string' && /^[0-9a-f]{64}$/.test(String(before.contentSha256))
        && (args.operation === 'TOGGLE' ? typeof after?.enabled === 'boolean' : args.operation === 'UPDATE' && typeof after?.content === 'string')
    }
    if (approval.action === 'BUSINESS_SYSTEM_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || approval.subject !== `BUSINESS_SYSTEM:${operation === 'CREATE' ? 'NEW' : args.projectId}`) return false
      if (operation === 'CREATE') return before == null && typeof after?.name === 'string'
      if (!before || typeof before.name !== 'string') return false
      if (operation === 'UPDATE') return typeof after?.name === 'string'
      if (operation === 'REGISTRY_CREDENTIAL') return typeof after?.appKey === 'string' && /^[0-9a-f]{64}$/.test(String(after.appSecretSha256)) && !('appSecret' in after)
      return operation === 'DELETE' && after == null
    }
    if (approval.action === 'MODEL_INSTANCE_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || approval.subject !== `MODEL_INSTANCE:${operation === 'CREATE' ? 'NEW' : args.modelId}`) return false
      if (operation === 'ARCHIVE') return !!before && typeof before.name === 'string' && after == null
      if (operation !== 'CREATE' && operation !== 'UPDATE') return false
      return (operation === 'CREATE' ? before == null : !!before && typeof before.name === 'string')
        && typeof after?.name === 'string' && modelSecretsSafe(after.connection)
    }
    if (approval.action === 'RUN_REPLAY') {
      const source = args.source as Record<string, unknown> | undefined
      const command = args.command as Record<string, unknown> | undefined
      return args.contractVersion === 1 && typeof args.traceId === 'string' && approval.subject === `RUN:${args.traceId}`
        && !!source && typeof source.agentId === 'string' && typeof command?.messageOverride === 'string' && !!command.messageOverride
    }
    if (approval.action === 'AGENT_WORKFLOW_PUBLISH') {
      return args.contractVersion === 1 && typeof args.agentId === 'string' && approval.subject === `AGENT:${args.agentId}`
        && Number.isSafeInteger(args.activeConfigVersionId) && Array.isArray(args.workflows)
        && (args.operation === 'PUBLISH_LATEST' || (args.operation === 'KNOWLEDGE_QA' && typeof args.knowledgeBaseCode === 'string'))
    }
    if (approval.action === 'PAGE_WORKFLOW_DELIVERY') {
      const plan = args.plan as Record<string, unknown> | undefined
      return args.contractVersion === 1 && typeof args.taskId === 'string' && approval.subject === `PAGE_WORKFLOW_TASK:${args.taskId}`
        && !!plan && typeof plan.workflowId === 'string' && !!plan.request
    }
    if (approval.action === 'MEMORY_ERASURE_REQUEST') {
      return args.contractVersion === 1 && ['tenantId', 'runtimeUserId', 'clientRequestId', 'reasonCode', 'referenceId']
        .every((key) => typeof args[key] === 'string' && (args[key] as string).length > 0)
        && approval.subject === `MEMORY_ERASURE:${args.clientRequestId}`
    }
    if (approval.action === 'WORKFLOW_CREDENTIAL_CHANGE') {
      const before = args.before as Record<string, unknown> | undefined
      if (args.contractVersion !== 1 || !Number.isSafeInteger(args.credentialId) || !before || before.id !== args.credentialId
        || approval.subject !== `WORKFLOW_CREDENTIAL:${args.credentialId}`) return false
      return args.operation === 'DISABLE' ? args.after == null : args.operation === 'UPDATE' && !!args.after && typeof args.secretChanged === 'boolean'
    }
    if (approval.action === 'EMBED_CHANGE') {
      const before = args.before as Record<string, unknown> | undefined
      if (args.contractVersion !== 1 || !Number.isSafeInteger(args.targetId) || !before || before.id !== args.targetId) return false
      if (args.operation === 'DELETE_PAGE') return args.after == null && Array.isArray(before.actions) && approval.subject === `EMBED_PAGE:${args.targetId}`
      const after = args.after as Record<string, unknown> | null
      return args.operation === 'UPDATE_POLICY' && !!after && Array.isArray(after.allowedOrigins) && Array.isArray(after.allowedAgentIds)
        && approval.subject === `EMBED_POLICY:${args.targetId}`
    }
    if (approval.action === 'CAPABILITY_CHANGE_REVIEW') {
      const change = args.change as Record<string, unknown> | undefined
      return args.contractVersion === 1 && typeof args.projectCode === 'string' && Number.isSafeInteger(args.diffItemId)
        && ['APPLY', 'IGNORE', 'ROLLBACK'].includes(String(args.action)) && !!change && change.id === args.diffItemId
        && approval.subject === `CAPABILITY_CHANGE:${args.projectCode}:${args.diffItemId}`
    }
    if (approval.action === 'KNOWLEDGE_DELETE') {
      const base = args.base as Record<string, unknown> | undefined
      if (args.contractVersion !== 1 || typeof args.kbCode !== 'string' || !base || base.code !== args.kbCode) return false
      if (args.operation === 'DELETE_BASE') return args.fileId == null && Array.isArray(args.files) && approval.subject === `KNOWLEDGE_BASE:${args.kbCode}`
      const file = args.file as Record<string, unknown> | undefined
      return args.operation === 'DELETE_FILE' && typeof args.fileId === 'string' && !!file && file.fileId === args.fileId
        && approval.subject === `KNOWLEDGE_FILE:${args.kbCode}/${args.fileId}`
    }
    if (approval.action === 'IDENTITY_MAPPING_CHANGE') return validIdentityChange(approval)
    if (approval.action === 'HTTP_API_CONNECTION_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | undefined
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || !Number.isSafeInteger(args.apiId) || approval.subject !== `HTTP_API:${args.apiId}` || !before) return false
      if (operation === 'REMOVE_OVERRIDE') return after == null && Number.isSafeInteger(args.expectedRevision)
      return (operation === 'SAVE_OVERRIDE' || operation === 'SAVE_PROJECT_DEFAULT') && !!after && 'origin' in after
    }
    if (approval.action === 'AGENT_LIFECYCLE_CHANGE') {
      const agent = args.agent as Record<string, unknown> | undefined
      return args.contractVersion === 1 && typeof args.agentId === 'string' && approval.subject === `AGENT:${args.agentId}`
        && ['ENABLE', 'DISABLE', 'DELETE'].includes(String(args.operation)) && agent?.id === args.agentId
    }
    if (approval.action === 'BUSINESS_INDEX_CHANGE') {
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || typeof args.indexCode !== 'string' || approval.subject !== `BUSINESS_INDEX:${args.indexCode}`
        || !before || before.indexCode !== args.indexCode) return false
      return args.operation === 'DELETE' ? after == null : args.operation === 'UPDATE' && after?.indexCode === args.indexCode
    }
    if (approval.action === 'ACCOUNT_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      const role = operation === 'CREATE_ROLE' || operation === 'UPDATE_ROLE'
      if (args.contractVersion !== 1 || approval.subject !== (operation === 'CREATE_ROLE' ? 'PLATFORM_ROLE:NEW'
        : `${role ? 'PLATFORM_ROLE' : 'PLATFORM_USER'}:${args.targetId}`)) return false
      if (operation === 'CREATE_ROLE') return before == null && typeof after?.roleCode === 'string' && Array.isArray(after.permissionCodes)
      if (!before || !Number.isSafeInteger(args.targetId)) return false
      if (operation === 'UPDATE_ROLE') return typeof after?.roleName === 'string' && Array.isArray(after.permissionCodes)
      if (operation === 'UPDATE_USER') return typeof after?.status === 'string'
      if (operation === 'REPLACE_GRANTS') return Array.isArray(after?.grants)
      return operation === 'REVOKE_SESSIONS' && after == null
    }
    if (approval.action === 'AUTOMATION_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || approval.subject !== `AUTOMATION:${operation === 'CREATE' ? 'NEW' : args.automationKey}`) return false
      const policy = after?.executionPolicy as { requireEmployee?: unknown } | undefined
      if ((operation === 'CREATE' || operation === 'UPDATE') && typeof policy?.requireEmployee !== 'boolean') return false
      if (operation === 'CREATE') return before == null && typeof after?.name === 'string'
      if (!before || !Number.isSafeInteger(before.revision)) return false
      if (operation === 'UPDATE') return !!after && typeof after === 'object'
      return (operation === 'RESUME' || operation === 'ARCHIVE') && after == null
    }
    if (approval.action === 'MCP_PUBLICATION_CHANGE') {
      const operation = String(args.operation)
      const publication = args.publication as Record<string, unknown> | undefined
      if (args.contractVersion !== 1 || !Number.isSafeInteger(args.publicationId) || approval.subject !== `MCP_PUBLICATION:${args.publicationId}`
        || !publication || typeof publication.state !== 'string' || !Array.isArray(args.items)) return false
      if (operation === 'PUBLISH') return !!args.precheck && typeof args.precheck === 'object'
      if (['SUSPEND', 'RESUME', 'ARCHIVE'].includes(operation)) return args.after == null
      if (operation === 'ROLLBACK') return Number.isSafeInteger(args.targetId)
      if (operation === 'EMPLOYEE_ACCESS') return !!args.after && !!args.employeeAccess
      if (operation === 'CLIENT_REVOKE') return Number.isSafeInteger(args.targetId) && !!args.client
      return operation === 'CLIENT_UPDATE' && Number.isSafeInteger(args.targetId) && !!args.client && !!args.after
    }
    if (approval.action === 'MODEL_PROVIDER_ACCOUNT_CHANGE') {
      const operation = String(args.operation)
      const before = args.before as Record<string, unknown> | null
      const after = args.after as Record<string, unknown> | null
      if (args.contractVersion !== 1 || approval.subject !== `MODEL_PROVIDER_ACCOUNT:${operation === 'CREATE' ? 'NEW' : args.accountId}`) return false
      if (operation === 'CREATE') return before == null && typeof after?.name === 'string' && typeof after.provider === 'string' && modelSecretsSafe(after.connection)
      if (!before || typeof before.name !== 'string') return false
      if (operation === 'DELETE') return after == null
      if (operation === 'CREATE_INSTANCES') return Array.isArray(after?.models) && after.models.length > 0
      return operation === 'UPDATE' && !!after && modelSecretsSafe(after.connection)
    }
    if (approval.action === 'SKILL_VERSION_GOVERNANCE') {
      const operation = String(args.operation)
      return args.contractVersion === 1 && ['REVIEW', 'PUBLISH', 'SET_DEFAULT', 'DEPRECATE', 'REVOKE'].includes(operation)
        && Number.isSafeInteger(args.skillId) && Number.isSafeInteger(args.versionId)
        && approval.subject === `SKILL:${args.skillId}:VERSION:${args.versionId}`
        && typeof args.sourceSha256 === 'string' && /^[0-9a-f]{64}$/.test(args.sourceSha256) && typeof args.status === 'string'
        && (operation === 'REVIEW' ? args.decision === 'APPROVE' || args.decision === 'REJECT' : args.decision == null)
    }
    if (approval.action === 'KNOWLEDGE_IMPORT_COMMIT' || approval.action === 'KNOWLEDGE_IMPORT_CANCEL') {
      const commit = approval.action === 'KNOWLEDGE_IMPORT_COMMIT'
      const preview = args.preview as Record<string, unknown> | undefined
      return args.contractVersion === 1 && args.operation === (commit ? 'COMMIT' : 'CANCEL')
        && typeof args.jobId === 'string' && approval.subject === `KNOWLEDGE_IMPORT_JOB:${args.jobId}`
        && typeof args.knowledgeBaseCode === 'string' && !!args.knowledgeBaseCode
        && (!commit || (args.status === 'PARSED' && !!preview && Number.isSafeInteger(preview.totalChunks)
          && typeof preview.chunksSha256 === 'string' && /^[0-9a-f]{64}$/.test(preview.chunksSha256)))
    }
    if (approval.action === 'WORKFLOW_ROLLBACK') {
      return args.contractVersion === 1 && approval.subject === `WORKFLOW:${args.workflowId}`
        && Number.isSafeInteger(args.versionId) && Number(args.versionId) > 0 && typeof args.targetVersion === 'string'
        && typeof args.baseRevision === 'string' && !!args.baseRevision
        && typeof args.targetGraphSha256 === 'string' && /^[0-9a-f]{64}$/.test(args.targetGraphSha256)
        && args.activeVersionId !== args.versionId
    }
    if (approval.action === 'PAGE_ASSISTANT_SYNC') {
      return args.contractVersion === 1 && approval.subject === `WORKFLOW:${args.workflowId}`
        && typeof args.projectCode === 'string' && !!args.projectCode && Number.isSafeInteger(args.workflowActiveVersionId)
        && (args.targetExists === true
          ? typeof args.agentId === 'string' && typeof args.baseRevision === 'string' && /^[a-f0-9]{64}$/.test(args.baseRevision) && args.createTarget === false
          : args.targetExists === false && args.createTarget === true && args.baseRevision == null)
    }
    if (approval.action === 'WORKFLOW_PUBLISH') {
      return args.contractVersion === 1 && !!workflowDefinition.value && workflowDefinition.value.id === args.workflowId
        && approval.subject === `WORKFLOW:${args.workflowId}` && typeof args.version === 'string' && !!args.version.trim()
        && typeof args.baseRevision === 'string' && !!args.baseRevision
        && typeof args.publishedGraph === 'string' && !!args.publishedGraph.trim()
        && workflowPublishedGraph.value !== null
        && typeof args.publicationDigest === 'string' && /^[0-9a-f]{64}$/.test(args.publicationDigest)
        && Object.prototype.hasOwnProperty.call(args, 'activeVersionId')
        && Object.prototype.hasOwnProperty.call(args, 'projectId') && Object.prototype.hasOwnProperty.call(args, 'projectCode')
    }
    if (approval.action === 'AGENT_PUBLISH') {
      const snapshot = args.snapshot as Record<string, unknown> | undefined
      return !!snapshot && snapshot.status === 'DRAFT' && snapshot.id === args.configVersionId && snapshot.agentId === args.agentId
        && approval.subject === `AGENT:${args.agentId}` && Number.isSafeInteger(args.configVersionId) && Number(args.configVersionId) > 0
        && typeof args.baseRevision === 'string' && /^[a-f0-9]{64}$/.test(args.baseRevision)
        && (snapshot.toolCatalogMode === 'PROJECT_CAPABILITIES' ? !!businessReview.value : args.businessReview == null)
        && args.workflowVersions != null && typeof args.workflowVersions === 'object' && !Array.isArray(args.workflowVersions)
        && Object.values(args.workflowVersions).every(id => Number.isSafeInteger(id) && Number(id) > 0)
        && Object.prototype.hasOwnProperty.call(args, 'projectId') && Object.prototype.hasOwnProperty.call(args, 'projectCode')
        && Object.prototype.hasOwnProperty.call(args, 'activeConfigVersionId')
        && !!publicationIdentity.value && typeof publicationIdentity.value.name === 'string'
        && publicationVisibility.value !== '未知' && typeof publicationIdentity.value.enabled === 'boolean'
        && publicationRoles.value !== null
    }
    return approval.action === 'HTTP_API_WRITE' ? typeof args.qualifiedName === 'string'
      : approval.action === 'BUSINESS_METHOD_WRITE' && Object.prototype.hasOwnProperty.call(args, 'input')
  })

  const reviewInput = computed(() => {
    const approval = reviewed.value
    const args = approval?.arguments
    if (!approval || !args) return null
    switch (approval.action) {
      case 'ACTIVITY_INSIGHT_GENERATE': return activityReview.value ? args : null
      case 'REGISTRY_ENROLLMENT':
        return { projectCode: args.projectCode, name: args.name, baseUrl: args.baseUrl, sdkLanguage: args.sdkLanguage,
          ttlHours: args.ttlHours, invocationId: args.invocationId }
      case 'KNOWLEDGE_SETTINGS_WRITE':
        return { resource: args.resource, before: args.before, after: args.after, changes: args.changes }
      case 'WORKFLOW_PUBLISH':
        return { definition: args.definition, publishedGraph: workflowPublishedGraph.value }
      case 'AGENT_PUBLISH':
        return { identity: args.identity, configuration: args.snapshot, workflowVersions: args.workflowVersions, businessReview: args.businessReview }
      case 'TOOL_ACL_CHANGE':
        return { operation: args.operation, aclId: args.aclId, before: args.before, overwritten: args.overwritten, after: args.after }
      case 'AGENT_WORKFLOW_PUBLISH':
        return { operation: args.operation, agentId: args.agentId, activeConfigVersionId: args.activeConfigVersionId, workflows: args.workflows, knowledgeBaseCode: args.knowledgeBaseCode, modelInstanceId: args.modelInstanceId }
      case 'PAGE_WORKFLOW_DELIVERY':
        return { projectCode: args.projectCode, taskId: args.taskId, plan: args.plan }
      case 'MEMORY_ERASURE_REQUEST':
        return { tenantId: args.tenantId, runtimeUserId: args.runtimeUserId, clientRequestId: args.clientRequestId, reasonCode: args.reasonCode, referenceId: args.referenceId }
      case 'WORKFLOW_CREDENTIAL_CHANGE':
        return { operation: args.operation, credentialId: args.credentialId, before: args.before, after: args.after, secretChanged: args.secretChanged }
      case 'EMBED_CHANGE':
        return { operation: args.operation, targetId: args.targetId, before: args.before, after: args.after }
      case 'CAPABILITY_CHANGE_REVIEW':
        return { projectCode: args.projectCode, diffItemId: args.diffItemId, action: args.action, note: args.note, change: args.change }
      case 'KNOWLEDGE_DELETE':
        return { operation: args.operation, kbCode: args.kbCode, fileId: args.fileId, base: args.base, files: args.files, file: args.file }
      case 'IDENTITY_MAPPING_CHANGE':
        return { operation: args.operation, targetId: args.targetId, before: args.before, after: args.after }
      case 'HTTP_API_CONNECTION_CHANGE':
        return { operation: args.operation, apiId: args.apiId, before: args.before, after: args.after, expectedRevision: args.expectedRevision }
      case 'AGENT_LIFECYCLE_CHANGE':
        return { operation: args.operation, agentId: args.agentId, agent: args.agent }
      case 'BUSINESS_INDEX_CHANGE':
        return { operation: args.operation, indexCode: args.indexCode, before: args.before, after: args.after }
      case 'BUSINESS_SYSTEM_CHANGE':
        return { operation: args.operation, projectId: args.projectId, before: args.before, after: args.after }
      case 'RUN_REPLAY':
        return { traceId: args.traceId, source: args.source, command: args.command }
      case 'ACCOUNT_CHANGE':
        return { operation: args.operation, targetId: args.targetId, before: args.before, after: args.after }
      case 'AUTOMATION_CHANGE':
        return { operation: args.operation, automationKey: args.automationKey, before: args.before, after: args.after }
      case 'MCP_PUBLICATION_CHANGE':
        return { operation: args.operation, publicationId: args.publicationId, targetId: args.targetId, publication: args.publication, items: args.items,
          revisions: args.revisions, precheck: args.precheck, client: args.client, employeeAccess: args.employeeAccess, after: args.after }
      case 'MODEL_PROVIDER_ACCOUNT_CHANGE':
        return { operation: args.operation, accountId: args.accountId, before: args.before, after: args.after }
      case 'MODEL_INSTANCE_CHANGE':
        return { operation: args.operation, modelId: args.modelId, before: args.before, after: args.after }
      case 'KNOWLEDGE_CHUNK_CHANGE':
        return { operation: args.operation, fileId: args.fileId, chunkId: args.chunkId, resource: args.resource, before: args.before, after: args.after }
      case 'SKILL_VERSION_GOVERNANCE':
        return { operation: args.operation, skill: `${args.publisher}/${args.name}`, versionId: args.versionId, version: args.version, status: args.status,
          sourceSha256: args.sourceSha256, contentTreeSha256: args.contentTreeSha256, riskReport: args.riskReport,
          defaultVersionId: args.defaultVersionId, decision: args.decision, comment: args.comment }
      case 'KNOWLEDGE_IMPORT_COMMIT':
      case 'KNOWLEDGE_IMPORT_CANCEL':
        return { jobId: args.jobId, knowledgeBase: args.knowledgeBaseCode, file: args.fileName, fileId: args.fileId,
          replaceFileId: args.replaceFileId, ...(approval.action === 'KNOWLEDGE_IMPORT_COMMIT' ? { preview: args.preview } : {}) }
      case 'WORKFLOW_ROLLBACK':
        return { workflowId: args.workflowId, project: args.projectCode, restoreVersionId: args.versionId, restoreVersion: args.targetVersion,
          targetGraphSha256: args.targetGraphSha256, replacesActiveVersionId: args.activeVersionId, baseRevision: args.baseRevision }
      case 'PAGE_ASSISTANT_SYNC':
        return { workflowId: args.workflowId, workflowActiveVersionId: args.workflowActiveVersionId, project: args.projectCode,
          target: args.targetExists ? { agentId: args.agentId, agentKeySlug: args.agentKeySlug, baseRevision: args.baseRevision } : 'CREATE',
          modelInstanceId: args.modelInstanceId, replaceWorkflowId: args.replaceWorkflowId }
      case 'HTTP_API_WRITE':
        return { pathParams: args.pathParams ?? {}, queryParams: args.queryParams ?? {}, body: args.body ?? null }
      default:
        return args.input
    }
  })

  return {
    reviewReady, reviewInput, isAgentPublication, isKnowledgeSettings, isWorkflowPublication,
    businessReview, activityReview, knowledgeReview, workflowDefinition, publicationIdentity, publicationVisibility, publicationRoles,
  }
}
