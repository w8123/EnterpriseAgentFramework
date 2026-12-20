import { Parser } from 'htmlparser2';

const BLOCKS = new Set(['p', 'div', 'li', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6']);

/** Plain text for the extraction node. Never insert the result as HTML. */
export function extractHtmlText(source: string): string {
  const parts: string[] = [];
  let hidden = 0;
  new Parser({
    onopentag(name) {
      if (name === 'script' || name === 'style') hidden++;
      if (!hidden && name === 'br') parts.push('\n');
    },
    onclosetag(name) {
      if (name === 'script' || name === 'style') hidden--;
      else if (!hidden && BLOCKS.has(name)) parts.push('\n');
    },
    ontext(text) { if (!hidden) parts.push(text); },
  }, { decodeEntities: false }).end(source);
  return parts.join('').trim();
}
