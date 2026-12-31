import assert from 'node:assert/strict'
import test from 'node:test'
import { checkedSessionId, embedData } from './check-office-published-agent.mjs'

test('requires a successful Control Embed response', () => {
  const data = { agentId: 'agent' }
  assert.equal(embedData({ code: 200, data }, 'create'), data)
  for (const body of [null, { code: 0, data }, { code: '200', data }, { code: 200, data, success: false }, { code: 200 }]) {
    assert.throws(() => embedData(body, 'create'), /Invalid API code/)
  }
})

test('uses only the issued sessionId for the selected agent', () => {
  const session = { id: 'wrong', sessionId: 'sid', agentId: 'agent' }
  assert.equal(checkedSessionId(session, 'agent'), 'sid')
  for (const invalid of [null, { ...session, sessionId: undefined }, { ...session, sessionId: ' ' }, { ...session, agentId: 'other' }]) {
    assert.throws(() => checkedSessionId(invalid, 'agent'), /Session or agent mismatch/)
  }
})
