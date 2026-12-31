import { createRouter, createWebHistory } from 'vue-router'
import type { RouteLocationNormalizedLoaded, RouteRecordRaw } from 'vue-router'
import {
  PLATFORM_PERMISSION_ADMIN,
  PLATFORM_PERMISSION_A2A_HUB_READ,
  PLATFORM_PERMISSION_AGENT_DEBUG,
  PLATFORM_PERMISSION_AGENT_EVALUATE,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_AUTOMATION_READ,
  PLATFORM_PERMISSION_BUSINESS_USER_READ,
  PLATFORM_PERMISSION_KNOWLEDGE_READ,
  AI_USAGE_PERMISSIONS,
  PLATFORM_PERMISSION_MCP_HUB_READ,
  PLATFORM_PERMISSION_MEMORY_ERASURE_MANAGE,
  PLATFORM_PERMISSION_MODEL_MANAGE,
  PLATFORM_PERMISSION_MODEL_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_RUNOPS_READ,
  PLATFORM_PERMISSION_SKILL_READ,
  PLATFORM_PERMISSION_TOOL_ACL_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
} from '@/auth/platformAccess'
import { resolvePlatformNavigation } from '@/auth/platformNavigation'
import { platformSessionUser } from '@/auth/platformSession'
import { API_MARKET_PERMISSIONS, PROMPT_REGISTRY_PERMISSIONS } from '@/components/common/sidebarMenu'
import { firstRunCenterPath } from '@/views/runops/runCenterTabs'

/** 项目详情动态面包屑目标：从当前路由取 projectCode。 */
const toProjectDetail = (route: RouteLocationNormalizedLoaded) => ({
  path: `/registry/projects/${route.params.projectCode}`,
})

const resolveAgentEditorTitle = (route: RouteLocationNormalizedLoaded) => (
  route.params.id === 'new' ? '新建 Agent' : 'Agent 编辑'
)

