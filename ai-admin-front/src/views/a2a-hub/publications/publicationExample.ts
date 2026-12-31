import type { A2aPublication, A2aPublicationRevision } from '@/types/a2aHub'

export function conformanceLabel(value?: string) {
  return ({ NOT_RUN: '未执行', PASSED: '已通过', FAILED: '未通过' } as Record<string, string>)[value || ''] || value || '未知'
}

export function publicationExample(
  publication?: Pick<A2aPublication, 'status' | 'publicHost' | 'currentRevisionId'>,
  revision?: Pick<A2aPublicationRevision, 'id' | 'status' | 'publicOrigin' | 'protocolVersion'> | null,
) {
  if (publication?.status !== 'PUBLISHED' || revision?.status !== 'PUBLISHED'
      || publication.currentRevisionId !== revision.id) return ''
  const origin = revision.publicOrigin || 'https://' + publication.publicHost
  return [
    '# 1. 获取当前主机发布的 Agent Card',
    'curl -sS "' + origin + '/.well-known/agent-card.json"',
    '',
    '# 2. 在本地设置 A2A_API_KEY。新消息使用新编号，重试同一消息请保留原编号。',
    'curl -sS -X POST "' + origin + '/a2a/v1/message:send" \\',
    '  --header "Content-Type: application/json" \\',
    '  --header "A2A-Version: ' + revision.protocolVersion + '" \\',
    '  --header "X-ReachAI-A2A-Key: $A2A_API_KEY" \\',
    '  --data \'{"message":{"messageId":"example-001","role":"ROLE_USER","parts":[{"text":"你好，请协助处理任务"}]}}\'',
  ].join('\n')
}
