export type PromptMessageRole = 'system' | 'user' | 'assistant'

export interface PromptMessageItem {
  role: PromptMessageRole
  content: string
}

export interface PromptTemplateSummary {
  templateId?: number
  resourceActions?: string[]
  projectCode: string
  promptKey: string
  name: string
  description: string | null
  latestVersion: number
  labels: Record<string, number>
  status: string
  updatedBy: string | null
  updatedAt: string | null
}

export interface PromptVersionView {
  templateId?: number
  projectCode: string
  promptKey: string
  name: string
  version: number
  resolvedLabel: string | null
  labels: Record<string, number>
  systemTemplate: string | null
  userTemplate: string | null
  messagesTemplate: PromptMessageItem[] | null
  variablesSchema: Record<string, unknown> | null
  modelAlias: string | null
  modelOptions: Record<string, unknown> | null
  outputSchema: Record<string, unknown> | null
  commitMessage: string | null
  contentDigest: string
  createdBy: string | null
  createdAt: string | null
}

export interface RenderedPromptView {
  projectCode: string
  promptKey: string
  version: number
  resolvedLabel: string | null
  contentDigest: string
  modelAlias: string | null
  modelOptions: Record<string, unknown> | null
  outputSchema: Record<string, unknown> | null
  systemPrompt: string | null
  userPrompt: string | null
  messages: PromptMessageItem[]
  resolvedVariables: Record<string, unknown>
}

export interface PromptVersionDiffView {
  projectCode: string
  promptKey: string
  fromVersion: number
  toVersion: number
  changed: boolean
  systemTemplateChanged: boolean
  userTemplateChanged: boolean
  variablesSchemaChanged: boolean
  modelAliasChanged: boolean
  outputSchemaChanged: boolean
  fromDigest: string
  toDigest: string
  changedFields: string[]
  fromSnapshot: Record<string, unknown>
  toSnapshot: Record<string, unknown>
}

export interface PublishPromptPayload {
  projectId?: number | null
  projectCode: string
  promptKey: string
  name?: string
  description?: string | null
  systemTemplate?: string | null
  userTemplate?: string | null
  messagesTemplate?: PromptMessageItem[] | null
  variablesSchema?: Record<string, unknown> | null
  modelAlias?: string | null
  modelOptions?: Record<string, unknown> | null
  outputSchema?: Record<string, unknown> | null
  commitMessage?: string | null
  labels?: string[]
}

export interface RenderPromptPayload {
  projectCode: string
  version?: number | null
  label?: string | null
  variables?: Record<string, unknown>
}
