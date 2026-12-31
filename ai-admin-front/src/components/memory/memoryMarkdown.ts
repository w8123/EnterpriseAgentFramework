import { renderSafeMarkdown } from '@/utils/safeMarkdown'

/** Keep remote media out of the live DOM, including pasted HTML in older notes. */
function memoryDocument(content: string) {
  const template = document.createElement('template')
  try {
    template.innerHTML = renderSafeMarkdown(content)
  } catch {
    // An unusually nested note must not break the whole list or lose the source.
    const text = document.createElement('pre')
    text.textContent = content
    template.content.append(text)
  }
  template.content.querySelectorAll('img').forEach(image => image.replaceWith(image.alt || '〔图片〕'))
  template.content.querySelectorAll('a').forEach(link => {
    if (!/^https?:\/\//i.test(link.getAttribute('href') || '')) {
      link.replaceWith(...Array.from(link.childNodes))
      return
    }
    link.target = '_blank'
    link.rel = 'noopener noreferrer'
  })
  return template
}

export function renderMemoryNote(content: string): string {
  return memoryDocument(content).innerHTML
}

export function memoryNoteSummary(content: string, maxLength = 140): string {
  const excerpt = content.slice(0, Math.max(1024, maxLength * 4))
  let text = excerpt
  if (/[\n`#*_[~<>|&]|^[-+]\s|^\d+[.)]\s/.test(excerpt)) {
    const fragment = memoryDocument(excerpt).content
    fragment.querySelectorAll('br, th, td, li, p, pre, h1, h2, h3, h4, h5, h6').forEach(el => el.after(' '))
    text = fragment.textContent || ''
  }
  const chars = Array.from(text.replace(/\s+/g, ' ').trim())
  const suffix = chars.length > maxLength || excerpt.length < content.length ? '…' : ''
  return chars.slice(0, maxLength).join('') + suffix
}
