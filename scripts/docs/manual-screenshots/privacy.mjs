// Only change the local rendering, never the approval or the submitted payload.
export async function maskPhoneNumbers(page) {
  for (const frame of page.frames()) {
    await frame.evaluate(() => {
      const phone = /(?<!\d)(1[3-9]\d)[ -]?\d{4}[ -]?(\d{4})(?!\d)/g
      const mask = value => value.replace(phone, '$1****$2')
      const nodes = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
      while (nodes.nextNode()) {
        const node = nodes.currentNode
        if (node.parentElement?.closest('script, style, noscript')) continue
        const masked = mask(node.data)
        if (masked !== node.data) node.data = masked
      }
      for (const input of document.querySelectorAll('input, textarea')) {
        if (input.type === 'file') continue
        if (mask(input.value) !== input.value) input.value = mask(input.value)
        input.placeholder = mask(input.placeholder)
      }
      if (phone.test(document.body.innerText)) throw new Error('截图中仍有未遮挡的手机号')
    })
  }
}
