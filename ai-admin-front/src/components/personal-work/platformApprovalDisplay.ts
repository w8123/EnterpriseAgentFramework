import type { PlatformAiApproval } from '@/api/platformAiApprovals'

export function requiresRiskConfirmation(approval: PlatformAiApproval) {
  const operation = approval.arguments?.operation
  return approval.action === 'MEMORY_ERASURE_REQUEST'
    || approval.action === 'KNOWLEDGE_DELETE'
    || approval.action === 'KNOWLEDGE_IMPORT_CANCEL'
    || approval.action === 'EMBED_CHANGE' && operation === 'DELETE_PAGE'
    || approval.action === 'SKILL_VERSION_GOVERNANCE' && operation === 'REVOKE'
    || approval.action === 'AUTOMATION_CHANGE' && operation === 'ARCHIVE'
    || operation === 'DELETE'
}

export function approvalDisplay(approval: PlatformAiApproval | null) {
  const args = approval?.arguments ?? {}
  switch (approval?.action) {
    case 'ACTIVITY_INSIGHT_GENERATE': return {
      title: '审核主动感知归纳',
      kind: '项目编码',
      note: '执行时将根据员工操作重新归纳常用流程和易错步骤，更新建议并清理不再匹配的未采纳建议。采集设置或既有归纳结果变化后须重新申请。',
      input: '统计参数、采集设置和既有归纳摘要',
      operation: '',
    }
    case 'REGISTRY_ENROLLMENT': return {
      title: '审核首次注册授权',
      kind: '项目编码',
      note: '批准后，当前 AI 连接可为新项目创建待接入记录并签发令牌，也可为已有待接入项目重新签发。重新签发会使原令牌失效。新令牌在 72 小时内可成功使用一次。',
      input: '完整输入',
      operation: '',
    }
    case 'KNOWLEDGE_SETTINGS_WRITE': return {
      title: '审核知识库设置',
      kind: '知识库',
      note: '保存使用你的平台权限，会影响之后的检索。当前设置或资源归属变化后须重新申请；保存不会自动重新解析文件。',
      input: '完整修改前后设置',
      operation: '',
    }
    case 'WORKFLOW_PUBLISH': return {
      title: '审核 Workflow 发布',
      kind: 'Workflow',
      note: '发布使用你的平台权限，会替换 Workflow 的线上版本。完整定义、固定后的业务契约或当前线上版本变化后，须重新申请审核。',
      input: '完整定义与本次发布的 GraphSpec',
      operation: '',
    }
    case 'AGENT_PUBLISH': return {
      title: '审核 Agent 发布',
      kind: 'Agent',
      note: '发布使用你的平台权限，会替换 Agent 的线上配置，并固定下方列出的业务能力和 Workflow 版本。配置或版本变化后须重新申请审核。',
      input: '配置快照与本次固定的 Workflow 版本',
      operation: '',
    }
    case 'PAGE_ASSISTANT_SYNC': return {
      title: '审核同步到页面副驾驶',
      kind: 'Workflow',
      note: '同步使用你的平台权限，会为项目页面副驾驶生成新的线上配置并接入此页面助手；草稿保持不变。页面副驾驶或页面助手线上版本变化后须重新申请审核。',
      input: '冻结的同步目标',
      operation: '',
    }
    case 'WORKFLOW_ROLLBACK': return {
      title: '审核 Workflow 回滚',
      kind: 'Workflow',
      note: '回滚使用你的平台权限，会把下方历史版本恢复为线上版本，当前线上版本被替换；工作副本保持不变。线上版本或工作副本变化后须重新申请审核。',
      input: '冻结的回滚目标',
      operation: '',
    }
    case 'KNOWLEDGE_IMPORT_COMMIT': return {
      title: '审核知识库文件入库',
      kind: '知识库文件',
      note: '入库使用你的平台权限，会把下方已解析的文件按预览切片写入知识库，之后的检索可以命中这些内容。任务或切片预览变化后须重新申请审核。',
      input: '冻结的导入任务',
      operation: '',
    }
    case 'KNOWLEDGE_IMPORT_CANCEL': return {
      title: '审核取消知识库导入',
      kind: '知识库文件',
      note: '取消使用你的平台权限，会停止这个导入任务并丢弃已上传的原件，需要重新上传才能再次导入。任务已进入索引或已结束时不会执行。',
      input: '冻结的导入任务',
      operation: '',
    }
    case 'SKILL_VERSION_GOVERNANCE': {
      const operation = ({ REVIEW: '评审', PUBLISH: '发布', SET_DEFAULT: '设为默认', DEPRECATE: '弃用', REVOKE: '撤销' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核 Skill 版本${operation}`,
        kind: 'Skill',
        note: (args.operation === 'REVOKE' ? '撤销使用你的平台权限，绑定此版本的 Agent 将不能再加载它，且不能恢复。'
          : args.operation === 'REVIEW' ? '评审使用你的平台权限和你的账号名记录评审人；包内容、风险报告或版本状态变化后须重新申请审核。'
          : '操作使用你的平台权限，会改变绑定此 Skill 的 Agent 可加载的版本；包内容、版本状态或默认版本变化后须重新申请审核。'),
        input: '冻结的 Skill 版本',
        operation,
      }
    }
    case 'TOOL_ACL_CHANGE': {
      const operation = ({ CREATE: '新建', UPDATE: '修改', TOGGLE: '启停', DELETE: '删除', BATCH_GRANT: '批量授权' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核调用权限规则${operation}`,
        kind: '调用权限规则',
        note: '修改使用你的平台权限，会改变哪些角色的 Agent 可以调用哪些工具。规则在审核前被他人改动时不会执行，须重新申请。',
        input: '冻结的调用权限规则',
        operation,
      }
    }
    case 'BUSINESS_SYSTEM_CHANGE': {
      const operation = ({ CREATE: '新建', UPDATE: '修改', REGISTRY_CREDENTIAL: '注册凭据替换', DELETE: '删除' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核业务系统${operation}`,
        kind: '业务系统',
        note: (args.operation === 'DELETE' ? '删除使用你的平台权限，会移除业务系统及其扫描出的接口、分组和注册凭据。项目编码不能复用。受保护的引用或授权未处理时不会执行。'
          : args.operation === 'REGISTRY_CREDENTIAL' ? '替换使用你的平台权限，业务系统之后用新的 AppKey/AppSecret 注册。审核单不包含密钥，只显示指纹；执行时 AI 须再次提供同一个密钥。'
          : '修改使用你的平台权限，会改变 Agent 通过此业务系统可以访问的内容。业务系统在审核前被他人改动时不会执行，须重新申请。'),
        input: '冻结的业务系统配置与修改',
        operation,
      }
    }
    case 'MODEL_INSTANCE_CHANGE': {
      const operation = ({ CREATE: '新建', UPDATE: '修改', ARCHIVE: '归档' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核模型实例${operation}`,
        kind: '模型实例',
        note: (args.operation === 'ARCHIVE' ? '归档使用你的平台权限，绑定这个模型的 Agent、Workflow 和知识库将不能再调用它。实例在审核前被改动时不会执行。'
          : '修改使用你的平台权限，会改变绑定此模型的 Agent 调用哪个提供商、地址和密钥。审核单不包含新密钥，只显示指纹；执行时 AI 须再次提供同样的密钥。实例在审核前被改动时不会执行。'),
        input: '冻结的模型实例与修改',
        operation,
      }
    }
    case 'MODEL_PROVIDER_ACCOUNT_CHANGE': {
      const operation = ({ CREATE: '新建', UPDATE: '修改', DELETE: '删除', CREATE_INSTANCES: '批量接入模型' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核提供商账号${operation}`,
        kind: '提供商账号',
        note: (args.operation === 'DELETE' ? '删除使用你的平台权限，账号的地址和密钥将被移除，不能恢复；仍有模型引用时不会执行。'
          : args.operation === 'CREATE_INSTANCES' ? '接入使用你的平台权限，会在这个账号下新建平台级模型实例，已接入的模型会被跳过。账号在审核前被改动时不会执行。'
          : '提供商账号是平台级的，地址和密钥对引用它的所有项目的模型生效。审核单不包含新密钥，只显示指纹；执行时 AI 须再次提供同样的密钥。账号在审核前被改动时不会执行。'),
        input: '冻结的提供商账号与修改',
        operation,
      }
    }
    case 'MCP_PUBLICATION_CHANGE': {
      const operation = ({ PUBLISH: '发布', SUSPEND: '暂停', RESUME: '恢复', ARCHIVE: '归档', ROLLBACK: '回滚', EMPLOYEE_ACCESS: '员工接入修改', CLIENT_UPDATE: '客户端修改', CLIENT_REVOKE: '客户端吊销' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核 MCP 发布变更（${operation}）`,
        kind: 'MCP 发布',
        note: (String(args.operation).startsWith('CLIENT_') ? '修改使用你的平台权限，会改变这个外部客户端能否调用、能调用哪些工具。客户端在审核前被改动时不会执行。'
          : args.operation === 'EMPLOYEE_ACCESS' ? '修改使用你的平台权限，会改变员工能否用自己的 AI 工具接入这个发布，以及写操作是否需要审批。'
          : '变更使用你的平台权限，会立即改变外部 AI 客户端能看到和调用的工具。发布条目、修订或检查结果在审核前变化时不会执行。'),
        input: '冻结的 MCP 发布与变更',
        operation,
      }
    }
    case 'AUTOMATION_CHANGE': {
      const operation = ({ CREATE: '新建', UPDATE: '修改', RESUME: '恢复', ARCHIVE: '归档' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核自动化${operation}`,
        kind: '自动化',
        note: (args.operation === 'ARCHIVE' ? '归档使用你的平台权限，自动化将不再运行，且不能恢复。'
          : '自动化启用后，按生效版本的授权和身份策略无人值守运行。执行时按审核时的修订提交，自动化在审核前被改动时不会执行。'),
        input: '冻结的自动化与新配置',
        operation,
      }
    }
    case 'RUN_REPLAY': return {
      title: '审核运行重放',
      kind: '运行',
      note: '重放会用下面的输入再次执行这次运行的已发布 Agent 版本，并以你的身份运行；Agent 的工具可能产生真实的业务副作用。',
      input: '冻结的原运行与重放输入',
      operation: '',
    }
    case 'HTTP_API_CONNECTION_CHANGE': {
      const operation = ({ SAVE_OVERRIDE: '修改', SAVE_PROJECT_DEFAULT: '项目默认修改', REMOVE_OVERRIDE: '改回项目默认' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核 API 连接${operation}`,
        kind: 'HTTP API',
        note: '修改使用你的平台权限，之后这个 API（或使用项目默认连接的所有 API）的调用会发往下面的地址并携带所列凭据，请确认地址可信。执行时按审核时的修订提交，连接在审核前被改动时不会执行。',
        input: '完整输入',
        operation,
      }
    }
    case 'IDENTITY_MAPPING_CHANGE': {
      const operation = '保存业务系统账号身份'
      return {
        title: `审核${operation}`,
        kind: '业务用户',
        note: '请核对业务用户、所属系统、账号和角色。执行时会再次检查账号身份，信息已变化时不会执行。',
        input: '完整输入',
        operation,
      }
    }
    case 'KNOWLEDGE_DELETE': return {
      title: (args.operation === 'DELETE_BASE' ? '审核删除知识库' : '审核删除知识库文件'),
      kind: '知识库',
      note: (args.operation === 'DELETE_BASE' ? '删除使用你的平台权限，知识库连同下面所有文件、切片和向量一起删除，无法撤销；用到它的 Workflow 将检索不到内容。文件清单在审核前变化时不会执行。' : '删除使用你的平台权限，文件连同它的切片和向量一起删除，无法撤销。文件在审核前变化时不会执行。'),
      input: '完整输入',
      operation: '',
    }
    case 'CAPABILITY_CHANGE_REVIEW': {
      const operation = ({ APPLY: '采纳', IGNORE: '忽略', ROLLBACK: '回滚' } as Record<string, string>)[String(args.action)] ?? ''
      return {
        title: `审核能力变更${operation}`,
        kind: '能力',
        note: '评审使用你的平台权限。采纳或回滚会改变 Agent 和 Workflow 调用这个能力时的契约，请先看下面的引用影响面。变更状态或影响面在审核前变化时不会执行。',
        input: '完整输入',
        operation,
      }
    }
    case 'EMBED_CHANGE': return {
      title: (args.operation === 'DELETE_PAGE' ? '审核删除嵌入页面' : '审核修改嵌入接入策略'),
      kind: (args.operation === 'DELETE_PAGE' ? '嵌入页面' : '接入策略'),
      note: (args.operation === 'DELETE_PAGE' ? '删除使用你的平台权限，页面连同它的页面动作、会话和对话记录一起删除，无法撤销。页面或动作在审核前变化时不会执行。' : '修改使用你的平台权限，之后只有下面列出的来源域名和 Agent 能打开嵌入式对话，请确认域名可信。策略在审核前被改动时不会执行。'),
      input: '完整输入',
      operation: '',
    }
    case 'WORKFLOW_CREDENTIAL_CHANGE': return {
      title: (args.operation === 'DISABLE' ? '审核停用 Workflow 凭据' : '审核修改 Workflow 凭据'),
      kind: '凭据',
      note: (args.operation === 'DISABLE' ? '停用使用你的平台权限，所有引用这个凭据的连接和 Workflow 调用会立即失败。凭据在审核前变化时不会执行。' : '修改使用你的平台权限，之后引用这个凭据的调用按新设置认证；审核单只保存新密钥的指纹，执行时 AI 必须提供同一密钥。凭据在审核前变化时不会执行。'),
      input: '完整输入',
      operation: '',
    }
    case 'MEMORY_ERASURE_REQUEST': return {
      title: '审核跨域记忆删除',
      kind: '运行时用户',
      note: '批准后会以你的合规管理权限创建删除请求，永久删除这个运行时用户在所有数据域的记忆，不可恢复。各数据域的人工证据仍需你在控制台提交。',
      input: '完整输入',
      operation: '',
    }
    case 'AGENT_WORKFLOW_PUBLISH': return {
      title: (args.operation === 'KNOWLEDGE_QA' ? '审核给 Agent 挂知识问答并发布' : '审核 Agent 更新到最新 Workflow 版本'),
      kind: 'Agent',
      note: (args.operation === 'KNOWLEDGE_QA' ? '批准后会以你的权限创建知识问答 Workflow 并发布新的 Agent 线上配置，Agent 立即用新配置回答。Agent 线上配置或 Workflow 版本在审核前变化时不会执行。' : '批准后会以你的权限发布新的 Agent 线上配置，把下列 Workflow 换成最新发布版本，Agent 立即生效。Agent 线上配置或 Workflow 版本在审核前变化时不会执行。'),
      input: '完整输入',
      operation: '',
    }
    case 'PAGE_WORKFLOW_DELIVERY': return {
      title: '审核页面 Workflow 交付',
      kind: '任务',
      note: '批准后会以你的权限发布这个页面 Workflow，填了 Agent 时还会发布新的 Agent 线上配置。任务有了更新的工程结果时不会执行。',
      input: '完整输入',
      operation: '',
    }
    case 'AGENT_LIFECYCLE_CHANGE': {
      const operation = ({ ENABLE: '启用', DISABLE: '停用', DELETE: '删除' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核${operation} Agent`,
        kind: 'Agent',
        note: (args.operation === 'DELETE' ? '删除使用你的平台权限，Agent 及其配置版本将被移除，不能恢复；嵌入它的页面和自动化将无法再调用。Agent 在审核前被改动时不会执行。'
          : args.operation === 'DISABLE' ? '停用使用你的平台权限，用户将不能再使用这个 Agent，可以再次启用。Agent 在审核前被改动时不会执行。'
          : '启用使用你的平台权限，可见范围内的用户将可以使用这个 Agent 的线上配置。Agent 在审核前被改动时不会执行。'),
        input: '完整输入',
        operation,
      }
    }
    case 'BUSINESS_INDEX_CHANGE': return {
      title: (args.operation === 'DELETE' ? '审核删除业务数据索引' : '审核业务数据索引修改'),
      kind: '业务数据索引',
      note: (args.operation === 'DELETE' ? '删除会移除业务数据索引及其全部记录，无法恢复。索引定义在审核前被改动时不会执行。'
        : '修改将使用你的平台权限。SDK 同步允许项目新增、更新和删除记录，SDK 搜索允许获取候选 ID。修改已有记录的字段、模板或向量模型会触发重建。请核对以下变更。'),
      input: '完整输入',
      operation: '',
    }
    case 'ACCOUNT_CHANGE': {
      const operation = ({ UPDATE_USER: '账号修改', REVOKE_SESSIONS: '强制下线', REPLACE_GRANTS: '角色授权替换', CREATE_ROLE: '新建角色', UPDATE_ROLE: '角色修改' } as Record<string, string>)[String(args.operation)] ?? ''
      return {
        title: `审核${operation}`,
        kind: (args.operation === 'CREATE_ROLE' || args.operation === 'UPDATE_ROLE' ? '角色' : '账号'),
        note: '变更使用你的平台管理员权限，会改变别人能登录什么、能做什么。AI 不能借此修改你自己的账号、授权或你持有的角色；账号、授权或角色在审核前被改动时不会执行。',
        input: '完整输入',
        operation,
      }
    }
    case 'KNOWLEDGE_CHUNK_CHANGE': return {
      title: (args.operation === 'TOGGLE' ? '审核知识切片启停' : '审核知识切片改写'),
      kind: '知识切片',
      note: '修改使用你的平台权限，之后检索到这个切片的 Agent 会看到新内容（停用后不再检索到）。切片在审核前被改动时不会执行；改写正文后会自动重新向量化并更新语义检索。',
      input: '冻结的知识切片',
      operation: '',
    }

    case 'HTTP_API_WRITE':
    case 'BUSINESS_METHOD_WRITE': return {
      title: '审核 AI 业务写入',
      kind: approval?.action === 'HTTP_API_WRITE' ? 'HTTP API' : '业务方法',
      note: approval?.action === 'HTTP_API_WRITE' ? '调用使用 API 配置的连接身份，不会携带你的业务用户身份。' : '调用使用项目测试身份，不会携带你的业务用户身份。',
      input: '完整输入',
      operation: '',
    }
    default: return {
      title: '审核平台操作', kind: approval?.action || '平台操作',
      note: '无法核对这项操作的完整审核内容，请勿批准。',
      input: '操作内容', operation: '',
    }
  }
}

export function approvalSubject(approval: PlatformAiApproval) {
  if (approval.action === 'ACTIVITY_INSIGHT_GENERATE') return `重新归纳员工操作 · ${approval.subject.replace(/^ACTIVITY_INSIGHT:/, '')}`
  if (approval.action === 'REGISTRY_ENROLLMENT') return `首次注册授权 ${approval.subject.replace(/^REGISTRY_ENROLLMENT:/, '')}`
  if (approval.action === 'KNOWLEDGE_SETTINGS_WRITE') return `修改知识库设置 ${approval.subject.replace(/^KNOWLEDGE:/, '')}`
  if (approval.action === 'WORKFLOW_PUBLISH') return `发布 Workflow ${approval.subject.replace(/^WORKFLOW:/, '')}`
  if (approval.action === 'HTTP_API_WRITE') return `HTTP API #${approval.subject.replace('HTTP_API:', '')}`
  if (approval.action === 'AGENT_PUBLISH') return `发布 Agent ${approval.subject.replace(/^AGENT:/, '')}`
  if (approval.action === 'TOOL_ACL_CHANGE') return `调用权限规则 ${approval.subject === 'TOOL_ACL:NEW' ? '新建' : approval.subject === 'TOOL_ACL:BATCH' ? '批量授权' : approval.subject.replace(/^TOOL_ACL:/, '#')}`
  if (approval.action === 'AGENT_WORKFLOW_PUBLISH') return `Agent ${approval.subject.replace(/^AGENT:/, '')} 线上配置`
  if (approval.action === 'PAGE_WORKFLOW_DELIVERY') return `页面 Workflow 交付 ${approval.subject.replace(/^PAGE_WORKFLOW_TASK:/, '')}`
  if (approval.action === 'MEMORY_ERASURE_REQUEST') return `跨域记忆删除 ${approval.subject.replace(/^MEMORY_ERASURE:/, '')}`
  if (approval.action === 'WORKFLOW_CREDENTIAL_CHANGE') return `Workflow 凭据 #${approval.subject.replace(/^WORKFLOW_CREDENTIAL:/, '')}`
  if (approval.action === 'EMBED_CHANGE') return approval.subject.startsWith('EMBED_PAGE:')
    ? `删除嵌入页面 #${approval.subject.replace(/^EMBED_PAGE:/, '')}` : `嵌入接入策略 #${approval.subject.replace(/^EMBED_POLICY:/, '')}`
  if (approval.action === 'CAPABILITY_CHANGE_REVIEW') return `能力变更 ${approval.subject.replace(/^CAPABILITY_CHANGE:/, '').replace(/:(\d+)$/, ' #$1')}`
  if (approval.action === 'KNOWLEDGE_DELETE') return approval.subject.startsWith('KNOWLEDGE_BASE:')
    ? `删除知识库 ${approval.subject.replace(/^KNOWLEDGE_BASE:/, '')}` : `删除知识库文件 ${approval.subject.replace(/^KNOWLEDGE_FILE:/, '')}`
  if (approval.action === 'IDENTITY_MAPPING_CHANGE') return `业务用户 #${approval.arguments?.targetId} 的账号身份`
  if (approval.action === 'HTTP_API_CONNECTION_CHANGE') return `API 连接 #${approval.subject.replace(/^HTTP_API:/, '')}`
  if (approval.action === 'AGENT_LIFECYCLE_CHANGE') return `Agent ${approval.subject.replace(/^AGENT:/, '')} 启停或删除`
  if (approval.action === 'BUSINESS_INDEX_CHANGE') return `业务数据索引 ${approval.subject.replace(/^BUSINESS_INDEX:/, '')}`
  if (approval.action === 'KNOWLEDGE_CHUNK_CHANGE') return `知识切片 ${approval.subject.replace(/^KNOWLEDGE_CHUNK:/, '#')}`
  if (approval.action === 'RUN_REPLAY') return `重放运行 ${approval.subject.replace(/^RUN:/, '')}`
  if (approval.action === 'ACCOUNT_CHANGE') return approval.subject === 'PLATFORM_ROLE:NEW' ? '新建角色'
    : approval.subject.startsWith('PLATFORM_ROLE:') ? `角色 #${approval.subject.replace(/^PLATFORM_ROLE:/, '')}` : `账号 #${approval.subject.replace(/^PLATFORM_USER:/, '')}`
  if (approval.action === 'AUTOMATION_CHANGE') return `自动化 ${approval.subject === 'AUTOMATION:NEW' ? '新建' : approval.subject.replace(/^AUTOMATION:/, '')}`
  if (approval.action === 'MCP_PUBLICATION_CHANGE') return `MCP 发布 #${approval.subject.replace(/^MCP_PUBLICATION:/, '')}`
  if (approval.action === 'MODEL_PROVIDER_ACCOUNT_CHANGE') return `提供商账号 ${approval.subject === 'MODEL_PROVIDER_ACCOUNT:NEW' ? '新建' : approval.subject.replace(/^MODEL_PROVIDER_ACCOUNT:/, '')}`
  if (approval.action === 'MODEL_INSTANCE_CHANGE') return `模型实例 ${approval.subject === 'MODEL_INSTANCE:NEW' ? '新建' : approval.subject.replace(/^MODEL_INSTANCE:/, '')}`
  if (approval.action === 'BUSINESS_SYSTEM_CHANGE') return `业务系统 ${approval.subject === 'BUSINESS_SYSTEM:NEW' ? '新建' : approval.subject.replace(/^BUSINESS_SYSTEM:/, '#')}`
  if (approval.action === 'SKILL_VERSION_GOVERNANCE') return `Skill 版本操作 ${approval.subject.replace(/^SKILL:(\d+):VERSION:(\d+)$/, 'Skill #$1 版本 #$2')}`
  if (approval.action === 'KNOWLEDGE_IMPORT_COMMIT') return `知识库文件入库 ${approval.subject.replace(/^KNOWLEDGE_IMPORT_JOB:/, '')}`
  if (approval.action === 'KNOWLEDGE_IMPORT_CANCEL') return `取消知识库导入 ${approval.subject.replace(/^KNOWLEDGE_IMPORT_JOB:/, '')}`
  if (approval.action === 'WORKFLOW_ROLLBACK') return `回滚 Workflow ${approval.subject.replace(/^WORKFLOW:/, '')}`
  if (approval.action === 'PAGE_ASSISTANT_SYNC') return `同步页面助手 ${approval.subject.replace(/^WORKFLOW:/, '')} 到页面副驾驶`
  return approval.subject
}
