import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

import { agentEditTemplate as template } from './agentEditSources.testutil'

const routerSource = readFileSync(resolve(__dirname, '../../router/index.ts'), 'utf8')
const breadcrumbSource = readFileSync(resolve(__dirname, '../../components/common/AppBreadcrumb.vue'), 'utf8')

describe('AgentEdit user-facing copy', () => {
  it('uses task-oriented names for the primary configuration areas', () => {
    expect(template).toContain(":title=\"form.name || (isNew ? '未命名 Agent' : agentId)\"")
    expect(template).toContain('title="模型与决策"')
    expect(template).toContain('title="可调用 Workflow"')
    expect(template).toContain('title="Agent 协作"')
    expect(template).toContain('title="Skill"')
    expect(template).toContain('aria-label="工作要求"')
  })

  it('keeps the new Agent header readable without claiming a persisted status', () => {
    expect(template).toContain('variant="entity"')
    expect(template).toContain('placeholder="未命名 Agent"')
    expect(template).toContain('placeholder="填写唯一标识"')
    expect(template).toContain('v-if="!isNew && draftConfig"')
    expect(template).not.toContain('预先配置')
    expect(template).not.toContain('创建并配置')
  })

  it('keeps internal architecture wording out of primary instructions', () => {
    expect(template).not.toContain('发布 Supervisor 配置')
    expect(template).not.toContain('Workflow 白名单')
    expect(template).not.toContain('title="A2A 远程 Agent"')
    expect(template).not.toContain('ACTIVE LOCAL_AGENT Principal')
    expect(template).not.toContain('Agent Skills / 岗位工作手册')
    expect(template).not.toContain('远程协作')
    expect(template).not.toContain('岗位工作指南')
    expect(template).not.toContain('allowed-tools')
  })

  it('explains editable technical fields in plain language', () => {
    expect(template).toContain('label="唯一标识"')
    expect(template).toContain('label="调用标识"')
    expect(template).toContain('label="操作类型"')
    expect(template).toContain('label="所需权限"')
    expect(template).toContain('placeholder="通常无需修改"')
    expect(template).toContain('placeholder="请选择协作身份"')
    expect(template).toContain('label="最长等待（秒）"')
    expect(template).not.toContain('label="最长等待（毫秒）"')
  })

  it('uses an explicit list breadcrumb with a truthful new/edit title', () => {
    const agentEditRoute = routerSource.match(
      /path: 'agent\/:id\/edit',[\s\S]*?(?=path: 'agent\/:id\/debug')/,
    )?.[0]

    expect(agentEditRoute).toBeTruthy()
    expect(agentEditRoute).toContain('title: resolveAgentEditorTitle')
    expect(agentEditRoute).toContain("{ title: 'AI 资产' }")
    expect(agentEditRoute).toContain("{ title: 'Agent', to: { path: '/agent' } }")
    expect(agentEditRoute).toContain('{ title: resolveAgentEditorTitle }')
    expect(routerSource).toContain("route.params.id === 'new' ? '新建 Agent' : 'Agent 编辑'")
    expect(routerSource).toContain("typeof metaTitle === 'function' ? metaTitle(to) : metaTitle")
    expect(breadcrumbSource).toContain("typeof item.title === 'function' ? item.title(route) : item.title")
  })
})
