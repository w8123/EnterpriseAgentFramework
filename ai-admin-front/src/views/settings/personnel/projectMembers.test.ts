import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  buildOrgTreeOptions,
  buildRulePayload,
  canGrantProjectRole,
  canGrantByRule,
  computeRuleMatchedPeople,
  formatPersonStatusLabel,
  isPersonActive,
  isDateTimeExpired,
  formatGrantSourceLabel,
  formatRuleCondition,
  getProjectMembersDetail,
  listManagedProjects,
  matchesAutoGrantRule,
  normalizeLocalDateTime,
  PROJECT_ADMIN_ROLE_CODE,
  resolveMemberAccessState,
  resolveRuleState,
  submitProjectMemberChange,
  type ProjectDirectoryPerson,
  type ProjectDirectoryUnit,
  type ProjectGrantableRole,
} from './projectMembers'

const httpMocks = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
}))

vi.mock('@/api/request', () => ({
  controlRequest: {
    get: httpMocks.get,
    post: httpMocks.post,
  },
}))

const sampleUnits: ProjectDirectoryUnit[] = [
  { id: 1, name: '集团总部', kind: 'ORG', parentId: null },
  { id: 2, name: '研发中心', kind: 'ORG', parentId: 1 },
  { id: 3, name: '后端研发部', kind: 'ORG', parentId: 2 },
  { id: 4, name: '财务部', kind: 'ORG', parentId: 1 },
  { id: 101, name: '架构师', kind: 'POSITION', parentId: null },
  { id: 102, name: '财务主管', kind: 'POSITION', parentId: null },
  { id: 201, name: 'AI 专项团队', kind: 'TEAM', parentId: null },
  { id: 202, name: '交付保障团队', kind: 'TEAM', parentId: null },
]

const samplePeople: ProjectDirectoryPerson[] = [
  {
    id: 11,
    name: '张明远',
    username: 'zhang.my',
    status: 'ACTIVE',
    appointments: [{ orgId: 3, positionId: 101 }],
    teamIds: [201],
  },
  {
    id: 12,
    name: '林知夏',
    username: 'lin.zx',
    status: 'ACTIVE',
    // 兼任两条任职：后端研发部-架构师、财务部-财务主管
    appointments: [
      { orgId: 3, positionId: 101 },
      { orgId: 4, positionId: 102 },
    ],
    teamIds: [201, 202],
  },
  {
    id: 13,
    name: '陈思雨',
    username: 'chen.sy',
    status: 'INACTIVE',
    appointments: [{ orgId: 3, positionId: 101 }],
    teamIds: [201],
  },
]

