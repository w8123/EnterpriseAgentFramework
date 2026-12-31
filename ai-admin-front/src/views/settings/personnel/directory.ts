import { controlRequest } from '@/api/request'
import type { ProjectDirectoryPerson as Person, ProjectDirectoryUnit as Unit, PersonAppointment } from './projectMembers'

export type { Person, Unit, PersonAppointment }
export type Kind = Unit['kind']
export const kinds = { ORG: '组织', POSITION: '岗位', TEAM: '团队' } as const
export const root = '/api/platform/personnel'
export interface Identity {
  userId: number
  businessId: number
  detachable: boolean
  externalUserId: string
  projectCode: string
  status: string
}
export interface Directory {
  revision: string
  units: Unit[]
  people: Person[]
  profiles: { userId: number; employeeNo: string; origin: string }[]
  identities: Identity[]
  connected: number[]
}
export interface Derived { project: string; rule: string; role: string }
export interface Access {
  grants: { role: string; scope: string; project: string; permissions: string[] }[]
  derived: Derived[]
  suspended: string[]
}
export const emptyDirectory = (): Directory => ({ revision: '', units: [], people: [], profiles: [], identities: [], connected: [] })
export const loadDirectory = () => controlRequest.get<Directory>(root)
export const loadAccess = (id: number) => controlRequest.get<Access>(`${root}/${id}/access`)
export function directoryIndex(directory: Directory) {
  const people = new Map(directory.people.map(item => [item.id, item]))
  const profiles = new Map(directory.profiles.map(item => [item.userId, item]))
  const byId = new Map(directory.units.map(item => [item.id, item]))
  const affiliations = new Map<number, Set<number>>()
  const identities = new Map<number, Identity[]>()
  for (const identity of directory.identities) {
    if (!identities.has(identity.userId)) identities.set(identity.userId, [])
    identities.get(identity.userId)!.push(identity)
  }
  function parents(id: number) {
    const result = new Set<number>()
    let current = byId.get(id)
    while (current && !result.has(current.id)) {
      result.add(current.id)
      current = current.parentId ? byId.get(current.parentId) : undefined
    }
    return [...result].reverse()
  }
  const paths = new Map(directory.units.map(item => [item.id, parents(item.id).map(id => byId.get(id)?.name).join(' / ')]))
  for (const person of directory.people) {
    const memberships = new Set(person.teamIds)
    for (const a of person.appointments) {
      for (const id of parents(a.orgId)) memberships.add(id)
      if (a.positionId) memberships.add(a.positionId)
    }
    for (const id of memberships) {
      if (!affiliations.has(id)) affiliations.set(id, new Set())
      affiliations.get(id)!.add(person.id)
    }
  }
  return { people, profiles, byId, identities, affiliations, paths, parents }
}
