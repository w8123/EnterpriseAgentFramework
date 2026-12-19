// ReachAI modifications to EigenPal core v2.45.1, Apache-2.0. The published ESM is
// bundled, so bind the reviewed source patches in scripts/word-compat to this
// exact npm artifact. Never mutate node_modules or apply to an unknown release.
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { dirname, join } from 'node:path'
const root = dirname(createRequire(import.meta.url).resolve('@docx-editor.dev/core/package.json'))
const chunk = 'chunk-NHEE6XIA.js'
const digest = 'a9f6a56259d176cb7a7dc4b582c7e035edaeadb6856aff7bb49e32793926ea37'
const read = (file) => readFileSync(join(root, file), 'utf8')

export function patchLayout(code) {
  if (createHash('sha256').update(code).digest('hex') !== digest)
    throw Error('Unexpected EigenPal layout bundle. Revalidate the Word patches.')
  function bind(before, after) {
    if (!code.includes(before) || code.indexOf(before) !== code.lastIndexOf(before))
      throw Error('Word patch site missing or ambiguous: ' + before)
    code = code.replace(before, () => after)
  }
  // Gf, _f, Hf are trustedFontBytes, tableDirectoryBase and tableOffset.
  bind(
    'function OG(e,t,n,r,o,a=false){',
    `
const reachWindowsBoxes = new WeakMap()
function reachWindowsBox(font) {
  if (reachWindowsBoxes.has(font)) return reachWindowsBoxes.get(font)
  const bytes = Gf(font), view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const base = _f(view, bytes.byteLength, font.faceIndex)
  const os2 = base === null ? null : Hf(view, bytes.byteLength, base, 1330851634, 86)
  const head = base === null ? null : Hf(view, bytes.byteLength, base, 1751474532, 54)
  let box = null
  if (os2 !== null && head !== null && (view.getUint16(os2 + 62) & 128) === 0) {
    const units = view.getUint16(head + 18), ascent = view.getUint16(os2 + 74), descent = view.getUint16(os2 + 76)
    if (units >= 16 && units <= 16384 && ascent > 0 && descent > 0 && ascent + descent >= units)
      box = { ascent: ascent / units, descent: descent / units }
  }
  reachWindowsBoxes.set(font, box)
  return box
}
function OG(e,t,n,r,o,a=false){`,
  )
  bind(
    'let s=Rye(e);if(s===0)return n;',
    `let s=Rye(e);if(s===0)return n;
  if (a && !l) {
    const win = reachWindowsBox(e)
    if (win && win.ascent*t+o < n.baseline-r && win.descent*t+o < n.height-n.baseline) {
      const box = (win.ascent+win.descent)*t, leading = box*(vG-1)
      return { height: box+leading, baseline: win.ascent*t+leading/2 }
    }
  }`,
  )
  // Dn resolves w:lang. Keep deletions, moves, formatting, underlines and RTL protected.
  bind(
    'function XJ(e){let t=e.style;return !e.revisions?.length&&',
    `
function reachChinese(piece) { return /^zh(?:-|$)/.test(Dn(piece.props) ?? '') }
function reachBlocked(piece) {
  return !!piece.revisions?.length && (!reachChinese(piece) || piece.revisions.some(r => r.kind !== 'insert'))
}
function XJ(e){let t=e.style;return !reachBlocked(e)&&`,
  )
  bind('W.inlineDrawing||W.revisions?.length||', 'W.inlineDrawing||reachBlocked(W)||')
  // A reduced advance can retain a plain underline. A shifted glyph cannot:
  // it uses transparent ink, so decline that fit before publishing the line.
  bind(
    '!t.textOutline&&!t.underline&&!t.strike',
    '!t.textOutline&&(!t.underline||(t.underline.variant==="single"&&reachChinese(e)&&!e.revisions?.length))&&!t.strike',
  )
  bind(
    'let W=H.span;L=_.before(W.range.start,L)',
    'let W=H.span;if(W.style.underline&&(H.shift!==0||W.glyphOffsetPt))return;L=_.before(W.range.start,L)',
  )
  bind(
    'e.text.length>0&&YJ(e.text).every(n=>n.text===" "||Ot(n.text.codePointAt(0))||bl.test(n.text))',
    'e.text.length>0&&(/^（[0-9]+）$/u.test(e.text)||YJ(e.text).every(n=>n.text===" "||Ot(n.text.codePointAt(0))||bl.test(n.text)||/^[“”]$/u.test(n.text)))',
  )
  // Local optical fitting already requires a measurable face. Handle a quote
  // in an unlabelled CJK run only if the two font families are identical.
  bind(
    'let f=r&&c.fontSlot==="eastAsia",m=YJ(c.text)',
    'let f=r&&(c.fontSlot==="eastAsia"||nIe(c)),m=YJ(c.text)',
  )
  // Keep a lone page break on a sheet with room for its natural line.
  // A floating drawing immediately after the break needs a line on the next sheet.
  bind(
    't.length===1&&i.height<=r+.01',
    't.length===1&&(i.height<=r+.01||(e.lineSpacing?.rule==="auto"&&e.lineSpacing.value>240&&i.height*240/e.lineSpacing.value<=r+.01))',
  )
  bind(
    'Gs=u?.pageBreakMarkOnNextPage===true;continue',
    'Gs=u?.pageBreakMarkOnNextPage===true||ane(e,{start:Z.end,end:Z.end+1});continue',
  )
  bind(
    'f=(s||d)&&o.settings?.punctuationKerning!==false;',
    `f=(s||d)&&(o.settings?.punctuationKerning!==false ||
    (s && o.settings?.legacyLineEndPunctuation===true && o.settings.compression==="compressPunctuation" && e.some(reachChinese)));`,
  )
  return code
}