export const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/Login.vue'),
    meta: { title: '登录', public: true },
  },
  {
    path: '/auth-unavailable',
    name: 'AuthUnavailable',
    component: () => import('@/views/AuthUnavailable.vue'),
    meta: { title: '登录状态验证不可用', public: true },
  },
  {
    // 员工业务门户：从业务系统的 AI 对话面板一键打开，连接员工业务系统工具与记忆。
    path: '/my/ai-tools',
    name: 'EmployeePortal',
    component: () => import('@/views/EmployeePortal.vue'),
    meta: { title: '业务 AI 工具', public: true },
  },
  {
    path: '/access-denied',
    name: 'AccessDenied',
    component: () => import('@/views/AccessDenied.vue'),
    meta: { title: '没有访问权限' },
  },
  {
    path: '/',
    component: () => import('@/views/layout/MainLayout.vue'),
    redirect: '/dashboard',
    children: [
      // ── 概览与引导 ──
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/dashboard/Dashboard.vue'),
        meta: { title: '概览', layoutMode: 'standard', hideBreadcrumb: true, compactSidebarOnNarrow: true, mobileSupported: true },
      },
      {
        path: 'getting-started',
        name: 'GettingStarted',
        component: () => import('@/views/getting-started/GettingStarted.vue'),
        meta: {
          title: '开始使用',
          layoutMode: 'standard',
          hideBreadcrumb: true,
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },
      {
        path: 'me',
        name: 'MyHome',
        component: () => import('@/views/me/MyWorkbench.vue'),
        meta: { title: '我的工作台', layoutMode: 'standard', hideBreadcrumb: true, mobileSupported: true },
      },

      // ── Agent 管理 ──
      {
        path: 'agent',
        name: 'AgentList',
        component: () => import('@/views/agent/AgentList.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: 'Agent' }],
          title: 'Agent',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_READ],
          projectScope: {
            permission: PLATFORM_PERMISSION_AGENT_READ,
            resourceLabel: 'Agent',
            authorizedCatalog: true,
            requiresProjectCode: false,
          },
        },
      },
      {
        path: 'agent/:id/edit',
        name: 'AgentEdit',
        component: () => import('@/views/agent/AgentEdit.vue'),
        meta: {
          title: resolveAgentEditorTitle,
          compactSidebar: true,
          breadcrumbActions: true,
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_READ],
          breadcrumb: [
            { title: 'AI 资产' },
            { title: 'Agent', to: { path: '/agent' } },
            { title: resolveAgentEditorTitle },
          ],
        },
      },
      {
        path: 'agent/:id/debug',
        name: 'AgentDebug',
        component: () => import('@/views/agent/AgentDebug.vue'),
        meta: {
          title: 'Agent 调试',
          layoutMode: 'edge-to-edge',
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_DEBUG],
          breadcrumb: [
            { title: 'AI 资产' },
            { title: 'Agent', to: { path: '/agent' } },
            { title: 'Agent 调试' },
          ],
        },
      },
      {
        path: 'api-market',
        name: 'ApiMarket',
        component: () => import('@/views/api/market/ApiMarket.vue'),
        meta: {
          title: 'API 市场',
          layoutMode: 'standard',
          breadcrumb: [{ title: 'AI 资产' }, { title: 'API 市场' }],
          anyPermissions: API_MARKET_PERMISSIONS,
        },
      },
      {
        path: 'skills',
        name: 'SkillCenter',
        component: () => import('@/views/skill/SkillCenter.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: 'Skill' }],
          title: 'Skill',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_SKILL_READ],
          projectScope: {
            permission: PLATFORM_PERMISSION_SKILL_READ,
            resourceLabel: 'Skill',
            authorizedCatalog: true,
            requiresProjectCode: false,
          },
        },
      },
      {
        path: 'skills/:skillId',
        name: 'SkillDetail',
        component: () => import('@/views/skill/SkillDetail.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: 'Skill', to: { path: '/skills' } }, { title: 'Skill 详情' }],
          title: 'Skill 详情',
          layoutMode: 'standard',
          activeMenu: '/skills',
          requiredPermissions: [PLATFORM_PERMISSION_SKILL_READ],
        },
      },
      {
        path: 'workflows',
        name: 'WorkflowList',
        component: () => import('@/views/workflow/WorkflowList.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: 'Workflow' }],
          title: 'Workflow',
          layoutMode: 'project-workbench',
          requiredPermissions: [PLATFORM_PERMISSION_WORKFLOW_READ],
          projectScope: {
            permission: PLATFORM_PERMISSION_WORKFLOW_READ,
            resourceLabel: 'Workflow',
            authorizedCatalog: true,
            requiresProjectCode: true,
          },
        },
      },
      {
        path: 'workflows/:workflowId/studio',
        name: 'WorkflowStudio',
        component: () => import('@/views/workflow/WorkflowStudio.vue'),
        meta: {
          title: 'Workflow 编排 Studio',
          layoutMode: 'studio',
          requiredPermissions: [PLATFORM_PERMISSION_WORKFLOW_READ],
        },
      },
      {
        path: 'prompts',
        name: 'PromptRegistry',
        component: () => import('@/views/prompt/PromptRegistry.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: '提示词库' }],
          title: '提示词库',
          layoutMode: 'standard',
          activeMenu: '/prompts',
          anyPermissions: PROMPT_REGISTRY_PERMISSIONS,
          projectScope: {
            permission: PROMPT_REGISTRY_PERMISSIONS,
            resourceLabel: '提示词库',
            authorizedCatalog: true,
            requiresProjectCode: true,
          },
        },
      },

      // ── 运行与治理 ──
      {
        path: 'runops',
        name: 'RunOpsList',
        component: () => import('@/views/runops/RunOpsList.vue'),
        meta: {
          title: '运行中心 · 运行记录',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '运行记录' }],
          requiredPermissions: [PLATFORM_PERMISSION_RUNOPS_READ],
          mobileSupported: true,
        },
      },
      {
        path: 'run-center',
        redirect: to => ({ path: firstRunCenterPath(platformSessionUser.value?.permissions), query: to.query, hash: to.hash }),
        meta: { layoutMode: 'standard' },
      },
      {
        path: 'runops/conversations',
        name: 'RunConversations',
        component: () => import('@/views/runops/RunConversations.vue'),
        meta: {
          title: '运行中心 · 对话',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '对话' }],
          requiredPermissions: [PLATFORM_PERMISSION_RUNOPS_READ],
          mobileSupported: true,
        },
      },
      {
        path: 'evolution',
        name: 'FlowEvolution',
        component: () => import('@/views/evolution/FlowEvolutionCenter.vue'),
        meta: {
          title: '流程改进',
          layoutMode: 'standard',
          activeMenu: '/evolution',
          breadcrumb: [{ title: '运行与治理' }, { title: '流程改进' }],
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_READ],
          mobileSupported: true,
        },
      },
      {
        path: 'usage',
        name: 'AiUsageOverview',
        component: () => import('@/views/usage/AiUsageOverview.vue'),
        meta: {
          title: 'AI 使用情况',
          layoutMode: 'standard',
          activeMenu: '/usage',
          breadcrumb: [{ title: '运行与治理' }, { title: 'AI 使用情况' }],
          anyPermissions: AI_USAGE_PERMISSIONS,
          mobileSupported: true,
        },
      },
      {
        path: 'automations',
        name: 'AutomationCenter',
        component: () => import('@/views/automation/AutomationCenter.vue'),
        meta: {
          title: '自动化中心',
          layoutMode: 'standard',
          activeMenu: '/automations',
          breadcrumb: [{ title: '运行与治理' }, { title: '自动化中心' }],
          requiredPermissions: [PLATFORM_PERMISSION_AUTOMATION_READ],
        },
      },
      {
        path: 'runops/evals',
        name: 'EvalOverview',
        component: () => import('@/views/runops/EvalOverview.vue'),
        meta: {
          title: '运行中心 · 评测',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '评测' }],
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_EVALUATE],
        },
      },
      {
        path: 'runops/evals/workflows/:id',
        name: 'WorkflowEval',
        component: () => import('@/views/runops/AgentEval.vue'),
        meta: {
          title: '工作流评测',
          targetType: 'WORKFLOW',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '评测', to: '/runops/evals' }, { title: '工作流评测' }],
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_EVALUATE],
        },
      },
      {
        path: 'runops/evals/:id',
        name: 'AgentEval',
        component: () => import('@/views/runops/AgentEval.vue'),
        meta: {
          title: 'Agent 评测',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '评测', to: '/runops/evals' }, { title: 'Agent 评测' }],
          requiredPermissions: [PLATFORM_PERMISSION_AGENT_EVALUATE],
        },
      },
      {
        path: 'runops/:traceId',
        name: 'RunOpsDetail',
        component: () => import('@/views/runops/RunOpsDetail.vue'),
        meta: {
          title: '运行详情',
          layoutMode: 'standard',
          activeMenu: '/run-center',
          breadcrumb: [{ title: '运行与治理' }, { title: '运行中心' }, { title: '运行记录', to: '/runops' }, { title: '运行详情' }],
          requiredPermissions: [PLATFORM_PERMISSION_RUNOPS_READ],
        },
      },

      // ── 知识库与业务数据索引 ──
      {
        path: 'knowledge',
        name: 'KnowledgeList',
        component: () => import('@/views/KnowledgeList.vue'),
        meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '知识库' }], title: '知识库', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ] },
      },
      {
        path: 'knowledge/:code',
        name: 'KnowledgeDetail',
        component: () => import('@/views/KnowledgeDetail.vue'),
        meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '知识库', to: { path: '/knowledge' } }, { title: '知识库详情' }], title: '知识库详情', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ] },
      },
      {
        path: 'knowledge/:code/file/:fileId',
        name: 'FileDetail',
        component: () => import('@/views/FileDetail.vue'),
        meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '知识库', to: { path: '/knowledge' } }, { title: '文件详情' }], title: '文件详情', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ] },
      },
      {
        path: 'biz-index',
        name: 'BizIndexList',
        component: () => import('@/views/BizIndexList.vue'),
        meta: { breadcrumb: [{ title: '智能化改造' }, { title: '项目管理', to: { path: '/registry/projects' } }, { title: '业务数据索引' }], title: '业务数据索引', layoutMode: 'standard', mobileSupported: true, requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ] },
      },
      {
        path: 'biz-index/:code',
        name: 'BizIndexDetail',
        component: () => import('@/views/BizIndexDetail.vue'),
        meta: { breadcrumb: [{ title: '智能化改造' }, { title: '项目管理', to: { path: '/registry/projects' } }, { title: '业务数据索引', to: (route: RouteLocationNormalizedLoaded) => ({ name: 'BizIndexList', query: { projectCode: route.query.projectCode, tenantId: route.query.tenantId } }) }, { title: '索引详情' }], title: '索引详情', layoutMode: 'standard', mobileSupported: true, requiredPermissions: [PLATFORM_PERMISSION_KNOWLEDGE_READ] },
      },

      // ── 平台资源：模型服务与沙箱 ──
      {
        path: 'model/instances',
        name: 'ModelInstances',
        component: () => import('@/views/model/ModelInstances.vue'),
        meta: { breadcrumb: [{ title: '平台资源' }, { title: '模型服务' }, { title: '模型中心' }], title: '模型中心', layoutMode: 'standard', activeMenu: '/model/instances', requiredPermissions: [PLATFORM_PERMISSION_MODEL_READ] },
      },
      {
        path: 'model/instances/:id',
        name: 'ModelInstanceDetail',
        component: () => import('@/views/model/ModelInstanceDetail.vue'),
        meta: {
          breadcrumb: [{ title: '平台资源' }, { title: '模型服务' }, { title: '模型中心', to: { path: '/model/instances' } }, { title: '模型详情' }],
          title: '模型详情',
          layoutMode: 'standard',
          activeMenu: '/model/instances',
          requiredPermissions: [PLATFORM_PERMISSION_MODEL_READ],
        },
      },
      {
        path: 'model/operations',
        name: 'ModelOperations',
        component: () => import('@/views/model/ModelOperations.vue'),
        meta: { breadcrumb: [{ title: '平台资源' }, { title: '模型服务' }, { title: '用量与限额' }], layoutMode: 'standard', title: '用量与限额', activeMenu: '/model/operations', requiredPermissions: [PLATFORM_PERMISSION_MODEL_MANAGE] },
      },
      {
        path: 'model/accounts',
        name: 'ModelAccounts',
        component: () => import('@/views/model/ModelAccounts.vue'),
        meta: { breadcrumb: [{ title: '平台资源' }, { title: '模型服务' }, { title: '厂商账号' }], layoutMode: 'standard', title: '厂商账号', activeMenu: '/model/accounts', requiredPermissions: [PLATFORM_PERMISSION_MODEL_MANAGE] },
      },
      {
        path: 'model/playground',
        name: 'ModelPlayground',
        component: () => import('@/views/model/ModelPlayground.vue'),
        meta: { breadcrumb: [{ title: '平台资源' }, { title: '模型服务' }, { title: '模型调试台' }], title: '模型调试台', layoutMode: 'edge-to-edge', requiredPermissions: [PLATFORM_PERMISSION_MODEL_READ] },
      },
      {
        path: 'sandbox',
        name: 'SandboxManagement',
        component: () => import('@/views/sandbox/SandboxManagement.vue'),
        meta: {
          breadcrumb: [{ title: '平台资源' }, { title: '沙箱管理' }],
          title: '沙箱管理',
          layoutMode: 'standard',
          activeMenu: '/sandbox',
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },

      // ── 集成与开放 ──
      {
        path: 'plugins',
        name: 'PluginCenter',
        component: () => import('@/views/plugins/PluginCenter.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: '插件中心' }],
          title: '插件中心',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_READ],
        },
      },
      {
        path: 'plugins/studio',
        name: 'PluginStudio',
        component: () => import('@/views/plugins/PluginStudio.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: '插件中心', to: { path: '/plugins' } }, { title: '开发插件' }],
          title: '插件开发工作台',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_READ],
        },
      },
      {
        path: 'plugins/:pluginId/pages/:pageId',
        name: 'PluginPage',
        component: () => import('@/views/plugins/PluginPage.vue'),
        meta: {
          breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: '插件中心', to: { path: '/plugins' } }, { title: '插件页面' }],
          title: '插件页面',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_READ],
        },
      },

      // ── 项目管理与接入 ──
      {
        path: 'registry/projects',
        name: 'RegistryProjectList',
        component: () => import('@/views/registry/RegistryProjectList.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: '项目管理 · 项目列表',
          layoutMode: 'project-workbench',
          activeMenu: '/registry/projects',
          breadcrumb: [{ title: '智能化改造' }, { title: '项目管理' }],
        },
      },
      {
        path: 'registry/projects/:projectCode',
        name: 'RegistryProjectDetail',
        component: () => import('@/views/registry/RegistryProjectDetail.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: '项目管理 · 项目详情',
          layoutMode: 'project-workbench',
          activeMenu: '/registry/projects',
          breadcrumb: [
            { title: '智能化改造' },
            { title: '项目管理', to: { path: '/registry/projects' } },
            { title: '项目详情' },
          ],
        },
      },
      {
        path: 'registry/projects/:projectCode/resources',
        name: 'ProjectBusinessResources',
        component: () => import('@/views/registry/ProjectBusinessResources.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: '业务资源管理',
          layoutMode: 'project-workbench',
          compactSidebar: true,
          mobileSupported: true,
          activeMenu: '/registry/projects',
          breadcrumb: [
            { title: '智能化改造' },
            { title: '项目管理', to: { path: '/registry/projects' } },
            { title: '项目详情', to: toProjectDetail },
            { title: '业务资源管理' },
          ],
        },
      },
      {
        path: 'registry/projects/:projectCode/resources/onboarding',
        name: 'ProjectResourceOnboarding',
        component: () => import('@/views/registry/ProjectResourceOnboarding.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: '业务资源接入',
          layoutMode: 'project-workbench',
          activeMenu: '/registry/projects',
          breadcrumb: [
            { title: '智能化改造' },
            { title: '项目管理', to: { path: '/registry/projects' } },
            { title: '项目详情', to: toProjectDetail },
            { title: '业务资源管理', to: (route: RouteLocationNormalizedLoaded) => ({
              name: 'ProjectBusinessResources', params: { projectCode: route.params.projectCode },
            }) },
            { title: '业务资源接入' },
          ],
        },
      },
      {
        path: 'registry/projects/:projectCode/sdk-access',
        name: 'SdkAccessWizard',
        component: () => import('@/views/registry/SdkAccessWizard.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: '项目接入工作台',
          breadcrumbActions: true,
          layoutMode: 'project-workbench',
          activeMenu: '/registry/projects',
          breadcrumb: [
            { title: '智能化改造' },
            { title: '项目管理', to: { path: '/registry/projects' } },
            { title: '项目详情', to: toProjectDetail },
            { title: '项目接入工作台' },
          ],
        },
      },
      {
        path: 'registry/projects/:projectCode/retrofit-records',
        name: 'ProjectRetrofitRecords',
        component: () => import('@/views/registry/CapabilityRetrofitWorkbench.vue'),
        meta: {
          requiredPermissions: [PLATFORM_PERMISSION_READ],
          title: 'AI 改造记录',
          layoutMode: 'project-workbench',
          activeMenu: '/registry/projects',
          breadcrumb: [
            { title: '智能化改造' },
            { title: '项目管理', to: { path: '/registry/projects' } },
            { title: '项目详情', to: toProjectDetail },
            { title: 'AI 改造记录' },
          ],
        },
      },

      // ── MCP 开放 ──
      {
        path: 'mcp-hub',
        component: () => import('@/views/mcp-hub/McpHubLayout.vue'),
        redirect: '/mcp-hub/publications',
        meta: { activeMenu: '/mcp-hub', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_MCP_HUB_READ] },
        children: [
          {
            path: 'publications',
            name: 'McpHubPublications',
            component: () => import('@/views/mcp-hub/McpPublicationList.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'MCP 开放', to: { path: '/mcp-hub/publications' } }, { title: 'MCP 服务' }], title: 'MCP 开放 · MCP 服务', activeMenu: '/mcp-hub', layoutMode: 'standard' },
          },
          {
            path: 'publications/:id',
            name: 'McpHubPublicationDetail',
            component: () => import('@/views/mcp-hub/McpPublicationDetail.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'MCP 开放', to: { path: '/mcp-hub/publications' } }, { title: '服务详情' }], title: 'MCP 开放 · 服务详情', activeMenu: '/mcp-hub', layoutMode: 'standard' },
          },
          {
            path: 'employee-connections',
            name: 'McpHubEmployeeConnections',
            component: () => import('@/views/mcp-hub/McpEmployeeConnectionList.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'MCP 开放', to: { path: '/mcp-hub/publications' } }, { title: '员工连接' }], title: 'MCP 开放 · 员工连接', activeMenu: '/mcp-hub', layoutMode: 'standard' },
          },
          {
            path: 'write-approvals',
            name: 'McpHubWriteApprovals',
            component: () => import('@/views/mcp-hub/McpWriteApprovalList.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'MCP 开放', to: { path: '/mcp-hub/publications' } }, { title: '写操作审批' }], title: 'MCP 开放 · 写操作审批', activeMenu: '/mcp-hub', layoutMode: 'standard' },
          },
          {
            path: 'call-logs',
            name: 'McpHubCallLogs',
            component: () => import('@/views/mcp-hub/McpCallLogList.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'MCP 开放', to: { path: '/mcp-hub/publications' } }, { title: '调用记录' }], title: 'MCP 开放 · 调用记录', activeMenu: '/mcp-hub', layoutMode: 'standard' },
          },
        ],
      },

      // ── A2A 互联中心 ──
      {
        path: 'a2a-hub',
        component: () => import('@/views/a2a-hub/A2aHubLayout.vue'),
        redirect: '/a2a-hub/publications',
        meta: { activeMenu: '/a2a-hub', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_A2A_HUB_READ] },
        children: [
          {
            path: 'publications',
            name: 'A2aHubPublications',
            component: () => import('@/views/a2a-hub/publications/A2aPublicationList.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'A2A 互联中心', to: { path: '/a2a-hub/publications' } }, { title: '对外服务' }], title: 'A2A 互联中心 · 对外服务', activeMenu: '/a2a-hub', layoutMode: 'standard' },
          },
          {
            path: 'remote-agents',
            name: 'A2aHubRemoteAgents',
            component: () => import('@/views/a2a-hub/remote-agents/A2aRemoteAgentCatalog.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'A2A 互联中心', to: { path: '/a2a-hub/publications' } }, { title: '外部 Agent' }], title: 'A2A 互联中心 · 外部 Agent', activeMenu: '/a2a-hub', layoutMode: 'standard' },
          },
          {
            path: 'tasks',
            name: 'A2aHubTasks',
            component: () => import('@/views/a2a-hub/tasks/A2aTaskCenter.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'A2A 互联中心', to: { path: '/a2a-hub/publications' } }, { title: '协作任务' }], title: 'A2A 互联中心 · 协作任务', activeMenu: '/a2a-hub', layoutMode: 'standard' },
          },
          {
            path: 'trust',
            name: 'A2aHubTrust',
            component: () => import('@/views/a2a-hub/trust/A2aTrustWorkspace.vue'),
            meta: { breadcrumb: [{ title: 'AI 资产' }, { title: '集成与开放' }, { title: 'A2A 互联中心', to: { path: '/a2a-hub/publications' } }, { title: '信任与策略' }], title: 'A2A 互联中心 · 信任与策略', activeMenu: '/a2a-hub', layoutMode: 'standard' },
          },
        ],
      },

      // ── 个人空间 ──
      {
        path: 'me/documents',
        name: 'DocumentWorkspace',
        component: () => import('@/views/me/DocumentWorkspace.vue'),
        meta: { title: '文档工作台', layoutMode: 'studio', hideBreadcrumb: true },
      },
      {
        path: 'me/ai-connections',
        name: 'MyPlatformAiConnections',
        component: () => import('@/views/me/AiToolAccess.vue'),
        meta: { breadcrumb: [{ title: '个人空间' }, { title: '平台 AI 接入' }], title: '平台 AI 接入', layoutMode: 'standard' },
      },
      {
        path: 'me/work',
        name: 'PersonalWork',
        component: () => import('@/views/me/PersonalWork.vue'),
        meta: { title: '消息与待办', layoutMode: 'standard', mobileSupported: true,
          breadcrumb: [{ title: '我的工作台', to: '/me' }, { title: '消息与待办' }] },
      },
      {
        path: 'me/conversations',
        name: 'MyConversations',
        component: () => import('@/views/me/MyConversations.vue'),
        meta: { title: '我的对话', layoutMode: 'standard', hideBreadcrumb: true, mobileSupported: true },
      },
      {
        path: 'me/apps',
        name: 'MyApps',
        component: () => import('@/views/me/MyApps.vue'),
        meta: { title: '我的应用', layoutMode: 'standard', mobileSupported: true,
          breadcrumb: [{ title: '我的工作台', to: '/me' }, { title: '我的应用' }] },
      },
      {
        path: 'me/memories',
        name: 'MyMemories',
        component: () => import('@/views/me/MyMemories.vue'),
        meta: { breadcrumb: [{ title: '个人空间' }, { title: '我的记忆' }], title: '我的记忆', layoutMode: 'standard', mobileSupported: true },
      },

      // ── 身份、权限与合规 ──
      {
        path: 'compliance/erasure',
        name: 'DataErasure',
        component: () => import('@/views/compliance/DataErasure.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '跨域数据擦除' }],
          title: '跨域数据擦除',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_MEMORY_ERASURE_MANAGE],
        },
      },
      {
        path: 'settings/platform-users',
        name: 'PlatformUserSettings',
        component: () => import('@/views/settings/PlatformUserSettings.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '组织与人员' }],
          title: '组织与人员',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },
      {
        path: 'settings/project-members',
        name: 'ProjectMembers',
        component: () => import('@/views/settings/ProjectMembers.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '项目成员' }],
          title: '项目成员',
          layoutMode: 'standard',
          requiredPermissions: ['project:member:manage'],
        },
      },
      {
        path: 'settings/access-roles',
        name: 'AccessRoles',
        component: () => import('@/views/settings/PlatformUserSettings.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '角色与授权' }],
          title: '角色与授权',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },
      {
        path: 'settings/access-audit',
        name: 'AccessAudit',
        component: () => import('@/views/settings/PlatformUserSettings.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '安全审计' }],
          title: '安全审计',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },
      {
        path: 'settings/business-users',
        name: 'BusinessUserDirectory',
        component: () => import('@/views/settings/BusinessUserDirectory.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '业务身份关联' }],
          title: '业务身份关联',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_BUSINESS_USER_READ],
        },
      },
      {
        path: 'settings/auth-providers',
        name: 'AuthProviderSettings',
        component: () => import('@/views/settings/AuthProviderSettings.vue'),
        meta: {
          breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '身份接入' }],
          title: '身份接入',
          layoutMode: 'standard',
          requiredPermissions: [PLATFORM_PERMISSION_ADMIN],
        },
      },
      {
        path: 'settings/tool-acl',
        name: 'ToolAclList',
        component: () => import('@/views/settings/ToolAclList.vue'),
        meta: { breadcrumb: [{ title: '运行与治理' }, { title: '身份与权限' }, { title: '调用权限' }], title: '调用权限', layoutMode: 'standard', requiredPermissions: [PLATFORM_PERMISSION_TOOL_ACL_READ] },
      },
    ],
  },
  // 已删除页面的旧书签和拼错的地址回到概览，不再显示空白页。
  { path: '/:pathMatch(.*)*', name: 'NotFound', redirect: '/dashboard' },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach(async (to) => {
  const metaTitle = to.meta.title
  const resolvedTitle = typeof metaTitle === 'function' ? metaTitle(to) : metaTitle
  document.title = `${typeof resolvedTitle === 'string' ? resolvedTitle : ''} - 睿池 ReachAI`
  return resolvePlatformNavigation(to)
})

export default router
