const policyFields = new Set(['allowedTenantIds', 'permissionRoles', 'confirmPageActions', 'irreversibleMode'])

export function readConfigObject(text: string, label: string) {
  let parsed
  try {
    parsed = JSON.parse(text.trim() || '{}')
  } catch {
    throw new Error(label + ' JSON 格式无效')
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new Error(label + '需要 JSON 对象')
  return parsed as Record<string, unknown> & { managedExecutor?: { enabled?: boolean; executorProvider?: string } }
}

export function withAgentPolicy(configJson: string, policyJson: string) {
  const root = readConfigObject(configJson, '扩展配置')
  const policy = readConfigObject(policyJson, '自定义策略')
  for (const key of Object.keys(policy)) {
    if (!policyFields.has(key)) throw new Error('自定义策略不支持字段「' + key + '」，请只填写策略内容')
  }
  if (Object.keys(policy).length) root.policy = policy
  else delete root.policy
  return root
}
