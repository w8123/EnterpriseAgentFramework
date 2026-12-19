import { createServerAutomationHost } from '@docx-editor.dev/core/automation'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { join } from 'node:path'
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'

const work = join(import.meta.dirname, '.work')
const reviewed = join(work, 'edit')
mkdirSync(reviewed, { recursive: true })
const author = '工作台验证'
function open(file) {
  const result = createServerAutomationHost(readFileSync(file))
  assert.ok(result.ok, result.reason)
  const host = result.host
  const op = (action) => {
    const out = host.execute({ operations: [action], expectedRevision: host.revision() })
    assert.ok(out.ok, JSON.stringify(out.results))
    return out.results[0].value
  }
  const document = op({ op: 'getDocument' }).handle
  const body = op({ op: 'getBody', document }).handle
  const find = (text) => {
    const { spans } = op({ op: 'search', scope: { body }, text })
    assert.equal(spans.length, 1)
    return spans[0]
  }
  function save(name) {
    const s = host.save()
    assert.ok(s.ok)
    writeFileSync(join(reviewed, name + '.docx'), s.bytes)
  }
  return { host, op, find, save, body }
}

test('publish edits on a private copy, never overwrite a newer revision', () => {
  const { host, op, find, save } = open(join(work, 'patched', 'mix.docx'))
  try {
    const initial = host.revision()
    const change = { op: 'proposeReplacement', span: find('40%'), text: '30%', author }
    const comment = {
      op: 'insertComment',
      span: find('内嵌明细X7'),
      text: '请复核嵌套明细。',
      author,
      date: '2026-12-16T00:00:00Z',
    }
    const combined = host.execute({ operations: [change, comment], expectedRevision: initial })
    assert.equal(combined.ok, false)
    assert.ok(combined.results.some((r) => r.error?.code === 'conflicting-operations'))
    assert.equal(host.revision(), initial)
    op(change)
    op({ ...comment, span: find('内嵌明细X7') })
    const stale = host.execute({
      operations: [{ op: 'replaceSpan', span: change.span, text: '35%' }],
      expectedRevision: initial,
    })
    assert.equal(stale.ok, false)
    assert.equal(stale.results[0].error.code, 'stale-revision')
    assert.equal(host.revision(), initial + 2)
    save('review')
  } finally {
    host.dispose()
  }

  for (const action of ['accept', 'reject']) {
    const copy = open(join(reviewed, 'review.docx'))
    try {
      const revisions = () => copy.op({ op: 'getRevisions', body: copy.body }).handles
      assert.equal(revisions().length, 4)
      for (let i = 0; i < 2; i++) {
        // The synthetic fixture uses a unique author. This is not an identity check.
        const mine = revisions().find((revision) =>
          JSON.stringify(copy.op({ op: 'getRevisionAuthor', revision })).includes(author),
        )
        assert.ok(mine)
        copy.op({ op: action + 'Revision', revision: mine })
      }
      assert.equal(revisions().length, 2)
      copy.find(action === 'accept' ? '30%' : '40%')
      copy.save(action)
    } finally {
      copy.host.dispose()
    }
  }
})

for (const [name, text] of Object.entries({
  many: '2100款',
  wide: '1900款',
  long1800: '1800款',
  rows100: '验收记录099',
  blockcc: 'XT-7777',
  one: '0001款',
})) {
  test('direct edit of ' + name, () => {
    const { host, op, find, save } = open(join(work, 'patched', name + '.docx'))
    try {
      op({ op: 'replaceSpan', span: find(text), text: 'LOCAL-QA' })
      find('LOCAL-QA')
      save(name + '-edit')
    } finally {
      host.dispose()
    }
  })
}
test('equal-width control in the same 33,000-character paragraph', () => {
  const { host, op, find, save } = open(join(work, 'patched', 'one.docx'))
  try {
    op({ op: 'replaceSpan', span: find('0001款'), text: '0002款' })
    find('0002款')
    save('one-fixed-edit')
  } finally {
    host.dispose()
  }
})