describe('projectMembers domain and API helpers', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('calls real project-members endpoints via controlRequest', async () => {
    httpMocks.get.mockResolvedValueOnce({ data: [{ code: 'erp', name: '集团 ERP' }] })
    httpMocks.get.mockResolvedValueOnce({ data: { platformAdmin: true, revision: 'r1' } })
    httpMocks.post.mockResolvedValueOnce({ status: 204, data: undefined })

    await listManagedProjects()
    expect(httpMocks.get).toHaveBeenNthCalledWith(1, '/api/platform/project-members', undefined)

    await getProjectMembersDetail('erp')
    expect(httpMocks.get).toHaveBeenNthCalledWith(
      2,
      '/api/platform/project-members/detail',
      expect.objectContaining({ params: { projectCode: 'erp' } }),
    )

    await submitProjectMemberChange({
      projectCode: 'erp',
      revision: 'r1',
      reason: '新增研发成员',
      action: 'ADD',
      userId: 11,
      roleCode: 'DEVELOPER',
      expiresAt: '2027-06-30T18:00:00',
    })
    expect(httpMocks.post).toHaveBeenCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'r1',
        reason: '新增研发成员',
        action: 'ADD',
        userId: 11,
        roleCode: 'DEVELOPER',
        expiresAt: '2027-06-30T18:00:00',
      },
      undefined,
    )
  })

  it('limits rules and delegated grants to project editors and viewers', () => {
    const roles: ProjectGrantableRole[] = [
      { code: PROJECT_ADMIN_ROLE_CODE, name: '项目管理员' },
      { code: 'DEVELOPER', name: '开发人员' },
      { code: 'MANAGER', name: '管理人员' },
      { code: 'PROJECT_VIEWER', name: '项目观察者' },
      { code: 'PROJECT_EDITOR', name: '项目编辑者' },
    ]
    expect(canGrantProjectRole('PLATFORM_ADMIN', true)).toBe(false)
    expect(canGrantProjectRole('OPERATOR', true)).toBe(false)
    expect(roles.filter(role => canGrantProjectRole(role.code, false))).toEqual(roles.slice(3))
    expect(roles.filter(role => canGrantProjectRole(role.code, true))).toEqual(roles)
    expect(roles.filter(role => canGrantByRule(role.code))).toEqual(roles.slice(3))
  })

  it('only accepts explicit local timestamps and retains fractional seconds', () => {
    expect(normalizeLocalDateTime(null)).toBeNull()
    expect(normalizeLocalDateTime('')).toBeNull()
    expect(normalizeLocalDateTime('2027-05-01T09:30:45')).toBe('2027-05-01T09:30:45')
    expect(normalizeLocalDateTime('2027-05-01T09:30:45.123')).toBe('2027-05-01T09:30:45.123')
    for (const invalid of ['   ', '2027-05-01', '2027-05-01 09:30:45', '2027-02-29T09:30:00', '2027-05-01T09:30:45Z']) {
      expect(() => normalizeLocalDateTime(invalid)).toThrow('授权期限无效')
      expect(isDateTimeExpired(invalid)).toBe(true)
    }
  })

  it('requires an active directory person and an explicit direct source', () => {
    expect(formatGrantSourceLabel('')).toBe('来源未知')
    expect(isPersonActive(undefined)).toBe(false)
    for (const status of ['', 'NORMAL', 'ENABLED', '在职', 'active']) {
      expect(isPersonActive({ ...samplePeople[0], status })).toBe(false)
      expect(formatPersonStatusLabel(status)).toBe('状态待核实')
    }
  })

  it('omits rule id when creating a rule and retains id when editing', () => {
    const created = buildRulePayload({
      name: '  研发团队自动授权  ',
      orgId: 2,
      positionId: 101,
      teamId: 201,
      includeChildren: true,
      roleCode: 'PROJECT_EDITOR',
      expiresAt: '2027-08-15T12:00:00',
      enabled: true,
    })
    expect('id' in created).toBe(false)
    expect('matchedIds' in created).toBe(false)
    expect(created).toEqual({
      name: '研发团队自动授权',
      orgId: 2,
      positionId: 101,
      teamId: 201,
      includeChildren: true,
      roleCode: 'PROJECT_EDITOR',
      expiresAt: '2027-08-15T12:00:00',
      enabled: true,
    })

    const updated = buildRulePayload(
      {
        name: '仅团队授权',
        orgId: null,
        positionId: null,
        teamId: 202,
        includeChildren: true,
        roleCode: 'PROJECT_VIEWER',
        expiresAt: null,
        enabled: false,
      },
      42,
    )
    expect(updated.id).toBe(42)
    expect(updated.includeChildren).toBe(false)
    expect(updated.expiresAt).toBeNull()
  })

  it('matches org subtree, position, team combinations on the same appointment and excludes inactive people', () => {
    // 空条件不匹配任何人
    expect(
      computeRuleMatchedPeople(samplePeople, sampleUnits, {
        orgId: null,
        positionId: null,
        teamId: null,
        includeChildren: true,
      }),
    ).toEqual([])

    // 研发中心（含下级）+ 架构师 + AI 专项团队 -> 张明远(11)、林知夏(12)，停用人员陈思雨(13)被排除
    const subtreeMatches = computeRuleMatchedPeople(samplePeople, sampleUnits, {
      orgId: 2,
      positionId: 101,
      teamId: 201,
      includeChildren: true,
    })
    expect(subtreeMatches.map((p) => p.id)).toEqual([11, 12])

    // 研发中心（不含下级）-> 无人直接挂在研发中心(id=2)下
    const exactOrgMatches = computeRuleMatchedPeople(samplePeople, sampleUnits, {
      orgId: 2,
      positionId: 101,
      teamId: null,
      includeChildren: false,
    })
    expect(exactOrgMatches).toEqual([])

    // 同一任职校验：林知夏(12) 在后端研发部(研发中心下级)任架构师(101)，在财务部(4)任财务主管(102)
    // 若规则要求 研发中心(含下级) + 财务主管(102)，因不在同一条任职上，必须不匹配
    expect(
      matchesAutoGrantRule(
        samplePeople[1],
        { orgId: 2, positionId: 102, teamId: null, includeChildren: true },
        sampleUnits,
      ),
    ).toBe(false)

    // 财务部 + 财务主管 + 交付保障团队 -> 同一条任职且在团队 202 中，命中林知夏(12)
    expect(
      matchesAutoGrantRule(
        samplePeople[1],
        { orgId: 4, positionId: 102, teamId: 202, includeChildren: false },
        sampleUnits,
      ),
    ).toBe(true)
  })

  it('formats org tree, rule condition with 团队 label, grant sources and lifecycle states', () => {
    const orgTree = buildOrgTreeOptions(sampleUnits)
    expect(orgTree.map((o) => o.pathLabel)).toEqual([
      '集团总部',
      '集团总部 / 研发中心',
      '集团总部 / 研发中心 / 后端研发部',
      '集团总部 / 财务部',
    ])

    const condition = formatRuleCondition(
      { orgId: 2, positionId: 101, teamId: 201, includeChildren: true },
      sampleUnits,
    )
    expect(condition).toBe('研发中心（含下级） ＋ 架构师 ＋ 团队：AI 专项团队')

    expect(formatGrantSourceLabel('DIRECT')).toBe('直接授权')
    expect(formatGrantSourceLabel('研发中心自动授权')).toBe('规则：研发中心自动授权')

    const now = new Date(2026, 11, 16, 12, 0, 0)
    expect(resolveRuleState({ enabled: false, expiresAt: null }, now).code).toBe('DISABLED')
    expect(resolveRuleState({ enabled: true, expiresAt: '2026-12-01T00:00:00' }, now).code).toBe('EXPIRED')
    expect(resolveRuleState({ enabled: true, expiresAt: '2027-01-01T00:00:00' }, now).code).toBe('ACTIVE')

    expect(
      resolveMemberAccessState(
        {
          userId: 11,
          suspended: true,
          grants: [{ roleCode: 'PROJECT_EDITOR', roleName: '开发人员', source: 'DIRECT', editable: true, expiresAt: null }],
        },
        samplePeople[0],
        now,
      ).code,
    ).toBe('SUSPENDED')
  })
})
