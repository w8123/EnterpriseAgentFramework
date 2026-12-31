export type AutomationStatus = 'DRAFT' | 'ACTIVE' | 'PAUSED' | 'COMPLETED' | 'ARCHIVED'
export type AutomationTargetType = 'AGENT' | 'WORKFLOW'
export type AutomationTriggerType = 'CRON' | 'ONCE' | 'WEBHOOK'
export type AutomationWebhookAuthMode = 'BEARER' | 'HMAC_SHA256'
export type AutomationMisfirePolicy = 'SKIP' | 'FIRE_ONCE' | 'CATCH_UP'
export type AutomationConcurrencyPolicy = 'SKIP' | 'QUEUE' | 'ALLOW'
export type AutomationOccurrenceStatus =
  | 'PENDING'
  | 'RETRY'
  | 'LEASED'
  | 'RUNNING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'DEAD'
  | 'CANCELLED'
  | 'SKIPPED'
  | 'REVIEW'
  | 'REVIEWED'

export interface AutomationTargetCommand {
  type: AutomationTargetType
  id: string
  versionId: number
}

export interface AutomationScheduleCommand {
  type: AutomationTriggerType
  cronExpression?: string
  fireAt?: string
  timeZone: string
  misfirePolicy: AutomationMisfirePolicy
  misfireGraceSeconds: number
  maxCatchUp: number
}

export interface AutomationExecutionPolicyCommand {
  requireEmployee?: boolean
  concurrencyPolicy: AutomationConcurrencyPolicy
  maxConcurrentRuns: number
  timeoutSeconds: number
  maxAttempts: number
  initialBackoffSeconds: number
  maxBackoffSeconds: number
}

export interface AutomationWebhookConfigCommand {
  authMode: AutomationWebhookAuthMode
  payloadMapping?: Record<string, string>
  rotateSecret?: boolean
}

export interface AutomationWebhookConfigView {
  endpointPath: string
  authMode: AutomationWebhookAuthMode
  secretHint?: string | null
  payloadMapping: Record<string, string>
}

export interface AutomationUpsertCommand {
  name: string
  description?: string
  tenantId?: string
  projectId?: number
  projectCode: string
  expectedRevision?: number
  draftVersionId?: number
  reauthorize?: boolean
  activate: boolean
  target: AutomationTargetCommand
  schedule: AutomationScheduleCommand
  executionPolicy: AutomationExecutionPolicyCommand
  input: Record<string, unknown>
  webhook?: AutomationWebhookConfigCommand
}

export interface AutomationSummary {
  reauthorizationRequired?: boolean
  automationKey: string
  name: string
  description?: string
  tenantId: string
  projectId?: number
  projectCode?: string
  status: AutomationStatus
  revision: number
  targetType?: AutomationTargetType
  targetId?: string
  targetVersionId?: number
  triggerType?: AutomationTriggerType
  scheduleLabel?: string
  timeZone?: string
  nextFireAt?: string
  lastFireAt?: string
  updatedAt?: string
  targetName?: string
  targetVersion?: string
  authorizedBy?: string
  requireEmployee?: boolean
  draftVersionId?: number
  lastStatus?: AutomationOccurrenceStatus
  lastRunAt?: string
  syncStatus?: string
  runningCount: number
  pendingCount: number
  reviewCount: number
  needsAttention: boolean
}

export interface AutomationVersion {
  id: number
  versionNo: number
  targetType: AutomationTargetType
  targetId: string
  targetVersionId: number
  targetSnapshot: Record<string, unknown>
  triggerType: AutomationTriggerType
  cronExpression?: string
  fireAt?: string
  timeZone: string
  misfirePolicy: AutomationMisfirePolicy
  misfireGraceSeconds: number
  maxCatchUp: number
  concurrencyPolicy: AutomationConcurrencyPolicy
  maxConcurrentRuns: number
  timeoutSeconds: number
  maxAttempts: number
  initialBackoffSeconds: number
  maxBackoffSeconds: number
  input: Record<string, unknown>
  principalType: string
  principalId: string
  fingerprintSha256: string
  createdBy?: string
  authorizedBy?: string
  requireEmployee?: boolean
  createdAt?: string
  webhook?: AutomationWebhookConfigView | null
}

export interface AutomationAttempt {
  id: number
  attemptNo: number
  status: string
  workerId?: string
  identityMode?: string
  identityReason?: string
  traceId?: string
  resultSummary?: string
  errorCode?: string
  errorMessage?: string
  startedAt?: string
  endedAt?: string
}

export interface AutomationReportDelivery {
  id: string
  status: 'GENERATED' | 'SUBMITTED' | 'DELIVERED' | 'FAILED' | 'UNKNOWN' | 'UNAVAILABLE'
  channel: 'EMPLOYEE_REPORT_BOX'
  recipient: string
  attempts: number
  retryAllowed: boolean
}

export interface AutomationOccurrence {
  deliveries?: AutomationReportDelivery[]
  id: number
  occurrenceKey: string
  automationKey: string
  automationVersionId: number
  sourceType: 'SCHEDULE' | 'MANUAL' | 'RETRY' | 'WEBHOOK'
  scheduledAt: string
  availableAt: string
  status: AutomationOccurrenceStatus
  attemptCount: number
  maxAttempts: number
  traceId?: string
  interactionId?: string
  errorCode?: string
  errorMessage?: string
  startedAt?: string
  completedAt?: string
  createdAt: string
  attempts: AutomationAttempt[]
  retryAllowed?: boolean
  reviewedBy?: string
  reviewNote?: string
}

export interface AutomationDetail {
  automation: AutomationSummary
  currentVersion?: AutomationVersion
  draftName?: string
  draftDescription?: string
  draftVersion?: AutomationVersion
  versions: AutomationVersion[]
  recentOccurrences: AutomationOccurrence[]
  issuedWebhookSecret?: string | null
}

export interface AutomationReadiness {
  enabled: boolean
  engine: string
  engineVersion: string
  clockOwnership: string
  executionOwnership: string
  timestampMode: string
  message: string
}

export interface AutomationPreview {
  actor: string
  engineReady: boolean
  identityStatus: string
  nextFireTimes: string[]
  target: {
    name?: string
    inputFields?: Record<string, string>
    requiredFields?: string[]
    fileOutput?: boolean
    employeeOnly?: boolean
    hasInteraction?: boolean
  }
}
