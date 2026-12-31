import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { splitSuggestion, suggestedInput } from '../views/me/businessWriteSuggestion'
import EmbedBusinessWrites from './EmbedBusinessWrites.vue'

const props = { apiBase:'/api/embed', sessionId:'s', disabled:false, locale:'zh-CN', getToken: async () => 'token' }
const row = { projectCode:'wms', projectId:3, sourceKind:'HTTP_API', sourceRef:'hold', name:'预留',
  inputSchema:JSON.stringify({ type:'object', properties:{ qty:{ type:'integer' } }, required:['qty'] }),
  version:'pin', policy:'CONFIRM_APPROVAL_RESUME' as const }
const options = { agentId:'a', version:'17', options:[row] }
const plan = { id:'p', agentId:'a', version:'17', steps:[{...row,index:0,status:'PENDING',arguments:{qty:4}}], state:'DRAFT', revision:1,
  nextAction:'CONFIRM', expiresAt:Date.now()+60000 }
function reply(value:unknown) { return {ok:true,json:async () => value} }
afterEach(() => { vi.unstubAllGlobals() })

it('compares only original and proposed scalar values on the reviewed step', async () => {
  const change = { before: { id: '1', detail: { qty: 2 }, token: 'masked' },
    after: { id: '1', detail: { qty: 4 }, token: 'other', added: true } }
  const fetch = vi.fn().mockResolvedValueOnce(reply(options)).mockResolvedValueOnce(reply({
    ...plan, steps: [{ ...plan.steps[0], arguments: change }],
  }))
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(EmbedBusinessWrites, { props })
  await flushPromises()
  await wrapper.get('button').trigger('click')
  await wrapper.get('select').setValue('0')
  await wrapper.get('article input').setValue('4')
  await wrapper.findAll('button').find(b => b.text() === '预检')!.trigger('click')
  await flushPromises()
  expect(wrapper.findAll('tbody tr')).toHaveLength(1)
  expect(wrapper.findAll('tbody tr > *').map(node => node.text())).toEqual(['detail.qty', '2', '4'])
  expect(wrapper.get('pre').text()).toContain('added')
  expect(fetch).toHaveBeenCalledTimes(2)
  wrapper.unmount()
})

it('keeps a legacy host read-only on denied or empty options',async () => {
  for (const result of [{ok:false},reply({...options,options:[]})]) {
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(result))
    const wrapper = mount(EmbedBusinessWrites,{props})
    await flushPromises()
    expect(wrapper.find('button').exists()).toBe(false)
    wrapper.unmount()
  }
})
it('previews typed input and continues only by explicit action and frozen revision, without retrying a lost response',async () => {
  const fetch = vi.fn().mockResolvedValueOnce(reply(options)).mockResolvedValueOnce(reply(plan))
    .mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(reply({...plan,state:'UNKNOWN',nextAction:null}))
  vi.stubGlobal('fetch',fetch)
  const wrapper = mount(EmbedBusinessWrites,{props})
  await flushPromises()
  const click = async (label:string) => {
    const button = wrapper.findAll('button').find(button => button.text().includes(label))!
    await button.trigger('click')
    await flushPromises()
  }
  await click('办理业务')
  await wrapper.get('select').setValue('0')
  await wrapper.get('article input').setValue('4')
  await click('预检')
  expect(fetch).toHaveBeenCalledTimes(2)
  const [path, request] = fetch.mock.calls[1]
  expect(path).toBe('/api/embed/chat/sessions/s/business-writes')
  expect(JSON.parse(request.body)).toMatchObject({agentId:'a',version:'17',steps:[
    {projectCode:'wms',projectId:3,sourceKind:'HTTP_API',sourceRef:'hold',version:'pin',arguments:{qty:4}}]})
  expect(request.headers.Authorization).toBe('Bearer token')
  expect(wrapper.get('button.primary').attributes('disabled')).toBeDefined()
  await wrapper.get('input[type=checkbox]').setValue(true)
  await click('确认并提交审批')
  expect(fetch.mock.calls[2][0]).toBe(path+'/p/actions')
  expect(JSON.parse(fetch.mock.calls[2][1].body)).toEqual({revision:1,action:'CONFIRM'})
  expect(wrapper.text()).not.toContain('确认并提交审批')
  await click('刷新进度')
  expect(fetch.mock.calls[3][0]).toBe(path+'/p')
  expect(fetch.mock.calls[3][1].method).toBe('GET')
  expect(wrapper.text()).toContain('切勿重复提交')
  expect(wrapper.text()).not.toContain('取消后续步骤')
  expect(fetch).toHaveBeenCalledTimes(4)
  wrapper.unmount()
})

