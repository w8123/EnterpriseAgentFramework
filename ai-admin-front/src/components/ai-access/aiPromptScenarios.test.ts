import { describe, expect, it } from 'vitest'
import {
  AI_PROMPT_SCENARIOS, findAiPromptScenario, missingAiPromptVariables, renderAiPrompt,
} from './aiPromptScenarios'

describe('aiPromptScenarios', () => {
  it('collects every prompt file with a unique key and known tools', () => {
    const keys = AI_PROMPT_SCENARIOS.map(item => item.key)
    expect(new Set(keys).size).toBe(keys.length)
    expect(keys).toEqual(expect.arrayContaining([
      'project-workbench-onboarding',
      'page-workbench',
      'doctor-project',
      'embed-react',
      'backend-go',
      'employee-business',
      'workflow-edit',
      'skill-manage',
      'automation-manage',
      'model-manage',
      'api-market-integrate',
      'biz-index-manage',
      'run-diagnose',
    ]))
    for (const item of AI_PROMPT_SCENARIOS) {
      expect(item.title).toMatch(/\S/)
      const declared = new Set(['reachaiUrl', ...item.variables.map(variable => variable.name)])
      const used = [...item.template.matchAll(/\{\{\s*(\w+)\s*\}\}/g)].map(match => match[1])
      for (const name of used) expect(declared.has(name!), `${item.key} uses undeclared {{${name}}}`).toBe(true)
    }
  })

  it('hands off Agent creation in a chosen project without publishing', () => {
    const scenario = findAiPromptScenario('agent-create')!
    expect(missingAiPromptVariables(scenario, {}).map(item => item.name)).toEqual(['projectCode'])
    const prompt = renderAiPrompt(scenario, { projectCode: 'orders', identity: '{"keySlug":"order-assistant"}' })
    expect(prompt).toContain('projectCode="orders"')
    expect(prompt).toContain('order-assistant')
    expect(prompt).toContain('reachai_agent_save_draft')
    expect(prompt).toContain('只保存草稿，不发布')
  })

  it('fills variables and reports missing required ones', () => {
    const scenario = findAiPromptScenario('project-workbench-onboarding')!
    expect(missingAiPromptVariables(scenario, {}).map(item => item.name)).toEqual(['projectCode'])
    expect(missingAiPromptVariables(scenario, { projectCode: 'yudao' })).toEqual([])
    const text = renderAiPrompt(scenario, { projectCode: 'yudao' })
    expect(text).toContain('projectCode="yudao"')
    expect(text).toContain('reachai_guide（topic="project-workbench-onboarding"')
    expect(text).not.toContain('STARTED')
    expect(text).not.toContain('reachai_ai_coding_task_claim')
    expect(text).not.toContain('claimCode')
    expect(text).not.toMatch(/\{\{/)
  })

  it('offers repository onboarding without a task or claim code', () => {
    const scenario = findAiPromptScenario('project-onboarding')!
    expect(scenario.requiresProjectCode).toBe(true)
    expect(missingAiPromptVariables(scenario, {})).toEqual([])
    const text = renderAiPrompt(scenario, {})
    expect(text).toContain('reachai_guide（topic="project-onboarding"）')
  })

  it('marks repository-code scenarios as requiring project code while leaving platform-only scenarios free of that step', () => {
    for (const key of [
      'project-onboarding',
      'project-workbench-onboarding',
      'backend-java',
      'embed-vue',
      'page-workbench',
      'http-api-import',
      'capability-retrofit',
      'retrofit-record-followup',
    ]) {
      expect(findAiPromptScenario(key)?.requiresProjectCode, `${key} should require project code`).toBe(true)
    }
    for (const key of [
      'workflow-draft',
      'workflow-edit',
      'agent-config',
      'doctor-project',
      'mcp-publication',
      'run-diagnose',
    ]) {
      expect(findAiPromptScenario(key)?.requiresProjectCode, `${key} should not require project code`).toBeFalsy()
    }
  })

  it.each(['page-workbench', 'ai-coding-task'])('hands off actual task context and defers operation rules to the guide for %s', (key) => {
    const scenario = findAiPromptScenario(key)!
    const text = renderAiPrompt(scenario, { projectCode: 'orders', taskId: 'task-1', claimCode: 'fixture-code' })
    expect(text).toContain(`reachai_guide（topic="${key}"`)
    expect(text).toContain('taskId="task-1"，claimCode="fixture-code"')
    expect(text).not.toContain('STARTED')
    expect(text).not.toContain('PowerShell')
    expect(text).not.toContain('taskToken=')
  })

  it('marks optional context as unspecified rather than inventing a target', () => {
    const scenario = findAiPromptScenario('workflow-draft')!
    expect(renderAiPrompt(scenario, {})).toContain('projectCode="（未指定）"')
  })

  it('requires workflowKey for workflow-edit and renders a copyable workflow prompt', () => {
    const scenario = findAiPromptScenario('workflow-edit')!
    expect(scenario.examples).toBeUndefined()
    expect(scenario.category).toBe('workflow')
    expect(missingAiPromptVariables(scenario, { projectCode: 'orders' }).map(item => item.name)).toEqual(['workflowKey'])
    expect(missingAiPromptVariables(scenario, { workflowKey: 'wf-order-sync' })).toEqual([])

    const text = renderAiPrompt(scenario, {
      projectCode: 'orders',
      workflowKey: 'wf-order-sync',
      selectedNodes: 'score_py（Python 评分，code）',
      validationIssues: '[score_py] 缺少输出字段',
      requirement: '修复评分节点输出',
    })
    expect(text).toContain('reachai_guide（topic="workflow-draft"，projectCode="orders"）')
    expect(text).toContain('workflowKey="wf-order-sync"')
    expect(text).toContain('当前选中节点：score_py（Python 评分，code）')
    expect(text).toContain('当前草稿阻断项：[score_py] 缺少输出字段')
    expect(text).toContain('我的需求：修复评分节点输出')
    expect(text).not.toMatch(/\{\{/)
  })

  it('supports optional traceId in run-diagnose', () => {
    const scenario = findAiPromptScenario('run-diagnose')!
    expect(missingAiPromptVariables(scenario, {})).toEqual([])
    expect(renderAiPrompt(scenario, {})).toContain('traceId="（未指定）"')
    const text = renderAiPrompt(scenario, { projectCode: 'erp', traceId: 'trace-42' })
    expect(text).toContain('projectCode="erp"，traceId="trace-42"')
  })

  it.each([
    ['skill-manage', ['reachai_skills_list', 'reachai_skill_get', 'reachai_skill_market_search', 'reachai_skill_package_discover', 'reachai_skill_package_import', 'reachai_skill_version_request_review', 'reachai_skill_version_request_lifecycle']],
    ['automation-manage', ['reachai_automations_list', 'reachai_automation_readiness', 'reachai_automation_get', 'reachai_automation_occurrences', 'reachai_automation_request_change', 'reachai_automation_pause', 'reachai_automation_run_now']],
    ['model-manage', ['reachai_models_list', 'reachai_model_get', 'reachai_model_templates_list', 'reachai_model_test', 'reachai_model_request_change', 'reachai_model_catalog_status']],
    ['api-market-integrate', ['reachai_api_market_entries', 'reachai_api_market_entry', 'reachai_api_market_integrations', 'reachai_api_market_select']],
    ['biz-index-manage', ['reachai_business_indexes_list', 'reachai_business_index_get', 'reachai_business_index_stats', 'reachai_business_index_create', 'reachai_business_index_rebuild', 'reachai_business_index_request_change']],
  ] as const)('guides %s with platform-basics and verified tools', (key, tools) => {
    const scenario = findAiPromptScenario(key)!
    expect(scenario.connection).toBe('platform')
    expect(missingAiPromptVariables(scenario, {})).toEqual([])
    const text = renderAiPrompt(scenario, {})
    expect(text).toContain('topic="platform-basics"')
    for (const tool of tools) expect(text).toContain(tool)
    expect(text).not.toMatch(/\{\{/)
  })
})