export function wordKernel() {
  const target = '/@docx-editor.dev/core/dist/' + chunk
  const patched = patchLayout(read('dist/' + chunk))
  let used = false
  return {
    // Part of Vite's dev dependency cache key. Invalidate immutable unpatched chunks.
    name: 'reachai-word-core-v5',
    enforce: 'pre',
    config: () => ({ optimizeDeps: { exclude: ['@docx-editor.dev/core'] } }),
    load(id) {
      // Vite appends a dependency version query in dev, including on nested chunks.
      const path = id.split(/[?#]/, 1)[0].replaceAll('\\', '/')
      if (path.endsWith('/@docx-editor.dev/core/dist/chunk-3KEHKWY3.js')) {
        // Expose the same completeProgressiveOpen(surface) used by selectAll,
        // without changing the user's selection or scrolling to the last page.
        const surface = read('dist/chunk-3KEHKWY3.js')
        const site = 'selectAll(){Oa(ye);'
        if (
          createHash('sha256').update(surface).digest('hex') !==
            'f84f0b9144243e07469c73f38a5eaaa7320db5bbfbcb1557d0a0a8ca9dba4afd' ||
          !surface.includes(site)
        )
          throw Error('Unexpected EigenPal paginated surface')
        // Match the frame-selection fix in scripts/word-compat/textbox-selection.patch.
        // Explicit drawing targets retain the upstream selectDrawing behavior.
        const frame = 'return e.revealParagraph(s),e.selectDrawing(i,s)?{ok:true,changed:false}:l'
        if (!surface.includes(frame) || surface.indexOf(frame) !== surface.lastIndexOf(frame))
          throw Error('Unexpected EigenPal drawing navigation')
        return surface.replace(site, 'reachCompleteOpen(){return Oa(ye)},' + site).replace(
          frame,
          `
            e.revealParagraph(s)
            if (t.scope?.kind === "frame") return e.selectDrawing(i,s)?{ok:true,changed:false}:l
            if (!e.setActiveScope(o) || !Gb(e,o)) return l
            e.setSelection({anchor:{paragraphId:t.blockId,offset:t.start},
              head:{paragraphId:t.blockId,offset:t.start+t.length}})
            return {ok:true,changed:false}
          `,
        )
      }
      // Inline SDK builds cannot use top-level await. Retain lazy WASM startup
      // behind the original loader promise, which also validates the ABI.
      if (path.endsWith('/@docx-editor.dev/core/dist/dist-6B5SEXL2.js')) {
        const source = read('dist/dist-6B5SEXL2.js')
        if (
          createHash('sha256').update(source).digest('hex') !==
          'e618576ca9aad2a7797dd462c4c5eedcc87877cd82ff902a4ebd18db0239e96f'
        )
          throw Error('Unexpected HarfBuzz adapter')
        return source.replace('Rr(await Ot());', 'export async function reachStart(){Rr(await Ot())}')
      }
      if (path.endsWith('/@docx-editor.dev/core/dist/chunk-IQSR57KL.js')) {
        const loader = read('dist/chunk-IQSR57KL.js')
        const site = "import('./dist-6B5SEXL2.js').then(e=>{"
        if (!loader.includes(site)) throw Error('Unexpected HarfBuzz loader')
        return loader.replace(site, "import('./dist-6B5SEXL2.js').then(async e=>{await e.reachStart();")
      }
      if (path.endsWith(target)) {
        used = true
        return patched
      }
    },
    generateBundle() {
      if (!used) this.error('Word layout patch missing from build')
      this.emitFile({
        type: 'asset',
        fileName: 'word-notices.txt',
        source: [
          'EigenPal docx-editor.dev core 2.45.1. ReachAI modified Chinese layout, Windows font metrics, text box selection, progressive pagination access and HarfBuzz initialization.',
          ...[
            'LICENSE',
            'THIRD_PARTY_NOTICES.md',
            'licenses/HarfBuzz-COPYING.txt',
            'licenses/ECMA-376.md',
            'licenses/MaterialSymbols-NOTICE.md',
          ].map(read),
        ].join('\n\n'),
      })
    },
  }
}