it('matches a suggestion to exactly one authorized action and only carries explicit values after a click', async () => {
  const answer = '请核对。\n<!--REACHAI_WRITE_SUGGESTION:{"projectCode":"wms","name":"预留","arguments":{"qty":4}}-->'
  const parsed = splitSuggestion(answer, '在 wms 预留 qty=4')
  expect(parsed.answer).toBe('请核对。')
  expect(parsed.suggestion?.arguments).toEqual({qty:4})
  for (const question of ['在 wms 预留 qty=40','在 wms 预留 qty=3','在 erp 预留 qty=4','在 wms 撤销 qty=4'])
    expect(splitSuggestion(answer,question).suggestion).toBeUndefined()
  expect(splitSuggestion(answer+answer,'在 wms 预留 qty=4').suggestion).toBeUndefined()
  expect(splitSuggestion(answer.replace('"qty":4','"qty":4,"role":"admin"'),'在 wms 预留 qty=4').suggestion).toBeUndefined()
  expect(suggestedInput(parsed.suggestion,[])).toBeUndefined()
  expect(suggestedInput(parsed.suggestion,[options.options[0],options.options[0]])).toBeUndefined()
  const fetch = vi.fn().mockResolvedValueOnce(reply(options))
  vi.stubGlobal('fetch',fetch)
  const wrapper = mount(EmbedBusinessWrites,{props:{...props,suggestion:parsed.suggestion}})
  await flushPromises()
  await wrapper.get('button').trigger('click')
  expect(wrapper.find('article input').exists()).toBe(false)
  await wrapper.findAll('button').find(b => b.text().includes('带入对话建议'))!.trigger('click')
  expect((wrapper.get('article input').element as HTMLInputElement).value).toBe('4')
  expect(fetch).toHaveBeenCalledTimes(1)
  wrapper.unmount()
})

it('offers a fresh preflight for a released plan without sending a write', async () => {
  const id = 'a'.repeat(32)
  const fetch = vi.fn().mockResolvedValueOnce(reply(options))
    .mockResolvedValueOnce(reply({ ...plan, id, state: 'EXPIRED', nextAction: null }))
    .mockResolvedValueOnce(reply({ ...plan, id, revision: 2 }))
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(EmbedBusinessWrites, { props })
  await flushPromises()
  await wrapper.get('button').trigger('click')
  await wrapper.get('details input').setValue(id)
  await wrapper.get('details button').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('已过期，需重新预检')
  expect(wrapper.text()).not.toContain('确认并提交审批')
  await wrapper.findAll('button').find(b => b.text() === '重新预检')!.trigger('click')
  await flushPromises()
  expect(fetch).toHaveBeenCalledTimes(3)
  expect(JSON.parse(fetch.mock.calls[2][1].body)).toEqual({ revision: 1, action: 'RESUBMIT' })
  expect(wrapper.text()).toContain('确认并提交审批')
  wrapper.unmount()
})

it('resumes only by reading the same session and matching the original Agent version',async () => {
  const id = 'a'.repeat(32)
  const fetch = vi.fn().mockResolvedValueOnce(reply(options)).mockResolvedValueOnce(reply({...plan,id,version:'18'}))
    .mockResolvedValueOnce(reply({...plan,id}))
  vi.stubGlobal('fetch',fetch)
  const wrapper = mount(EmbedBusinessWrites,{props})
  await flushPromises()
  await wrapper.get('button').trigger('click')
  await wrapper.get('details input').setValue(id)
  await wrapper.get('details button').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('当前会话无法查看')
  await wrapper.get('details button').trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('确认并提交审批')
  expect(fetch.mock.calls[2][0]).toBe('/api/embed/chat/sessions/s/business-writes/'+id)
  expect(fetch.mock.calls.every(([,options]) => options.method === 'GET')).toBe(true)
  wrapper.unmount()
})

it.each([
  ['CONFIRM','CONFIRM','确认并执行',true], ['EXECUTE','APPROVAL_RESUME','执行已审批操作',true],
  ['DIRECT','DIRECT','直接办理',false], ['SUBMIT','APPROVAL','提交审批',false],
] as const)('checks the %s action against the current revision and resets after refresh', async (nextAction,policy,label,check) => {
  const id = 'c'.repeat(32)
  const loaded = {...plan,id,nextAction,state:nextAction==='EXECUTE'?'READY':'DRAFT',steps:[{...plan.steps[0],policy}]}
  const fetch = vi.fn().mockResolvedValueOnce(reply(options)).mockResolvedValueOnce(reply(loaded))
    .mockResolvedValueOnce(reply({...loaded,revision:2})).mockResolvedValueOnce({ok:false,status:403})
  vi.stubGlobal('fetch', fetch)
  const w = mount(EmbedBusinessWrites,{props})
  await flushPromises()
  await w.get('button').trigger('click')
  await w.get('details input').setValue(id)
  await w.get('details button').trigger('click')
  await flushPromises()
  expect(w.get('button.primary').text()).toBe(label)
  expect(w.find('input[type=checkbox]').exists()).toBe(check)
  if (check) {
    expect(w.get('button.primary').attributes('disabled')).toBeDefined()
    await w.get('input[type=checkbox]').setValue(true)
  }
  await w.findAll('button').find(b=>b.text()==='刷新进度')!.trigger('click')
  await flushPromises()
  expect(fetch).toHaveBeenCalledTimes(3)
  if (check) {
    expect(w.get('button.primary').attributes('disabled')).toBeDefined()
    await w.get('input[type=checkbox]').setValue(true)
  }
  await w.get('button.primary').trigger('click')
  await flushPromises()
  expect(JSON.parse(fetch.mock.calls[3][1].body)).toEqual({action:nextAction,revision:2})
  expect(w.text()).not.toContain(id)
  expect(w.text()).toContain('没有查看该申请的权限')
  w.unmount()
})
