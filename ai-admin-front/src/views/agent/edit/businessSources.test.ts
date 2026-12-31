import { expect, it } from 'vitest'
import { prepareBusinessDraft, readWrites, writeSystems, newSystem } from './businessSystems'

const write = { projectId:3, projectCode:'procurement', sourceKind:'HTTP_API', sourceRef:'order' }
const linked = newSystem({projectId:2,projectCode:'wms',name:'库存'})
const market = [{ connectionId:'fx' }]
it('retains the owner page and scope, removes only server pins from linked reads and keeps market and writes separate', () => {
  for (const enabled of [false,true]) {
    const scope = { projectCode:'erp', include:['PAGE:orders'] }
    const cfg:Record<string,any> = { businessDiscovery:{ pages:true, scope, sourceVersion:2, writeRequests:[write] }, marketTools:market }
    const system = { ...linked,scope:{...linked.scope,pins:{'HTTP_API:stock':['a'.repeat(64)]}} }
    writeSystems(cfg, [system], true)
    expect(prepareBusinessDraft(cfg, {code:'erp',enabled})).toBe(true)
    expect(cfg.businessDiscovery).toMatchObject({ownerEnabled:enabled,pages:true,scope,writeRequests:[write],sourceVersion:2})
    expect(cfg.businessDiscovery.systems[0].scope.pins).toBeUndefined()
    writeSystems(cfg, [], true)
    expect(cfg.businessDiscovery.writeRequests).toEqual([write])
    expect(cfg.marketTools).toEqual(market)
  }
})
it('saves independent reads as v2 with no owner privileges, with or without a market connection', () => {
  const cfg:Record<string,any> = {}
  writeSystems(cfg, [linked])
  expect(prepareBusinessDraft(cfg)).toBe(true)
  expect(cfg.businessDiscovery).toMatchObject({sourceVersion:2,ownerEnabled:false,systems:[linked]})
  cfg.marketTools=market
  prepareBusinessDraft(cfg)
  expect(cfg.businessDiscovery).toMatchObject({sourceVersion:2,ownerEnabled:false,systems:[linked]})
})
it('rejects repeated targets, extra write fields and unknown versions before modifying a draft', () => {
  expect(() => readWrites([write,write])).toThrow()
  expect(() => readWrites([{...write,approval:false}])).toThrow()
  for (const invalid of [{ systems:[linked] }, {sourceVersion:1,systems:[linked]}, {sourceVersion:2,ownerEnabled:true,systems:[linked]}])
    expect(() => prepareBusinessDraft({ businessDiscovery:invalid })).toThrow()
  expect(() => prepareBusinessDraft({businessDiscovery:{sourceVersion:2,systems:[linked]}},{code:'WMS',enabled:true})).toThrow()
  expect(() => prepareBusinessDraft({businessDiscovery:{sourceVersion:3}})).toThrow()
})
