import { controlRequest } from './request'
import { platformSessionId } from '@/auth/platformSession'
import { readWorkbenchConnections, type WorkbenchConnection } from '@/views/me/myWorkbench'

export interface PersonalConversation {
  id: string
  sessionId: string
  title: string
  preview: string
  projectCode: string
  agentId: string
  agentName: string
  updatedAt: string
  source: 'EMBED' | 'PORTAL'
}

export interface PersonalConversationPage {
  items: PersonalConversation[]
  total?: number | null
  nextBefore?: string | null
  available: string[]
}

export interface ConversationHistory {
  conversation: PersonalConversation
  messages: { id: string; role: 'assistant' | 'user'; text: string; createdAt: string }[]
  nextBefore?: string | null
  revision: string
  canResume: boolean
  reason: string
}

const path = '/api/me/conversations'

// A directory request carries both credentials. Never put a bearer value into a URL, route or history item.
function headers(connections?: WorkbenchConnection[], projectCode?: string) {
  const current = connections ?? readWorkbenchConnections(platformSessionId.value)
  const tokens = current.filter(connection => !connection.expired &&
    (!projectCode || connection.profile.projectCode === projectCode)).map(connection => connection.token)
  return { 'X-ReachAI-Employee-Sessions': tokens.join(',') }
}

export { headers as employeeSessionHeaders }

export async function listPersonalConversations(
  query: { projectCode?: string; q?: string; before?: string; limit?: number
    updatedFrom?: number; updatedUntil?: number; matchAll?: boolean; includeTotal?: boolean } = {},
  signal?: AbortSignal, connections?: WorkbenchConnection[],
): Promise<PersonalConversationPage> {
  const { data } = await controlRequest.get<PersonalConversationPage>(path, {
    params: query, headers: headers(connections, query.projectCode), signal, errorFeedback: 'local',
  })
  return data
}

export async function getPersonalConversation(
  id: string, connections: WorkbenchConnection[], signal?: AbortSignal, before?: string,
): Promise<ConversationHistory> {
  const { data } = await controlRequest.get<ConversationHistory>(path + '/' + encodeURIComponent(id), {
    params: { before }, headers: headers(connections), signal, errorFeedback: 'local',
  })
  return data
}

export async function resumePersonalConversation(
  detail: ConversationHistory, connection: WorkbenchConnection, assistantToken: string, signal?: AbortSignal,
) {
  await controlRequest.post(path + '/' + encodeURIComponent(detail.conversation.id) + '/resume',
    { revision: detail.revision }, {
      headers: { ...headers([connection]), 'X-ReachAI-Assistant-Token': assistantToken },
      signal, errorFeedback: 'local',
    })
  return detail.conversation.sessionId
}
