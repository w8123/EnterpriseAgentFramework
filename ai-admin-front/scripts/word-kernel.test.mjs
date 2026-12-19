import assert from 'node:assert/strict'
import test from 'node:test'
import { wordKernel } from './word-kernel.mjs'

test('Vite dev applies the same Word core patches as the SDK build', () => {
  const kernel = wordKernel()
  const root = '/node_modules/@docx-editor.dev/core/dist/'
  for (const [file, marker] of [
    ['chunk-3KEHKWY3.js', 'reachCompleteOpen()'],
    ['chunk-NHEE6XIA.js', 'reachChinese('],
    ['dist-6B5SEXL2.js', 'function reachStart()'],
    ['chunk-IQSR57KL.js', 'await e.reachStart()'],
  ]) {
    const production = kernel.load(root + file)
    assert.ok(production.includes(marker), file)
    const devId = 'D:\\work' + (root + file).replaceAll('/', '\\') + '?v=e214c0ff'
    assert.equal(kernel.load(devId), production)
    assert.equal(kernel.load('/unrelated/' + file + '?v=123'), undefined)
  }
  const layout = kernel.load(root + 'chunk-NHEE6XIA.js')
  assert.match(layout, /lineSpacing\.value>240/)
  assert.match(layout, /start:Z.end,end:Z.end\+1/)
  assert.match(layout, /underline.variant==="single"/)
  assert.match(kernel.load(root + 'chunk-3KEHKWY3.js'), /setActiveScope\(o\)/)
})
